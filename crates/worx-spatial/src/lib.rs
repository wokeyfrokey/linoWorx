#![forbid(unsafe_code)]

//! Pure-Rust spatial index backed by `rstar` for hit-testing, viewport culling, and magnetic snapping.

mod geometry;
mod snap;

use std::collections::HashSet;

use rstar::{RTree, RTreeObject, AABB};
use worx_core::{NodeId, NodeKey, NodeKind, Rect, Scene};
use worx_render_ir::{allowed_hit_mask, hit_mask, HitTestResult, SnapGuide, WorkspaceMode};

use crate::geometry::{
    distance_to_vector_path, is_finite_point, is_finite_rect, layout_handle_points, point_distance,
    point_to_rect_distance, sample_path_at_t, sanitize_zoom, vector_path_control_bounds,
};

/// Screen-space hit slop (dp) applied to point and handle targets before dividing by zoom.
pub const DEFAULT_HIT_SLOP_DP: f32 = 24.0;

/// Minimum screen-space hit slop (dp) added around thin vector path bodies.
const PATH_BODY_HIT_SLOP_DP: f32 = 6.0;

/// Core screen-space radius (dp) within which layout handles take precedence over overlapping bodies.
const LAYOUT_HANDLE_CORE_DP: f32 = 8.0;

#[derive(Clone, Copy, Debug)]
enum EntryTarget {
    NodeBody,
    ShapeBody,
    PathBody {
        stroke_half: f32,
        filled: bool,
    },
    Anchor {
        anchor_index: u32,
        x: f32,
        y: f32,
    },
    BezierHandle {
        anchor_index: u32,
        x: f32,
        y: f32,
    },
    WidthStop {
        width_stop_index: u32,
        x: f32,
        y: f32,
    },
    LayoutHandle {
        x: f32,
        y: f32,
    },
    AnnotationPin,
    SliceBox,
}

#[derive(Clone, Copy, Debug)]
struct SpatialEntry {
    node_id: NodeId,
    z_order: u32,
    kind_mask: u32,
    is_node_body: bool,
    bounds: Rect,
    target: EntryTarget,
    envelope: AABB<[f32; 2]>,
}

impl RTreeObject for SpatialEntry {
    type Envelope = AABB<[f32; 2]>;

    fn envelope(&self) -> Self::Envelope {
        self.envelope
    }
}

/// R-tree spatial index over a [`Scene`] covering nodes, anchors, width stops,
/// layout handles, annotations, and export slices with back-to-front z-order ranking.
#[derive(Clone, Debug, Default)]
pub struct SpatialIndex {
    tree: RTree<SpatialEntry>,
}

impl SpatialIndex {
    pub fn new() -> Self {
        Self::default()
    }

    /// Rebuilds the internal `rstar` R-tree from `scene` in back-to-front painter order.
    pub fn rebuild(&mut self, scene: &Scene) {
        let mut entries = Vec::new();
        let mut visited = HashSet::new();
        let mut next_z = 0u32;

        for &root_key in &scene.roots {
            index_subtree(
                scene,
                root_key,
                true,
                &mut next_z,
                &mut visited,
                &mut entries,
            );
        }

        self.tree = RTree::bulk_load(entries);
    }

    /// Returns the total number of indexed spatial entries (nodes, handles, anchors, stops, pins, slices).
    pub fn len(&self) -> usize {
        self.tree.size()
    }

    /// Returns `true` when the index contains no entries.
    pub fn is_empty(&self) -> bool {
        self.tree.size() == 0
    }

