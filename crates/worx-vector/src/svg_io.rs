use std::collections::BTreeMap;
use std::fmt::Write;

use kurbo::{BezPath, PathEl, Point};
use worx_core::{
    AnchorType, EngineError, EngineResult, NodeId, NodeKey, NodeKind, PathAnchor, Point2D, Rect,
    Scene, StrokeCap, StrokeJoin, VectorPathData,
};

use crate::geometry::{
    expand_stroke, shape_to_bezpath, vector_path_to_bezpath, SUBPATH_BREAK_MARKER,
};

/// Imports an SVG string into `scene` under `parent_id` via `usvg`.
///
/// Returns the IDs of top-level nodes created directly under `parent_id`.
/// Malformed SVGs fail cleanly with `EngineError::SvgError`.
pub fn import_svg_to_scene(
    svg_text: &str,
    scene: &mut Scene,
    parent_id: Option<NodeId>,
    timestamp_ms: u64,
) -> EngineResult<Vec<NodeId>> {
    if svg_text.trim().is_empty() {
        return Err(EngineError::SvgError {
            message: "SVG input is empty".to_string(),
        });
    }
    let opt = usvg::Options::default();
    let tree = usvg::Tree::from_str(svg_text, &opt).map_err(|e| EngineError::SvgError {
        message: e.to_string(),
    })?;

    let mut created_top_level = Vec::new();
    import_group_children(
        tree.root().children(),
        1.0,
        scene,
        parent_id,
        timestamp_ms,
        &mut created_top_level,
    )?;
    Ok(created_top_level)
}

fn import_group_children(
    children: &[usvg::Node],
    parent_opacity: f32,
    scene: &mut Scene,
    parent_id: Option<NodeId>,
    timestamp_ms: u64,
    out_ids: &mut Vec<NodeId>,
) -> EngineResult<()> {
    for (idx, node) in children.iter().enumerate() {
        match node {
            usvg::Node::Group(group) => {
                if group.children().is_empty() {
                    continue;
                }
                let group_opacity = (parent_opacity * group.opacity().get()).clamp(0.0, 1.0);
                let bounds = usvg_rect_to_rect(group.abs_bounding_box());
                let name = if group.id().is_empty() {
                    format!("group_{}", idx + 1)
                } else {
                    group.id().to_string()
                };
                let gid = scene.create_node(
                    name,
                    NodeKind::Frame { is_slot: false },
                    parent_id,
                    bounds,
                    timestamp_ms,
                )?;
                if let Some(key) = scene.key_for_id(gid) {
                    if let Some(hot) = scene.hot.get_mut(key) {
                        hot.opacity = group_opacity;
                    }
                    if let Some(warm) = scene.warm.get_mut(key) {
                        warm.resolved_style.opacity = group_opacity;
                    }
                }
                let mut child_ids = Vec::new();
                import_group_children(
                    group.children(),
                    group_opacity,
                    scene,
                    Some(gid),
                    timestamp_ms,
                    &mut child_ids,
                )?;
                out_ids.push(gid);
            }
            usvg::Node::Path(path) => {
                let id =
                    import_path_node(path, idx, parent_opacity, scene, parent_id, timestamp_ms)?;
                out_ids.push(id);
            }
            usvg::Node::Text(text) => {
                let flattened = text.flattened();
                if flattened.children().is_empty() {
                    continue;
                }
                let text_opacity = (parent_opacity * flattened.opacity().get()).clamp(0.0, 1.0);
                let bounds = usvg_rect_to_rect(text.abs_bounding_box());
                let name = if text.id().is_empty() {
                    format!("text_{}", idx + 1)
                } else {
                    text.id().to_string()
                };
                let gid = scene.create_node(
                    name,
                    NodeKind::Frame { is_slot: false },
                    parent_id,
                    bounds,
                    timestamp_ms,
                )?;
                let mut child_ids = Vec::new();
                import_group_children(
                    flattened.children(),
                    text_opacity,
                    scene,
                    Some(gid),
                    timestamp_ms,
                    &mut child_ids,
                )?;
                out_ids.push(gid);
            }
            usvg::Node::Image(_) => {
                // Raster images are ignored inside pure vector scene import.
            }
        }
    }
    Ok(())
}

