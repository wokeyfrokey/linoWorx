#![forbid(unsafe_code)]

//! Headless CSS Flexbox/Grid layout solver backed by `taffy`.
//!
//! Each `NodeKind::Artboard` owns an independent `TaffyTree` root so edits inside
//! one artboard never force layout recomputation across unrelated artboards.
//!
//! Computed node bounds are stored in **absolute world coordinates**
//! (`parent_origin_x + layout.location.x`, `parent_origin_y + layout.location.y`)
//! with each artboard's origin (`bounds.x`, `bounds.y`) preserved so spatial
//! indexing (`rstar`) and rendering (`Canvas`) share a single coordinate system.
//!
//! `SizingRule::Percent` and `GridTrack::Percent` values follow CSS percentage
//! units (`0.0..=100.0`) and are divided by `100.0` before passing to `taffy`.

mod style_map;

use crate::style_map::{
    detect_hug_fill_cycles, sanitize_non_negative, to_artboard_root_style,
    to_breakpoint_root_style, to_taffy_style, ParentContext,
};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet, HashSet};
use taffy::prelude::{AvailableSpace, NodeId as TaffyNodeId, Size as TaffySize, Style, TaffyTree};
use worx_core::{
    DirtyFlags, DisplayMode, EngineError, EngineResult, NodeId, NodeKey, NodeKind, PositionMode,
    Rect, Scene,
};

/// Maximum parent-to-child traversal depth enforced when building a layout tree.
///
/// The root container sits at depth `0`; direct children are at depth `1`.
/// Descendants deeper than `64` are skipped with a `MAX_DEPTH_EXCEEDED` warning.
pub const MAX_LAYOUT_DEPTH: usize = 64;

const BOUNDS_EPSILON: f32 = 1e-4;
const OVERFLOW_EPSILON: f32 = 0.5;

/// Non-fatal diagnostic emitted during layout solving.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct LayoutWarning {
    pub node_id: NodeId,
    pub code: String,
    pub message: String,
}

/// Summary returned by [`LayoutSolver::solve_scene`].
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct LayoutOutcome {
    pub solved_nodes: usize,
    pub artboards_solved: usize,
    pub warnings: Vec<LayoutWarning>,
}

/// Non-mutating responsive width simulation returned by [`LayoutSolver::simulate_breakpoint_width`].
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct BreakpointStressResult {
    pub width: f32,
    pub overflow_node_ids: Vec<NodeId>,
    pub resolved_bounds: BTreeMap<NodeId, Rect>,
}

/// Leaf intrinsic dimensions captured prior to running `taffy` layout so
/// `Hug` leaves keep their existing size while still supporting `align-items: stretch`.
#[derive(Clone, Copy, Debug)]
struct LeafMeasure {
    width: f32,
    height: f32,
}

/// Pure-Rust layout solver wrapping `taffy` with zero `taffy` types in the public API.
#[derive(Clone, Debug, Default)]
pub struct LayoutSolver;

impl LayoutSolver {
    pub fn new() -> Self {
        Self
    }

    /// Solves layout for every `NodeKind::Artboard` in `scene` using one independent
    /// `TaffyTree` per artboard.
    ///
    /// * Discovers artboards recursively through `NodeKind::Page` and `NodeKind::Section` roots.
    /// * Skips `NodeKind::Annotation` and `NodeKind::Slice` nodes from flow layout.
    /// * Writes absolute world coordinates (`parent_origin + location`) into `HotNode.bounds`.
    /// * Marks `DirtyFlags::SPATIAL | DirtyFlags::PAINT` only when bounds actually change,
    ///   and clears `DirtyFlags::LAYOUT` on every solved node.
    pub fn solve_scene(&mut self, scene: &mut Scene) -> EngineResult<LayoutOutcome> {
        let mut artboard_keys = Vec::new();
        let mut visited = HashSet::new();
        let roots = scene.roots.clone();
        for root_key in roots {
            collect_artboards(scene, root_key, &mut visited, &mut artboard_keys);
        }

        let mut outcome = LayoutOutcome::default();
        for artboard_key in artboard_keys {
            let Some(artboard_id) = scene.id_for_key(artboard_key) else {
                continue;
            };
            let Some(artboard_hot) = scene.hot.get(artboard_key) else {
                continue;
            };
            let origin_x = sanitize_finite_origin(artboard_hot.bounds.x);
            let origin_y = sanitize_finite_origin(artboard_hot.bounds.y);
            let viewport_w = sanitize_non_negative(artboard_hot.bounds.width);
            let viewport_h = sanitize_non_negative(artboard_hot.bounds.height);
            let artboard_bounds = Rect::new(origin_x, origin_y, viewport_w, viewport_h);

            let Some(artboard_warm) = scene.warm.get(artboard_key) else {
                continue;
            };
            let root_style = to_artboard_root_style(&artboard_warm.layout, artboard_bounds);
            let root_parent_ctx = ParentContext::from_node(&artboard_warm.layout, true);

            let mut tree: TaffyTree<LeafMeasure> = TaffyTree::new();
            let mut active_path = HashSet::new();
            active_path.insert(artboard_key);
            let root_children = build_children(
                scene,
                artboard_key,
                root_parent_ctx,
                1,
                &mut tree,
                &mut active_path,
                &mut outcome.warnings,
            )?;

            let root_taffy = if root_children.is_empty() {
                tree.new_leaf_with_context(
                    root_style,
                    LeafMeasure {
                        width: viewport_w,
                        height: viewport_h,
                    },
                )
            } else {
                tree.new_with_children(root_style, &root_children.taffy_ids())
            }
            .map_err(|e| map_taffy_error("create artboard layout root", artboard_id, e))?;

            let available = TaffySize {
                width: AvailableSpace::Definite(viewport_w),
                height: AvailableSpace::Definite(viewport_h),
            };
            tree.compute_layout_with_measure(root_taffy, available, measure_leaf)
                .map_err(|e| map_taffy_error("compute artboard layout", artboard_id, e))?;

            let root_entry = BuiltNode {
                node_id: artboard_id,
                node_key: artboard_key,
                taffy_id: root_taffy,
                children: root_children,
            };
            let solved = apply_world_layout(scene, &tree, &root_entry, origin_x, origin_y, true)?;
            outcome.solved_nodes = outcome.solved_nodes.saturating_add(solved);
            outcome.artboards_solved = outcome.artboards_solved.saturating_add(1);
        }

        Ok(outcome)
    }

