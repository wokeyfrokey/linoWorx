use crate::flags::DirtyFlags;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

slotmap::new_key_type! {
    /// Internal arena key. Never expose across UniFFI; use `NodeId` (`u64`) externally.
    pub struct NodeKey;
}

/// Stable, serializable node identifier exported across FFI and `.worx` snapshots.
pub type NodeId = u64;

#[derive(Clone, Copy, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct Rect {
    pub x: f32,
    pub y: f32,
    pub width: f32,
    pub height: f32,
}

impl Rect {
    pub const ZERO: Self = Self {
        x: 0.0,
        y: 0.0,
        width: 0.0,
        height: 0.0,
    };

    pub const fn new(x: f32, y: f32, width: f32, height: f32) -> Self {
        Self {
            x,
            y,
            width,
            height,
        }
    }

    pub fn right(self) -> f32 {
        self.x + self.width
    }

    pub fn bottom(self) -> f32 {
        self.y + self.height
    }

    pub fn center(self) -> Point2D {
        Point2D {
            x: self.x + self.width * 0.5,
            y: self.y + self.height * 0.5,
        }
    }

    pub fn intersects(self, other: Self) -> bool {
        self.x <= other.right()
            && self.right() >= other.x
            && self.y <= other.bottom()
            && self.bottom() >= other.y
    }