fn import_path_node(
    path: &usvg::Path,
    idx: usize,
    parent_opacity: f32,
    scene: &mut Scene,
    parent_id: Option<NodeId>,
    timestamp_ms: u64,
) -> EngineResult<NodeId> {
    let tf = path.abs_transform();
    let (anchors, closed) = convert_tiny_skia_path(path.data(), tf);

    let mut path_data = VectorPathData {
        anchors,
        closed,
        width_stops: Vec::new(),
        stroke_cap: StrokeCap::Butt,
        stroke_join: StrokeJoin::Miter,
        miter_limit: 4.0,
    };

    let mut fill_argb: Option<u32> = None;
    if let Some(fill) = path.fill() {
        fill_argb = paint_to_argb(fill.paint(), fill.opacity().get() * parent_opacity);
    }

    let mut stroke_argb: Option<u32> = None;
    let mut stroke_width: f32 = 0.0;
    if let Some(stroke) = path.stroke() {
        stroke_argb = paint_to_argb(stroke.paint(), stroke.opacity().get() * parent_opacity);
        let avg_scale =
            ((tf.sx * tf.sx + tf.ky * tf.ky).sqrt() + (tf.kx * tf.kx + tf.sy * tf.sy).sqrt()) * 0.5;
        let scale = if avg_scale.is_finite() && avg_scale > 1e-4 {
            avg_scale
        } else {
            1.0
        };
        stroke_width = stroke.width().get() * scale;
        path_data.stroke_cap = match stroke.linecap() {
            usvg::LineCap::Butt => StrokeCap::Butt,
            usvg::LineCap::Round => StrokeCap::Round,
            usvg::LineCap::Square => StrokeCap::Square,
        };
        path_data.stroke_join = match stroke.linejoin() {
            usvg::LineJoin::Miter | usvg::LineJoin::MiterClip => StrokeJoin::Miter,
            usvg::LineJoin::Round => StrokeJoin::Round,
            usvg::LineJoin::Bevel => StrokeJoin::Bevel,
        };
        path_data.miter_limit = stroke.miterlimit().get();
    }

    let bp = vector_path_to_bezpath(&path_data);
    let bounds = bezpath_bounds(&bp).unwrap_or_else(|| usvg_rect_to_rect(path.abs_bounding_box()));
    let name = if path.id().is_empty() {
        format!("path_{}", idx + 1)
    } else {
        path.id().to_string()
    };

    let id = scene.create_node(
        name,
        NodeKind::Path(path_data),
        parent_id,
        bounds,
        timestamp_ms,
    )?;
    if let Some(key) = scene.key_for_id(id) {
        if let Some(hot) = scene.hot.get_mut(key) {
            hot.visible = path.is_visible();
            hot.opacity = parent_opacity;
        }
        if let Some(warm) = scene.warm.get_mut(key) {
            warm.resolved_style.fill_argb = fill_argb;
            warm.resolved_style.stroke_argb = stroke_argb;
            warm.resolved_style.stroke_width = stroke_width;
            warm.resolved_style.opacity = parent_opacity;
        }
    }
    Ok(id)
}

