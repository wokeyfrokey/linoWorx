use serde::Serialize;
use serde_json::{Map, Number, Value};
use std::collections::BTreeMap;
use worx_core::{
    CanvasGuide, Edges, EngineError, EngineResult, GridTrack, LayerEffect, LayoutSpec, NodeKind,
    PathAnchor, Point2D, Rect, RedlineNote, ResolvedStyle, SceneSnapshot, SerializedNode,
    ShapeKind, SizingRule, SliceData, StoryboardCaption, TextData, VectorPathData, WidthStop,
};

/// Normalizes an `f32` to 2 decimal places, mapping `-0.0`, `NaN`, and infinities to `0.0`.
pub fn round2(value: f32) -> f32 {
    if !value.is_finite() {
        return 0.0;
    }
    let scaled = value * 100.0;
    let result = if scaled.is_finite() {
        scaled.round() / 100.0
    } else {
        value
    };
    if result == 0.0 {
        0.0
    } else {
        result
    }
}

/// Normalizes an `f64` to 2 decimal places, mapping `-0.0`, `NaN`, and infinities to `0.0`.
pub fn round2_f64(value: f64) -> f64 {
    if !value.is_finite() {
        return 0.0;
    }
    let result = (value * 100.0).round() / 100.0;
    if result == 0.0 || !result.is_finite() {
        0.0
    } else {
        result
    }
}

/// Serializes any value into deterministic pretty-printed JSON with sorted keys and 2-decimal floats.
pub fn to_canonical_json<T: Serialize>(value: &T) -> EngineResult<String> {
    let raw = serde_json::to_value(value).map_err(|e| EngineError::Internal {
        message: format!("Failed to convert value to JSON: {e}"),
    })?;
    let canonical = canonicalize_json_value(raw);
    serde_json::to_string_pretty(&canonical).map_err(|e| EngineError::Internal {
        message: format!("Failed to serialize canonical JSON: {e}"),
    })
}

/// Converts a value into a canonicalized `serde_json::Value` with sorted keys and 2-decimal floats.
pub fn to_canonical_value<T: Serialize>(value: &T) -> EngineResult<Value> {
    let raw = serde_json::to_value(value).map_err(|e| EngineError::Internal {
        message: format!("Failed to convert value to JSON: {e}"),
    })?;
    Ok(canonicalize_json_value(raw))
}

/// Recursively sorts object keys lexicographically and rounds floating-point numbers to 2 decimals.
pub fn canonicalize_json_value(value: Value) -> Value {
    match value {
        Value::Object(map) => {
            let mut sorted = BTreeMap::new();
            for (k, v) in map {
                sorted.insert(k, canonicalize_json_value(v));
            }
            let mut out = Map::new();
            for (k, v) in sorted {
                out.insert(k, v);
            }
            Value::Object(out)
        }
        Value::Array(items) => {
            Value::Array(items.into_iter().map(canonicalize_json_value).collect())
        }
        Value::Number(num) => {
            if num.is_i64() || num.is_u64() {
                Value::Number(num)
            } else if let Some(f) = num.as_f64() {
                let rounded = round2_f64(f);
                Value::Number(Number::from_f64(rounded).unwrap_or_else(|| Number::from(0)))
            } else {
                Value::Number(Number::from(0))
            }
        }
        other => other,
    }
}

/// Returns a deterministic clone of `snapshot` with sorted collections and 2-decimal floats.
pub fn normalize_snapshot(snapshot: &SceneSnapshot) -> SceneSnapshot {
    let mut nodes: Vec<SerializedNode> = snapshot.nodes.iter().map(normalize_node).collect();
    nodes.sort_by_key(|n| n.id);

    let mut flow_connectors = snapshot.flow_connectors.clone();
    flow_connectors.sort_by_key(|c| c.id);

    let mut captions: Vec<StoryboardCaption> =
        snapshot.captions.iter().map(normalize_caption).collect();
    captions.sort_by_key(|c| c.node_id);

    let mut guides: Vec<CanvasGuide> = snapshot.guides.iter().map(normalize_guide).collect();
    guides.sort_by_key(|g| g.id);

    SceneSnapshot {
        schema_version: snapshot.schema_version,
        min_supported_version: snapshot.min_supported_version,
        revision: snapshot.revision,
        css_sheet: snapshot.css_sheet.clone(),
        roots: snapshot.roots.clone(),
        nodes,
        flow_connectors,
        captions,
        guides,
        extra: normalize_extra(&snapshot.extra),
    }
}

fn normalize_extra(extra: &BTreeMap<String, Value>) -> BTreeMap<String, Value> {
    extra
        .iter()
        .map(|(k, v)| (k.clone(), canonicalize_json_value(v.clone())))
        .collect()
}

