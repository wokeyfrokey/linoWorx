//! Thin UniFFI facade composing pure Tier 0 `worx-*` crates into `liblinoworx_engine.so`.
//!
//! No external crate types (`slotmap::NodeKey`, `taffy::NodeId`, `kurbo::BezPath`,
//! `lightningcss` AST, `rstar`) cross this boundary, and no fallible FFI path panics.

use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashMap, VecDeque};
use std::path::Path;
use std::sync::{Arc, Mutex};
use std::time::{SystemTime, UNIX_EPOCH};
use worx_archive::{
    load_worx_path, read_legacy_vui_path, save_worx_atomic, WorxDocument, CONTAINER_VERSION,
};
use worx_bridge::{
    compute_scene_diff, export_handoff_bundle, import_bundle_into_scene, MCP_PROTOCOL_VERSION,
};
use worx_capability::CapabilitySet;
use worx_core::{
    AnnotationCategory, BlendModeTag, DirtyFlags, EngineError, LayerEffect, McpMutation, NodeKind,
    Rect, RedlineNote, Scene, StrokeCap, StrokeJoin, TextAlign, VectorPathData, WidthStop,
    CURRENT_SCHEMA_VERSION,
};
use worx_layout::LayoutSolver;
use worx_render_ir::{BinaryPath, ColorSpaceTag, FrameRenderParams, WorkspaceMode};
use worx_spatial::SpatialIndex;
use worx_style::{DiagnosticSeverity, StyleEngine};
use worx_vector::{
    boolean_op as vec_boolean_op, icon_ingest, shape_to_binary_path, svg_io,
    vector_path_to_binary_path, BooleanOp,
};

uniffi::setup_scaffolding!();

/// Independent UniFFI engine API contract version.
pub const ENGINE_API_VERSION: u32 = 1;
const ERROR_RING_CAPACITY: usize = 100;

#[derive(uniffi::Error, thiserror::Error, Debug, Clone, PartialEq, Eq)]
pub enum FfiEngineError {
    #[error("{code}: {message}")]
    Engine { code: String, message: String },
}

#[derive(uniffi::Enum, Clone, Copy, Debug, PartialEq, Eq)]
pub enum FfiWorkspaceMode {
    Vector,
    Layout,
    Code,
    Audit,
    Export,
}

impl From<FfiWorkspaceMode> for WorkspaceMode {
    fn from(value: FfiWorkspaceMode) -> Self {
        match value {
            FfiWorkspaceMode::Vector => Self::Vector,
            FfiWorkspaceMode::Layout => Self::Layout,
            FfiWorkspaceMode::Code => Self::Code,
            FfiWorkspaceMode::Audit => Self::Audit,
            FfiWorkspaceMode::Export => Self::Export,
        }
    }
}

#[derive(uniffi::Enum, Clone, Copy, Debug, PartialEq, Eq)]
pub enum FfiColorSpace {
    Srgb,
    DisplayP3,
}

impl From<FfiColorSpace> for ColorSpaceTag {
    fn from(value: FfiColorSpace) -> Self {
        match value {
            FfiColorSpace::Srgb => Self::Srgb,
            FfiColorSpace::DisplayP3 => Self::DisplayP3,
        }
    }
}

impl From<ColorSpaceTag> for FfiColorSpace {
    fn from(value: ColorSpaceTag) -> Self {
        match value {
            ColorSpaceTag::Srgb => Self::Srgb,
            ColorSpaceTag::DisplayP3 => Self::DisplayP3,
        }
    }
}

#[derive(uniffi::Enum, Clone, Copy, Debug, PartialEq, Eq)]
pub enum FfiBlendMode {
    Normal,
    Multiply,
    Screen,
    Overlay,
    Darken,
    Lighten,
    ColorDodge,
    ColorBurn,
    HardLight,
    SoftLight,
    Difference,
    Exclusion,
    Hue,
    Saturation,
    Color,
    Luminosity,
}

impl From<BlendModeTag> for FfiBlendMode {
    fn from(value: BlendModeTag) -> Self {
        match value {
            BlendModeTag::Normal => Self::Normal,
            BlendModeTag::Multiply => Self::Multiply,
            BlendModeTag::Screen => Self::Screen,
            BlendModeTag::Overlay => Self::Overlay,
            BlendModeTag::Darken => Self::Darken,
            BlendModeTag::Lighten => Self::Lighten,
            BlendModeTag::ColorDodge => Self::ColorDodge,
            BlendModeTag::ColorBurn => Self::ColorBurn,
            BlendModeTag::HardLight => Self::HardLight,
            BlendModeTag::SoftLight => Self::SoftLight,
            BlendModeTag::Difference => Self::Difference,
            BlendModeTag::Exclusion => Self::Exclusion,
            BlendModeTag::Hue => Self::Hue,
            BlendModeTag::Saturation => Self::Saturation,
            BlendModeTag::Color => Self::Color,
            BlendModeTag::Luminosity => Self::Luminosity,
        }
    }
}

#[derive(uniffi::Enum, Clone, Copy, Debug, PartialEq, Eq)]
pub enum FfiStrokeCap {
    Butt,
    Round,
    Square,
}

impl From<StrokeCap> for FfiStrokeCap {
    fn from(value: StrokeCap) -> Self {
        match value {
            StrokeCap::Butt => Self::Butt,
            StrokeCap::Round => Self::Round,
            StrokeCap::Square => Self::Square,
        }
    }
}

#[derive(uniffi::Enum, Clone, Copy, Debug, PartialEq, Eq)]
pub enum FfiStrokeJoin {
    Miter,
    Round,
    Bevel,
}

impl From<StrokeJoin> for FfiStrokeJoin {
    fn from(value: StrokeJoin) -> Self {
        match value {
            StrokeJoin::Miter => Self::Miter,
            StrokeJoin::Round => Self::Round,
            StrokeJoin::Bevel => Self::Bevel,
        }
    }
}

#[derive(uniffi::Enum, Clone, Copy, Debug, PartialEq, Eq)]
pub enum FfiTextAlign {
    Left,
    Center,
    Right,
    Justify,
}

impl From<TextAlign> for FfiTextAlign {
    fn from(value: TextAlign) -> Self {
        match value {
            TextAlign::Left => Self::Left,
            TextAlign::Center => Self::Center,
            TextAlign::Right => Self::Right,
            TextAlign::Justify => Self::Justify,
        }
    }
}

#[derive(uniffi::Enum, Clone, Copy, Debug, PartialEq, Eq)]
pub enum FfiBooleanOp {
    Union,
    Subtract,
    Intersect,
    Exclude,
}

impl From<FfiBooleanOp> for BooleanOp {
    fn from(value: FfiBooleanOp) -> Self {
        match value {
            FfiBooleanOp::Union => Self::Union,
            FfiBooleanOp::Subtract => Self::Subtract,
            FfiBooleanOp::Intersect => Self::Intersect,
            FfiBooleanOp::Exclude => Self::Exclude,
        }
    }
}

#[derive(uniffi::Enum, Clone, Copy, Debug, PartialEq, Eq)]
pub enum FfiDiagnosticSeverity {
    Error,
    Warning,
}