fn convert_tiny_skia_path(
    data: &usvg::tiny_skia_path::Path,
    tf: usvg::Transform,
) -> (Vec<PathAnchor>, bool) {
    let map_pt = |mut p: usvg::tiny_skia_path::Point| -> Point {
        tf.map_point(&mut p);
        Point::new(p.x as f64, p.y as f64)
    };

    let mut anchors: Vec<PathAnchor> = Vec::new();
    let mut closed = false;
    let mut subpath_idx = 0usize;
    let mut subpath_start: Option<usize> = None;

    for seg in data.segments() {
        match seg {
            usvg::tiny_skia_path::PathSegment::MoveTo(p) => {
                if let Some(start) = subpath_start.take() {
                    collapse_closing(&mut anchors, start);
                }
                let pt = map_pt(p);
                let marker = if subpath_idx == 0 {
                    0.0
                } else {
                    SUBPATH_BREAK_MARKER
                };
                subpath_start = Some(anchors.len());
                subpath_idx += 1;
                anchors.push(PathAnchor {
                    x: pt.x as f32,
                    y: pt.y as f32,
                    handle_in: None,
                    handle_out: None,
                    anchor_type: AnchorType::Sharp,
                    corner_radius: marker,
                });
            }
            usvg::tiny_skia_path::PathSegment::LineTo(p) => {
                let pt = map_pt(p);
                anchors.push(PathAnchor {
                    x: pt.x as f32,
                    y: pt.y as f32,
                    handle_in: None,
                    handle_out: None,
                    anchor_type: AnchorType::Sharp,
                    corner_radius: 0.0,
                });
            }
            usvg::tiny_skia_path::PathSegment::QuadTo(c, p) => {
                let cp = map_pt(c);
                let pt = map_pt(p);
                if let Some(prev) = anchors.last_mut() {
                    let p0 = Point::new(prev.x as f64, prev.y as f64);
                    let c1 = p0 + (cp - p0) * (2.0 / 3.0);
                    let c2 = pt + (cp - pt) * (2.0 / 3.0);
                    prev.handle_out = Some(Point2D {
                        x: c1.x as f32,
                        y: c1.y as f32,
                    });
                    anchors.push(PathAnchor {
                        x: pt.x as f32,
                        y: pt.y as f32,
                        handle_in: Some(Point2D {
                            x: c2.x as f32,
                            y: c2.y as f32,
                        }),
                        handle_out: None,
                        anchor_type: AnchorType::Smooth,
                        corner_radius: 0.0,
                    });
                }
            }
            usvg::tiny_skia_path::PathSegment::CubicTo(c1, c2, p) => {
                let p1 = map_pt(c1);
                let p2 = map_pt(c2);
                let pt = map_pt(p);
                if let Some(prev) = anchors.last_mut() {
                    prev.handle_out = Some(Point2D {
                        x: p1.x as f32,
                        y: p1.y as f32,
                    });
                }
                anchors.push(PathAnchor {
                    x: pt.x as f32,
                    y: pt.y as f32,
                    handle_in: Some(Point2D {
                        x: p2.x as f32,
                        y: p2.y as f32,
                    }),
                    handle_out: None,
                    anchor_type: AnchorType::Smooth,
                    corner_radius: 0.0,
                });
            }
            usvg::tiny_skia_path::PathSegment::Close => {
                closed = true;
                if let Some(start) = subpath_start.take() {
                    collapse_closing(&mut anchors, start);
                }
            }
        }
    }

    (anchors, closed)
}

fn collapse_closing(anchors: &mut Vec<PathAnchor>, start: usize) {
    if anchors.len() <= start + 1 {
        return;
    }
    let last_idx = anchors.len() - 1;
    let dx = anchors[last_idx].x - anchors[start].x;
    let dy = anchors[last_idx].y - anchors[start].y;
    if dx * dx + dy * dy <= 1e-6 {
        if let Some(last) = anchors.pop() {
            if anchors[start].handle_in.is_none() {
                anchors[start].handle_in = last.handle_in;
            }
        }
    }
}

fn paint_to_argb(paint: &usvg::Paint, opacity: f32) -> Option<u32> {
    let alpha = (opacity.clamp(0.0, 1.0) * 255.0).round() as u32;
    match paint {
        usvg::Paint::Color(c) => {
            Some((alpha << 24) | ((c.red as u32) << 16) | ((c.green as u32) << 8) | (c.blue as u32))
        }
        usvg::Paint::LinearGradient(lg) => lg.stops().first().map(|s| {
            let c = s.color();
            let a = (s.opacity().get() * opacity.clamp(0.0, 1.0) * 255.0).round() as u32;
            (a << 24) | ((c.red as u32) << 16) | ((c.green as u32) << 8) | (c.blue as u32)
        }),
        usvg::Paint::RadialGradient(rg) => rg.stops().first().map(|s| {
            let c = s.color();
            let a = (s.opacity().get() * opacity.clamp(0.0, 1.0) * 255.0).round() as u32;
            (a << 24) | ((c.red as u32) << 16) | ((c.green as u32) << 8) | (c.blue as u32)
        }),
        usvg::Paint::Pattern(_) => None,
    }
}