    /// Simulates resizing `container_id` to `test_width` without mutating `scene`.
    ///
    /// Returns the resolved world bounds (anchored at the container's current `x, y`)
    /// and any descendant `NodeId` whose right or bottom edge overflows its parent's
    /// content box (for in-flow nodes) or outer bounds (for `PositionMode::Absolute` nodes).
    pub fn simulate_breakpoint_width(
        &self,
        scene: &Scene,
        container_id: NodeId,
        test_width: f32,
    ) -> EngineResult<BreakpointStressResult> {
        let container_key = scene
            .key_for_id(container_id)
            .ok_or(EngineError::NodeNotFound {
                node_id: container_id,
            })?;
        let container_hot = scene
            .hot
            .get(container_key)
            .ok_or(EngineError::NodeNotFound {
                node_id: container_id,
            })?;
        let container_warm = scene
            .warm
            .get(container_key)
            .ok_or(EngineError::NodeNotFound {
                node_id: container_id,
            })?;

        let width = sanitize_non_negative(test_width);
        let origin_x = sanitize_finite_origin(container_hot.bounds.x);
        let origin_y = sanitize_finite_origin(container_hot.bounds.y);
        let is_artboard = matches!(container_warm.kind, NodeKind::Artboard { .. });

        let (root_style, definite_height) = to_breakpoint_root_style(
            &container_warm.layout,
            container_hot.bounds,
            width,
            is_artboard,
        );
        let root_parent_ctx = ParentContext::from_node(&container_warm.layout, is_artboard);

        let mut tree: TaffyTree<LeafMeasure> = TaffyTree::new();
        let mut active_path = HashSet::new();
        active_path.insert(container_key);
        let mut ignored_warnings = Vec::new();
        let root_children = build_children(
            scene,
            container_key,
            root_parent_ctx,
            1,
            &mut tree,
            &mut active_path,
            &mut ignored_warnings,
        )?;

        let root_taffy = if root_children.is_empty() {
            tree.new_leaf_with_context(
                root_style,
                LeafMeasure {
                    width,
                    height: definite_height.unwrap_or(0.0),
                },
            )
        } else {
            tree.new_with_children(root_style, &root_children.taffy_ids())
        }
        .map_err(|e| map_taffy_error("create breakpoint root", container_id, e))?;

        let available = TaffySize {
            width: AvailableSpace::Definite(width),
            height: match definite_height {
                Some(h) => AvailableSpace::Definite(h),
                None => AvailableSpace::MaxContent,
            },
        };
        tree.compute_layout_with_measure(root_taffy, available, measure_leaf)
            .map_err(|e| map_taffy_error("simulate breakpoint layout", container_id, e))?;

        let root_entry = BuiltNode {
            node_id: container_id,
            node_key: container_key,
            taffy_id: root_taffy,
            children: root_children,
        };

        let mut resolved_bounds = BTreeMap::new();
        let mut overflow_set = BTreeSet::new();
        collect_breakpoint_results(
            scene,
            &tree,
            &root_entry,
            origin_x,
            origin_y,
            true,
            &mut resolved_bounds,
            &mut overflow_set,
        )?;

        Ok(BreakpointStressResult {
            width,
            overflow_node_ids: overflow_set.into_iter().collect(),
            resolved_bounds,
        })
    }
}

struct BuiltNode {
    node_id: NodeId,
    node_key: NodeKey,
    taffy_id: TaffyNodeId,
    children: Vec<BuiltNode>,
}

trait BuiltSliceExt {
    fn taffy_ids(&self) -> Vec<TaffyNodeId>;
}

impl BuiltSliceExt for [BuiltNode] {
    fn taffy_ids(&self) -> Vec<TaffyNodeId> {
        self.iter().map(|c| c.taffy_id).collect()
    }
}

fn sanitize_finite_origin(value: f32) -> f32 {
    if value.is_finite() {
        value
    } else {
        0.0
    }
}

fn map_taffy_error(action: &str, node_id: NodeId, err: taffy::TaffyError) -> EngineError {
    EngineError::Internal {
        message: format!("Failed to {action} for node {node_id}: {err:?}"),
    }
}