#[derive(uniffi::Enum, Clone, Copy, Debug, PartialEq, Eq)]
pub enum FfiHistorySource {
    User,
    OpenCodeMcp,
    Import,
}

#[derive(uniffi::Record, Clone, Copy, Debug, PartialEq)]
pub struct FfiRect {
    pub x: f32,
    pub y: f32,
    pub width: f32,
    pub height: f32,
}

impl From<FfiRect> for Rect {
    fn from(value: FfiRect) -> Self {
        Self::new(value.x, value.y, value.width, value.height)
    }
}

impl From<Rect> for FfiRect {
    fn from(value: Rect) -> Self {
        Self {
            x: value.x,
            y: value.y,
            width: value.width,
            height: value.height,
        }
    }
}

#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct FfiTransformUpdate {
    pub node_id: u64,
    pub bounds: FfiRect,
}

#[derive(uniffi::Record, Clone, Copy, Debug, PartialEq)]
pub struct FfiStrokePoint {
    pub x: f32,
    pub y: f32,
    pub pressure: f32,
}

#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct FfiBinaryPath {
    pub node_id: u64,
    pub geom_rev: u64,
    pub verbs: Vec<u8>,
    pub coords: Vec<f32>,
}

impl From<BinaryPath> for FfiBinaryPath {
    fn from(value: BinaryPath) -> Self {
        Self {
            node_id: value.node_id,
            geom_rev: value.geom_rev,
            verbs: value.verbs,
            coords: value.coords,
        }
    }
}

#[derive(uniffi::Enum, Clone, Debug, PartialEq)]
pub enum FfiLayerEffect {
    DropShadow {
        dx: f32,
        dy: f32,
        blur: f32,
        spread: f32,
        color_argb: u32,
    },
    InnerShadow {
        dx: f32,
        dy: f32,
        blur: f32,
        spread: f32,
        color_argb: u32,
    },
    GaussianBlur {
        radius: f32,
    },
}

impl From<&LayerEffect> for FfiLayerEffect {
    fn from(value: &LayerEffect) -> Self {
        match value {
            LayerEffect::DropShadow {
                dx,
                dy,
                blur,
                spread,
                color_argb,
            } => Self::DropShadow {
                dx: *dx,
                dy: *dy,
                blur: *blur,
                spread: *spread,
                color_argb: *color_argb,
            },
            LayerEffect::InnerShadow {
                dx,
                dy,
                blur,
                spread,
                color_argb,
            } => Self::InnerShadow {
                dx: *dx,
                dy: *dy,
                blur: *blur,
                spread: *spread,
                color_argb: *color_argb,
            },
            LayerEffect::GaussianBlur { radius } => Self::GaussianBlur { radius: *radius },
        }
    }
}

#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct FfiFrameRenderParams {
    pub viewport: FfiRect,
    pub zoom: f32,
    pub mode: FfiWorkspaceMode,
    pub effect_quality: u8,
    pub color_space: FfiColorSpace,
    pub isolation_root: Option<u64>,
    pub include_annotations: bool,
    pub include_slices: bool,
}

#[derive(uniffi::Enum, Clone, Debug, PartialEq)]
pub enum FfiDrawCommand {
    PushClip {
        node_id: u64,
        bounds: FfiRect,
        corner_radii: Vec<f32>,
        path: Option<FfiBinaryPath>,
        is_mask: bool,
    },
    PopClip,
    PushLayerEffect {
        node_id: u64,
        bounds: FfiRect,
        opacity: f32,
        blend_mode: FfiBlendMode,
        effects: Vec<FfiLayerEffect>,
    },
    PopLayerEffect,
    FillPath {
        node_id: u64,
        path: FfiBinaryPath,
        color_argb: u32,
        color_space: FfiColorSpace,
    },
    StrokePath {
        node_id: u64,
        path: FfiBinaryPath,
        color_argb: u32,
        width: f32,
        cap: FfiStrokeCap,
        join: FfiStrokeJoin,
        miter_limit: f32,
        color_space: FfiColorSpace,
    },
    DrawText {
        node_id: u64,
        bounds: FfiRect,
        text: String,
        font_family: String,
        font_size: f32,
        font_weight: u16,
        line_height: f32,
        align: FfiTextAlign,
        color_argb: u32,
    },
    DrawPinBadge {
        node_id: u64,
        pin_number: u32,
        x: f32,
        y: f32,
        resolved: bool,
    },
}

#[derive(uniffi::Record, Clone, Debug, PartialEq, Eq)]
pub struct FfiLayerRow {
    pub node_id: u64,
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

#[derive(uniffi::Record, Clone, Debug, PartialEq, Eq)]
pub struct FfiHistoryRow {
    pub id: u64,
    pub label: String,
    pub source: FfiHistorySource,
    pub timestamp_ms: u64,
    pub is_current: bool,
    pub is_on_active_branch: bool,
    pub branch_count: u32,
    pub active_branch_index: u32,
}

#[derive(uniffi::Record, Clone, Debug, PartialEq, Eq)]
pub struct FfiCssDiagnostic {
    pub line: u32,
    pub column: u32,
    pub message: String,
    pub severity: FfiDiagnosticSeverity,
}

#[derive(uniffi::Record, Clone, Debug, PartialEq, Eq)]
pub struct FfiCssApplyResult {
    pub accepted: bool,
    pub revision: u64,
    pub diagnostics: Vec<FfiCssDiagnostic>,
}

#[derive(uniffi::Record, Clone, Debug, PartialEq, Eq)]
pub struct FfiTokenBlastRadius {
    pub token_name: String,
    pub node_ids: Vec<u64>,
    pub frame_count: u32,
}

#[derive(uniffi::Record, Clone, Copy, Debug, PartialEq)]
pub struct FfiWidthStop {
    pub t: f64,
    pub left_width: f32,
    pub right_width: f32,
}

#[derive(uniffi::Record, Clone, Copy, Debug, PartialEq)]
pub struct FfiHitTestResult {
    pub node_id: u64,
    pub hit_kind_mask: u32,
    pub anchor_index: Option<u32>,
    pub width_stop_index: Option<u32>,
    pub distance: f32,
}

#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct FfiSnapGuide {
    pub is_vertical: bool,
    pub position: f32,
    pub source_label: String,
    pub start: f32,
    pub end: f32,
}

#[derive(uniffi::Record, Clone, Debug, PartialEq, Eq)]
pub struct FfiEngineInfo {
    pub worx_platform_ver: String,
    pub engine_api_version: u32,
    pub container_version: u32,
    pub schema_version: u32,
    pub mcp_protocol_version: String,
    pub supported_target_stacks: Vec<String>,
    pub capabilities: Vec<String>,
}

#[derive(uniffi::Record, Clone, Debug, PartialEq, Eq)]
pub struct FfiEngineErrorEntry {
    pub code: String,
    pub message: String,
    pub node_id: Option<u64>,
    pub line: Option<u32>,
    pub column: Option<u32>,
    pub timestamp_ms: u64,
}

#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct FfiIconAsset {
    pub id: String,
    pub name: String,
    pub kind: String,
    pub tintable: bool,
    pub viewbox: Vec<f32>,
    pub tags: Vec<String>,
    pub svg_path: String,
    pub svg_content: String,
}