    /// Performs a mode-masked hit test at world coordinates `(x, y)`.
    ///
    /// Enforces [`allowed_hit_mask`], visibility, lock state (keeping visible `Annotation`
    /// pins inspectable in [`WorkspaceMode::Audit`]), Isolation Mode descendant scoping,
    /// and zoom-scaled hit slop (`DEFAULT_HIT_SLOP_DP / zoom.max(0.05)`).
    pub fn hit_test(
        &self,
        scene: &Scene,
        x: f32,
        y: f32,
        mode: WorkspaceMode,
        zoom: f32,
        isolation_root: Option<NodeId>,
    ) -> Option<HitTestResult> {
        if !is_finite_point(x, y) {
            return None;
        }
        let isolation_key = match isolation_root {
            Some(root_id) => Some(scene.key_for_id(root_id)?),
            None => None,
        };

        let allowed = allowed_hit_mask(mode);
        let safe_zoom = sanitize_zoom(zoom);
        let point_slop = DEFAULT_HIT_SLOP_DP / safe_zoom;
        let path_slop = PATH_BODY_HIT_SLOP_DP / safe_zoom;
        let query_env = AABB::from_corners(
            [x - point_slop, y - point_slop],
            [x + point_slop, y + point_slop],
        );

        let mut best: Option<(HitRank, HitTestResult)> = None;

        for entry in self.tree.locate_in_envelope_intersecting(&query_env) {
            let matched_mask = entry.kind_mask & allowed;
            if matched_mask == 0 {
                continue;
            }

            let Some(node_key) = scene.key_for_id(entry.node_id) else {
                continue;
            };

            if !is_effectively_visible(scene, node_key) {
                continue;
            }

            let is_audit_annotation =
                mode == WorkspaceMode::Audit && matches!(entry.target, EntryTarget::AnnotationPin);
            if !is_audit_annotation && is_effectively_locked(scene, node_key) {
                continue;
            }

            if let Some(iso_key) = isolation_key {
                if !is_strict_descendant(scene, node_key, iso_key) {
                    continue;
                }
            }

            let (distance, max_slop, anchor_index, width_stop_index, sub_priority) =
                match entry.target {
                    EntryTarget::NodeBody => (
                        point_to_rect_distance(entry.bounds, x, y),
                        0.0,
                        None,
                        None,
                        0u8,
                    ),
                    EntryTarget::ShapeBody => (
                        point_to_rect_distance(entry.bounds, x, y),
                        0.0,
                        None,
                        None,
                        if matched_mask == hit_mask::PATH_BODIES {
                            1u8
                        } else {
                            0u8
                        },
                    ),
                    EntryTarget::PathBody {
                        stroke_half,
                        filled,
                    } => {
                        let center_dist = match scene.warm.get(node_key).map(|w| &w.kind) {
                            Some(NodeKind::Path(data)) => {
                                distance_to_vector_path(data, filled, entry.bounds, x, y)
                            }
                            _ => point_to_rect_distance(entry.bounds, x, y),
                        };
                        let dist = (center_dist - stroke_half).max(0.0);
                        (dist, path_slop, None, None, 1u8)
                    }
                    EntryTarget::Anchor {
                        anchor_index,
                        x: ax,
                        y: ay,
                    } => (
                        point_distance(x, y, ax, ay),
                        point_slop,
                        Some(anchor_index),
                        None,
                        3u8,
                    ),
                    EntryTarget::BezierHandle {
                        anchor_index,
                        x: hx,
                        y: hy,
                    } => (
                        point_distance(x, y, hx, hy),
                        point_slop,
                        Some(anchor_index),
                        None,
                        1u8,
                    ),
                    EntryTarget::WidthStop {
                        width_stop_index,
                        x: sx,
                        y: sy,
                    } => (
                        point_distance(x, y, sx, sy),
                        point_slop,
                        None,
                        Some(width_stop_index),
                        2u8,
                    ),
                    EntryTarget::LayoutHandle { x: lx, y: ly } => {
                        (point_distance(x, y, lx, ly), point_slop, None, None, 2u8)
                    }
                    EntryTarget::AnnotationPin => (
                        point_to_rect_distance(entry.bounds, x, y),
                        point_slop,
                        None,
                        None,
                        3u8,
                    ),
                    EntryTarget::SliceBox => (
                        point_to_rect_distance(entry.bounds, x, y),
                        0.0,
                        None,
                        None,
                        2u8,
                    ),
                };

            if !distance.is_finite() || distance > max_slop {
                continue;
            }

            let tier = match entry.target {
                EntryTarget::Anchor { .. }
                | EntryTarget::BezierHandle { .. }
                | EntryTarget::WidthStop { .. }
                | EntryTarget::AnnotationPin => 3u8,
                EntryTarget::LayoutHandle { .. } => {
                    if distance <= LAYOUT_HANDLE_CORE_DP / safe_zoom {
                        2u8
                    } else {
                        0u8
                    }
                }
                EntryTarget::NodeBody
                | EntryTarget::ShapeBody
                | EntryTarget::PathBody { .. }
                | EntryTarget::SliceBox => 1u8,
            };

            let rank = HitRank {
                tier,
                z_order: entry.z_order,
                sub_priority,
                distance,
                node_id: entry.node_id,
            };
            let result = HitTestResult {
                node_id: entry.node_id,
                hit_kind_mask: matched_mask,
                anchor_index,
                width_stop_index,
                distance,
            };

            let replace = match &best {
                None => true,
                Some((best_rank, _)) => rank.beats(best_rank),
            };
            if replace {
                best = Some((rank, result));
            }
        }

        best.map(|(_, res)| res)
    }

    /// Returns visible indexed node IDs whose bounding envelopes intersect `viewport`, sorted deterministically.
    pub fn query_viewport(&self, viewport: Rect) -> Vec<NodeId> {
        if !is_finite_rect(viewport) {
            return Vec::new();
        }
        let env = AABB::from_corners(
            [viewport.x, viewport.y],
            [viewport.right(), viewport.bottom()],
        );
        let mut ids: Vec<NodeId> = self
            .tree
            .locate_in_envelope_intersecting(&env)
            .filter(|entry| entry.is_node_body)
            .map(|entry| entry.node_id)
            .collect();
        ids.sort_unstable();
        ids.dedup();
        ids
    }

    /// Computes magnetic snap guides for `moving_bounds` within threshold `6.0 / zoom.max(0.05)`.
    ///
    /// Returns an empty vector immediately when `snap_disabled` is `true` (`No-Snap` modifier).
    pub fn snap_candidates(
        &self,
        scene: &Scene,
        moving_bounds: Rect,
        exclude_ids: &[NodeId],
        spacing_tokens_px: &[(&str, f32)],
        zoom: f32,
        snap_disabled: bool,
    ) -> Vec<SnapGuide> {
        snap::compute_snap_guides(
            scene,
            moving_bounds,
            exclude_ids,
            spacing_tokens_px,
            zoom,
            snap_disabled,
        )
    }
}

#[derive(Clone, Copy, Debug)]
struct HitRank {
    tier: u8,
    z_order: u32,
    sub_priority: u8,
    distance: f32,
    node_id: NodeId,
}

impl HitRank {
    /// Defines a strict total order across four tiers:
    /// - Tier 3 (`ANCHORS`, `BezierHandle`, `WidthStop`, `ANNOTATIONS`): closest distance first.
    /// - Tier 2 (`LAYOUT_HANDLES` within core radius): closest distance first.
    /// - Tier 1 (`NODES`, `PATH_BODIES`, `SLICES`): higher `z_order` first, then `sub_priority`, closer distance.
    /// - Tier 0 (outer-slop `LAYOUT_HANDLES`): closest distance first.
    fn beats(&self, other: &Self) -> bool {
        if self.tier != other.tier {
            return self.tier > other.tier;
        }
        if self.tier == 1 {
            match self.z_order.cmp(&other.z_order) {
                std::cmp::Ordering::Greater => return true,
                std::cmp::Ordering::Less => return false,
                std::cmp::Ordering::Equal => {}
            }
            match self.sub_priority.cmp(&other.sub_priority) {
                std::cmp::Ordering::Greater => return true,
                std::cmp::Ordering::Less => return false,
                std::cmp::Ordering::Equal => {}
            }
            match self.distance.total_cmp(&other.distance) {
                std::cmp::Ordering::Less => return true,
                std::cmp::Ordering::Greater => return false,
                std::cmp::Ordering::Equal => {}
            }
            self.node_id > other.node_id
        } else {
            match self.distance.total_cmp(&other.distance) {
                std::cmp::Ordering::Less => return true,
                std::cmp::Ordering::Greater => return false,
                std::cmp::Ordering::Equal => {}
            }
            match self.sub_priority.cmp(&other.sub_priority) {
                std::cmp::Ordering::Greater => return true,
                std::cmp::Ordering::Less => return false,
                std::cmp::Ordering::Equal => {}
            }
            match self.z_order.cmp(&other.z_order) {
                std::cmp::Ordering::Greater => return true,
                std::cmp::Ordering::Less => return false,
                std::cmp::Ordering::Equal => {}
            }
            self.node_id > other.node_id
        }
    }
}