fn usvg_rect_to_rect(r: usvg::Rect) -> Rect {
    Rect::new(r.x(), r.y(), r.width(), r.height())
}

fn bezpath_bounds(bp: &BezPath) -> Option<Rect> {
    use kurbo::Shape;
    if bp.elements().is_empty() {
        return None;
    }
    let bbox = bp.bounding_box();
    if !bbox.x0.is_finite() || !bbox.y0.is_finite() || !bbox.x1.is_finite() || !bbox.y1.is_finite()
    {
        return None;
    }
    Some(Rect::new(
        bbox.x0 as f32,
        bbox.y0 as f32,
        bbox.width().max(0.0) as f32,
        bbox.height().max(0.0) as f32,
    ))
}

/// Exports `scene` (or the subtree rooted at `root_id`) as deterministic standalone SVG.
///
/// Explicitly excludes `NodeKind::Annotation`, `NodeKind::Slice`, `guides`, `flow_connectors`,
/// `captions`, and hidden nodes. Attributes are sorted alphabetically and floats are normalized to
/// 2 decimal places (`-0.00` becomes `0.00`).
pub fn export_scene_svg(scene: &Scene, root_id: Option<NodeId>) -> EngineResult<String> {
    let root_keys: Vec<NodeKey> = match root_id {
        Some(rid) => {
            let key = scene
                .key_for_id(rid)
                .ok_or(EngineError::NodeNotFound { node_id: rid })?;
            vec![key]
        }
        None => scene.roots.clone(),
    };

    let viewbox = compute_export_viewbox(scene, &root_keys);
    let mut out = String::new();

    let vb_str = format!(
        "{} {} {} {}",
        fmt_f32(viewbox.x),
        fmt_f32(viewbox.y),
        fmt_f32(viewbox.width),
        fmt_f32(viewbox.height)
    );
    let mut root_attrs = BTreeMap::new();
    root_attrs.insert("height", fmt_f32(viewbox.height));
    root_attrs.insert("viewBox", vb_str);
    root_attrs.insert("width", fmt_f32(viewbox.width));
    root_attrs.insert("xmlns", "http://www.w3.org/2000/svg".to_string());

    write_open_tag(&mut out, 0, "svg", &root_attrs, false);
    for key in root_keys {
        export_node(scene, key, 1, &mut out);
    }
    out.push_str("</svg>\n");
    Ok(out)
}

fn is_excluded_kind(kind: &NodeKind) -> bool {
    matches!(kind, NodeKind::Annotation(_) | NodeKind::Slice(_))
}

fn compute_export_viewbox(scene: &Scene, root_keys: &[NodeKey]) -> Rect {
    let mut min_x = f32::INFINITY;
    let mut min_y = f32::INFINITY;
    let mut max_x = f32::NEG_INFINITY;
    let mut max_y = f32::NEG_INFINITY;

    for &rk in root_keys {
        accumulate_bounds(scene, rk, &mut min_x, &mut min_y, &mut max_x, &mut max_y);
    }

    if !min_x.is_finite() || !min_y.is_finite() || !max_x.is_finite() || !max_y.is_finite() {
        return Rect::new(0.0, 0.0, 100.0, 100.0);
    }
    Rect::new(
        min_x,
        min_y,
        (max_x - min_x).max(0.0),
        (max_y - min_y).max(0.0),
    )
}

fn accumulate_bounds(
    scene: &Scene,
    key: NodeKey,
    min_x: &mut f32,
    min_y: &mut f32,
    max_x: &mut f32,
    max_y: &mut f32,
) {
    let (Some(hot), Some(warm)) = (scene.hot.get(key), scene.warm.get(key)) else {
        return;
    };
    if !hot.visible || is_excluded_kind(&warm.kind) {
        return;
    }
    let b = hot.bounds;
    if b.x.is_finite()
        && b.y.is_finite()
        && b.width.is_finite()
        && b.height.is_finite()
        && (b.width > 0.0 || b.height > 0.0)
    {
        *min_x = (*min_x).min(b.x);
        *min_y = (*min_y).min(b.y);
        *max_x = (*max_x).max(b.right());
        *max_y = (*max_y).max(b.bottom());
    }
    if matches!(warm.kind, NodeKind::Artboard { .. }) {
        return;
    }
    for &child in &hot.children {
        accumulate_bounds(scene, child, min_x, min_y, max_x, max_y);
    }
}