#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct FfiIconPackManifest {
    pub schema_version: u32,
    pub pack_id: String,
    pub display_name: String,
    pub source_type: String,
    pub icons: Vec<FfiIconAsset>,
}

#[derive(uniffi::Record, Clone, Debug, PartialEq, Eq)]
pub struct FfiBundleExportResult {
    pub bundle_id: String,
    pub files: HashMap<String, String>,
    pub revision: u64,
}

#[derive(uniffi::Record, Clone, Debug, PartialEq, Eq)]
pub struct FfiMcpPatchResult {
    pub applied: bool,
    pub current_revision: u64,
    pub conflict_diff_json: Option<String>,
    pub summary: String,
}

#[derive(Deserialize, Serialize, Debug)]
#[serde(tag = "op")]
enum McpOpPayload {
    #[serde(rename = "patch_css")]
    PatchCss { css: String },
    #[serde(rename = "set_fill")]
    SetFill {
        node_id: u64,
        color_argb: Option<u32>,
    },
    #[serde(rename = "set_bounds")]
    SetBounds { node_id: u64, bounds: Rect },
    #[serde(rename = "resolve_annotation")]
    ResolveAnnotation {
        node_id: u64,
        resolved: bool,
        summary: Option<String>,
    },
    #[serde(rename = "set_css_class")]
    SetCssClass {
        node_id: u64,
        css_class: Option<String>,
    },
}

struct EngineState {
    scene: Scene,
    style: StyleEngine,
    layout: LayoutSolver,
    spatial: SpatialIndex,
    passthrough_chunks: BTreeMap<String, Vec<u8>>,
    assets: BTreeMap<String, Vec<u8>>,
    underlay_png: Option<Vec<u8>>,
    error_ring: VecDeque<FfiEngineErrorEntry>,
    spatial_dirty: bool,
    layout_dirty: bool,
}

impl EngineState {
    fn new() -> Self {
        Self {
            scene: Scene::new(),
            style: StyleEngine::new(),
            layout: LayoutSolver::new(),
            spatial: SpatialIndex::new(),
            passthrough_chunks: BTreeMap::new(),
            assets: BTreeMap::new(),
            underlay_png: None,
            error_ring: VecDeque::with_capacity(ERROR_RING_CAPACITY),
            spatial_dirty: true,
            layout_dirty: true,
        }
    }

    fn record_error(&mut self, err: &EngineError) -> FfiEngineError {
        let loc = err.location();
        let entry = FfiEngineErrorEntry {
            code: err.code().to_string(),
            message: err.to_string(),
            node_id: err.node_id(),
            line: loc.map(|(l, _)| l),
            column: loc.map(|(_, c)| c),
            timestamp_ms: now_ms(),
        };
        if self.error_ring.len() >= ERROR_RING_CAPACITY {
            self.error_ring.pop_front();
        }
        self.error_ring.push_back(entry.clone());
        FfiEngineError::Engine {
            code: entry.code,
            message: entry.message,
        }
    }

    fn ensure_synced(&mut self) {
        if self.layout_dirty {
            if let Err(err) = self.layout.solve_scene(&mut self.scene) {
                let _ = self.record_error(&err);
            }
            self.layout_dirty = false;
            self.spatial_dirty = true;
        }
        if self.spatial_dirty {
            self.spatial.rebuild(&self.scene);
            self.spatial_dirty = false;
        }
    }