fn normalize_caption(caption: &StoryboardCaption) -> StoryboardCaption {
    let mut out = caption.clone();
    out.extra = normalize_extra(&caption.extra);
    out
}

fn normalize_guide(guide: &CanvasGuide) -> CanvasGuide {
    CanvasGuide {
        id: guide.id,
        orientation: guide.orientation,
        position: round2(guide.position),
        artboard_id: guide.artboard_id,
    }
}

fn normalize_node(node: &SerializedNode) -> SerializedNode {
    SerializedNode {
        id: node.id,
        parent_id: node.parent_id,
        children_ids: node.children_ids.clone(),
        name: node.name.clone(),
        expanded: node.expanded,
        bounds: normalize_rect(node.bounds),
        visible: node.visible,
        locked: node.locked,
        clip_children: node.clip_children,
        is_mask: node.is_mask,
        isolated: node.isolated,
        opacity: round2(node.opacity),
        blend_mode: node.blend_mode,
        kind: normalize_kind(&node.kind),
        layout: normalize_layout(&node.layout),
        resolved_style: normalize_style(&node.resolved_style),
        inline_style: node.inline_style.clone(),
        css_class: node.css_class.clone(),
        extra: normalize_extra(&node.extra),
    }
}

fn normalize_rect(r: Rect) -> Rect {
    Rect {
        x: round2(r.x),
        y: round2(r.y),
        width: round2(r.width),
        height: round2(r.height),
    }
}

fn normalize_point(p: Point2D) -> Point2D {
    Point2D {
        x: round2(p.x),
        y: round2(p.y),
    }
}

fn normalize_edges(e: Edges) -> Edges {
    Edges {
        top: round2(e.top),
        right: round2(e.right),
        bottom: round2(e.bottom),
        left: round2(e.left),
    }
}

fn normalize_effect(effect: &LayerEffect) -> LayerEffect {
    match *effect {
        LayerEffect::DropShadow {
            dx,
            dy,
            blur,
            spread,
            color_argb,
        } => LayerEffect::DropShadow {
            dx: round2(dx),
            dy: round2(dy),
            blur: round2(blur),
            spread: round2(spread),
            color_argb,
        },
        LayerEffect::InnerShadow {
            dx,
            dy,
            blur,
            spread,
            color_argb,
        } => LayerEffect::InnerShadow {
            dx: round2(dx),
            dy: round2(dy),
            blur: round2(blur),
            spread: round2(spread),
            color_argb,
        },
        LayerEffect::GaussianBlur { radius } => LayerEffect::GaussianBlur {
            radius: round2(radius),
        },
    }
}

fn normalize_kind(kind: &NodeKind) -> NodeKind {
    match kind {
        NodeKind::Page => NodeKind::Page,
        NodeKind::Section { ready_status } => NodeKind::Section {
            ready_status: *ready_status,
        },
        NodeKind::Artboard {
            display_scale,
            background_argb,
            ready_status,
        } => NodeKind::Artboard {
            display_scale: round2(*display_scale),
            background_argb: *background_argb,
            ready_status: *ready_status,
        },
        NodeKind::Frame { is_slot } => NodeKind::Frame { is_slot: *is_slot },
        NodeKind::Shape(shape) => NodeKind::Shape(normalize_shape(shape)),
        NodeKind::Path(path) => NodeKind::Path(normalize_path(path)),
        NodeKind::Text(text) => NodeKind::Text(normalize_text(text)),
        NodeKind::Annotation(note) => NodeKind::Annotation(normalize_note(note)),
        NodeKind::Slice(slice) => NodeKind::Slice(SliceData {
            format: slice.format,
            scale: round2(slice.scale),
            export_name: slice.export_name.clone(),
            target_node_id: slice.target_node_id,
        }),
    }
}

fn normalize_shape(shape: &ShapeKind) -> ShapeKind {
    match *shape {
        ShapeKind::Rectangle { corner_radii } => ShapeKind::Rectangle {
            corner_radii: corner_radii.map(round2),
        },
        ShapeKind::Ellipse => ShapeKind::Ellipse,
        ShapeKind::Polygon {
            sides,
            corner_radius,
        } => ShapeKind::Polygon {
            sides,
            corner_radius: round2(corner_radius),
        },
        ShapeKind::Star {
            points,
            inner_ratio,
        } => ShapeKind::Star {
            points,
            inner_ratio: round2(inner_ratio),
        },
        ShapeKind::Arrow {
            head_width,
            head_length,
        } => ShapeKind::Arrow {
            head_width: round2(head_width),
            head_length: round2(head_length),
        },
    }
}