fn export_node(scene: &Scene, key: NodeKey, indent: usize, out: &mut String) {
    let (Some(hot), Some(warm), Some(cold)) =
        (scene.hot.get(key), scene.warm.get(key), scene.cold.get(key))
    else {
        return;
    };
    if !hot.visible || is_excluded_kind(&warm.kind) {
        return;
    }

    let node_id_attr = sanitize_xml_id(&cold.name, scene.id_for_key(key).unwrap_or(0));
    let style = &warm.resolved_style;
    let opacity = (hot.opacity * style.opacity).clamp(0.0, 1.0);

    match &warm.kind {
        NodeKind::Page | NodeKind::Section { .. } | NodeKind::Frame { .. } => {
            let mut attrs = BTreeMap::new();
            attrs.insert("id", node_id_attr);
            if opacity < 0.999 {
                attrs.insert("opacity", fmt_f32(opacity));
            }
            let has_rect_paint = style.fill_argb.is_some() || style.stroke_argb.is_some();
            if hot.children.is_empty() && !has_rect_paint {
                return;
            }
            write_open_tag(out, indent, "g", &attrs, false);
            if has_rect_paint && hot.bounds.width > 0.0 && hot.bounds.height > 0.0 {
                let mut r_attrs = BTreeMap::new();
                r_attrs.insert("height", fmt_f32(hot.bounds.height));
                r_attrs.insert("width", fmt_f32(hot.bounds.width));
                r_attrs.insert("x", fmt_f32(hot.bounds.x));
                r_attrs.insert("y", fmt_f32(hot.bounds.y));
                let radius = style.corner_radii[0];
                if radius > 0.0 {
                    r_attrs.insert("rx", fmt_f32(radius));
                    r_attrs.insert("ry", fmt_f32(radius));
                }
                insert_fill_stroke_attrs(&mut r_attrs, style);
                write_open_tag(out, indent + 1, "rect", &r_attrs, true);
            }
            for &child in &hot.children {
                export_node(scene, child, indent + 1, out);
            }
            write_close_tag(out, indent, "g");
        }
        NodeKind::Artboard {
            background_argb, ..
        } => {
            let mut attrs = BTreeMap::new();
            attrs.insert("id", node_id_attr);
            if opacity < 0.999 {
                attrs.insert("opacity", fmt_f32(opacity));
            }
            write_open_tag(out, indent, "g", &attrs, false);
            if hot.bounds.width > 0.0 && hot.bounds.height > 0.0 {
                let (hex, a) = argb_to_hex_and_alpha(*background_argb);
                if a > 0 {
                    let mut bg_attrs = BTreeMap::new();
                    bg_attrs.insert("fill", hex);
                    if a < 255 {
                        bg_attrs.insert("fill-opacity", fmt_f32(a as f32 / 255.0));
                    }
                    bg_attrs.insert("height", fmt_f32(hot.bounds.height));
                    bg_attrs.insert("width", fmt_f32(hot.bounds.width));
                    bg_attrs.insert("x", fmt_f32(hot.bounds.x));
                    bg_attrs.insert("y", fmt_f32(hot.bounds.y));
                    write_open_tag(out, indent + 1, "rect", &bg_attrs, true);
                }
            }
            for &child in &hot.children {
                export_node(scene, child, indent + 1, out);
            }
            write_close_tag(out, indent, "g");
        }
        NodeKind::Shape(shape) => {
            let bp = shape_to_bezpath(shape, hot.bounds, 0.25);
            let d = bezpath_to_svg_d(&bp);
            if d.is_empty() {
                return;
            }
            let mut attrs = BTreeMap::new();
            attrs.insert("d", d);
            attrs.insert("id", node_id_attr);
            if opacity < 0.999 {
                attrs.insert("opacity", fmt_f32(opacity));
            }
            insert_fill_stroke_attrs(&mut attrs, style);
            write_open_tag(out, indent, "path", &attrs, true);
        }
        NodeKind::Path(path_data) => {
            let mut attrs = BTreeMap::new();
            attrs.insert("id", node_id_attr);
            if opacity < 0.999 {
                attrs.insert("opacity", fmt_f32(opacity));
            }
            if !path_data.width_stops.is_empty() {
                let expanded = expand_stroke(path_data, style.stroke_width)
                    .unwrap_or_else(|_| path_data.clone());
                let bp = vector_path_to_bezpath(&expanded);
                let d = bezpath_to_svg_d(&bp);
                if d.is_empty() {
                    return;
                }
                attrs.insert("d", d);
                if let Some(argb) = style.stroke_argb.or(style.fill_argb) {
                    let (hex, a) = argb_to_hex_and_alpha(argb);
                    attrs.insert("fill", hex);
                    if a < 255 {
                        attrs.insert("fill-opacity", fmt_f32(a as f32 / 255.0));
                    }
                } else {
                    attrs.insert("fill", "#000000".to_string());
                }
            } else {
                let bp = vector_path_to_bezpath(path_data);
                let d = bezpath_to_svg_d(&bp);
                if d.is_empty() {
                    return;
                }
                attrs.insert("d", d);
                insert_fill_stroke_attrs(&mut attrs, style);
                if style.stroke_argb.is_some() && style.stroke_width > 0.0 {
                    match path_data.stroke_cap {
                        StrokeCap::Butt => {}
                        StrokeCap::Round => {
                            attrs.insert("stroke-linecap", "round".to_string());
                        }
                        StrokeCap::Square => {
                            attrs.insert("stroke-linecap", "square".to_string());
                        }
                    }
                    match path_data.stroke_join {
                        StrokeJoin::Miter => {
                            if (path_data.miter_limit - 4.0).abs() > 0.01 {
                                attrs.insert("stroke-miterlimit", fmt_f32(path_data.miter_limit));
                            }
                        }
                        StrokeJoin::Round => {
                            attrs.insert("stroke-linejoin", "round".to_string());
                        }
                        StrokeJoin::Bevel => {
                            attrs.insert("stroke-linejoin", "bevel".to_string());
                        }
                    }
                }
            }
            write_open_tag(out, indent, "path", &attrs, true);
        }
        NodeKind::Text(text) => {
            let mut attrs = BTreeMap::new();
            let color = style.color_argb.or(style.fill_argb).unwrap_or(0xFF00_0000);
            let (hex, a) = argb_to_hex_and_alpha(color);
            attrs.insert("fill", hex);
            if a < 255 {
                attrs.insert("fill-opacity", fmt_f32(a as f32 / 255.0));
            }
            let family = style
                .font_family
                .as_deref()
                .unwrap_or(&text.font_family)
                .to_string();
            let size = style.font_size.unwrap_or(text.font_size);
            let weight = style.font_weight.unwrap_or(text.font_weight);
            attrs.insert("font-family", family);
            attrs.insert("font-size", fmt_f32(size));
            attrs.insert("font-weight", weight.to_string());
            attrs.insert("id", node_id_attr);
            if opacity < 0.999 {
                attrs.insert("opacity", fmt_f32(opacity));
            }
            attrs.insert("x", fmt_f32(hot.bounds.x));
            attrs.insert("y", fmt_f32(hot.bounds.y + size));

            push_indent(out, indent);
            out.push_str("<text");
            for (k, v) in &attrs {
                let _ = write!(out, " {k}=\"{}\"", escape_xml(v));
            }
            let _ = writeln!(out, ">{}</text>", escape_xml(&text.text));
        }
        NodeKind::Annotation(_) | NodeKind::Slice(_) => {}
    }
}