    fn mark_mutated(&mut self) {
        self.layout_dirty = true;
        self.spatial_dirty = true;
    }
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

fn lock_error() -> FfiEngineError {
    FfiEngineError::Engine {
        code: "INTERNAL".to_string(),
        message: "Engine mutex poisoned".to_string(),
    }
}

fn parse_category(raw: &str) -> AnnotationCategory {
    match raw.trim().to_ascii_lowercase().as_str() {
        "spacing" => AnnotationCategory::Spacing,
        "radius" => AnnotationCategory::Radius,
        "color" => AnnotationCategory::Color,
        "typography" => AnnotationCategory::Typography,
        "alignment" => AnnotationCategory::Alignment,
        "copy" => AnnotationCategory::Copy,
        "bug" => AnnotationCategory::Bug,
        _ => AnnotationCategory::General,
    }
}

fn rect_to_binary_path(
    node_id: u64,
    geom_rev: u64,
    bounds: Rect,
    corner_radii: [f32; 4],
) -> BinaryPath {
    let shape = worx_core::ShapeKind::Rectangle { corner_radii };
    shape_to_binary_path(node_id, geom_rev, &shape, bounds, 1.0)
}

fn emit_node_commands(
    state: &EngineState,
    key: worx_core::NodeKey,
    params: &FrameRenderParams,
    out: &mut Vec<FfiDrawCommand>,
) {
    let (Some(hot), Some(warm), Some(&node_id)) = (
        state.scene.hot.get(key),
        state.scene.warm.get(key),
        state.scene.id_for_key(key).as_ref(),
    ) else {
        return;
    };
    if !hot.visible {
        return;
    }

    let is_annotation = matches!(warm.kind, NodeKind::Annotation(_));
    let is_slice = matches!(warm.kind, NodeKind::Slice(_));
    if is_annotation && !params.include_annotations {
        return;
    }
    if is_slice && !params.include_slices {
        return;
    }

    let pushed_effect = hot.opacity < 0.999
        || hot.blend_mode != BlendModeTag::Normal
        || (params.effect_quality > 0 && !warm.resolved_style.effects.is_empty());

    if pushed_effect {
        let effects = if params.effect_quality > 0 {
            warm.resolved_style
                .effects
                .iter()
                .map(FfiLayerEffect::from)
                .collect()
        } else {
            Vec::new()
        };
        out.push(FfiDrawCommand::PushLayerEffect {
            node_id,
            bounds: hot.bounds.into(),
            opacity: hot.opacity,
            blend_mode: hot.blend_mode.into(),
            effects,
        });
    }

    let clip_path = if hot.clip_children {
        out.push(FfiDrawCommand::PushClip {
            node_id,
            bounds: hot.bounds.into(),
            corner_radii: warm.resolved_style.corner_radii.to_vec(),
            path: None,
            is_mask: false,
        });
        true
    } else {
        false
    };

    // Draw node payload.
    let color_space = params.color_space.into();
    match &warm.kind {
        NodeKind::Page | NodeKind::Section { .. } => {}
        NodeKind::Artboard {
            background_argb, ..
        } => {
            let bp = rect_to_binary_path(node_id, hot.geom_rev, hot.bounds, [0.0; 4]);
            out.push(FfiDrawCommand::FillPath {
                node_id,
                path: bp.into(),
                color_argb: *background_argb,
                color_space,
            });
        }
        NodeKind::Frame { .. } => {
            let bp = rect_to_binary_path(
                node_id,
                hot.geom_rev,
                hot.bounds,
                warm.resolved_style.corner_radii,
            );
            if let Some(fill) = warm.resolved_style.fill_argb {
                out.push(FfiDrawCommand::FillPath {
                    node_id,
                    path: bp.clone().into(),
                    color_argb: fill,
                    color_space,
                });
            }
            if let (Some(stroke), true) = (
                warm.resolved_style.stroke_argb,
                warm.resolved_style.stroke_width > 0.0,
            ) {
                out.push(FfiDrawCommand::StrokePath {
                    node_id,
                    path: bp.into(),
                    color_argb: stroke,
                    width: warm.resolved_style.stroke_width,
                    cap: FfiStrokeCap::Butt,
                    join: FfiStrokeJoin::Miter,
                    miter_limit: 4.0,
                    color_space,
                });
            }
        }
        NodeKind::Shape(shape) => {
            let bp = shape_to_binary_path(node_id, hot.geom_rev, shape, hot.bounds, params.zoom);
            if let Some(fill) = warm.resolved_style.fill_argb {
                out.push(FfiDrawCommand::FillPath {
                    node_id,
                    path: bp.clone().into(),
                    color_argb: fill,
                    color_space,
                });
            }
            if let (Some(stroke), true) = (
                warm.resolved_style.stroke_argb,
                warm.resolved_style.stroke_width > 0.0,
            ) {
                out.push(FfiDrawCommand::StrokePath {
                    node_id,
                    path: bp.into(),
                    color_argb: stroke,
                    width: warm.resolved_style.stroke_width,
                    cap: FfiStrokeCap::Butt,
                    join: FfiStrokeJoin::Miter,
                    miter_limit: 4.0,
                    color_space,
                });
            }
        }
        NodeKind::Path(path_data) => {
            let bp = vector_path_to_binary_path(
                node_id,
                hot.geom_rev,
                path_data,
                warm.resolved_style.stroke_width,
                params.zoom,
            );
            if !path_data.width_stops.is_empty() {
                let fill = warm
                    .resolved_style
                    .fill_argb
                    .or(warm.resolved_style.stroke_argb)
                    .unwrap_or(0xFF11_1827);
                out.push(FfiDrawCommand::FillPath {
                    node_id,
                    path: bp.into(),
                    color_argb: fill,
                    color_space,
                });
            } else {
                if let Some(fill) = warm.resolved_style.fill_argb {
                    out.push(FfiDrawCommand::FillPath {
                        node_id,
                        path: bp.clone().into(),
                        color_argb: fill,
                        color_space,
                    });
                }
                if let (Some(stroke), true) = (
                    warm.resolved_style.stroke_argb,
                    warm.resolved_style.stroke_width > 0.0,
                ) {
                    out.push(FfiDrawCommand::StrokePath {
                        node_id,
                        path: bp.into(),
                        color_argb: stroke,
                        width: warm.resolved_style.stroke_width,
                        cap: path_data.stroke_cap.into(),
                        join: path_data.stroke_join.into(),
                        miter_limit: path_data.miter_limit,
                        color_space,
                    });
                }
            }
        }
        NodeKind::Text(text) => {
            out.push(FfiDrawCommand::DrawText {
                node_id,
                bounds: hot.bounds.into(),
                text: text.text.clone(),
                font_family: warm
                    .resolved_style
                    .font_family
                    .clone()
                    .unwrap_or_else(|| text.font_family.clone()),
                font_size: warm.resolved_style.font_size.unwrap_or(text.font_size),
                font_weight: warm.resolved_style.font_weight.unwrap_or(text.font_weight),
                line_height: warm.resolved_style.line_height.unwrap_or(text.line_height),
                align: text.align.into(),
                color_argb: warm.resolved_style.color_argb.unwrap_or(0xFF11_1827),
            });
        }
        NodeKind::Annotation(note) => {
            out.push(FfiDrawCommand::DrawPinBadge {
                node_id,
                pin_number: note.pin_number,
                x: hot.bounds.x,
                y: hot.bounds.y,
                resolved: note.resolved,
            });
        }
        NodeKind::Slice(_) => {
            let bp = rect_to_binary_path(node_id, hot.geom_rev, hot.bounds, [0.0; 4]);
            out.push(FfiDrawCommand::StrokePath {
                node_id,
                path: bp.into(),
                color_argb: 0xFF0A_84FF,
                width: 1.5,
                cap: FfiStrokeCap::Butt,
                join: FfiStrokeJoin::Miter,
                miter_limit: 4.0,
                color_space,
            });
        }
    }

    for &child in &hot.children {
        emit_node_commands(state, child, params, out);
    }

    if clip_path {
        out.push(FfiDrawCommand::PopClip);
    }
    if pushed_effect {
        out.push(FfiDrawCommand::PopLayerEffect);
    }
}

fn kind_icon_name(kind: &NodeKind) -> &'static str {
    match kind {
        NodeKind::Page => "page",
        NodeKind::Section { .. } => "section",
        NodeKind::Artboard { .. } => "artboard",
        NodeKind::Frame { .. } => "frame",
        NodeKind::Shape(_) => "shape",
        NodeKind::Path(_) => "path",
        NodeKind::Text(_) => "text",
        NodeKind::Annotation(_) => "pin",
        NodeKind::Slice(_) => "slice",
    }
}

fn flatten_layer_rows(
    scene: &Scene,
    key: worx_core::NodeKey,
    depth: u32,
    modified_ids: &BTreeMap<u64, String>,
    out: &mut Vec<FfiLayerRow>,
) {
    let (Some(hot), Some(warm), Some(cold), Some(node_id)) = (
        scene.hot.get(key),
        scene.warm.get(key),
        scene.cold.get(key),
        scene.id_for_key(key),
    ) else {
        return;
    };
    let has_mask = hot
        .children
        .iter()
        .any(|ck| scene.hot.get(*ck).is_some_and(|ch| ch.is_mask));
    out.push(FfiLayerRow {
        node_id,
        depth,
        is_expanded: cold.expanded,
        has_children: !hot.children.is_empty(),
        kind_icon: kind_icon_name(&warm.kind).to_string(),
        name: cold.name.clone(),
        css_class_chip: warm.css_class.clone(),
        visible: hot.visible,
        locked: hot.locked,
        is_mask: hot.is_mask,
        has_mask,
        has_effects: !warm.resolved_style.effects.is_empty(),
        modified_status: modified_ids.get(&node_id).cloned(),
    });
    if cold.expanded {
        for &child in hot.children.iter().rev() {
            flatten_layer_rows(scene, child, depth.saturating_add(1), modified_ids, out);
        }
    }
}

#[derive(uniffi::Object)]
pub struct LinoWorxEngine {
    state: Mutex<EngineState>,
}

#[uniffi::export]
impl LinoWorxEngine {
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> {
        Arc::new(Self {
            state: Mutex::new(EngineState::new()),
        })
    }

    pub fn get_engine_info(&self) -> FfiEngineInfo {
        let caps = CapabilitySet::linoworx_defaults();
        FfiEngineInfo {
            worx_platform_ver: env!("CARGO_PKG_VERSION").to_string(),
            engine_api_version: ENGINE_API_VERSION,
            container_version: CONTAINER_VERSION,
            schema_version: CURRENT_SCHEMA_VERSION,
            mcp_protocol_version: MCP_PROTOCOL_VERSION.to_string(),
            supported_target_stacks: vec![
                "compose".to_string(),
                "qml".to_string(),
                "godot".to_string(),
                "web".to_string(),
            ],
            capabilities: caps.flags.into_iter().collect(),
        }
    }