fn rect_aabb(r: Rect, pad: f32) -> Option<AABB<[f32; 2]>> {
    if !is_finite_rect(r) || !pad.is_finite() {
        return None;
    }
    let min_x = r.x - pad;
    let min_y = r.y - pad;
    let max_x = r.right() + pad;
    let max_y = r.bottom() + pad;
    if !(min_x.is_finite() && min_y.is_finite() && max_x.is_finite() && max_y.is_finite()) {
        return None;
    }
    Some(AABB::from_corners([min_x, min_y], [max_x, max_y]))
}

fn point_aabb(x: f32, y: f32) -> Option<AABB<[f32; 2]>> {
    if !is_finite_point(x, y) {
        return None;
    }
    Some(AABB::from_corners([x, y], [x, y]))
}

fn index_subtree(
    scene: &Scene,
    key: NodeKey,
    parent_visible: bool,
    next_z: &mut u32,
    visited: &mut HashSet<NodeKey>,
    entries: &mut Vec<SpatialEntry>,
) {
    if !visited.insert(key) {
        return;
    }
    let Some(hot) = scene.hot.get(key) else {
        return;
    };
    let effective_visible = parent_visible && hot.visible;
    if !effective_visible {
        return;
    }
    let (Some(node_id), Some(warm)) = (scene.id_for_key(key), scene.warm.get(key)) else {
        return;
    };

    let z_order = *next_z;
    *next_z = next_z.saturating_add(1);

    match &warm.kind {
        NodeKind::Page
        | NodeKind::Section { .. }
        | NodeKind::Artboard { .. }
        | NodeKind::Frame { .. }
        | NodeKind::Text(_) => {
            if let Some(envelope) = rect_aabb(hot.bounds, 0.0) {
                entries.push(SpatialEntry {
                    node_id,
                    z_order,
                    kind_mask: hit_mask::NODES,
                    is_node_body: true,
                    bounds: hot.bounds,
                    target: EntryTarget::NodeBody,
                    envelope,
                });
            }
            for pt in layout_handle_points(scene, key, hot, &warm.kind) {
                if let Some(envelope) = point_aabb(pt.x, pt.y) {
                    entries.push(SpatialEntry {
                        node_id,
                        z_order,
                        kind_mask: hit_mask::LAYOUT_HANDLES,
                        is_node_body: false,
                        bounds: Rect::new(pt.x, pt.y, 0.0, 0.0),
                        target: EntryTarget::LayoutHandle { x: pt.x, y: pt.y },
                        envelope,
                    });
                }
            }
        }
        NodeKind::Shape(_) => {
            if let Some(envelope) = rect_aabb(hot.bounds, 0.0) {
                entries.push(SpatialEntry {
                    node_id,
                    z_order,
                    kind_mask: hit_mask::NODES | hit_mask::PATH_BODIES,
                    is_node_body: true,
                    bounds: hot.bounds,
                    target: EntryTarget::ShapeBody,
                    envelope,
                });
            }
            for pt in layout_handle_points(scene, key, hot, &warm.kind) {
                if let Some(envelope) = point_aabb(pt.x, pt.y) {
                    entries.push(SpatialEntry {
                        node_id,
                        z_order,
                        kind_mask: hit_mask::LAYOUT_HANDLES,
                        is_node_body: false,
                        bounds: Rect::new(pt.x, pt.y, 0.0, 0.0),
                        target: EntryTarget::LayoutHandle { x: pt.x, y: pt.y },
                        envelope,
                    });
                }
            }
        }
        NodeKind::Path(path_data) => {
            let stroke_width = if warm.resolved_style.stroke_width.is_finite() {
                warm.resolved_style.stroke_width.max(0.0)
            } else {
                0.0
            };
            let stroke_half = stroke_width * 0.5;
            let filled = warm.resolved_style.fill_argb.is_some();

            if let Some(path_bounds) = vector_path_control_bounds(path_data, hot.bounds) {
                if let Some(envelope) = rect_aabb(path_bounds, stroke_half) {
                    entries.push(SpatialEntry {
                        node_id,
                        z_order,
                        kind_mask: hit_mask::PATH_BODIES,
                        is_node_body: true,
                        bounds: path_bounds,
                        target: EntryTarget::PathBody {
                            stroke_half,
                            filled,
                        },
                        envelope,
                    });
                }
            }

            for (idx, anchor) in path_data.anchors.iter().enumerate() {
                let Ok(anchor_index) = u32::try_from(idx) else {
                    break;
                };
                if let Some(envelope) = point_aabb(anchor.x, anchor.y) {
                    entries.push(SpatialEntry {
                        node_id,
                        z_order,
                        kind_mask: hit_mask::ANCHORS,
                        is_node_body: false,
                        bounds: Rect::new(anchor.x, anchor.y, 0.0, 0.0),
                        target: EntryTarget::Anchor {
                            anchor_index,
                            x: anchor.x,
                            y: anchor.y,
                        },
                        envelope,
                    });
                }
                for handle in [anchor.handle_in, anchor.handle_out].into_iter().flatten() {
                    if let Some(envelope) = point_aabb(handle.x, handle.y) {
                        entries.push(SpatialEntry {
                            node_id,
                            z_order,
                            kind_mask: hit_mask::ANCHORS,
                            is_node_body: false,
                            bounds: Rect::new(handle.x, handle.y, 0.0, 0.0),
                            target: EntryTarget::BezierHandle {
                                anchor_index,
                                x: handle.x,
                                y: handle.y,
                            },
                            envelope,
                        });
                    }
                }
            }

            for (idx, stop) in path_data.width_stops.iter().enumerate() {
                let Ok(width_stop_index) = u32::try_from(idx) else {
                    break;
                };
                if let Some(pt) = sample_path_at_t(path_data, stop.t) {
                    if let Some(envelope) = point_aabb(pt.x, pt.y) {
                        entries.push(SpatialEntry {
                            node_id,
                            z_order,
                            kind_mask: hit_mask::ANCHORS,
                            is_node_body: false,
                            bounds: Rect::new(pt.x, pt.y, 0.0, 0.0),
                            target: EntryTarget::WidthStop {
                                width_stop_index,
                                x: pt.x,
                                y: pt.y,
                            },
                            envelope,
                        });
                    }
                }
            }
        }
        NodeKind::Annotation(_) => {
            if let Some(envelope) = rect_aabb(hot.bounds, 0.0) {
                entries.push(SpatialEntry {
                    node_id,
                    z_order,
                    kind_mask: hit_mask::ANNOTATIONS,
                    is_node_body: true,
                    bounds: hot.bounds,
                    target: EntryTarget::AnnotationPin,
                    envelope,
                });
            }
        }
        NodeKind::Slice(_) => {
            if let Some(envelope) = rect_aabb(hot.bounds, 0.0) {
                entries.push(SpatialEntry {
                    node_id,
                    z_order,
                    kind_mask: hit_mask::SLICES,
                    is_node_body: true,
                    bounds: hot.bounds,
                    target: EntryTarget::SliceBox,
                    envelope,
                });
            }
        }
    }

    for &child_key in &hot.children {
        index_subtree(scene, child_key, true, next_z, visited, entries);
    }
}

