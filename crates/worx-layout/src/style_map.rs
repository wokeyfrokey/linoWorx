use taffy::prelude::{
    auto, fr, length, percent, AlignItems, AlignSelf, Dimension, Display, FlexDirection, FlexWrap,
    JustifyContent, LengthPercentage, LengthPercentageAuto, Position, Rect as TaffyRect,
    Size as TaffySize, Style, TrackSizingFunction,
};
use worx_core::{
    AlignKind, DisplayMode, Edges, FlexDirectionKind, FlexWrapKind, GridTrack, JustifyContentKind,
    LayoutSpec, NodeId, PositionMode, Rect, SizingRule,
};

/// Context inherited from the parent node while converting `LayoutSpec` to `taffy::Style`.
#[derive(Clone, Copy, Debug)]
pub(crate) struct ParentContext {
    pub(crate) display: DisplayMode,
    pub(crate) flex_direction: FlexDirectionKind,
    pub(crate) width_is_hug: bool,
    pub(crate) height_is_hug: bool,
}

impl ParentContext {
    pub(crate) const ROOT: Self = Self {
        display: DisplayMode::Block,
        flex_direction: FlexDirectionKind::Row,
        width_is_hug: false,
        height_is_hug: false,
    };

    pub(crate) fn from_node(spec: &LayoutSpec, is_fixed_viewport_root: bool) -> Self {
        Self {
            display: spec.display,
            flex_direction: spec.flex_direction,
            width_is_hug: !is_fixed_viewport_root
                && spec.display != DisplayMode::None
                && matches!(spec.width, SizingRule::Hug),
            height_is_hug: !is_fixed_viewport_root
                && spec.display != DisplayMode::None
                && matches!(spec.height, SizingRule::Hug),
        }
    }
}

/// Sanitizes non-negative finite floats (lengths, gaps, padding, flex factors, track sizes).
#[inline]
pub(crate) fn sanitize_non_negative(value: f32) -> f32 {
    if value.is_finite() {
        value.max(0.0)
    } else {
        0.0
    }
}

/// Sanitizes finite floats where negative values are meaningful (margins, insets).
#[inline]
fn sanitize_finite(value: f32) -> f32 {
    if value.is_finite() {
        value
    } else {
        0.0
    }
}

/// Converts a CSS percentage value (`0.0..=100.0`) into Taffy's normalized fraction (`0.0..=1.0`).
#[inline]
fn normalize_percent(value: f32) -> f32 {
    sanitize_non_negative(value) / 100.0
}

fn map_display(display: DisplayMode) -> Display {
    match display {
        DisplayMode::Flex => Display::Flex,
        DisplayMode::Grid => Display::Grid,
        DisplayMode::Block => Display::Block,
        DisplayMode::None => Display::None,
    }
}

fn map_flex_direction(dir: FlexDirectionKind) -> FlexDirection {
    match dir {
        FlexDirectionKind::Row => FlexDirection::Row,
        FlexDirectionKind::Column => FlexDirection::Column,
        FlexDirectionKind::RowReverse => FlexDirection::RowReverse,
        FlexDirectionKind::ColumnReverse => FlexDirection::ColumnReverse,
    }
}

fn map_flex_wrap(wrap: FlexWrapKind) -> FlexWrap {
    match wrap {
        FlexWrapKind::NoWrap => FlexWrap::NoWrap,
        FlexWrapKind::Wrap => FlexWrap::Wrap,
        FlexWrapKind::WrapReverse => FlexWrap::WrapReverse,
    }
}

fn map_justify_content(justify: JustifyContentKind) -> JustifyContent {
    match justify {
        JustifyContentKind::Start => JustifyContent::Start,
        JustifyContentKind::Center => JustifyContent::Center,
        JustifyContentKind::End => JustifyContent::End,
        JustifyContentKind::SpaceBetween => JustifyContent::SpaceBetween,
        JustifyContentKind::SpaceAround => JustifyContent::SpaceAround,
        JustifyContentKind::SpaceEvenly => JustifyContent::SpaceEvenly,
    }
}