    pub fn current_revision(&self) -> u64 {
        self.state.lock().map(|s| s.scene.revision).unwrap_or(0)
    }

    pub fn create_node(
        &self,
        name: String,
        kind_json: String,
        parent_id: Option<u64>,
        bounds: FfiRect,
    ) -> Result<u64, FfiEngineError> {
        let mut st = self.state.lock().map_err(|_| lock_error())?;
        let kind: NodeKind = serde_json::from_str(&kind_json).map_err(|e| {
            let err = EngineError::InvalidInput {
                message: format!("Invalid kind_json: {e}"),
            };
            st.record_error(&err)
        })?;
        let id = st
            .scene
            .create_node(name, kind, parent_id, bounds.into(), now_ms())
            .map_err(|e| st.record_error(&e))?;
        st.mark_mutated();
        Ok(id)
    }

    pub fn delete_node(&self, node_id: u64) -> Result<(), FfiEngineError> {
        let mut st = self.state.lock().map_err(|_| lock_error())?;
        st.scene
            .delete_node(node_id, now_ms())
            .map_err(|e| st.record_error(&e))?;
        st.mark_mutated();
        Ok(())
    }

    pub fn reparent_node(
        &self,
        node_id: u64,
        new_parent_id: Option<u64>,
        new_index: u32,
    ) -> Result<(), FfiEngineError> {
        let mut st = self.state.lock().map_err(|_| lock_error())?;
        st.scene
            .reparent_node(node_id, new_parent_id, new_index as usize, now_ms())
            .map_err(|e| st.record_error(&e))?;
        st.mark_mutated();
        Ok(())
    }

    pub fn apply_css_sheet(&self, css: String) -> Result<FfiCssApplyResult, FfiEngineError> {
        let mut st = self.state.lock().map_err(|_| lock_error())?;
        let EngineState {
            ref mut scene,
            ref mut style,
            ..
        } = *st;
        let outcome = style.apply_css_sheet(&css, scene);
        if outcome.accepted {
            st.scene.set_css_sheet(css, Some(0xC550_0001), now_ms());
            st.mark_mutated();
            st.ensure_synced();
        }
        let diagnostics = outcome
            .diagnostics
            .into_iter()
            .map(|d| FfiCssDiagnostic {
                line: d.line,
                column: d.column,
                message: d.message,
                severity: match d.severity {
                    DiagnosticSeverity::Error => FfiDiagnosticSeverity::Error,
                    DiagnosticSeverity::Warning => FfiDiagnosticSeverity::Warning,
                },
            })
            .collect();
        Ok(FfiCssApplyResult {
            accepted: outcome.accepted,
            revision: st.scene.revision,
            diagnostics,
        })
    }

    pub fn token_blast_radius(&self, token_name: String) -> FfiTokenBlastRadius {
        let Ok(st) = self.state.lock() else {
            return FfiTokenBlastRadius {
                token_name,
                node_ids: Vec::new(),
                frame_count: 0,
            };
        };
        let node_ids = st.style.nodes_using_token(&token_name, &st.scene);
        let frame_count = node_ids
            .iter()
            .filter(|id| {
                st.scene
                    .key_for_id(**id)
                    .and_then(|k| st.scene.warm.get(k))
                    .is_some_and(|w| {
                        matches!(w.kind, NodeKind::Frame { .. } | NodeKind::Artboard { .. })
                    })
            })
            .count() as u32;
        FfiTokenBlastRadius {
            token_name,
            node_ids,
            frame_count,
        }
    }

    pub fn set_width_stop(
        &self,
        node_id: u64,
        stop: FfiWidthStop,
        coalesce_key: Option<u64>,
    ) -> Result<(), FfiEngineError> {
        let mut st = self.state.lock().map_err(|_| lock_error())?;
        let key = st.scene.key_for_id(node_id).ok_or_else(|| {
            let err = EngineError::NodeNotFound { node_id };
            st.record_error(&err)
        })?;
        let mut stops = match st.scene.warm.get(key).map(|w| &w.kind) {
            Some(NodeKind::Path(p)) => p.width_stops.clone(),
            _ => {
                let err = EngineError::InvalidInput {
                    message: format!("Node {node_id} is not a Path node"),
                };
                return Err(st.record_error(&err));
            }
        };
        let clamped = WidthStop::clamped(stop.t, stop.left_width, stop.right_width);
        if let Some(existing) = stops.iter_mut().find(|s| (s.t - clamped.t).abs() < 0.01) {
            *existing = clamped;
        } else {
            stops.push(clamped);
        }
        st.scene
            .set_width_stops(node_id, stops, coalesce_key, now_ms())
            .map_err(|e| st.record_error(&e))?;
        st.spatial_dirty = true;
        Ok(())
    }

    pub fn boolean_op(
        &self,
        node_a: u64,
        node_b: u64,
        op: FfiBooleanOp,
    ) -> Result<u64, FfiEngineError> {
        let mut st = self.state.lock().map_err(|_| lock_error())?;
        let path_a = extract_vector_path(&st.scene, node_a).map_err(|e| st.record_error(&e))?;
        let path_b = extract_vector_path(&st.scene, node_b).map_err(|e| st.record_error(&e))?;
        let result_path =
            vec_boolean_op(&path_a, &path_b, op.into()).map_err(|e| st.record_error(&e))?;
        let parent_id = st.scene.parent_id(node_a).ok().flatten();
        let bounds = st
            .scene
            .key_for_id(node_a)
            .and_then(|k| st.scene.hot.get(k))
            .map(|h| h.bounds)
            .unwrap_or(Rect::ZERO);
        let new_id = st
            .scene
            .create_node(
                format!("Boolean {op:?}"),
                NodeKind::Path(result_path),
                parent_id,
                bounds,
                now_ms(),
            )
            .map_err(|e| st.record_error(&e))?;
        st.mark_mutated();
        Ok(new_id)
    }

    pub fn apply_transform_batch(
        &self,
        updates: Vec<FfiTransformUpdate>,
        coalesce_key: Option<u64>,
    ) -> Result<(), FfiEngineError> {
        let mut st = self.state.lock().map_err(|_| lock_error())?;
        let pairs = updates
            .into_iter()
            .map(|u| (u.node_id, u.bounds.into()))
            .collect();
        st.scene
            .apply_transform_batch(pairs, coalesce_key, now_ms())
            .map_err(|e| st.record_error(&e))?;
        st.mark_mutated();
        Ok(())
    }

    pub fn add_annotation(
        &self,
        target_node_id: Option<u64>,
        bounds: FfiRect,
        category: String,
        note: String,
        stroke_points: Vec<FfiStrokePoint>,
    ) -> Result<u64, FfiEngineError> {
        let mut st = self.state.lock().map_err(|_| lock_error())?;
        let pin = st.scene.next_pin_number;
        let redline = RedlineNote {
            pin_number: 0,
            target_node_id,
            category: parse_category(&category),
            note,
            resolved: false,
            resolution_summary: None,
            stroke_points: stroke_points
                .into_iter()
                .map(|p| (p.x, p.y, p.pressure))
                .collect(),
        };
        let id = st
            .scene
            .create_node(
                format!("Pin #{pin}"),
                NodeKind::Annotation(redline),
                None,
                bounds.into(),
                now_ms(),
            )
            .map_err(|e| st.record_error(&e))?;
        st.spatial_dirty = true;
        Ok(id)
    }