    pub fn contains_point(self, x: f32, y: f32) -> bool {
        x >= self.x && x <= self.right() && y >= self.y && y <= self.bottom()
    }
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct Point2D {
    pub x: f32,
    pub y: f32,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum BlendModeTag {
    #[default]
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

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(tag = "type")]
pub enum LayerEffect {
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

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(tag = "shape_type")]
pub enum ShapeKind {
    Rectangle {
        #[serde(default)]
        corner_radii: [f32; 4],
    },
    Ellipse,
    Polygon {
        sides: u32,
        #[serde(default)]
        corner_radius: f32,
    },
    Star {
        points: u32,
        inner_ratio: f32,
    },
    Arrow {
        head_width: f32,
        head_length: f32,
    },
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum AnchorType {
    #[default]
    Sharp,
    Smooth,
    Smart,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct PathAnchor {
    pub x: f32,
    pub y: f32,
    #[serde(default)]
    pub handle_in: Option<Point2D>,
    #[serde(default)]
    pub handle_out: Option<Point2D>,
    #[serde(default)]
    pub anchor_type: AnchorType,
    #[serde(default)]
    pub corner_radius: f32,
}

/// Variable-width stroke control stop along normalized arc-length parameter `t` in `0.0..=1.0`.
#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
pub struct WidthStop {
    pub t: f64,
    pub left_width: f32,
    pub right_width: f32,
}

impl WidthStop {
    /// Clamps `t` to `0.0..=1.0` and widths to `>= 0.0`, guarding against NaN/infinity.
    pub fn clamped(t: f64, left_width: f32, right_width: f32) -> Self {
        let safe_t = if t.is_finite() {
            t.clamp(0.0, 1.0)
        } else {
            0.0
        };
        let safe_left = if left_width.is_finite() {
            left_width.max(0.0)
        } else {
            0.0
        };
        let safe_right = if right_width.is_finite() {
            right_width.max(0.0)
        } else {
            0.0
        };
        Self {
            t: safe_t,
            left_width: safe_left,
            right_width: safe_right,
        }
    }
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum StrokeCap {
    #[default]
    Butt,
    Round,
    Square,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum StrokeJoin {
    #[default]
    Miter,
    Round,
    Bevel,
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct VectorPathData {
    #[serde(default)]
    pub anchors: Vec<PathAnchor>,
    #[serde(default)]
    pub closed: bool,
    #[serde(default)]
    pub width_stops: Vec<WidthStop>,
    #[serde(default)]
    pub stroke_cap: StrokeCap,
    #[serde(default)]
    pub stroke_join: StrokeJoin,
    #[serde(default = "default_miter_limit")]
    pub miter_limit: f32,
}

fn default_miter_limit() -> f32 {
    4.0
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum TextAlign {
    #[default]
    Left,
    Center,
    Right,
    Justify,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct TextData {
    pub text: String,
    #[serde(default = "default_font_family")]
    pub font_family: String,
    #[serde(default = "default_font_size")]
    pub font_size: f32,
    #[serde(default = "default_font_weight")]
    pub font_weight: u16,
    #[serde(default = "default_line_height")]
    pub line_height: f32,
    #[serde(default)]
    pub letter_spacing: f32,
    #[serde(default)]
    pub align: TextAlign,
    #[serde(default)]
    pub max_width: Option<f32>,
}

fn default_font_family() -> String {
    "sans-serif".to_string()
}

fn default_font_size() -> f32 {
    16.0
}

fn default_font_weight() -> u16 {
    400
}

fn default_line_height() -> f32 {
    1.4
}

impl Default for TextData {
    fn default() -> Self {
        Self {
            text: String::new(),
            font_family: default_font_family(),
            font_size: default_font_size(),
            font_weight: default_font_weight(),
            line_height: default_line_height(),
            letter_spacing: 0.0,
            align: TextAlign::Left,
            max_width: None,
        }
    }
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum AnnotationCategory {
    Spacing,
    Radius,
    Color,
    Typography,
    Alignment,
    Copy,
    Bug,
    #[default]
    General,
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct RedlineNote {
    pub pin_number: u32,
    #[serde(default)]
    pub target_node_id: Option<NodeId>,
    #[serde(default)]
    pub category: AnnotationCategory,
    #[serde(default)]
    pub note: String,
    #[serde(default)]
    pub resolved: bool,
    #[serde(default)]
    pub resolution_summary: Option<String>,
    /// Freehand redline samples `(x, y, pressure)`.
    #[serde(default)]
    pub stroke_points: Vec<(f32, f32, f32)>,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum SliceFormat {
    #[default]
    Svg,
    Png,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct SliceData {
    #[serde(default)]
    pub format: SliceFormat,
    #[serde(default = "default_one")]
    pub scale: f32,
    #[serde(default)]
    pub export_name: String,
    #[serde(default)]
    pub target_node_id: Option<NodeId>,
}

fn default_one() -> f32 {
    1.0
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum ReadyStatus {
    #[default]
    Draft,
    Ready,
    Changed,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(tag = "type")]
pub enum NodeKind {
    Page,
    Section {
        #[serde(default)]
        ready_status: ReadyStatus,
    },
    Artboard {
        #[serde(default = "default_one")]
        display_scale: f32,
        #[serde(default = "default_white_argb")]
        background_argb: u32,
        #[serde(default)]
        ready_status: ReadyStatus,
    },
    Frame {
        #[serde(default)]
        is_slot: bool,
    },
    Shape(ShapeKind),
    Path(VectorPathData),
    Text(TextData),
    Annotation(RedlineNote),
    Slice(SliceData),
}

fn default_white_argb() -> u32 {
    0xFFFF_FFFF
}

impl NodeKind {
    pub fn type_name(&self) -> &'static str {
        match self {
            Self::Page => "Page",
            Self::Section { .. } => "Section",
            Self::Artboard { .. } => "Artboard",
            Self::Frame { .. } => "Frame",
            Self::Shape(_) => "Shape",
            Self::Path(_) => "Path",
            Self::Text(_) => "Text",
            Self::Annotation(_) => "Annotation",
            Self::Slice(_) => "Slice",
        }
    }
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum DisplayMode {
    #[default]
    Flex,
    Grid,
    Block,
    None,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum FlexDirectionKind {
    #[default]
    Row,
    Column,
    RowReverse,
    ColumnReverse,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum FlexWrapKind {
    #[default]
    NoWrap,
    Wrap,
    WrapReverse,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum JustifyContentKind {
    #[default]
    Start,
    Center,
    End,
    SpaceBetween,
    SpaceAround,
    SpaceEvenly,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum AlignKind {
    #[default]
    Stretch,
    Start,
    Center,
    End,
    Baseline,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(tag = "mode")]
pub enum SizingRule {
    #[default]
    Hug,
    Fill,
    Fixed {
        value: f32,
    },
    Percent {
        value: f32,
    },
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum PositionMode {
    #[default]
    Relative,
    Absolute,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct Edges {
    pub top: f32,
    pub right: f32,
    pub bottom: f32,
    pub left: f32,
}

impl Edges {
    pub const ZERO: Self = Self {
        top: 0.0,
        right: 0.0,
        bottom: 0.0,
        left: 0.0,
    };

    pub const fn all(v: f32) -> Self {
        Self {
            top: v,
            right: v,
            bottom: v,
            left: v,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
#[serde(tag = "unit")]
pub enum GridTrack {
    Px { value: f32 },
    Fr { value: f32 },
    Percent { value: f32 },
    Auto,
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct LayoutSpec {
    #[serde(default)]
    pub display: DisplayMode,
    #[serde(default)]
    pub flex_direction: FlexDirectionKind,
    #[serde(default)]
    pub flex_wrap: FlexWrapKind,
    #[serde(default)]
    pub justify_content: JustifyContentKind,
    #[serde(default)]
    pub align_items: AlignKind,
    #[serde(default)]
    pub align_self: Option<AlignKind>,
    #[serde(default)]
    pub width: SizingRule,
    #[serde(default)]
    pub height: SizingRule,
    #[serde(default)]
    pub min_width: Option<f32>,
    #[serde(default)]
    pub max_width: Option<f32>,
    #[serde(default)]
    pub min_height: Option<f32>,
    #[serde(default)]
    pub max_height: Option<f32>,
    #[serde(default)]
    pub padding: Edges,
    #[serde(default)]
    pub margin: Edges,
    #[serde(default)]
    pub gap_row: f32,
    #[serde(default)]
    pub gap_col: f32,
    #[serde(default)]
    pub position: PositionMode,
    #[serde(default)]
    pub inset_top: Option<f32>,
    #[serde(default)]
    pub inset_right: Option<f32>,
    #[serde(default)]
    pub inset_bottom: Option<f32>,
    #[serde(default)]
    pub inset_left: Option<f32>,
    #[serde(default)]
    pub flex_grow: f32,
    #[serde(default)]
    pub flex_shrink: f32,
    #[serde(default)]
    pub grid_columns: Vec<GridTrack>,
    #[serde(default)]
    pub grid_rows: Vec<GridTrack>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct ResolvedStyle {
    #[serde(default)]
    pub fill_argb: Option<u32>,
    #[serde(default)]
    pub stroke_argb: Option<u32>,
    #[serde(default)]
    pub stroke_width: f32,
    #[serde(default = "default_one")]
    pub opacity: f32,
    #[serde(default)]
    pub corner_radii: [f32; 4],
    #[serde(default)]
    pub effects: Vec<LayerEffect>,
    #[serde(default)]
    pub font_family: Option<String>,
    #[serde(default)]
    pub font_size: Option<f32>,
    #[serde(default)]
    pub font_weight: Option<u16>,
    #[serde(default)]
    pub color_argb: Option<u32>,
    #[serde(default)]
    pub line_height: Option<f32>,
    /// Property name -> bound `--token` name (for inspector badges and blast radius).
    #[serde(default)]
    pub token_bindings: BTreeMap<String, String>,
    /// Property names explicitly overridden inline relative to the node's CSS class.
    #[serde(default)]
    pub inline_overrides: Vec<String>,
    /// Valid CSS properties preserved for OpenCode export that are not previewed on canvas.
    #[serde(default)]
    pub unpreviewed_properties: BTreeMap<String, String>,
}

impl Default for ResolvedStyle {
    fn default() -> Self {
        Self {
            fill_argb: None,
            stroke_argb: None,
            stroke_width: 0.0,
            opacity: 1.0,
            corner_radii: [0.0; 4],
            effects: Vec::new(),
            font_family: None,
            font_size: None,
            font_weight: None,
            color_argb: None,
            line_height: None,
            token_bindings: BTreeMap::new(),
            inline_overrides: Vec::new(),
            unpreviewed_properties: BTreeMap::new(),
        }
    }
}

/// Hot scene-graph storage read on every render frame and spatial traversal.
#[derive(Clone, Debug, PartialEq)]
pub struct HotNode {
    pub parent: Option<NodeKey>,
    /// Back-to-front ordering (last child paints on top).
    pub children: Vec<NodeKey>,
    pub bounds: Rect,
    pub visible: bool,
    pub locked: bool,
    pub clip_children: bool,
    pub is_mask: bool,
    pub isolated: bool,
    pub dirty: DirtyFlags,
    pub geom_rev: u64,
    pub opacity: f32,
    pub blend_mode: BlendModeTag,
}

impl Default for HotNode {
    fn default() -> Self {
        Self {
            parent: None,
            children: Vec::new(),
            bounds: Rect::ZERO,
            visible: true,
            locked: false,
            clip_children: false,
            is_mask: false,
            isolated: false,
            dirty: DirtyFlags::ALL,
            geom_rev: 1,
            opacity: 1.0,
            blend_mode: BlendModeTag::Normal,
        }
    }
}

/// Warm scene-graph storage accessed during layout, style cascade, and geometry edits.
#[derive(Clone, Debug, PartialEq)]
pub struct WarmNode {
    pub kind: NodeKind,
    pub layout: LayoutSpec,
    pub resolved_style: ResolvedStyle,
    pub inline_style: BTreeMap<String, String>,
    pub css_class: Option<String>,
}

/// Cold metadata rarely touched during frame rendering.
#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct ColdNode {
    pub name: String,
    #[serde(default = "default_true")]
    pub expanded: bool,
    #[serde(default)]
    #[serde(flatten)]
    pub extra: BTreeMap<String, serde_json::Value>,
}

fn default_true() -> bool {
    true
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum FlowConnectorStyle {
    #[default]
    HappyPath,
    Warning,
    Error,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct FlowConnector {
    pub id: u64,
    pub from_node_id: NodeId,
    pub to_node_id: NodeId,
    #[serde(default)]
    pub label: String,
    #[serde(default)]
    pub style: FlowConnectorStyle,
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct StoryboardCaption {
    pub node_id: NodeId,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub route: String,
    #[serde(default)]
    pub user_intent: String,
    #[serde(default)]
    pub required_states: Vec<String>,
    #[serde(default)]
    pub notes: String,
    #[serde(default)]
    #[serde(flatten)]
    pub extra: BTreeMap<String, serde_json::Value>,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum GuideOrientation {
    #[default]
    Horizontal,
    Vertical,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct CanvasGuide {
    pub id: u64,
    pub orientation: GuideOrientation,
    pub position: f32,
    #[serde(default)]
    pub artboard_id: Option<NodeId>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct SerializedNode {
    pub id: NodeId,
    #[serde(default)]
    pub parent_id: Option<NodeId>,
    #[serde(default)]
    pub children_ids: Vec<NodeId>,
    pub name: String,
    #[serde(default = "default_true")]
    pub expanded: bool,
    pub bounds: Rect,
    #[serde(default = "default_true")]
    pub visible: bool,
    #[serde(default)]
    pub locked: bool,
    #[serde(default)]
    pub clip_children: bool,
    #[serde(default)]
    pub is_mask: bool,
    #[serde(default)]
    pub isolated: bool,
    #[serde(default = "default_one")]
    pub opacity: f32,
    #[serde(default)]
    pub blend_mode: BlendModeTag,
    pub kind: NodeKind,
    #[serde(default)]
    pub layout: LayoutSpec,
    #[serde(default)]
    pub resolved_style: ResolvedStyle,
    #[serde(default)]
    pub inline_style: BTreeMap<String, String>,
    #[serde(default)]
    pub css_class: Option<String>,
    #[serde(default)]
    #[serde(flatten)]
    pub extra: BTreeMap<String, serde_json::Value>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct SceneSnapshot {
    pub schema_version: u32,
    pub min_supported_version: u32,
    #[serde(default)]
    pub revision: u64,
    #[serde(default)]
    pub css_sheet: String,
    #[serde(default)]
    pub roots: Vec<NodeId>,
    #[serde(default)]
    pub nodes: Vec<SerializedNode>,
    #[serde(default)]
    pub flow_connectors: Vec<FlowConnector>,
    #[serde(default)]
    pub captions: Vec<StoryboardCaption>,
    #[serde(default)]
    pub guides: Vec<CanvasGuide>,
    #[serde(default)]
    #[serde(flatten)]
    pub extra: BTreeMap<String, serde_json::Value>,
}