fn insert_fill_stroke_attrs(
    attrs: &mut BTreeMap<&'static str, String>,
    style: &worx_core::ResolvedStyle,
) {
    match style.fill_argb {
        Some(argb) => {
            let (hex, a) = argb_to_hex_and_alpha(argb);
            attrs.insert("fill", hex);
            if a < 255 {
                attrs.insert("fill-opacity", fmt_f32(a as f32 / 255.0));
            }
        }
        None => {
            attrs.insert("fill", "none".to_string());
        }
    }
    if let Some(argb) = style.stroke_argb {
        if style.stroke_width > 0.0 {
            let (hex, a) = argb_to_hex_and_alpha(argb);
            attrs.insert("stroke", hex);
            if a < 255 {
                attrs.insert("stroke-opacity", fmt_f32(a as f32 / 255.0));
            }
            attrs.insert("stroke-width", fmt_f32(style.stroke_width));
        }
    }
}

pub(crate) fn bezpath_to_svg_d(bp: &BezPath) -> String {
    let mut d = String::new();
    for el in bp.elements() {
        if !d.is_empty() {
            d.push(' ');
        }
        match *el {
            PathEl::MoveTo(p) => {
                let _ = write!(d, "M {} {}", fmt_f64(p.x), fmt_f64(p.y));
            }
            PathEl::LineTo(p) => {
                let _ = write!(d, "L {} {}", fmt_f64(p.x), fmt_f64(p.y));
            }
            PathEl::QuadTo(c, p) => {
                let _ = write!(
                    d,
                    "Q {} {} {} {}",
                    fmt_f64(c.x),
                    fmt_f64(c.y),
                    fmt_f64(p.x),
                    fmt_f64(p.y)
                );
            }
            PathEl::CurveTo(c1, c2, p) => {
                let _ = write!(
                    d,
                    "C {} {} {} {} {} {}",
                    fmt_f64(c1.x),
                    fmt_f64(c1.y),
                    fmt_f64(c2.x),
                    fmt_f64(c2.y),
                    fmt_f64(p.x),
                    fmt_f64(p.y)
                );
            }
            PathEl::ClosePath => {
                d.push('Z');
            }
        }
    }
    d
}