fn map_align(align: AlignKind) -> AlignItems {
    match align {
        AlignKind::Stretch => AlignItems::Stretch,
        AlignKind::Start => AlignItems::Start,
        AlignKind::Center => AlignItems::Center,
        AlignKind::End => AlignItems::End,
        AlignKind::Baseline => AlignItems::Baseline,
    }
}

fn map_edges_lp(edges: Edges) -> TaffyRect<LengthPercentage> {
    TaffyRect {
        left: length(sanitize_non_negative(edges.left)),
        right: length(sanitize_non_negative(edges.right)),
        top: length(sanitize_non_negative(edges.top)),
        bottom: length(sanitize_non_negative(edges.bottom)),
    }
}

fn map_edges_lpa(edges: Edges) -> TaffyRect<LengthPercentageAuto> {
    TaffyRect {
        left: length(sanitize_finite(edges.left)),
        right: length(sanitize_finite(edges.right)),
        top: length(sanitize_finite(edges.top)),
        bottom: length(sanitize_finite(edges.bottom)),
    }
}

fn map_opt_length_auto(value: Option<f32>) -> LengthPercentageAuto {
    match value {
        Some(v) if v.is_finite() => length(v),
        _ => auto(),
    }
}

fn map_opt_dimension(value: Option<f32>) -> Dimension {
    match value {
        Some(v) if v.is_finite() => length(v.max(0.0)),
        _ => auto(),
    }
}

fn map_grid_track(track: GridTrack) -> TrackSizingFunction {
    match track {
        GridTrack::Px { value } => length(sanitize_non_negative(value)),
        GridTrack::Fr { value } => fr(sanitize_non_negative(value)),
        GridTrack::Percent { value } => percent(normalize_percent(value)),
        GridTrack::Auto => auto(),
    }
}

fn is_horizontal_main(dir: FlexDirectionKind) -> bool {
    matches!(dir, FlexDirectionKind::Row | FlexDirectionKind::RowReverse)
}

/// Checks whether a child creates a circular Hug <-> Fill dependency along either axis.
pub(crate) fn detect_hug_fill_cycles(
    node_id: NodeId,
    spec: &LayoutSpec,
    parent: ParentContext,
) -> Vec<(&'static str, String)> {
    if spec.position == PositionMode::Absolute || spec.display == DisplayMode::None {
        return Vec::new();
    }

    let mut warnings = Vec::new();
    if parent.width_is_hug && matches!(spec.width, SizingRule::Fill) {
        warnings.push((
            "HUG_FILL_CYCLE",
            format!("Node {node_id} uses Fill width inside a Hug parent on the horizontal axis"),
        ));
    }
    if parent.height_is_hug && matches!(spec.height, SizingRule::Fill) {
        warnings.push((
            "HUG_FILL_CYCLE",
            format!("Node {node_id} uses Fill height inside a Hug parent on the vertical axis"),
        ));
    }
    warnings
}