fn normalize_path(path: &VectorPathData) -> VectorPathData {
    VectorPathData {
        anchors: path
            .anchors
            .iter()
            .map(|a| PathAnchor {
                x: round2(a.x),
                y: round2(a.y),
                handle_in: a.handle_in.map(normalize_point),
                handle_out: a.handle_out.map(normalize_point),
                anchor_type: a.anchor_type,
                corner_radius: round2(a.corner_radius),
            })
            .collect(),
        closed: path.closed,
        width_stops: path
            .width_stops
            .iter()
            .map(|w| WidthStop {
                t: round2_f64(w.t),
                left_width: round2(w.left_width),
                right_width: round2(w.right_width),
            })
            .collect(),
        stroke_cap: path.stroke_cap,
        stroke_join: path.stroke_join,
        miter_limit: round2(path.miter_limit),
    }
}

fn normalize_text(text: &TextData) -> TextData {
    TextData {
        text: text.text.clone(),
        font_family: text.font_family.clone(),
        font_size: round2(text.font_size),
        font_weight: text.font_weight,
        line_height: round2(text.line_height),
        letter_spacing: round2(text.letter_spacing),
        align: text.align,
        max_width: text.max_width.map(round2),
    }
}

fn normalize_note(note: &RedlineNote) -> RedlineNote {
    RedlineNote {
        pin_number: note.pin_number,
        target_node_id: note.target_node_id,
        category: note.category,
        note: note.note.clone(),
        resolved: note.resolved,
        resolution_summary: note.resolution_summary.clone(),
        stroke_points: note
            .stroke_points
            .iter()
            .map(|&(x, y, p)| (round2(x), round2(y), round2(p)))
            .collect(),
    }
}

fn normalize_sizing(rule: SizingRule) -> SizingRule {
    match rule {
        SizingRule::Hug => SizingRule::Hug,
        SizingRule::Fill => SizingRule::Fill,
        SizingRule::Fixed { value } => SizingRule::Fixed {
            value: round2(value),
        },
        SizingRule::Percent { value } => SizingRule::Percent {
            value: round2(value),
        },
    }
}

fn normalize_track(track: GridTrack) -> GridTrack {
    match track {
        GridTrack::Px { value } => GridTrack::Px {
            value: round2(value),
        },
        GridTrack::Fr { value } => GridTrack::Fr {
            value: round2(value),
        },
        GridTrack::Percent { value } => GridTrack::Percent {
            value: round2(value),
        },
        GridTrack::Auto => GridTrack::Auto,
    }
}

fn normalize_layout(layout: &LayoutSpec) -> LayoutSpec {
    LayoutSpec {
        display: layout.display,
        flex_direction: layout.flex_direction,
        flex_wrap: layout.flex_wrap,
        justify_content: layout.justify_content,
        align_items: layout.align_items,
        align_self: layout.align_self,
        width: normalize_sizing(layout.width),
        height: normalize_sizing(layout.height),
        min_width: layout.min_width.map(round2),
        max_width: layout.max_width.map(round2),
        min_height: layout.min_height.map(round2),
        max_height: layout.max_height.map(round2),
        padding: normalize_edges(layout.padding),
        margin: normalize_edges(layout.margin),
        gap_row: round2(layout.gap_row),
        gap_col: round2(layout.gap_col),
        position: layout.position,
        inset_top: layout.inset_top.map(round2),
        inset_right: layout.inset_right.map(round2),
        inset_bottom: layout.inset_bottom.map(round2),
        inset_left: layout.inset_left.map(round2),
        flex_grow: round2(layout.flex_grow),
        flex_shrink: round2(layout.flex_shrink),
        grid_columns: layout
            .grid_columns
            .iter()
            .copied()
            .map(normalize_track)
            .collect(),
        grid_rows: layout
            .grid_rows
            .iter()
            .copied()
            .map(normalize_track)
            .collect(),
    }
}

fn normalize_style(style: &ResolvedStyle) -> ResolvedStyle {
    ResolvedStyle {
        fill_argb: style.fill_argb,
        stroke_argb: style.stroke_argb,
        stroke_width: round2(style.stroke_width),
        opacity: round2(style.opacity),
        corner_radii: style.corner_radii.map(round2),
        effects: style.effects.iter().map(normalize_effect).collect(),
        font_family: style.font_family.clone(),
        font_size: style.font_size.map(round2),
        font_weight: style.font_weight,
        color_argb: style.color_argb,
        line_height: style.line_height.map(round2),
        token_bindings: style.token_bindings.clone(),
        inline_overrides: style.inline_overrides.clone(),
        unpreviewed_properties: style.unpreviewed_properties.clone(),
    }
}