    pub fn resolve_annotation(
        &self,
        node_id: u64,
        resolved: bool,
        summary: Option<String>,
    ) -> Result<(), FfiEngineError> {
        let mut st = self.state.lock().map_err(|_| lock_error())?;
        st.scene
            .resolve_annotation(node_id, resolved, summary, now_ms())
            .map_err(|e| st.record_error(&e))?;
        Ok(())
    }

    pub fn import_bundle(
        &self,
        _manifest_json: String,
        scene_json: String,
        spec_css: String,
    ) -> Result<u64, FfiEngineError> {
        let mut st = self.state.lock().map_err(|_| lock_error())?;
        let EngineState { ref mut scene, .. } = *st;
        let rev = import_bundle_into_scene(scene, &scene_json, &spec_css)
            .map_err(|e| st.record_error(&e))?;
        let EngineState {
            ref mut scene,
            ref mut style,
            ..
        } = *st;
        let _ = style.apply_css_sheet(&spec_css, scene);
        st.mark_mutated();
        st.ensure_synced();
        Ok(rev)
    }

    pub fn export_opencode_bundle(
        &self,
        target_stack: String,
        mode: String,
    ) -> Result<FfiBundleExportResult, FfiEngineError> {
        let mut st = self.state.lock().map_err(|_| lock_error())?;
        st.ensure_synced();
        let mut svg_assets = BTreeMap::new();
        let root_pairs: Vec<_> = st
            .scene
            .roots
            .iter()
            .filter_map(|k| st.scene.id_for_key(*k).map(|id| (id, *k)))
            .collect();
        for (id, key) in root_pairs {
            if let Some(warm) = st.scene.warm.get(key) {
                if matches!(warm.kind, NodeKind::Artboard { .. }) {
                    if let Ok(svg) = svg_io::export_scene_svg(&st.scene, Some(id)) {
                        svg_assets.insert(format!("artboard_{id}.svg"), svg);
                    }
                }
            }
        }
        let bundle = export_handoff_bundle(&st.scene, &target_stack, &mode, &svg_assets)
            .map_err(|e| st.record_error(&e))?;
        let mut files = HashMap::new();
        files.insert("manifest.json".to_string(), bundle.manifest_json);
        files.insert("spec.css".to_string(), bundle.spec_css);
        files.insert("scene.json".to_string(), bundle.scene_json);
        files.insert("diff.json".to_string(), bundle.diff_json);
        files.insert("handoff_prompt.md".to_string(), bundle.handoff_prompt_md);
        for (name, content) in bundle.assets {
            files.insert(format!("assets/{name}"), content);
        }
        Ok(FfiBundleExportResult {
            bundle_id: bundle.bundle_id,
            files,
            revision: st.scene.revision,
        })
    }

    pub fn hit_test(
        &self,
        x: f32,
        y: f32,
        mode: FfiWorkspaceMode,
        zoom: f32,
        isolation_root: Option<u64>,
    ) -> Option<FfiHitTestResult> {
        let mut st = self.state.lock().ok()?;
        st.ensure_synced();
        st.spatial
            .hit_test(&st.scene, x, y, mode.into(), zoom, isolation_root)
            .map(|r| FfiHitTestResult {
                node_id: r.node_id,
                hit_kind_mask: r.hit_kind_mask,
                anchor_index: r.anchor_index,
                width_stop_index: r.width_stop_index,
                distance: r.distance,
            })
    }

    pub fn snap_candidates(
        &self,
        bounds: FfiRect,
        _mode: FfiWorkspaceMode,
        zoom: f32,
        disabled: bool,
    ) -> Vec<FfiSnapGuide> {
        let Ok(mut st) = self.state.lock() else {
            return Vec::new();
        };
        st.ensure_synced();
        let token_pairs: Vec<(String, f32)> = st
            .style
            .tokens()
            .into_iter()
            .filter_map(|(k, v)| {
                let num = v
                    .trim()
                    .trim_end_matches("px")
                    .trim_end_matches("dp")
                    .parse::<f32>()
                    .ok()?;
                Some((k, num))
            })
            .collect();
        let borrowed: Vec<(&str, f32)> =
            token_pairs.iter().map(|(k, v)| (k.as_str(), *v)).collect();
        st.spatial
            .snap_candidates(&st.scene, bounds.into(), &[], &borrowed, zoom, disabled)
            .into_iter()
            .map(|g| FfiSnapGuide {
                is_vertical: g.is_vertical,
                position: g.position,
                source_label: g.source_label,
                start: g.start,
                end: g.end,
            })
            .collect()
    }

    pub fn render_frame(&self, params: FfiFrameRenderParams) -> Vec<FfiDrawCommand> {
        let Ok(mut st) = self.state.lock() else {
            return Vec::new();
        };
        st.ensure_synced();
        let ir_params = FrameRenderParams {
            viewport: params.viewport.into(),
            zoom: params.zoom,
            mode: params.mode.into(),
            effect_quality: params.effect_quality,
            color_space: params.color_space.into(),
            isolation_root: params.isolation_root,
            include_annotations: params.include_annotations,
            include_slices: params.include_slices,
        };
        let mut cmds = Vec::new();
        if let Some(root_id) = ir_params.isolation_root {
            if let Some(root_key) = st.scene.key_for_id(root_id) {
                emit_node_commands(&st, root_key, &ir_params, &mut cmds);
            }
        } else {
            let roots = st.scene.roots.clone();
            for rk in roots {
                emit_node_commands(&st, rk, &ir_params, &mut cmds);
            }
        }
        cmds
    }

    pub fn list_layer_rows(&self, _mode: FfiWorkspaceMode) -> Vec<FfiLayerRow> {
        let Ok(st) = self.state.lock() else {
            return Vec::new();
        };
        let mut modified_ids = BTreeMap::new();
        if let Ok(diff) = compute_scene_diff(&st.scene) {
            for a in diff.added {
                modified_ids.insert(a.id, "added".to_string());
            }
            for m in diff.modified {
                modified_ids.insert(m.node_id, "modified".to_string());
            }
        }
        let mut rows = Vec::new();
        for &rk in st.scene.roots.iter().rev() {
            flatten_layer_rows(&st.scene, rk, 0, &modified_ids, &mut rows);
        }
        rows
    }

    pub fn list_history_rows(&self) -> Vec<FfiHistoryRow> {
        let Ok(st) = self.state.lock() else {
            return Vec::new();
        };
        st.scene
            .history_summaries()
            .into_iter()
            .map(|h| FfiHistoryRow {
                id: h.id,
                label: h.label,
                source: match h.source_tag {
                    worx_core::HistorySource::User => FfiHistorySource::User,
                    worx_core::HistorySource::OpenCodeMcp => FfiHistorySource::OpenCodeMcp,
                    worx_core::HistorySource::Import => FfiHistorySource::Import,
                },
                timestamp_ms: h.timestamp_ms,
                is_current: h.is_current,
                is_on_active_branch: h.is_on_active_branch,
                branch_count: h.branch_count as u32,
                active_branch_index: h.active_branch_index as u32,
            })
            .collect()
    }