#[inline]
pub(crate) fn fmt_f32(v: f32) -> String {
    fmt_f64(v as f64)
}

#[inline]
pub(crate) fn fmt_f64(v: f64) -> String {
    let safe = if v.is_finite() { v } else { 0.0 };
    let norm = if safe.abs() < 0.005 { 0.0 } else { safe };
    format!("{norm:.2}")
}

fn argb_to_hex_and_alpha(argb: u32) -> (String, u8) {
    let a = ((argb >> 24) & 0xFF) as u8;
    let r = ((argb >> 16) & 0xFF) as u8;
    let g = ((argb >> 8) & 0xFF) as u8;
    let b = (argb & 0xFF) as u8;
    (format!("#{r:02x}{g:02x}{b:02x}"), a)
}

fn sanitize_xml_id(name: &str, fallback_id: u64) -> String {
    let mut out = String::new();
    for ch in name.trim().chars() {
        if ch.is_ascii_alphanumeric() || ch == '-' || ch == '_' {
            out.push(ch);
        } else if ch.is_whitespace() {
            out.push('_');
        }
    }
    if out.is_empty() {
        format!("node_{fallback_id}")
    } else {
        out
    }
}

fn write_open_tag(
    out: &mut String,
    indent: usize,
    tag: &str,
    attrs: &BTreeMap<&'static str, String>,
    self_closing: bool,
) {
    push_indent(out, indent);
    out.push('<');
    out.push_str(tag);
    for (k, v) in attrs {
        let _ = write!(out, " {k}=\"{}\"", escape_xml(v));
    }
    if self_closing {
        out.push_str("/>\n");
    } else {
        out.push_str(">\n");
    }
}

fn write_close_tag(out: &mut String, indent: usize, tag: &str) {
    push_indent(out, indent);
    let _ = writeln!(out, "</{tag}>");
}

fn push_indent(out: &mut String, indent: usize) {
    for _ in 0..indent {
        out.push_str("  ");
    }
}

pub(crate) fn escape_xml(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for ch in s.chars() {
        match ch {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            '\'' => out.push_str("&apos;"),
            _ => out.push(ch),
        }
    }
    out
}