pub(crate) fn is_effectively_visible(scene: &Scene, key: NodeKey) -> bool {
    let mut cursor = Some(key);
    let max_steps = scene.node_count().saturating_add(1);
    let mut steps = 0usize;
    while let Some(k) = cursor {
        if steps >= max_steps {
            return false;
        }
        steps += 1;
        let Some(hot) = scene.hot.get(k) else {
            return false;
        };
        if !hot.visible {
            return false;
        }
        cursor = hot.parent;
    }
    true
}

fn is_effectively_locked(scene: &Scene, key: NodeKey) -> bool {
    let mut cursor = Some(key);
    let max_steps = scene.node_count().saturating_add(1);
    let mut steps = 0usize;
    while let Some(k) = cursor {
        if steps >= max_steps {
            return true;
        }
        steps += 1;
        let Some(hot) = scene.hot.get(k) else {
            return true;
        };
        if hot.locked {
            return true;
        }
        cursor = hot.parent;
    }
    false
}

fn is_strict_descendant(scene: &Scene, candidate: NodeKey, ancestor: NodeKey) -> bool {
    if candidate == ancestor {
        return false;
    }
    let mut cursor = scene.hot.get(candidate).and_then(|h| h.parent);
    let max_steps = scene.node_count().saturating_add(1);
    let mut steps = 0usize;
    while let Some(k) = cursor {
        if k == ancestor {
            return true;
        }
        if steps >= max_steps {
            return false;
        }
        steps += 1;
        cursor = scene.hot.get(k).and_then(|h| h.parent);
    }
    false
}

#[cfg(test)]
mod tests {
    use super::*;
    use worx_core::{
        AnchorType, CanvasGuide, GuideOrientation, LayoutSpec, PathAnchor, Point2D, ReadyStatus,
        RedlineNote, ShapeKind, SliceData, SliceFormat, VectorPathData, WidthStop,
    };

    fn make_anchor(x: f32, y: f32) -> PathAnchor {
        PathAnchor {
            x,
            y,
            handle_in: None,
            handle_out: None,
            anchor_type: AnchorType::Sharp,
            corner_radius: 0.0,
        }
    }

