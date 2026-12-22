#![forbid(unsafe_code)]

use serde::{Deserialize, Serialize};
use worx_core::{BlendModeTag, LayerEffect, NodeId, Rect, StrokeCap, StrokeJoin, TextAlign};

/// Compact path verb bytes for `BinaryPath` (zero ASCII SVG parsing in live render loop).
pub mod path_verb {
    pub const MOVE_TO: u8 = 0; // 2 floats: x, y
    pub const LINE_TO: u8 = 1; // 2 floats: x, y
    pub const QUAD_TO: u8 = 2; // 4 floats: cx, cy, x, y
    pub const CUBIC_TO: u8 = 3; // 6 floats: c1x, c1y, c2x, c2y, x, y
    pub const CLOSE: u8 = 4; // 0 floats
}

/// Versioned binary path payload cached on the native side keyed by `(node_id, geom_rev)`.
#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct BinaryPath {
    pub node_id: NodeId,
    pub geom_rev: u64,
    pub verbs: Vec<u8>,
    pub coords: Vec<f32>,
}

impl BinaryPath {
    pub fn new(node_id: NodeId, geom_rev: u64) -> Self {
        Self {
            node_id,
            geom_rev,
            verbs: Vec::new(),
            coords: Vec::new(),
        }
    }

    pub fn move_to(&mut self, x: f32, y: f32) {
        self.verbs.push(path_verb::MOVE_TO);
        self.coords.extend_from_slice(&[x, y]);
    }

    pub fn line_to(&mut self, x: f32, y: f32) {
        self.verbs.push(path_verb::LINE_TO);
        self.coords.extend_from_slice(&[x, y]);
    }

    pub fn quad_to(&mut self, cx: f32, cy: f32, x: f32, y: f32) {
        self.verbs.push(path_verb::QUAD_TO);
        self.coords.extend_from_slice(&[cx, cy, x, y]);
    }

    pub fn cubic_to(&mut self, c1x: f32, c1y: f32, c2x: f32, c2y: f32, x: f32, y: f32) {
        self.verbs.push(path_verb::CUBIC_TO);
        self.coords.extend_from_slice(&[c1x, c1y, c2x, c2y, x, y]);
    }

    pub fn close(&mut self) {
        self.verbs.push(path_verb::CLOSE);
    }

    /// Validates that `verbs` contain only known opcodes and `coords` length matches exactly.
    pub fn validate(&self) -> bool {
        let mut expected_coords = 0usize;
        for &verb in &self.verbs {
            match verb {
                path_verb::MOVE_TO | path_verb::LINE_TO => expected_coords += 2,
                path_verb::QUAD_TO => expected_coords += 4,
                path_verb::CUBIC_TO => expected_coords += 6,
                path_verb::CLOSE => {}
                _ => return false,
            }
        }
        expected_coords == self.coords.len()
    }
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum ColorSpaceTag {
    #[default]
    Srgb,
    DisplayP3,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum WorkspaceMode {
    Vector,
    #[default]
    Layout,
    Code,
    Audit,
    Export,
}

/// Bitmask sent to `worx-spatial` R-tree queries so modes cannot grab foreign targets.
pub mod hit_mask {
    pub const NODES: u32 = 1 << 0;
    pub const PATH_BODIES: u32 = 1 << 1;
    pub const ANCHORS: u32 = 1 << 2;
    pub const LAYOUT_HANDLES: u32 = 1 << 3;
    pub const ANNOTATIONS: u32 = 1 << 4;
    pub const SLICES: u32 = 1 << 5;
}

pub const fn allowed_hit_mask(mode: WorkspaceMode) -> u32 {
    match mode {
        WorkspaceMode::Vector => hit_mask::PATH_BODIES | hit_mask::ANCHORS,
        WorkspaceMode::Layout => hit_mask::NODES | hit_mask::PATH_BODIES | hit_mask::LAYOUT_HANDLES,
        WorkspaceMode::Code => hit_mask::NODES | hit_mask::PATH_BODIES,
        WorkspaceMode::Audit => hit_mask::ANNOTATIONS | hit_mask::NODES,
        WorkspaceMode::Export => hit_mask::SLICES,
    }
}

pub const fn can_mutate_geometry(mode: WorkspaceMode) -> bool {
    matches!(mode, WorkspaceMode::Vector)
}

pub const fn can_mutate_layout(mode: WorkspaceMode) -> bool {
    matches!(mode, WorkspaceMode::Layout | WorkspaceMode::Code)
}

pub const fn can_mutate_annotations(mode: WorkspaceMode) -> bool {
    matches!(mode, WorkspaceMode::Audit)
}

pub const fn can_mutate_slices(mode: WorkspaceMode) -> bool {
    matches!(mode, WorkspaceMode::Export)
}

/// Per-frame rendering parameters passed from the platform shell to `render_frame()`.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct FrameRenderParams {
    pub viewport: Rect,
    pub zoom: f32,
    pub mode: WorkspaceMode,
    /// `0` = minimal/thermal safe, `1` = balanced, `2` = full effects/blur.
    pub effect_quality: u8,
    pub color_space: ColorSpaceTag,
    pub isolation_root: Option<NodeId>,
    pub include_annotations: bool,
    pub include_slices: bool,
}

impl Default for FrameRenderParams {
    fn default() -> Self {
        Self {
            viewport: Rect::new(0.0, 0.0, 1280.0, 800.0),
            zoom: 1.0,
            mode: WorkspaceMode::Layout,
            effect_quality: 2,
            color_space: ColorSpaceTag::Srgb,
            isolation_root: None,
            include_annotations: false,
            include_slices: false,
        }
    }
}

/// Flat renderer-agnostic draw instruction stream emitted by Rust for native Canvas painting.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub enum DrawCommand {
    PushClip {
        node_id: NodeId,
        bounds: Rect,
        corner_radii: [f32; 4],
        path: Option<BinaryPath>,
        is_mask: bool,
    },
    PopClip,
    PushLayerEffect {
        node_id: NodeId,
        bounds: Rect,
        opacity: f32,
        blend_mode: BlendModeTag,
        effects: Vec<LayerEffect>,
    },
    PopLayerEffect,
    FillPath {
        node_id: NodeId,
        path: BinaryPath,
        color_argb: u32,
        color_space: ColorSpaceTag,
    },
    StrokePath {
        node_id: NodeId,
        path: BinaryPath,
        color_argb: u32,
        width: f32,
        cap: StrokeCap,
        join: StrokeJoin,
        miter_limit: f32,
        color_space: ColorSpaceTag,
    },
    DrawText {
        node_id: NodeId,
        bounds: Rect,
        text: String,
        font_family: String,
        font_size: f32,
        font_weight: u16,
        line_height: f32,
        align: TextAlign,
        color_argb: u32,
    },
    DrawPinBadge {
        node_id: NodeId,
        pin_number: u32,
        x: f32,
        y: f32,
        resolved: bool,
    },
}