fn measure_leaf(
    known_dimensions: TaffySize<Option<f32>>,
    _available_space: TaffySize<AvailableSpace>,
    _node_id: TaffyNodeId,
    context: Option<&mut LeafMeasure>,
    _style: &Style,
) -> TaffySize<f32> {
    let intrinsic = context.copied().unwrap_or(LeafMeasure {
        width: 0.0,
        height: 0.0,
    });
    TaffySize {
        width: known_dimensions.width.unwrap_or(intrinsic.width),
        height: known_dimensions.height.unwrap_or(intrinsic.height),
    }
}

fn collect_artboards(
    scene: &Scene,
    key: NodeKey,
    visited: &mut HashSet<NodeKey>,
    out: &mut Vec<NodeKey>,
) {
    if !visited.insert(key) {
        return;
    }
    let Some(warm) = scene.warm.get(key) else {
        return;
    };
    match warm.kind {
        NodeKind::Artboard { .. } => {
            out.push(key);
        }
        NodeKind::Page | NodeKind::Section { .. } => {
            if let Some(hot) = scene.hot.get(key) {
                for &child_key in &hot.children {
                    collect_artboards(scene, child_key, visited, out);
                }
            }
        }
        _ => {}
    }
}

fn should_skip_in_layout(kind: &NodeKind) -> bool {
    matches!(kind, NodeKind::Annotation(_) | NodeKind::Slice(_))
}

fn build_children(
    scene: &Scene,
    parent_key: NodeKey,
    parent_ctx: ParentContext,
    child_depth: usize,
    tree: &mut TaffyTree<LeafMeasure>,
    active_path: &mut HashSet<NodeKey>,
    warnings: &mut Vec<LayoutWarning>,
) -> EngineResult<Vec<BuiltNode>> {
    let Some(parent_hot) = scene.hot.get(parent_key) else {
        return Ok(Vec::new());
    };
    let mut built = Vec::with_capacity(parent_hot.children.len());

    for &child_key in &parent_hot.children {
        let Some(child_id) = scene.id_for_key(child_key) else {
            continue;
        };
        let Some(child_warm) = scene.warm.get(child_key) else {
            continue;
        };
        if should_skip_in_layout(&child_warm.kind) {
            continue;
        }
        if !active_path.insert(child_key) {
            warnings.push(LayoutWarning {
                node_id: child_id,
                code: "CYCLE_SKIPPED".into(),
                message: format!("Skipped cyclic layout reference at node {child_id}"),
            });
            continue;
        }

        if child_depth > MAX_LAYOUT_DEPTH {
            warnings.push(LayoutWarning {
                node_id: child_id,
                code: "MAX_DEPTH_EXCEEDED".into(),
                message: format!(
                    "Layout recursion depth exceeded max {MAX_LAYOUT_DEPTH} at node {child_id}"
                ),
            });
            active_path.remove(&child_key);
            continue;
        }

        for (code, message) in detect_hug_fill_cycles(child_id, &child_warm.layout, parent_ctx) {
            warnings.push(LayoutWarning {
                node_id: child_id,
                code: code.into(),
                message,
            });
        }

        let style = to_taffy_style(&child_warm.layout, parent_ctx);
        let next_parent_ctx = ParentContext::from_node(&child_warm.layout, false);
        let grandchildren = build_children(
            scene,
            child_key,
            next_parent_ctx,
            child_depth.saturating_add(1),
            tree,
            active_path,
            warnings,
        )?;

        let taffy_id = if grandchildren.is_empty() {
            let bounds = scene
                .hot
                .get(child_key)
                .map(|h| h.bounds)
                .unwrap_or(Rect::ZERO);
            tree.new_leaf_with_context(
                style,
                LeafMeasure {
                    width: sanitize_non_negative(bounds.width),
                    height: sanitize_non_negative(bounds.height),
                },
            )
        } else {
            tree.new_with_children(style, &grandchildren.taffy_ids())
        }
        .map_err(|e| map_taffy_error("create layout node", child_id, e))?;

        active_path.remove(&child_key);
        built.push(BuiltNode {
            node_id: child_id,
            node_key: child_key,
            taffy_id,
            children: grandchildren,
        });
    }

    Ok(built)
}

fn bounds_differ(a: Rect, b: Rect) -> bool {
    (a.x - b.x).abs() > BOUNDS_EPSILON
        || (a.y - b.y).abs() > BOUNDS_EPSILON
        || (a.width - b.width).abs() > BOUNDS_EPSILON
        || (a.height - b.height).abs() > BOUNDS_EPSILON
}

fn apply_world_layout(
    scene: &mut Scene,
    tree: &TaffyTree<LeafMeasure>,
    entry: &BuiltNode,
    parent_world_x: f32,
    parent_world_y: f32,
    is_root: bool,
) -> EngineResult<usize> {
    let layout = tree
        .layout(entry.taffy_id)
        .map_err(|e| map_taffy_error("read computed layout", entry.node_id, e))?;

    let (world_x, world_y) = if is_root {
        (parent_world_x, parent_world_y)
    } else {
        (
            parent_world_x + layout.location.x,
            parent_world_y + layout.location.y,
        )
    };
    let next_bounds = Rect::new(world_x, world_y, layout.size.width, layout.size.height);

    if let Some(hot) = scene.hot.get_mut(entry.node_key) {
        if bounds_differ(hot.bounds, next_bounds) {
            hot.bounds = next_bounds;
            hot.dirty
                .insert(DirtyFlags::SPATIAL.union(DirtyFlags::PAINT));
        }
        hot.dirty.remove(DirtyFlags::LAYOUT);
    }

    let mut count = 1usize;
    for child in &entry.children {
        count = count.saturating_add(apply_world_layout(
            scene, tree, child, world_x, world_y, false,
        )?);
    }
    Ok(count)
}