    #[test]
    fn allowed_hit_mask_enforced_across_all_five_modes() {
        let mut scene = Scene::new();
        let artboard = scene
            .create_node(
                "Artboard",
                NodeKind::Artboard {
                    display_scale: 1.0,
                    background_argb: 0xFFFF_FFFF,
                    ready_status: ReadyStatus::Draft,
                },
                None,
                Rect::new(0.0, 0.0, 400.0, 400.0),
                1,
            )
            .expect("artboard");

        let mut layout = LayoutSpec::default();
        layout.padding.top = 16.0;
        let frame = scene
            .create_node(
                "Frame",
                NodeKind::Frame { is_slot: false },
                Some(artboard),
                Rect::new(20.0, 20.0, 200.0, 200.0),
                2,
            )
            .expect("frame");
        scene.set_layout(frame, layout, 3).expect("set layout");

        let path = scene
            .create_node(
                "Curve",
                NodeKind::Path(VectorPathData {
                    anchors: vec![make_anchor(60.0, 100.0), make_anchor(160.0, 100.0)],
                    closed: false,
                    width_stops: vec![WidthStop::clamped(0.5, 4.0, 4.0)],
                    ..Default::default()
                }),
                Some(frame),
                Rect::new(60.0, 100.0, 100.0, 0.0),
                4,
            )
            .expect("path");

        let pin = scene
            .create_node(
                "Pin 1",
                NodeKind::Annotation(RedlineNote {
                    pin_number: 1,
                    target_node_id: Some(frame),
                    note: "Check padding".into(),
                    ..Default::default()
                }),
                Some(artboard),
                Rect::new(300.0, 60.0, 20.0, 20.0),
                5,
            )
            .expect("pin");

        let slice = scene
            .create_node(
                "Slice 1",
                NodeKind::Slice(SliceData {
                    format: SliceFormat::Svg,
                    scale: 2.0,
                    export_name: "icon".into(),
                    target_node_id: Some(path),
                }),
                Some(artboard),
                Rect::new(250.0, 250.0, 80.0, 80.0),
                6,
            )
            .expect("slice");

        let mut index = SpatialIndex::new();
        index.rebuild(&scene);
        assert!(!index.is_empty());

        // Vector hits anchors and width stops, ignores annotations, slices, and frame bodies.
        let vec_anchor = index
            .hit_test(&scene, 60.0, 100.0, WorkspaceMode::Vector, 1.0, None)
            .expect("vector anchor");
        assert_eq!(vec_anchor.node_id, path);
        assert_eq!(vec_anchor.hit_kind_mask, hit_mask::ANCHORS);
        assert_eq!(vec_anchor.anchor_index, Some(0));

        let vec_stop = index
            .hit_test(&scene, 110.0, 100.0, WorkspaceMode::Vector, 1.0, None)
            .expect("vector width stop");
        assert_eq!(vec_stop.node_id, path);
        assert_eq!(vec_stop.hit_kind_mask, hit_mask::ANCHORS);
        assert_eq!(vec_stop.width_stop_index, Some(0));

        assert!(index
            .hit_test(&scene, 310.0, 70.0, WorkspaceMode::Vector, 1.0, None)
            .is_none());
        assert!(index
            .hit_test(&scene, 290.0, 290.0, WorkspaceMode::Vector, 1.0, None)
            .is_none());
        assert!(index
            .hit_test(&scene, 180.0, 180.0, WorkspaceMode::Vector, 1.0, None)
            .is_none());

        // Layout hits frame, layout handles, and path body — NEVER anchors, annotations, or slices.
        let layout_at_anchor = index
            .hit_test(&scene, 60.0, 100.0, WorkspaceMode::Layout, 1.0, None)
            .expect("layout path body");
        assert_eq!(layout_at_anchor.node_id, path);
        assert_eq!(layout_at_anchor.hit_kind_mask, hit_mask::PATH_BODIES);
        assert_eq!(layout_at_anchor.anchor_index, None);
        assert_eq!(layout_at_anchor.width_stop_index, None);

        let layout_pad_handle = index
            .hit_test(&scene, 120.0, 28.0, WorkspaceMode::Layout, 1.0, None)
            .expect("layout padding handle");
        assert_eq!(layout_pad_handle.node_id, frame);
        assert_eq!(layout_pad_handle.hit_kind_mask, hit_mask::LAYOUT_HANDLES);

        // Slice box point falls through to artboard (NODES), never SLICES.
        let layout_at_slice = index
            .hit_test(&scene, 290.0, 290.0, WorkspaceMode::Layout, 1.0, None)
            .expect("layout artboard");
        assert_eq!(layout_at_slice.node_id, artboard);
        assert_eq!(layout_at_slice.hit_kind_mask, hit_mask::NODES);

        // Code hits nodes and path bodies only — never handles, anchors, annotations, or slices.
        let code_at_pad = index
            .hit_test(&scene, 120.0, 28.0, WorkspaceMode::Code, 1.0, None)
            .expect("code frame");
        assert_eq!(code_at_pad.node_id, frame);
        assert_eq!(code_at_pad.hit_kind_mask, hit_mask::NODES);

        let code_at_anchor = index
            .hit_test(&scene, 60.0, 100.0, WorkspaceMode::Code, 1.0, None)
            .expect("code path body");
        assert_eq!(code_at_anchor.node_id, path);
        assert_eq!(code_at_anchor.hit_kind_mask, hit_mask::PATH_BODIES);
        assert_eq!(code_at_anchor.anchor_index, None);

        // Audit hits annotations and nodes (read-only target link), ignores path bodies, anchors, slices.
        let audit_pin = index
            .hit_test(&scene, 310.0, 70.0, WorkspaceMode::Audit, 1.0, None)
            .expect("audit pin");
        assert_eq!(audit_pin.node_id, pin);
        assert_eq!(audit_pin.hit_kind_mask, hit_mask::ANNOTATIONS);

        let audit_at_path = index
            .hit_test(&scene, 110.0, 100.0, WorkspaceMode::Audit, 1.0, None)
            .expect("audit hits containing frame, not path body");
        assert_eq!(audit_at_path.node_id, frame);
        assert_eq!(audit_at_path.hit_kind_mask, hit_mask::NODES);

        // Export hits slices only.
        let export_slice = index
            .hit_test(&scene, 290.0, 290.0, WorkspaceMode::Export, 1.0, None)
            .expect("export slice");
        assert_eq!(export_slice.node_id, slice);
        assert_eq!(export_slice.hit_kind_mask, hit_mask::SLICES);

        assert!(index
            .hit_test(&scene, 120.0, 120.0, WorkspaceMode::Export, 1.0, None)
            .is_none());
        assert!(index
            .hit_test(&scene, 310.0, 70.0, WorkspaceMode::Export, 1.0, None)
            .is_none());
    }

    #[test]
    fn hidden_and_locked_nodes_excluded_except_audit_annotation() {
        let mut scene = Scene::new();
        let locked_frame = scene
            .create_node(
                "Locked Frame",
                NodeKind::Frame { is_slot: false },
                None,
                Rect::new(0.0, 0.0, 200.0, 200.0),
                1,
            )
            .expect("locked frame");
        scene
            .set_visibility_lock(locked_frame, true, true, 2)
            .expect("lock frame");

        let hidden_box = scene
            .create_node(
                "Hidden Box",
                NodeKind::Shape(ShapeKind::Rectangle {
                    corner_radii: [0.0; 4],
                }),
                None,
                Rect::new(250.0, 0.0, 100.0, 100.0),
                3,
            )
            .expect("hidden box");
        scene
            .set_visibility_lock(hidden_box, false, false, 4)
            .expect("hide box");

        let pin_on_locked = scene
            .create_node(
                "Pin on Locked",
                NodeKind::Annotation(RedlineNote {
                    pin_number: 1,
                    target_node_id: Some(locked_frame),
                    note: "Needs 16px gap".into(),
                    ..Default::default()
                }),
                Some(locked_frame),
                Rect::new(100.0, 100.0, 20.0, 20.0),
                5,
            )
            .expect("pin");

        let hidden_pin = scene
            .create_node(
                "Hidden Pin",
                NodeKind::Annotation(RedlineNote {
                    pin_number: 2,
                    target_node_id: Some(locked_frame),
                    note: "Hidden".into(),
                    ..Default::default()
                }),
                None,
                Rect::new(20.0, 20.0, 20.0, 20.0),
                6,
            )
            .expect("hidden pin");
        scene
            .set_visibility_lock(hidden_pin, false, false, 7)
            .expect("hide pin");

        let mut index = SpatialIndex::new();
        index.rebuild(&scene);

        // Hidden box is neither hittable nor returned in viewport queries.
        assert!(index
            .hit_test(&scene, 300.0, 50.0, WorkspaceMode::Layout, 1.0, None)
            .is_none());
        let vis = index.query_viewport(Rect::new(0.0, 0.0, 400.0, 400.0));
        assert!(!vis.contains(&hidden_box));
        assert!(!vis.contains(&hidden_pin));
        assert!(vis.contains(&locked_frame));
        assert!(vis.contains(&pin_on_locked));

        // Locked frame cannot be hit in Layout or Audit.
        assert!(index
            .hit_test(&scene, 40.0, 180.0, WorkspaceMode::Layout, 1.0, None)
            .is_none());
        assert!(index
            .hit_test(&scene, 40.0, 180.0, WorkspaceMode::Audit, 1.0, None)
            .is_none());

        // Visible annotation pin referencing/nested under locked frame remains selectable in Audit.
        let hit = index
            .hit_test(&scene, 110.0, 110.0, WorkspaceMode::Audit, 1.0, None)
            .expect("pin selectable in audit");
        assert_eq!(hit.node_id, pin_on_locked);
        assert_eq!(hit.hit_kind_mask, hit_mask::ANNOTATIONS);

        // Hidden pin is still excluded.
        assert!(index
            .hit_test(&scene, 30.0, 30.0, WorkspaceMode::Audit, 1.0, None)
            .is_none());
    }