    pub fn undo(&self) -> Result<Option<String>, FfiEngineError> {
        let mut st = self.state.lock().map_err(|_| lock_error())?;
        let label = st.scene.undo().map_err(|e| st.record_error(&e))?;
        st.mark_mutated();
        Ok(label)
    }

    pub fn redo(&self) -> Result<Option<String>, FfiEngineError> {
        let mut st = self.state.lock().map_err(|_| lock_error())?;
        let label = st.scene.redo().map_err(|e| st.record_error(&e))?;
        st.mark_mutated();
        Ok(label)
    }

    pub fn cycle_future(&self) -> Option<u64> {
        self.state.lock().ok()?.scene.cycle_future()
    }

    pub fn scrub_history(&self, target_id: Option<u64>) -> Result<(), FfiEngineError> {
        let mut st = self.state.lock().map_err(|_| lock_error())?;
        st.scene
            .scrub_history(target_id)
            .map_err(|e| st.record_error(&e))?;
        st.mark_mutated();
        Ok(())
    }

    pub fn apply_mcp_batch(
        &self,
        base_rev: u64,
        ops_json: String,
        label: String,
    ) -> Result<FfiMcpPatchResult, FfiEngineError> {
        let mut st = self.state.lock().map_err(|_| lock_error())?;
        if base_rev != st.scene.revision {
            let diff_json = compute_scene_diff(&st.scene)
                .ok()
                .and_then(|d| serde_json::to_string_pretty(&d).ok());
            return Ok(FfiMcpPatchResult {
                applied: false,
                current_revision: st.scene.revision,
                conflict_diff_json: diff_json,
                summary: format!(
                    "Revision mismatch: expected {base_rev}, current is {}",
                    st.scene.revision
                ),
            });
        }
        let parsed: Vec<McpOpPayload> = serde_json::from_str(&ops_json).map_err(|e| {
            let err = EngineError::InvalidInput {
                message: format!("Invalid MCP ops_json: {e}"),
            };
            st.record_error(&err)
        })?;
        let mut mutations = Vec::with_capacity(parsed.len());
        let mut css_to_validate = None;
        for op in parsed {
            match op {
                McpOpPayload::PatchCss { css } => {
                    css_to_validate = Some(css.clone());
                    mutations.push(McpMutation::PatchCssSheet(css));
                }
                McpOpPayload::SetFill {
                    node_id,
                    color_argb,
                } => mutations.push(McpMutation::SetFill {
                    node_id,
                    color_argb,
                }),
                McpOpPayload::SetBounds { node_id, bounds } => {
                    mutations.push(McpMutation::SetBounds { node_id, bounds });
                }
                McpOpPayload::ResolveAnnotation {
                    node_id,
                    resolved,
                    summary,
                } => mutations.push(McpMutation::ResolveAnnotation {
                    node_id,
                    resolved,
                    summary,
                }),
                McpOpPayload::SetCssClass { node_id, css_class } => {
                    mutations.push(McpMutation::SetCssClass { node_id, css_class });
                }
            }
        }
        let mut next_style = None;
        if let Some(ref css) = css_to_validate {
            let mut probe_style = st.style.clone();
            let mut probe_scene = st.scene.clone();
            let outcome = probe_style.apply_css_sheet(css, &mut probe_scene);
            if !outcome.accepted {
                let first_msg = outcome
                    .diagnostics
                    .first()
                    .map(|d| format!("L{}:C{} {}", d.line, d.column, d.message))
                    .unwrap_or_else(|| "CSS validation failed".to_string());
                let err = EngineError::CssParseError {
                    line: outcome.diagnostics.first().map(|d| d.line).unwrap_or(0),
                    column: outcome.diagnostics.first().map(|d| d.column).unwrap_or(1),
                    message: first_msg,
                };
                return Err(st.record_error(&err));
            }
            next_style = Some(probe_style);
        }
        let count = mutations.len();
        let new_rev = st
            .scene
            .apply_mcp_batch(base_rev, &label, mutations, now_ms())
            .map_err(|e| st.record_error(&e))?;
        if let Some(mut style) = next_style {
            let css = st.scene.css_sheet.clone();
            let _ = style.apply_css_sheet(&css, &mut st.scene);
            st.style = style;
        }
        st.mark_mutated();
        st.ensure_synced();
        Ok(FfiMcpPatchResult {
            applied: true,
            current_revision: new_rev,
            conflict_diff_json: None,
            summary: format!("{label} ({count} op(s))"),
        })
    }

    pub fn ingest_icon_svg(
        &self,
        svg_content: String,
        pack_id: String,
        icon_name: String,
    ) -> Result<FfiIconPackManifest, FfiEngineError> {
        let mut st = self.state.lock().map_err(|_| lock_error())?;
        let manifest = icon_ingest::ingest_svg_asset(&svg_content, &pack_id, &icon_name)
            .map_err(|e| st.record_error(&e))?;
        Ok(FfiIconPackManifest {
            schema_version: manifest.schema_version,
            pack_id: manifest.pack_id,
            display_name: manifest.display_name,
            source_type: manifest.source_type,
            icons: manifest
                .icons
                .into_iter()
                .map(|i| FfiIconAsset {
                    id: i.id,
                    name: i.name,
                    kind: match i.kind {
                        icon_ingest::IconKind::Glyph => "glyph".to_string(),
                        icon_ingest::IconKind::Logo => "logo".to_string(),
                    },
                    tintable: i.tintable,
                    viewbox: i.viewbox.to_vec(),
                    tags: i.tags,
                    svg_path: i.svg_path,
                    svg_content: i.svg_content,
                })
                .collect(),
        })
    }

    pub fn save_worx(&self, target_path: String) -> Result<bool, FfiEngineError> {
        let mut st = self.state.lock().map_err(|_| lock_error())?;
        let mut doc = WorxDocument::from_scene(&st.scene, "linoworx", "vector_ui");
        doc.passthrough_chunks = st.passthrough_chunks.clone();
        doc.assets = st.assets.clone();
        doc.underlay_png = st.underlay_png.clone();
        save_worx_atomic(Path::new(&target_path), &doc).map_err(|e| st.record_error(&e))?;
        Ok(true)
    }

    pub fn load_worx(&self, source_path: String) -> Result<bool, FfiEngineError> {
        let mut st = self.state.lock().map_err(|_| lock_error())?;
        let path = Path::new(&source_path);
        let doc = if path
            .extension()
            .and_then(|e| e.to_str())
            .is_some_and(|ext| ext.eq_ignore_ascii_case("vui"))
        {
            read_legacy_vui_path(path)
        } else {
            load_worx_path(path)
        }
        .map_err(|e| st.record_error(&e))?;
        let mut loaded_scene = Scene::from_snapshot(doc.scene).map_err(|e| st.record_error(&e))?;
        loaded_scene.css_sheet = doc.spec_css;
        loaded_scene.baseline_scene_json = doc.baseline_scene_json;
        let css = loaded_scene.css_sheet.clone();
        let mut style = StyleEngine::new();
        if !css.trim().is_empty() {
            let _ = style.apply_css_sheet(&css, &mut loaded_scene);
        }
        loaded_scene.mark_all_dirty(DirtyFlags::ALL);
        st.scene = loaded_scene;
        st.style = style;
        st.passthrough_chunks = doc.passthrough_chunks;
        st.assets = doc.assets;
        st.underlay_png = doc.underlay_png;
        st.mark_mutated();
        st.ensure_synced();
        Ok(true)
    }