/// Flattened, virtualized row emitted by Rust for `LazyColumn` in `LayerTreePanel`.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct LayerTreeRow {
    pub node_id: NodeId,
    pub depth: u32,
    pub is_expanded: bool,
    pub has_children: bool,
    pub kind_icon: String,
    pub name: String,
    pub css_class_chip: Option<String>,
    pub visible: bool,
    pub locked: bool,
    pub is_mask: bool,
    pub has_mask: bool,
    pub has_effects: bool,
    pub modified_status: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct EngineInfo {
    pub worx_platform_ver: String,
    pub engine_api_version: u32,
    pub container_version: u32,
    pub schema_version: u32,
    pub supported_target_stacks: Vec<String>,
    pub capabilities: Vec<String>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct HitTestResult {
    pub node_id: NodeId,
    pub hit_kind_mask: u32,
    pub anchor_index: Option<u32>,
    pub width_stop_index: Option<u32>,
    pub distance: f32,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct SnapGuide {
    pub is_vertical: bool,
    pub position: f32,
    pub source_label: String,
    pub start: f32,
    pub end: f32,
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn mode_masks_and_mutation_guards() {
        assert_ne!(
            allowed_hit_mask(WorkspaceMode::Vector) & hit_mask::ANCHORS,
            0
        );
        assert_eq!(
            allowed_hit_mask(WorkspaceMode::Layout) & hit_mask::ANCHORS,
            0
        );
        assert_eq!(
            allowed_hit_mask(WorkspaceMode::Audit) & hit_mask::ANCHORS,
            0
        );
        assert_ne!(
            allowed_hit_mask(WorkspaceMode::Audit) & hit_mask::ANNOTATIONS,
            0
        );
        assert_eq!(allowed_hit_mask(WorkspaceMode::Export), hit_mask::SLICES);

        assert!(can_mutate_geometry(WorkspaceMode::Vector));
        assert!(!can_mutate_geometry(WorkspaceMode::Layout));
        assert!(can_mutate_layout(WorkspaceMode::Layout));
        assert!(can_mutate_layout(WorkspaceMode::Code));
        assert!(!can_mutate_layout(WorkspaceMode::Audit));
        assert!(can_mutate_annotations(WorkspaceMode::Audit));
        assert!(!can_mutate_annotations(WorkspaceMode::Vector));
        assert!(can_mutate_slices(WorkspaceMode::Export));
    }

    #[test]
    fn binary_path_validation() {
        let mut p = BinaryPath::new(7, 3);
        p.move_to(0.0, 0.0);
        p.line_to(10.0, 0.0);
        p.quad_to(15.0, 5.0, 10.0, 10.0);
        p.cubic_to(8.0, 12.0, 2.0, 12.0, 0.0, 10.0);
        p.close();
        assert!(p.validate());

        let mut bad = p.clone();
        bad.coords.pop();
        assert!(!bad.validate());

        let mut bad_verb = p;
        bad_verb.verbs.push(99);
        assert!(!bad_verb.validate());
    }
}