    #[test]
    fn isolation_mode_scopes_hits_to_descendants() {
        let mut scene = Scene::new();
        let group_a = scene
            .create_node(
                "Group A",
                NodeKind::Frame { is_slot: false },
                None,
                Rect::new(0.0, 0.0, 200.0, 200.0),
                1,
            )
            .expect("group a");
        let child_a = scene
            .create_node(
                "Child A",
                NodeKind::Shape(ShapeKind::Rectangle {
                    corner_radii: [0.0; 4],
                }),
                Some(group_a),
                Rect::new(20.0, 20.0, 80.0, 80.0),
                2,
            )
            .expect("child a");
        let sibling_b = scene
            .create_node(
                "Sibling B",
                NodeKind::Shape(ShapeKind::Rectangle {
                    corner_radii: [0.0; 4],
                }),
                None,
                Rect::new(30.0, 30.0, 120.0, 120.0),
                3,
            )
            .expect("sibling b");

        let mut index = SpatialIndex::new();
        index.rebuild(&scene);

        // Without isolation, sibling_b (higher z-order) wins at (50, 50).
        let unisolated = index
            .hit_test(&scene, 50.0, 50.0, WorkspaceMode::Layout, 1.0, None)
            .expect("unisolated hit");
        assert_eq!(unisolated.node_id, sibling_b);

        // With isolation on group_a, sibling_b and group_a itself are excluded; child_a wins.
        let isolated = index
            .hit_test(
                &scene,
                50.0,
                50.0,
                WorkspaceMode::Layout,
                1.0,
                Some(group_a),
            )
            .expect("isolated hit");
        assert_eq!(isolated.node_id, child_a);

        // Outside child_a (still inside group_a and sibling_b), returns None.
        assert!(index
            .hit_test(
                &scene,
                140.0,
                140.0,
                WorkspaceMode::Layout,
                1.0,
                Some(group_a)
            )
            .is_none());
    }

    #[test]
    fn zoom_scaled_hit_slop_expands_at_25_percent_and_shrinks_at_400_percent() {
        let mut scene = Scene::new();
        let path = scene
            .create_node(
                "Line",
                NodeKind::Path(VectorPathData {
                    anchors: vec![
                        PathAnchor {
                            x: 100.0,
                            y: 100.0,
                            handle_in: None,
                            handle_out: Some(Point2D { x: 130.0, y: 100.0 }),
                            anchor_type: AnchorType::Smooth,
                            corner_radius: 0.0,
                        },
                        make_anchor(200.0, 100.0),
                    ],
                    closed: false,
                    ..Default::default()
                }),
                None,
                Rect::new(100.0, 100.0, 100.0, 0.0),
                1,
            )
            .expect("path");

        let mut index = SpatialIndex::new();
        index.rebuild(&scene);

        // Distance from (100, 140) to anchor (100, 100) is 40.0 world units.
        // At 25% zoom, slop = 24 / 0.25 = 96.0 -> HIT.
        let hit_25 = index
            .hit_test(&scene, 100.0, 140.0, WorkspaceMode::Vector, 0.25, None)
            .expect("hit at 25% zoom");
        assert_eq!(hit_25.node_id, path);
        assert_eq!(hit_25.hit_kind_mask, hit_mask::ANCHORS);
        assert_eq!(hit_25.anchor_index, Some(0));
        assert!((hit_25.distance - 40.0).abs() < 0.01);

        // At 400% zoom, slop = 24 / 4.0 = 6.0 -> MISS at 10.0 units away, HIT at 5.0 units away.
        assert!(index
            .hit_test(&scene, 100.0, 110.0, WorkspaceMode::Vector, 4.0, None)
            .is_none());
        let hit_400 = index
            .hit_test(&scene, 100.0, 105.0, WorkspaceMode::Vector, 4.0, None)
            .expect("hit within 6px at 400% zoom");
        assert_eq!(hit_400.node_id, path);
        assert_eq!(hit_400.anchor_index, Some(0));
    }

    #[test]
    fn query_viewport_culls_offscreen_nodes() {
        let mut scene = Scene::new();
        let on_screen_a = scene
            .create_node(
                "A",
                NodeKind::Shape(ShapeKind::Ellipse),
                None,
                Rect::new(10.0, 10.0, 50.0, 50.0),
                1,
            )
            .expect("a");
        let on_screen_b = scene
            .create_node(
                "B",
                NodeKind::Frame { is_slot: false },
                None,
                Rect::new(90.0, 90.0, 50.0, 50.0),
                2,
            )
            .expect("b");
        let off_screen = scene
            .create_node(
                "Off",
                NodeKind::Shape(ShapeKind::Rectangle {
                    corner_radii: [0.0; 4],
                }),
                None,
                Rect::new(2000.0, 2000.0, 80.0, 80.0),
                3,
            )
            .expect("off");

        let mut index = SpatialIndex::new();
        index.rebuild(&scene);

        let result = index.query_viewport(Rect::new(0.0, 0.0, 100.0, 100.0));
        assert_eq!(result, vec![on_screen_a, on_screen_b]);
        assert!(!result.contains(&off_screen));
    }