/// Converts a `LayoutSpec` for a non-root node into a `taffy::Style`.
pub(crate) fn to_taffy_style(spec: &LayoutSpec, parent: ParentContext) -> Style {
    let mut style = Style {
        display: map_display(spec.display),
        position: match spec.position {
            PositionMode::Relative => Position::Relative,
            PositionMode::Absolute => Position::Absolute,
        },
        inset: TaffyRect {
            left: map_opt_length_auto(spec.inset_left),
            right: map_opt_length_auto(spec.inset_right),
            top: map_opt_length_auto(spec.inset_top),
            bottom: map_opt_length_auto(spec.inset_bottom),
        },
        flex_direction: map_flex_direction(spec.flex_direction),
        flex_wrap: map_flex_wrap(spec.flex_wrap),
        justify_content: Some(map_justify_content(spec.justify_content)),
        align_items: Some(map_align(spec.align_items)),
        align_self: spec.align_self.map(map_align),
        min_size: TaffySize {
            width: map_opt_dimension(spec.min_width),
            height: map_opt_dimension(spec.min_height),
        },
        max_size: TaffySize {
            width: map_opt_dimension(spec.max_width),
            height: map_opt_dimension(spec.max_height),
        },
        padding: map_edges_lp(spec.padding),
        margin: map_edges_lpa(spec.margin),
        gap: TaffySize {
            width: length(sanitize_non_negative(spec.gap_col)),
            height: length(sanitize_non_negative(spec.gap_row)),
        },
        flex_grow: sanitize_non_negative(spec.flex_grow),
        flex_shrink: sanitize_non_negative(spec.flex_shrink),
        grid_template_columns: spec
            .grid_columns
            .iter()
            .copied()
            .map(map_grid_track)
            .collect(),
        grid_template_rows: spec.grid_rows.iter().copied().map(map_grid_track).collect(),
        ..Style::DEFAULT
    };

    let in_flex_flow =
        parent.display == DisplayMode::Flex && spec.position == PositionMode::Relative;
    let in_grid_flow =
        parent.display == DisplayMode::Grid && spec.position == PositionMode::Relative;
    let main_horizontal = is_horizontal_main(parent.flex_direction);

    style.size.width = match spec.width {
        SizingRule::Hug => Dimension::Auto,
        SizingRule::Fixed { value } => length(sanitize_non_negative(value)),
        SizingRule::Percent { value } => percent(normalize_percent(value)),
        SizingRule::Fill => {
            if in_flex_flow && main_horizontal {
                style.flex_grow = style.flex_grow.max(1.0);
                style.flex_basis = length(0.0_f32);
                Dimension::Auto
            } else if in_flex_flow && matches!(spec.align_self, None | Some(AlignKind::Stretch)) {
                style.align_self = Some(AlignSelf::Stretch);
                Dimension::Auto
            } else if in_grid_flow {
                style.justify_self = Some(AlignSelf::Stretch);
                Dimension::Auto
            } else {
                percent(1.0_f32)
            }
        }
    };

    style.size.height = match spec.height {
        SizingRule::Hug => Dimension::Auto,
        SizingRule::Fixed { value } => length(sanitize_non_negative(value)),
        SizingRule::Percent { value } => percent(normalize_percent(value)),
        SizingRule::Fill => {
            if in_flex_flow && !main_horizontal {
                style.flex_grow = style.flex_grow.max(1.0);
                style.flex_basis = length(0.0_f32);
                Dimension::Auto
            } else if (in_flex_flow && matches!(spec.align_self, None | Some(AlignKind::Stretch)))
                || in_grid_flow
            {
                style.align_self = Some(AlignSelf::Stretch);
                Dimension::Auto
            } else {
                percent(1.0_f32)
            }
        }
    };

    style
}

/// Converts a root `Artboard` node's `LayoutSpec` into a definite-viewport `taffy::Style`.
pub(crate) fn to_artboard_root_style(spec: &LayoutSpec, bounds: Rect) -> Style {
    let mut style = to_taffy_style(spec, ParentContext::ROOT);
    style.position = Position::Relative;
    style.inset = TaffyRect::auto();
    style.margin = TaffyRect::zero();
    style.size = TaffySize {
        width: length(sanitize_non_negative(bounds.width)),
        height: length(sanitize_non_negative(bounds.height)),
    };
    style
}

/// Converts a subtree root node's `LayoutSpec` for non-mutating breakpoint stress testing.
pub(crate) fn to_breakpoint_root_style(
    spec: &LayoutSpec,
    bounds: Rect,
    test_width: f32,
    is_artboard: bool,
) -> (Style, Option<f32>) {
    let width = sanitize_non_negative(test_width);
    let mut style = to_taffy_style(spec, ParentContext::ROOT);
    style.position = Position::Relative;
    style.inset = TaffyRect::auto();
    style.margin = TaffyRect::zero();
    style.size.width = length(width);
    style.min_size.width = Dimension::Auto;
    style.max_size.width = Dimension::Auto;

    let definite_height = if is_artboard {
        Some(sanitize_non_negative(bounds.height))
    } else {
        match spec.height {
            SizingRule::Fixed { value } => Some(sanitize_non_negative(value)),
            SizingRule::Hug => None,
            SizingRule::Fill | SizingRule::Percent { .. } => {
                let h = sanitize_non_negative(bounds.height);
                if h > 0.0 {
                    Some(h)
                } else {
                    None
                }
            }
        }
    };

    style.size.height = match definite_height {
        Some(h) => length(h),
        None => Dimension::Auto,
    };

    (style, definite_height)
}