    pub fn export_svg(&self, root_node_id: Option<u64>) -> Result<String, FfiEngineError> {
        let mut st = self.state.lock().map_err(|_| lock_error())?;
        st.ensure_synced();
        svg_io::export_scene_svg(&st.scene, root_node_id).map_err(|e| st.record_error(&e))
    }

    pub fn recent_errors(&self) -> Vec<FfiEngineErrorEntry> {
        self.state
            .lock()
            .map(|s| s.error_ring.iter().cloned().collect())
            .unwrap_or_default()
    }
}

fn extract_vector_path(scene: &Scene, node_id: u64) -> Result<VectorPathData, EngineError> {
    let key = scene
        .key_for_id(node_id)
        .ok_or(EngineError::NodeNotFound { node_id })?;
    let warm = scene
        .warm
        .get(key)
        .ok_or(EngineError::NodeNotFound { node_id })?;
    match &warm.kind {
        NodeKind::Path(p) => Ok(p.clone()),
        NodeKind::Shape(worx_core::ShapeKind::Rectangle { .. }) => {
            let b = scene
                .hot
                .get(key)
                .ok_or(EngineError::NodeNotFound { node_id })?
                .bounds;
            Ok(VectorPathData {
                anchors: vec![
                    worx_core::PathAnchor {
                        x: b.x,
                        y: b.y,
                        handle_in: None,
                        handle_out: None,
                        anchor_type: worx_core::AnchorType::Sharp,
                        corner_radius: 0.0,
                    },
                    worx_core::PathAnchor {
                        x: b.right(),
                        y: b.y,
                        handle_in: None,
                        handle_out: None,
                        anchor_type: worx_core::AnchorType::Sharp,
                        corner_radius: 0.0,
                    },
                    worx_core::PathAnchor {
                        x: b.right(),
                        y: b.bottom(),
                        handle_in: None,
                        handle_out: None,
                        anchor_type: worx_core::AnchorType::Sharp,
                        corner_radius: 0.0,
                    },
                    worx_core::PathAnchor {
                        x: b.x,
                        y: b.bottom(),
                        handle_in: None,
                        handle_out: None,
                        anchor_type: worx_core::AnchorType::Sharp,
                        corner_radius: 0.0,
                    },
                ],
                closed: true,
                ..Default::default()
            })
        }
        other => Err(EngineError::InvalidInput {
            message: format!(
                "Node {node_id} ({}) cannot be used in boolean_op",
                other.type_name()
            ),
        }),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ffi_end_to_end_create_css_render_boolean_mcp_save_and_errors() {
        let engine = LinoWorxEngine::new();
        let info = engine.get_engine_info();
        assert_eq!(info.engine_api_version, 1);
        assert_eq!(info.container_version, 1);
        assert_eq!(info.schema_version, 1);

        let artboard = engine
            .create_node(
                "Home".into(),
                r#"{"type":"Artboard","display_scale":1.0,"background_argb":4294967295,"ready_status":"Ready"}"#.into(),
                None,
                FfiRect {
                    x: 0.0,
                    y: 0.0,
                    width: 390.0,
                    height: 844.0,
                },
            )
            .expect("create artboard");

        let rect_a = engine
            .create_node(
                "BoxA".into(),
                r#"{"type":"Shape","shape_type":"Rectangle","corner_radii":[8.0,8.0,8.0,8.0]}"#
                    .into(),
                Some(artboard),
                FfiRect {
                    x: 20.0,
                    y: 20.0,
                    width: 80.0,
                    height: 80.0,
                },
            )
            .expect("create rect_a");
        let rect_b = engine
            .create_node(
                "BoxB".into(),
                r#"{"type":"Shape","shape_type":"Rectangle","corner_radii":[0.0,0.0,0.0,0.0]}"#
                    .into(),
                Some(artboard),
                FfiRect {
                    x: 200.0,
                    y: 200.0,
                    width: 50.0,
                    height: 50.0,
                },
            )
            .expect("create rect_b");

        // Valid CSS applies; broken CSS preserves state.
        let valid_css = engine
            .apply_css_sheet(":root { --accent: #0A84FF; }".into())
            .expect("apply valid css");
        assert!(valid_css.accepted);
        let invalid_css = engine
            .apply_css_sheet(":root { --accent: ".into())
            .expect("apply invalid css");
        assert!(!invalid_css.accepted);
        assert!(!invalid_css.diagnostics.is_empty());

        // Disjoint intersect errors cleanly and logs to ring buffer.
        let err = engine
            .boolean_op(rect_a, rect_b, FfiBooleanOp::Intersect)
            .expect_err("disjoint intersect must fail");
        assert!(
            matches!(err, FfiEngineError::Engine { ref code, .. } if code == "EMPTY_BOOLEAN_RESULT")
        );
        assert!(!engine.recent_errors().is_empty());

        // Render emits BinaryPath DrawCommands.
        let cmds = engine.render_frame(FfiFrameRenderParams {
            viewport: FfiRect {
                x: 0.0,
                y: 0.0,
                width: 400.0,
                height: 900.0,
            },
            zoom: 1.0,
            mode: FfiWorkspaceMode::Layout,
            effect_quality: 2,
            color_space: FfiColorSpace::Srgb,
            isolation_root: None,
            include_annotations: false,
            include_slices: false,
        });
        assert!(cmds
            .iter()
            .any(|c| matches!(c, FfiDrawCommand::FillPath { .. })));

        // MCP conflict returns diff.json; matching rev commits as 1 undo step.
        let rev = engine.current_revision();
        let conflict = engine
            .apply_mcp_batch(rev + 5, "[]".into(), "stale".into())
            .expect("conflict result");
        assert!(!conflict.applied);
        assert!(conflict.conflict_diff_json.is_some());

        let ops = serde_json::json!([
            { "op": "patch_css", "css": ":root { --accent: #FF3B30; }" },
            { "op": "set_fill", "node_id": rect_a, "color_argb": 0xFFFF3B30u32 }
        ])
        .to_string();
        let applied = engine
            .apply_mcp_batch(rev, ops, "OpenCode: red accent".into())
            .expect("mcp apply");
        assert!(applied.applied);
        let undone = engine.undo().expect("undo mcp");
        assert_eq!(undone.as_deref(), Some("OpenCode: red accent"));

        // Save/load .worx round-trip and SVG export.
        let tmp_path = std::env::temp_dir().join("linoworx_ffi_smoke.worx");
        let tmp_str = tmp_path.to_string_lossy().to_string();
        assert!(engine.save_worx(tmp_str.clone()).expect("save"));
        let reloaded = LinoWorxEngine::new();
        assert!(reloaded.load_worx(tmp_str).expect("load"));
        let _ = std::fs::remove_file(&tmp_path);
        let svg = reloaded.export_svg(None).expect("export svg");
        assert!(svg.contains("<svg"));
    }
}