    #[test]
    fn snap_candidates_edges_centers_optical_guides_tokens_and_disabled() {
        let mut scene = Scene::new();
        let artboard = scene
            .create_node(
                "Screen",
                NodeKind::Artboard {
                    display_scale: 1.0,
                    background_argb: 0xFFFF_FFFF,
                    ready_status: ReadyStatus::Draft,
                },
                None,
                Rect::new(0.0, 0.0, 400.0, 600.0),
                1,
            )
            .expect("artboard");

        let neighbor = scene
            .create_node(
                "Card",
                NodeKind::Frame { is_slot: false },
                Some(artboard),
                Rect::new(100.0, 100.0, 100.0, 80.0),
                2,
            )
            .expect("neighbor");

        // Right-pointing play triangle inside (100, 240, 60, 60):
        // geometric center X = 130.0, visual-mass centroid X = (100 + 100 + 160)/3 = 120.0.
        let play_icon = scene
            .create_node(
                "Play",
                NodeKind::Path(VectorPathData {
                    anchors: vec![
                        make_anchor(100.0, 240.0),
                        make_anchor(100.0, 300.0),
                        make_anchor(160.0, 270.0),
                    ],
                    closed: true,
                    ..Default::default()
                }),
                Some(artboard),
                Rect::new(100.0, 240.0, 60.0, 60.0),
                3,
            )
            .expect("play icon");

        scene.guides.push(CanvasGuide {
            id: 7,
            orientation: GuideOrientation::Vertical,
            position: 218.0,
            artboard_id: Some(artboard),
        });

        let mut index = SpatialIndex::new();
        index.rebuild(&scene);

        let tokens = [
            ("--space-sm", 8.0),
            ("--space-md", 16.0),
            ("--space-lg", 24.0),
        ];

        // Moving box at x=216..316, y=102..182 (left edge 216 is 16px right of neighbor right=200 -> --space-md,
        // within 2px of persistent guide at 218.0, and top edge 102 is within 2px of neighbor top 100.0).
        let moving = Rect::new(216.0, 102.0, 100.0, 80.0);
        let guides = index.snap_candidates(&scene, moving, &[], &tokens, 1.0, false);

        assert!(guides
            .iter()
            .any(|g| !g.is_vertical && g.source_label == "edge-top"));
        assert!(guides
            .iter()
            .any(|g| g.is_vertical && g.source_label == "guide-7"));
        assert!(guides
            .iter()
            .any(|g| !g.is_vertical && g.source_label == "--space-md"));

        // Geometric center alignment against neighbor center (150, 140).
        let centered = Rect::new(111.0, 100.0, 80.0, 80.0); // center x = 151 (within 6px of 150)
        let center_guides = index.snap_candidates(&scene, centered, &[], &tokens, 1.0, false);
        assert!(center_guides.iter().any(|g| g.is_vertical
            && g.source_label == "center-x"
            && (g.position - 150.0).abs() < 0.01));

        // Excluding neighbor removes edge-top and --space-md token snap against it.
        let excl_guides = index.snap_candidates(&scene, moving, &[neighbor], &tokens, 1.0, false);
        assert!(!excl_guides.iter().any(|g| g.source_label == "--space-md"));
        assert!(!excl_guides.iter().any(|g| g.source_label == "edge-top"));

        // At 400% zoom, threshold shrinks to 6.0 / 4.0 = 1.5, so a 2.0px delta misses edge-top/guide-7.
        let tight_guides = index.snap_candidates(&scene, moving, &[], &tokens, 4.0, false);
        assert!(!tight_guides.iter().any(|g| g.source_label == "edge-top"));
        assert!(!tight_guides.iter().any(|g| g.source_label == "guide-7"));

        // Optical center alignment against play icon centroid x = 120.0 (moving center x = 121.0).
        let opt_align = Rect::new(101.0, 320.0, 40.0, 40.0);
        let opt_guides = index.snap_candidates(&scene, opt_align, &[], &tokens, 1.0, false);
        assert!(opt_guides.iter().any(|g| g.is_vertical
            && g.source_label == "optical-center"
            && (g.position - 120.0).abs() < 0.01));

        // Optical center when moving the play icon itself relative to artboard center x = 200.0.
        let moving_play = Rect::new(180.0, 240.0, 60.0, 60.0); // geo_cx = 210, opt_cx = 200
        let self_opt_guides =
            index.snap_candidates(&scene, moving_play, &[play_icon], &tokens, 1.0, false);
        assert!(self_opt_guides.iter().any(|g| g.is_vertical
            && g.source_label == "optical-center"
            && (g.position - 200.0).abs() < 0.01));

        // No-Snap modifier returns empty immediately.
        assert!(index
            .snap_candidates(&scene, moving, &[], &tokens, 1.0, true)
            .is_empty());
    }