#[allow(clippy::too_many_arguments)]
fn collect_breakpoint_results(
    scene: &Scene,
    tree: &TaffyTree<LeafMeasure>,
    entry: &BuiltNode,
    parent_world_x: f32,
    parent_world_y: f32,
    is_root: bool,
    resolved_bounds: &mut BTreeMap<NodeId, Rect>,
    overflow_node_ids: &mut BTreeSet<NodeId>,
) -> EngineResult<()> {
    let layout = tree
        .layout(entry.taffy_id)
        .map_err(|e| map_taffy_error("read breakpoint layout", entry.node_id, e))?;

    let (world_x, world_y) = if is_root {
        (parent_world_x, parent_world_y)
    } else {
        (
            parent_world_x + layout.location.x,
            parent_world_y + layout.location.y,
        )
    };
    let parent_rect = Rect::new(world_x, world_y, layout.size.width, layout.size.height);
    resolved_bounds.insert(entry.node_id, parent_rect);

    let pad_right = sanitize_non_negative(layout.padding.right);
    let pad_bottom = sanitize_non_negative(layout.padding.bottom);

    for child in &entry.children {
        let child_layout = tree
            .layout(child.taffy_id)
            .map_err(|e| map_taffy_error("read child breakpoint layout", child.node_id, e))?;
        let child_warm = scene.warm.get(child.node_key);
        let child_display = child_warm.map(|w| w.layout.display).unwrap_or_default();
        let child_position = child_warm.map(|w| w.layout.position).unwrap_or_default();

        let child_rect = Rect::new(
            world_x + child_layout.location.x,
            world_y + child_layout.location.y,
            child_layout.size.width,
            child_layout.size.height,
        );

        if child_display != DisplayMode::None {
            let (bound_right, bound_bottom) = match child_position {
                PositionMode::Absolute => (parent_rect.right(), parent_rect.bottom()),
                PositionMode::Relative => (
                    parent_rect.right() - pad_right,
                    parent_rect.bottom() - pad_bottom,
                ),
            };
            if child_rect.right() > bound_right + OVERFLOW_EPSILON
                || child_rect.bottom() > bound_bottom + OVERFLOW_EPSILON
            {
                overflow_node_ids.insert(child.node_id);
            }
        }

        collect_breakpoint_results(
            scene,
            tree,
            child,
            world_x,
            world_y,
            false,
            resolved_bounds,
            overflow_node_ids,
        )?;
    }

    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use worx_core::{
        Edges, FlexDirectionKind, FlexWrapKind, GridTrack, JustifyContentKind, LayoutSpec,
        ReadyStatus, RedlineNote, ShapeKind, SizingRule, SliceData,
    };

    fn artboard_kind() -> NodeKind {
        NodeKind::Artboard {
            display_scale: 1.0,
            background_argb: 0xFFFF_FFFF,
            ready_status: ReadyStatus::Draft,
        }
    }

    fn fixed_layout(width: f32, height: f32) -> LayoutSpec {
        LayoutSpec {
            width: SizingRule::Fixed { value: width },
            height: SizingRule::Fixed { value: height },
            ..LayoutSpec::default()
        }
    }

    fn rect_shape() -> NodeKind {
        NodeKind::Shape(ShapeKind::Rectangle {
            corner_radii: [0.0; 4],
        })
    }

    #[test]
    fn flexbox_row_column_wrap_and_gap_auto() -> EngineResult<()> {
        let mut scene = Scene::new();
        let artboard = scene.create_node(
            "Board",
            artboard_kind(),
            None,
            Rect::new(100.0, 50.0, 400.0, 600.0),
            1,
        )?;
        scene.set_layout(
            artboard,
            LayoutSpec {
                display: DisplayMode::Flex,
                flex_direction: FlexDirectionKind::Column,
                gap_row: 10.0,
                padding: Edges::all(10.0),
                ..LayoutSpec::default()
            },
            2,
        )?;

        // Row with Gap: Auto (SpaceBetween)
        let spaced_row = scene.create_node(
            "SpacedRow",
            NodeKind::Frame { is_slot: false },
            Some(artboard),
            Rect::ZERO,
            3,
        )?;
        scene.set_layout(
            spaced_row,
            LayoutSpec {
                display: DisplayMode::Flex,
                flex_direction: FlexDirectionKind::Row,
                justify_content: JustifyContentKind::SpaceBetween,
                width: SizingRule::Fill,
                height: SizingRule::Fixed { value: 40.0 },
                ..LayoutSpec::default()
            },
            4,
        )?;
        let left = scene.create_node("Left", rect_shape(), Some(spaced_row), Rect::ZERO, 5)?;
        scene.set_layout(left, fixed_layout(60.0, 40.0), 6)?;
        let right = scene.create_node("Right", rect_shape(), Some(spaced_row), Rect::ZERO, 7)?;
        scene.set_layout(right, fixed_layout(80.0, 40.0), 8)?;

        // Wrapping row
        let wrap_row = scene.create_node(
            "WrapRow",
            NodeKind::Frame { is_slot: false },
            Some(artboard),
            Rect::ZERO,
            9,
        )?;
        scene.set_layout(
            wrap_row,
            LayoutSpec {
                display: DisplayMode::Flex,
                flex_direction: FlexDirectionKind::Row,
                flex_wrap: FlexWrapKind::Wrap,
                gap_col: 10.0,
                gap_row: 8.0,
                width: SizingRule::Fixed { value: 220.0 },
                height: SizingRule::Hug,
                ..LayoutSpec::default()
            },
            10,
        )?;
        let c1 = scene.create_node("C1", rect_shape(), Some(wrap_row), Rect::ZERO, 11)?;
        scene.set_layout(c1, fixed_layout(100.0, 30.0), 12)?;
        let c2 = scene.create_node("C2", rect_shape(), Some(wrap_row), Rect::ZERO, 13)?;
        scene.set_layout(c2, fixed_layout(100.0, 30.0), 14)?;
        let c3 = scene.create_node("C3", rect_shape(), Some(wrap_row), Rect::ZERO, 15)?;
        scene.set_layout(c3, fixed_layout(100.0, 30.0), 16)?;

        // Annotations and slices are excluded from layout flow.
        let note = scene.create_node(
            "Pin",
            NodeKind::Annotation(RedlineNote::default()),
            Some(artboard),
            Rect::new(5.0, 6.0, 12.0, 12.0),
            17,
        )?;
        let slice = scene.create_node(
            "Slice",
            NodeKind::Slice(SliceData {
                format: worx_core::SliceFormat::Svg,
                scale: 1.0,
                export_name: "hero".into(),
                target_node_id: None,
            }),
            Some(artboard),
            Rect::new(7.0, 8.0, 20.0, 20.0),
            18,
        )?;

        scene.clear_dirty_flags(DirtyFlags::SPATIAL.union(DirtyFlags::PAINT));
        let mut solver = LayoutSolver::new();
        let outcome = solver.solve_scene(&mut scene)?;
        assert_eq!(outcome.artboards_solved, 1);
        assert_eq!(outcome.solved_nodes, 8);
        assert!(outcome.warnings.is_empty());

        let row_key = scene
            .key_for_id(spaced_row)
            .ok_or(EngineError::NodeNotFound {
                node_id: spaced_row,
            })?;
        let left_key = scene
            .key_for_id(left)
            .ok_or(EngineError::NodeNotFound { node_id: left })?;
        let right_key = scene
            .key_for_id(right)
            .ok_or(EngineError::NodeNotFound { node_id: right })?;
        // Inner width = 400 - 20 = 380; origin_x = 100 + 10 = 110.
        assert_eq!(
            scene.hot[row_key].bounds,
            Rect::new(110.0, 60.0, 380.0, 40.0)
        );
        assert_eq!(
            scene.hot[left_key].bounds,
            Rect::new(110.0, 60.0, 60.0, 40.0)
        );
        assert_eq!(
            scene.hot[right_key].bounds,
            Rect::new(410.0, 60.0, 80.0, 40.0)
        );

        // Dirty flags cleared LAYOUT and set SPATIAL | PAINT when bounds moved.
        assert!(!scene.hot[row_key].dirty.contains(DirtyFlags::LAYOUT));
        assert!(scene.hot[row_key].dirty.contains(DirtyFlags::SPATIAL));
        assert!(scene.hot[row_key].dirty.contains(DirtyFlags::PAINT));

        let c1_key = scene
            .key_for_id(c1)
            .ok_or(EngineError::NodeNotFound { node_id: c1 })?;
        let c2_key = scene
            .key_for_id(c2)
            .ok_or(EngineError::NodeNotFound { node_id: c2 })?;
        let c3_key = scene
            .key_for_id(c3)
            .ok_or(EngineError::NodeNotFound { node_id: c3 })?;
        let wrap_key = scene
            .key_for_id(wrap_row)
            .ok_or(EngineError::NodeNotFound { node_id: wrap_row })?;
        // wrap_row starts at y = 60 + 40 + 10 = 110.
        assert_eq!(
            scene.hot[c1_key].bounds,
            Rect::new(110.0, 110.0, 100.0, 30.0)
        );
        assert_eq!(
            scene.hot[c2_key].bounds,
            Rect::new(220.0, 110.0, 100.0, 30.0)
        );
        // c3 wraps to second row: y = 110 + 30 + 8 = 148.
        assert_eq!(
            scene.hot[c3_key].bounds,
            Rect::new(110.0, 148.0, 100.0, 30.0)
        );
        assert_eq!(scene.hot[wrap_key].bounds.height, 68.0);

        // Annotation and Slice remain untouched.
        let note_key = scene
            .key_for_id(note)
            .ok_or(EngineError::NodeNotFound { node_id: note })?;
        let slice_key = scene
            .key_for_id(slice)
            .ok_or(EngineError::NodeNotFound { node_id: slice })?;
        assert_eq!(scene.hot[note_key].bounds, Rect::new(5.0, 6.0, 12.0, 12.0));
        assert_eq!(scene.hot[slice_key].bounds, Rect::new(7.0, 8.0, 20.0, 20.0));
        Ok(())
    }

    #[test]
    fn css_grid_tracks_and_gaps() -> EngineResult<()> {
        let mut scene = Scene::new();
        let artboard = scene.create_node(
            "GridBoard",
            artboard_kind(),
            None,
            Rect::new(0.0, 0.0, 400.0, 300.0),
            1,
        )?;
        scene.set_layout(
            artboard,
            LayoutSpec {
                display: DisplayMode::Grid,
                grid_columns: vec![
                    GridTrack::Px { value: 60.0 },
                    GridTrack::Percent { value: 25.0 },
                    GridTrack::Auto,
                    GridTrack::Fr { value: 1.0 },
                ],
                grid_rows: vec![GridTrack::Px { value: 40.0 }, GridTrack::Fr { value: 1.0 }],
                gap_col: 10.0,
                gap_row: 12.0,
                ..LayoutSpec::default()
            },
            2,
        )?;

        let mut items = Vec::new();
        for i in 0..8 {
            let id = scene.create_node(
                format!("Cell{i}"),
                rect_shape(),
                Some(artboard),
                Rect::new(0.0, 0.0, if i == 2 { 50.0 } else { 0.0 }, 0.0),
                3 + i,
            )?;
            if i == 2 {
                scene.set_layout(
                    id,
                    LayoutSpec {
                        width: SizingRule::Fixed { value: 50.0 },
                        height: SizingRule::Fill,
                        ..LayoutSpec::default()
                    },
                    20 + i,
                )?;
            } else {
                scene.set_layout(
                    id,
                    LayoutSpec {
                        width: SizingRule::Fill,
                        height: SizingRule::Fill,
                        ..LayoutSpec::default()
                    },
                    20 + i,
                )?;
            }
            items.push(id);
        }

        let mut solver = LayoutSolver::new();
        let outcome = solver.solve_scene(&mut scene)?;
        assert_eq!(outcome.solved_nodes, 9);
        assert!(outcome.warnings.is_empty());

        // Columns: 60px, 25% of 400 = 100px, auto (50px from Cell2), 1fr = 400 - (60+100+50) - 3*10 = 160px.
        let b0 = scene.hot[scene
            .key_for_id(items[0])
            .ok_or(EngineError::NodeNotFound { node_id: items[0] })?]
        .bounds;
        let b1 = scene.hot[scene
            .key_for_id(items[1])
            .ok_or(EngineError::NodeNotFound { node_id: items[1] })?]
        .bounds;
        let b2 = scene.hot[scene
            .key_for_id(items[2])
            .ok_or(EngineError::NodeNotFound { node_id: items[2] })?]
        .bounds;
        let b3 = scene.hot[scene
            .key_for_id(items[3])
            .ok_or(EngineError::NodeNotFound { node_id: items[3] })?]
        .bounds;
        let b4 = scene.hot[scene
            .key_for_id(items[4])
            .ok_or(EngineError::NodeNotFound { node_id: items[4] })?]
        .bounds;

        assert_eq!(b0, Rect::new(0.0, 0.0, 60.0, 40.0));
        assert_eq!(b1, Rect::new(70.0, 0.0, 100.0, 40.0));
        assert_eq!(b2, Rect::new(180.0, 0.0, 50.0, 40.0));
        assert_eq!(b3, Rect::new(240.0, 0.0, 160.0, 40.0));
        // Second row: y = 40 + 12 = 52, height = 300 - 52 = 248.
        assert_eq!(b4, Rect::new(0.0, 52.0, 60.0, 248.0));
        Ok(())
    }

    #[test]
    fn absolute_position_excluded_from_sibling_flow() -> EngineResult<()> {
        let mut scene = Scene::new();
        let artboard = scene.create_node(
            "Board",
            artboard_kind(),
            None,
            Rect::new(0.0, 0.0, 200.0, 100.0),
            1,
        )?;
        scene.set_layout(
            artboard,
            LayoutSpec {
                display: DisplayMode::Flex,
                flex_direction: FlexDirectionKind::Row,
                gap_col: 10.0,
                ..LayoutSpec::default()
            },
            2,
        )?;

        let s1 = scene.create_node("S1", rect_shape(), Some(artboard), Rect::ZERO, 3)?;
        scene.set_layout(s1, fixed_layout(50.0, 40.0), 4)?;
        let badge = scene.create_node("Badge", rect_shape(), Some(artboard), Rect::ZERO, 5)?;
        scene.set_layout(
            badge,
            LayoutSpec {
                position: PositionMode::Absolute,
                inset_top: Some(8.0),
                inset_right: Some(12.0),
                width: SizingRule::Fixed { value: 20.0 },
                height: SizingRule::Fixed { value: 20.0 },
                ..LayoutSpec::default()
            },
            6,
        )?;
        let s2 = scene.create_node("S2", rect_shape(), Some(artboard), Rect::ZERO, 7)?;
        scene.set_layout(s2, fixed_layout(50.0, 40.0), 8)?;

        let mut solver = LayoutSolver::new();
        solver.solve_scene(&mut scene)?;

        let s1_b = scene.hot[scene
            .key_for_id(s1)
            .ok_or(EngineError::NodeNotFound { node_id: s1 })?]
        .bounds;
        let s2_b = scene.hot[scene
            .key_for_id(s2)
            .ok_or(EngineError::NodeNotFound { node_id: s2 })?]
        .bounds;
        let badge_b = scene.hot[scene
            .key_for_id(badge)
            .ok_or(EngineError::NodeNotFound { node_id: badge })?]
        .bounds;

        assert_eq!(s1_b, Rect::new(0.0, 0.0, 50.0, 40.0));
        // S2 sits immediately after S1 + gap (no space consumed by badge).
        assert_eq!(s2_b, Rect::new(60.0, 0.0, 50.0, 40.0));
        // Badge pinned to top-right: x = 200 - 12 - 20 = 168, y = 8.
        assert_eq!(badge_b, Rect::new(168.0, 8.0, 20.0, 20.0));
        Ok(())
    }

    #[test]
    fn min_and_max_width_bounds_honored() -> EngineResult<()> {
        let mut scene = Scene::new();
        let artboard = scene.create_node(
            "Board",
            artboard_kind(),
            None,
            Rect::new(0.0, 0.0, 600.0, 200.0),
            1,
        )?;
        scene.set_layout(
            artboard,
            LayoutSpec {
                display: DisplayMode::Flex,
                flex_direction: FlexDirectionKind::Column,
                ..LayoutSpec::default()
            },
            2,
        )?;

        let clamped_min =
            scene.create_node("MinCard", rect_shape(), Some(artboard), Rect::ZERO, 3)?;
        scene.set_layout(
            clamped_min,
            LayoutSpec {
                width: SizingRule::Fixed { value: 120.0 },
                min_width: Some(280.0),
                height: SizingRule::Fixed { value: 40.0 },
                ..LayoutSpec::default()
            },
            4,
        )?;
        let clamped_max =
            scene.create_node("MaxCard", rect_shape(), Some(artboard), Rect::ZERO, 5)?;
        scene.set_layout(
            clamped_max,
            LayoutSpec {
                width: SizingRule::Percent { value: 100.0 },
                max_width: Some(480.0),
                height: SizingRule::Fixed { value: 40.0 },
                ..LayoutSpec::default()
            },
            6,
        )?;

        let mut solver = LayoutSolver::new();
        solver.solve_scene(&mut scene)?;

        let min_b = scene.hot[scene
            .key_for_id(clamped_min)
            .ok_or(EngineError::NodeNotFound {
                node_id: clamped_min,
            })?]
        .bounds;
        let max_b = scene.hot[scene
            .key_for_id(clamped_max)
            .ok_or(EngineError::NodeNotFound {
                node_id: clamped_max,
            })?]
        .bounds;
        assert_eq!(min_b.width, 280.0);
        assert_eq!(max_b.width, 480.0);
        Ok(())
    }

    #[test]
    fn hug_fill_cycle_emits_warning_without_crashing() -> EngineResult<()> {
        let mut scene = Scene::new();
        let artboard = scene.create_node(
            "Board",
            artboard_kind(),
            None,
            Rect::new(0.0, 0.0, 400.0, 400.0),
            1,
        )?;
        let parent_hug = scene.create_node(
            "HugParent",
            NodeKind::Frame { is_slot: false },
            Some(artboard),
            Rect::ZERO,
            2,
        )?;
        scene.set_layout(
            parent_hug,
            LayoutSpec {
                display: DisplayMode::Flex,
                flex_direction: FlexDirectionKind::Row,
                width: SizingRule::Hug,
                height: SizingRule::Hug,
                ..LayoutSpec::default()
            },
            3,
        )?;
        let child_fill = scene.create_node(
            "FillChild",
            NodeKind::Frame { is_slot: false },
            Some(parent_hug),
            Rect::ZERO,
            4,
        )?;
        scene.set_layout(
            child_fill,
            LayoutSpec {
                width: SizingRule::Fill,
                height: SizingRule::Fill,
                ..LayoutSpec::default()
            },
            5,
        )?;

        let mut solver = LayoutSolver::new();
        let outcome = solver.solve_scene(&mut scene)?;
        assert_eq!(outcome.artboards_solved, 1);
        assert!(outcome
            .warnings
            .iter()
            .any(|w| w.node_id == child_fill && w.code == "HUG_FILL_CYCLE"));
        assert_eq!(
            outcome
                .warnings
                .iter()
                .filter(|w| w.node_id == child_fill && w.code == "HUG_FILL_CYCLE")
                .count(),
            2
        );
        Ok(())
    }

    #[test]
    fn max_layout_depth_64_enforced_gracefully() -> EngineResult<()> {
        let mut scene = Scene::new();
        let artboard = scene.create_node(
            "DeepBoard",
            artboard_kind(),
            None,
            Rect::new(0.0, 0.0, 500.0, 500.0),
            1,
        )?;
        let mut parent = artboard;
        let mut node_at_65 = 0;
        for depth in 1..=70usize {
            let child = scene.create_node(
                format!("Frame_{depth}"),
                NodeKind::Frame { is_slot: false },
                Some(parent),
                Rect::ZERO,
                depth as u64 + 1,
            )?;
            if depth == MAX_LAYOUT_DEPTH + 1 {
                node_at_65 = child;
            }
            parent = child;
        }

        // Sibling directly under artboard still solves cleanly.
        let sibling =
            scene.create_node("Sibling", rect_shape(), Some(artboard), Rect::ZERO, 200)?;
        scene.set_layout(sibling, fixed_layout(40.0, 40.0), 201)?;

        let mut solver = LayoutSolver::new();
        let outcome = solver.solve_scene(&mut scene)?;
        assert_eq!(outcome.artboards_solved, 1);
        assert!(outcome
            .warnings
            .iter()
            .any(|w| w.node_id == node_at_65 && w.code == "MAX_DEPTH_EXCEEDED"));
        let sibling_b = scene.hot[scene
            .key_for_id(sibling)
            .ok_or(EngineError::NodeNotFound { node_id: sibling })?]
        .bounds;
        assert_eq!(sibling_b.width, 40.0);
        assert_eq!(sibling_b.height, 40.0);
        Ok(())
    }

    #[test]
    fn multiple_artboards_solve_independently() -> EngineResult<()> {
        let mut scene = Scene::new();
        let page = scene.create_node("Page 1", NodeKind::Page, None, Rect::ZERO, 1)?;
        let section = scene.create_node(
            "Auth",
            NodeKind::Section {
                ready_status: ReadyStatus::Ready,
            },
            Some(page),
            Rect::ZERO,
            2,
        )?;

        let board_a = scene.create_node(
            "Login",
            artboard_kind(),
            Some(section),
            Rect::new(0.0, 0.0, 390.0, 844.0),
            3,
        )?;
        let card_a = scene.create_node("CardA", rect_shape(), Some(board_a), Rect::ZERO, 4)?;
        scene.set_layout(card_a, fixed_layout(100.0, 50.0), 5)?;

        let board_b = scene.create_node(
            "Signup",
            artboard_kind(),
            Some(page),
            Rect::new(500.0, 40.0, 412.0, 915.0),
            6,
        )?;
        let card_b = scene.create_node("CardB", rect_shape(), Some(board_b), Rect::ZERO, 7)?;
        scene.set_layout(card_b, fixed_layout(120.0, 60.0), 8)?;

        let mut solver = LayoutSolver::new();
        let outcome = solver.solve_scene(&mut scene)?;
        assert_eq!(outcome.artboards_solved, 2);
        assert_eq!(outcome.solved_nodes, 4);

        // First solve clears LAYOUT on both boards; edit only board_a and verify board_b keeps clean SPATIAL | PAINT.
        scene.clear_dirty_flags(DirtyFlags::ALL);
        scene.set_layout(card_a, fixed_layout(180.0, 50.0), 9)?;
        let outcome2 = solver.solve_scene(&mut scene)?;
        assert_eq!(outcome2.artboards_solved, 2);

        let a_key = scene
            .key_for_id(card_a)
            .ok_or(EngineError::NodeNotFound { node_id: card_a })?;
        let b_key = scene
            .key_for_id(card_b)
            .ok_or(EngineError::NodeNotFound { node_id: card_b })?;
        assert_eq!(scene.hot[a_key].bounds, Rect::new(0.0, 0.0, 180.0, 50.0));
        assert!(scene.hot[a_key].dirty.contains(DirtyFlags::SPATIAL));
        assert_eq!(scene.hot[b_key].bounds, Rect::new(500.0, 40.0, 120.0, 60.0));
        assert!(!scene.hot[b_key].dirty.contains(DirtyFlags::SPATIAL));
        assert!(!scene.hot[b_key].dirty.contains(DirtyFlags::PAINT));
        Ok(())
    }

    #[test]
    fn simulate_breakpoint_width_detects_overflow_without_mutating_scene() -> EngineResult<()> {
        let mut scene = Scene::new();
        let artboard = scene.create_node(
            "ResponsiveBoard",
            artboard_kind(),
            None,
            Rect::new(20.0, 30.0, 400.0, 200.0),
            1,
        )?;
        scene.set_layout(
            artboard,
            LayoutSpec {
                display: DisplayMode::Flex,
                flex_direction: FlexDirectionKind::Row,
                padding: Edges::all(16.0),
                ..LayoutSpec::default()
            },
            2,
        )?;
        let wide_card = scene.create_node(
            "WideCard",
            rect_shape(),
            Some(artboard),
            Rect::new(36.0, 46.0, 300.0, 80.0),
            3,
        )?;
        scene.set_layout(
            wide_card,
            LayoutSpec {
                width: SizingRule::Fixed { value: 300.0 },
                height: SizingRule::Fixed { value: 80.0 },
                ..LayoutSpec::default()
            },
            4,
        )?;

        let before = scene.to_snapshot();
        let solver = LayoutSolver::new();

        let wide = solver.simulate_breakpoint_width(&scene, artboard, 400.0)?;
        assert!(wide.overflow_node_ids.is_empty());
        assert_eq!(
            wide.resolved_bounds.get(&wide_card),
            Some(&Rect::new(36.0, 46.0, 300.0, 80.0))
        );

        let narrow = solver.simulate_breakpoint_width(&scene, artboard, 240.0)?;
        assert_eq!(narrow.width, 240.0);
        assert_eq!(narrow.overflow_node_ids, vec![wide_card]);
        assert_eq!(
            narrow.resolved_bounds.get(&artboard),
            Some(&Rect::new(20.0, 30.0, 240.0, 200.0))
        );

        // Scene must be strictly unmodified.
        assert_eq!(scene.to_snapshot(), before);
        Ok(())
    }
}