    #[test]
    fn edge_cases_cubic_stop_filled_path_gap_handle_polygon_optical_and_nan_safety() {
        let mut scene = Scene::new();
        let flex = LayoutSpec {
            gap_col: 16.0,
            ..Default::default()
        };
        let container = scene
            .create_node(
                "Flex",
                NodeKind::Frame { is_slot: false },
                None,
                Rect::new(0.0, 0.0, 200.0, 100.0),
                1,
            )
            .expect("flex");
        scene.set_layout(container, flex, 2).expect("set layout");

        let _child_l = scene
            .create_node(
                "Left",
                NodeKind::Shape(ShapeKind::Rectangle {
                    corner_radii: [0.0; 4],
                }),
                Some(container),
                Rect::new(0.0, 20.0, 60.0, 40.0),
                3,
            )
            .expect("left");
        let child_r = scene
            .create_node(
                "Right",
                NodeKind::Shape(ShapeKind::Polygon {
                    sides: 3,
                    corner_radius: 0.0,
                }),
                Some(container),
                Rect::new(76.0, 20.0, 60.0, 60.0),
                4,
            )
            .expect("right triangle");

        // Unfilled vs filled closed path.
        let hollow_rect = scene
            .create_node(
                "Hollow",
                NodeKind::Path(VectorPathData {
                    anchors: vec![
                        make_anchor(300.0, 0.0),
                        make_anchor(400.0, 0.0),
                        make_anchor(400.0, 100.0),
                        make_anchor(300.0, 100.0),
                    ],
                    closed: true,
                    ..Default::default()
                }),
                None,
                Rect::new(300.0, 0.0, 100.0, 100.0),
                5,
            )
            .expect("hollow");
        let filled_rect = scene
            .create_node(
                "Filled",
                NodeKind::Path(VectorPathData {
                    anchors: vec![
                        make_anchor(500.0, 0.0),
                        make_anchor(600.0, 0.0),
                        make_anchor(600.0, 100.0),
                        make_anchor(500.0, 100.0),
                    ],
                    closed: true,
                    ..Default::default()
                }),
                None,
                Rect::new(500.0, 0.0, 100.0, 100.0),
                6,
            )
            .expect("filled");
        scene
            .set_fill_argb(filled_rect, Some(0xFF00_00FF), None, 7)
            .expect("fill");

        let mut index = SpatialIndex::new();
        assert!(index.is_empty());
        assert_eq!(index.len(), 0);
        index.rebuild(&scene);
        assert!(!index.is_empty());

        // Gap handle between Left (right=60) and Right (left=76) sits at (68, 40).
        let gap_hit = index
            .hit_test(&scene, 68.0, 40.0, WorkspaceMode::Layout, 1.0, None)
            .expect("gap handle");
        assert_eq!(gap_hit.node_id, container);
        assert_eq!(gap_hit.hit_kind_mask, hit_mask::LAYOUT_HANDLES);

        // Vector mode hits Shape (PATH_BODIES) and rejects unknown isolation root.
        let shape_vec_hit = index
            .hit_test(&scene, 30.0, 40.0, WorkspaceMode::Vector, 1.0, None)
            .expect("shape hit in vector mode");
        assert_eq!(shape_vec_hit.hit_kind_mask, hit_mask::PATH_BODIES);
        assert!(index
            .hit_test(&scene, 30.0, 40.0, WorkspaceMode::Layout, 1.0, Some(9999))
            .is_none());

        // Unfilled closed path misses interior; filled closed path hits interior.
        assert!(index
            .hit_test(&scene, 350.0, 50.0, WorkspaceMode::Vector, 2.0, None)
            .is_none());
        let filled_hit = index
            .hit_test(&scene, 550.0, 50.0, WorkspaceMode::Vector, 2.0, None)
            .expect("filled interior hit");
        assert_eq!(filled_hit.node_id, filled_rect);
        assert_eq!(filled_hit.hit_kind_mask, hit_mask::PATH_BODIES);
        let _ = hollow_rect;

        // Triangle polygon vertical optical center differs from bbox center y=50.0 (shifted down to ~57.5).
        let opt_box = Rect::new(200.0, 38.0, 40.0, 40.0); // center y = 58.0
        let tri_guides = index.snap_candidates(&scene, opt_box, &[], &[], 1.0, false);
        assert!(tri_guides
            .iter()
            .any(|g| !g.is_vertical && g.source_label == "optical-center"));

        // Non-finite inputs return None / empty without panicking.
        assert!(index
            .hit_test(&scene, f32::NAN, 0.0, WorkspaceMode::Layout, 1.0, None)
            .is_none());
        assert!(index
            .query_viewport(Rect::new(f32::NAN, 0.0, 100.0, 100.0))
            .is_empty());
        assert!(index
            .snap_candidates(
                &scene,
                Rect::new(0.0, f32::INFINITY, 10.0, 10.0),
                &[],
                &[],
                1.0,
                false
            )
            .is_empty());

        // Delete node and confirm rebuild shrinks index entry count.
        let count_before_hide = index.len();
        scene
            .set_visibility_lock(container, false, false, 8)
            .expect("hide container");
        index.rebuild(&scene);
        assert!(index.len() < count_before_hide);
        assert!(!index
            .query_viewport(Rect::new(0.0, 0.0, 200.0, 100.0))
            .contains(&child_r));
        assert!(index
            .hit_test(&scene, 100.0, 50.0, WorkspaceMode::Layout, 1.0, None)
            .is_none());

        // Cubic Bezier curve width stop at t=0.5 lies near midpoint (850, 50), not straight chord (850, 0).
        let curved = scene
            .create_node(
                "Curve",
                NodeKind::Path(VectorPathData {
                    anchors: vec![
                        PathAnchor {
                            x: 800.0,
                            y: 0.0,
                            handle_in: None,
                            handle_out: Some(Point2D {
                                x: 800.0,
                                y: 66.6667,
                            }),
                            anchor_type: AnchorType::Smooth,
                            corner_radius: 0.0,
                        },
                        PathAnchor {
                            x: 900.0,
                            y: 0.0,
                            handle_in: Some(Point2D {
                                x: 900.0,
                                y: 66.6667,
                            }),
                            handle_out: None,
                            anchor_type: AnchorType::Smooth,
                            corner_radius: 0.0,
                        },
                    ],
                    closed: false,
                    width_stops: vec![WidthStop::clamped(0.5, 3.0, 3.0)],
                    ..Default::default()
                }),
                None,
                Rect::new(800.0, 0.0, 100.0, 50.0),
                9,
            )
            .expect("curved");
        index.rebuild(&scene);
        let stop_hit = index
            .hit_test(&scene, 850.0, 50.0, WorkspaceMode::Vector, 4.0, None)
            .expect("curved width stop hit");
        assert_eq!(stop_hit.node_id, curved);
        assert_eq!(stop_hit.hit_kind_mask, hit_mask::ANCHORS);
        assert_eq!(stop_hit.width_stop_index, Some(0));
        assert!(stop_hit.distance < 2.0);
    }
}
