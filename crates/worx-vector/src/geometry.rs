use std::f64::consts::{FRAC_PI_2, PI, TAU};

use kurbo::{
    Affine, BezPath, Cap, Ellipse, Join, PathEl, Point, Rect as KRect, RoundedRect,
    RoundedRectRadii, Shape, Stroke, StrokeOpts, Vec2,
};
use worx_core::{
    AnchorType, EngineError, EngineResult, NodeId, PathAnchor, Point2D, Rect, ShapeKind, StrokeCap,
    StrokeJoin, VectorPathData, WidthStop,
};
use worx_render_ir::BinaryPath;

/// Sentinel stored in `PathAnchor::corner_radius` on the first anchor of an additional subpath
/// inside a single `VectorPathData` (valid corner radii are always `>= 0.0`).
///
/// Using a finite sentinel preserves JSON compatibility and avoids modifying `worx-core`'s
/// `VectorPathData` schema while letting booleans, stroke expansion, live rendering, and SVG
/// export represent multi-contour results (disjoint unions and holes) without bridge artifacts.
pub const SUBPATH_BREAK_MARKER: f32 = -1.0;

const EPS: f64 = 1e-6;
const DEFAULT_STROKE_TOLERANCE: f64 = 0.25;

#[inline]
pub(crate) fn is_subpath_break(anchor: &PathAnchor) -> bool {
    anchor.corner_radius < 0.0 && (anchor.corner_radius - SUBPATH_BREAK_MARKER).abs() < 1e-3
}

#[inline]
pub(crate) fn flatten_tolerance(zoom: f32) -> f64 {
    let safe_zoom = if zoom.is_finite() { zoom.max(0.1) } else { 1.0 };
    (0.5 / safe_zoom) as f64
}

#[inline]
fn sanitize_non_neg(v: f32, fallback: f32) -> f64 {
    if v.is_finite() {
        v.max(0.0) as f64
    } else {
        fallback.max(0.0) as f64
    }
}

#[inline]
fn sanitize_rect(bounds: Rect) -> Option<KRect> {
    if !bounds.x.is_finite()
        || !bounds.y.is_finite()
        || !bounds.width.is_finite()
        || !bounds.height.is_finite()
    {
        return None;
    }
    if bounds.width <= 0.0 || bounds.height <= 0.0 {
        return None;
    }
    Some(KRect::new(
        bounds.x as f64,
        bounds.y as f64,
        (bounds.x + bounds.width) as f64,
        (bounds.y + bounds.height) as f64,
    ))
}

/// Converts a parametric `ShapeKind` and its `bounds` into a `BinaryPath` using zoom-adaptive
/// curve flattening tolerance.
pub fn shape_to_binary_path(
    node_id: NodeId,
    geom_rev: u64,
    shape: &ShapeKind,
    bounds: Rect,
    zoom: f32,
) -> BinaryPath {
    let bp = shape_to_bezpath(shape, bounds, flatten_tolerance(zoom));
    bezpath_to_binary_path(node_id, geom_rev, &bp)
}

/// Converts a `VectorPathData` into a `BinaryPath`.
///
/// When `width_stops` is empty, emits compact exact path verbs (`MOVE_TO`, `LINE_TO`,
/// `CUBIC_TO`, `CLOSE`). When `width_stops` is non-empty, builds a variable-width stroke contour
/// using zoom-adaptive flattening tolerance `0.5 / zoom.max(0.1)`.
pub fn vector_path_to_binary_path(
    node_id: NodeId,
    geom_rev: u64,
    path: &VectorPathData,
    stroke_width: f32,
    zoom: f32,
) -> BinaryPath {
    if path.width_stops.is_empty() {
        let bp = vector_path_to_bezpath(path);
        return bezpath_to_binary_path(node_id, geom_rev, &bp);
    }

    let tol = flatten_tolerance(zoom);
    match expand_stroke_to_bezpath(path, stroke_width, tol) {
        Ok(expanded) => bezpath_to_binary_path(node_id, geom_rev, &expanded),
        Err(_) => {
            let bp = vector_path_to_bezpath(path);
            bezpath_to_binary_path(node_id, geom_rev, &bp)
        }
    }
}

pub(crate) fn bezpath_to_binary_path(node_id: NodeId, geom_rev: u64, bp: &BezPath) -> BinaryPath {
    let mut out = BinaryPath::new(node_id, geom_rev);
    for el in bp.elements() {
        match *el {
            PathEl::MoveTo(p) => out.move_to(p.x as f32, p.y as f32),
            PathEl::LineTo(p) => out.line_to(p.x as f32, p.y as f32),
            PathEl::QuadTo(c, p) => out.quad_to(c.x as f32, c.y as f32, p.x as f32, p.y as f32),
            PathEl::CurveTo(c1, c2, p) => out.cubic_to(
                c1.x as f32,
                c1.y as f32,
                c2.x as f32,
                c2.y as f32,
                p.x as f32,
                p.y as f32,
            ),
            PathEl::ClosePath => out.close(),
        }
    }
    out
}

pub(crate) fn shape_to_bezpath(shape: &ShapeKind, bounds: Rect, tol: f64) -> BezPath {
    let Some(rect) = sanitize_rect(bounds) else {
        return BezPath::new();
    };
    let w = rect.width();
    let h = rect.height();
    let cx = rect.x0 + w * 0.5;
    let cy = rect.y0 + h * 0.5;

    match shape {
        ShapeKind::Rectangle { corner_radii } => {
            let mut tl = sanitize_non_neg(corner_radii[0], 0.0);
            let mut tr = sanitize_non_neg(corner_radii[1], 0.0);
            let mut br = sanitize_non_neg(corner_radii[2], 0.0);
            let mut bl = sanitize_non_neg(corner_radii[3], 0.0);

            // CSS proportional corner-radius clamping when adjacent radii exceed box dimensions.
            let mut scale = 1.0_f64;
            if tl + tr > w && tl + tr > 0.0 {
                scale = scale.min(w / (tl + tr));
            }
            if bl + br > w && bl + br > 0.0 {
                scale = scale.min(w / (bl + br));
            }
            if tl + bl > h && tl + bl > 0.0 {
                scale = scale.min(h / (tl + bl));
            }
            if tr + br > h && tr + br > 0.0 {
                scale = scale.min(h / (tr + br));
            }
            tl *= scale;
            tr *= scale;
            br *= scale;
            bl *= scale;

            let mut bp = if tl <= EPS && tr <= EPS && br <= EPS && bl <= EPS {
                rect.to_path(tol)
            } else {
                let radii = RoundedRectRadii::new(tl, tr, br, bl);
                RoundedRect::from_rect(rect, radii).to_path(tol)
            };
            if !matches!(bp.elements().last(), Some(PathEl::ClosePath)) {
                bp.close_path();
            }
            bp
        }
        ShapeKind::Ellipse => {
            let mut bp = Ellipse::from_rect(rect).to_path(tol);
            if !matches!(bp.elements().last(), Some(PathEl::ClosePath)) {
                bp.close_path();
            }
            bp
        }
        ShapeKind::Polygon {
            sides,
            corner_radius,
        } => {
            let n = (*sides).max(3) as usize;
            let rx = w * 0.5;
            let ry = h * 0.5;
            let mut pts = Vec::with_capacity(n);
            for i in 0..n {
                let angle = -FRAC_PI_2 + TAU * (i as f64) / (n as f64);
                pts.push(Point::new(cx + rx * angle.cos(), cy + ry * angle.sin()));
            }
            let r = sanitize_non_neg(*corner_radius, 0.0);
            if r > EPS {
                let radii = vec![r; n];
                rounded_polygon_to_bezpath(&pts, &radii)
            } else {
                polygon_to_bezpath(&pts, true)
            }
        }
        ShapeKind::Star {
            points,
            inner_ratio,
        } => {
            let n = (*points).max(3) as usize;
            let ratio = if inner_ratio.is_finite() {
                (*inner_ratio as f64).clamp(0.05, 0.99)
            } else {
                0.5
            };
            let rx = w * 0.5;
            let ry = h * 0.5;
            let total = n * 2;
            let mut pts = Vec::with_capacity(total);
            for i in 0..total {
                let angle = -FRAC_PI_2 + TAU * (i as f64) / (total as f64);
                let factor = if i % 2 == 0 { 1.0 } else { ratio };
                pts.push(Point::new(
                    cx + rx * factor * angle.cos(),
                    cy + ry * factor * angle.sin(),
                ));
            }
            polygon_to_bezpath(&pts, true)
        }
        ShapeKind::Arrow {
            head_width,
            head_length,
        } => {
            let hw = sanitize_non_neg(*head_width, h as f32)
                .clamp(h.min(1.0) * 0.1, h)
                .max(EPS);
            let hl = sanitize_non_neg(*head_length, (w * 0.35) as f32)
                .clamp(w.min(1.0) * 0.1, w)
                .max(EPS);
            let head_half = (hw * 0.5).min(h * 0.5);
            let shaft_half = (head_half * 0.45).min(head_half);
            let neck_x = rect.x1 - hl;

            let pts = [
                Point::new(rect.x0, cy - shaft_half),
                Point::new(neck_x, cy - shaft_half),
                Point::new(neck_x, cy - head_half),
                Point::new(rect.x1, cy),
                Point::new(neck_x, cy + head_half),
                Point::new(neck_x, cy + shaft_half),
                Point::new(rect.x0, cy + shaft_half),
            ];
            polygon_to_bezpath(&pts, true)
        }
    }
}

pub(crate) fn polygon_to_bezpath(pts: &[Point], closed: bool) -> BezPath {
    let mut bp = BezPath::new();
    let Some((first, rest)) = pts.split_first() else {
        return bp;
    };
    bp.move_to(*first);
    for p in rest {
        bp.line_to(*p);
    }
    if closed {
        bp.close_path();
    }
    bp
}

/// Computes rounded corner entry/exit points and circular-arc cubic control points for vertex `curr`.
fn rounded_corner_arc(
    prev: Point,
    curr: Point,
    next: Point,
    radius: f64,
) -> Option<(Point, Point, Point, Point)> {
    if radius <= EPS {
        return None;
    }
    let v_in = prev - curr;
    let v_out = next - curr;
    let len_in = v_in.hypot();
    let len_out = v_out.hypot();
    if len_in <= EPS || len_out <= EPS {
        return None;
    }
    let u_in = v_in / len_in;
    let u_out = v_out / len_out;
    let dot = u_in.dot(u_out).clamp(-1.0, 1.0);
    let alpha = dot.acos();
    if !alpha.is_finite() || alpha <= 1e-4 || (PI - alpha) <= 1e-4 {
        return None;
    }
    let half_alpha = alpha * 0.5;
    let tan_half = half_alpha.tan();
    if tan_half <= EPS {
        return None;
    }
    let max_d = 0.49 * len_in.min(len_out);
    let raw_d = radius / tan_half;
    let d = raw_d.min(max_d);
    let r_eff = d * tan_half;
    if d <= EPS || r_eff <= EPS {
        return None;
    }
    let theta = PI - alpha;
    let handle_len = (4.0 / 3.0) * (theta * 0.25).tan() * r_eff;

    let p_in = curr + u_in * d;
    let p_out = curr + u_out * d;
    let c1 = p_in - u_in * handle_len;
    let c2 = p_out - u_out * handle_len;
    Some((p_in, c1, c2, p_out))
}

fn rounded_polygon_to_bezpath(pts: &[Point], radii: &[f64]) -> BezPath {
    let n = pts.len();
    if n < 3 {
        return polygon_to_bezpath(pts, true);
    }
    let mut bp = BezPath::new();
    let mut started = false;
    for i in 0..n {
        let prev = pts[(i + n - 1) % n];
        let curr = pts[i];
        let next = pts[(i + 1) % n];
        let r = radii.get(i).copied().unwrap_or(0.0);
        if let Some((p_in, c1, c2, p_out)) = rounded_corner_arc(prev, curr, next, r) {
            if !started {
                bp.move_to(p_in);
                started = true;
            } else {
                bp.line_to(p_in);
            }
            bp.curve_to(c1, c2, p_out);
        } else if !started {
            bp.move_to(curr);
            started = true;
        } else {
            bp.line_to(curr);
        }
    }
    bp.close_path();
    bp
}

pub(crate) fn split_subpaths(anchors: &[PathAnchor]) -> Vec<&[PathAnchor]> {
    let mut subpaths = Vec::new();
    let mut start = 0usize;
    for (i, anchor) in anchors.iter().enumerate() {
        if i > 0 && is_subpath_break(anchor) {
            if i > start {
                subpaths.push(&anchors[start..i]);
            }
            start = i;
        }
    }
    if start < anchors.len() {
        subpaths.push(&anchors[start..]);
    }
    subpaths
}

pub(crate) fn vector_path_to_bezpath(path: &VectorPathData) -> BezPath {
    let mut bp = BezPath::new();
    for sub in split_subpaths(&path.anchors) {
        append_subpath_to_bezpath(&mut bp, sub, path.closed);
    }
    bp
}

fn append_subpath_to_bezpath(bp: &mut BezPath, anchors: &[PathAnchor], closed: bool) {
    let n = anchors.len();
    if n == 0 {
        return;
    }

    let has_valid_point = |a: &PathAnchor| a.x.is_finite() && a.y.is_finite();
    if !anchors.iter().all(has_valid_point) {
        // Filter out non-finite anchors without panicking.
        let clean: Vec<PathAnchor> = anchors
            .iter()
            .filter(|a| has_valid_point(a))
            .cloned()
            .collect();
        if !clean.is_empty() && clean.len() != anchors.len() {
            append_subpath_to_bezpath(bp, &clean, closed);
        }
        return;
    }

    let any_rounded = anchors
        .iter()
        .any(|a| !is_subpath_break(a) && a.corner_radius.is_finite() && a.corner_radius > 0.0);

    if !any_rounded {
        bp.move_to(Point::new(anchors[0].x as f64, anchors[0].y as f64));
        let seg_count = if closed && n >= 2 {
            n
        } else {
            n.saturating_sub(1)
        };
        for i in 0..seg_count {
            let a = &anchors[i];
            let b = &anchors[(i + 1) % n];
            append_anchor_segment(bp, a, b);
        }
        if closed && n >= 2 {
            bp.close_path();
        }
        return;
    }

    let pt_of = |a: &PathAnchor| Point::new(a.x as f64, a.y as f64);
    let corner_of = |i: usize| -> Option<(Point, Point, Point, Point)> {
        let a = &anchors[i];
        if is_subpath_break(a) || !a.corner_radius.is_finite() || a.corner_radius <= 0.0 {
            return None;
        }
        if a.handle_in.is_some() || a.handle_out.is_some() {
            return None;
        }
        if !closed && (i == 0 || i + 1 >= n) {
            return None;
        }
        if n < 3 {
            return None;
        }
        let prev = &anchors[(i + n - 1) % n];
        let next = &anchors[(i + 1) % n];
        if prev.handle_out.is_some() || next.handle_in.is_some() {
            return None;
        }
        rounded_corner_arc(pt_of(prev), pt_of(a), pt_of(next), a.corner_radius as f64)
    };

    let corners: Vec<Option<(Point, Point, Point, Point)>> = (0..n).map(corner_of).collect();
    if let Some((p_in, c1, c2, p_out)) = corners[0] {
        bp.move_to(p_in);
        bp.curve_to(c1, c2, p_out);
    } else {
        bp.move_to(pt_of(&anchors[0]));
    }

    let seg_count = if closed && n >= 2 {
        n
    } else {
        n.saturating_sub(1)
    };
    for i in 0..seg_count {
        let next_i = (i + 1) % n;
        let a = &anchors[i];
        let b = &anchors[next_i];
        if next_i == 0 && closed {
            if let Some((p_in, _, _, _)) = corners[0] {
                bp.line_to(p_in);
            }
            continue;
        }
        if let Some((p_in, c1, c2, p_out)) = corners[next_i] {
            bp.line_to(p_in);
            bp.curve_to(c1, c2, p_out);
        } else {
            append_anchor_segment(bp, a, b);
        }
    }

    if closed && n >= 2 {
        bp.close_path();
    }
}

fn append_anchor_segment(bp: &mut BezPath, a: &PathAnchor, b: &PathAnchor) {
    let p_a = Point::new(a.x as f64, a.y as f64);
    let p_b = Point::new(b.x as f64, b.y as f64);
    match (a.handle_out, b.handle_in) {
        (None, None) => bp.line_to(p_b),
        (ho, hi) => {
            let c1 = ho
                .filter(|p| p.x.is_finite() && p.y.is_finite())
                .map(|p| Point::new(p.x as f64, p.y as f64))
                .unwrap_or(p_a);
            let c2 = hi
                .filter(|p| p.x.is_finite() && p.y.is_finite())
                .map(|p| Point::new(p.x as f64, p.y as f64))
                .unwrap_or(p_b);
            bp.curve_to(c1, c2, p_b);
        }
    }
}

/// Converts a `kurbo::BezPath` back to `VectorPathData`, encoding additional subpaths with
/// `SUBPATH_BREAK_MARKER`.
pub(crate) fn bezpath_to_vector_path_data(
    bp: &BezPath,
    template: &VectorPathData,
) -> VectorPathData {
    let mut anchors: Vec<PathAnchor> = Vec::new();
    let mut any_closed = false;
    let mut subpath_idx = 0usize;
    let mut subpath_start: Option<usize> = None;

    for el in bp.elements() {
        match *el {
            PathEl::MoveTo(p) => {
                if let Some(start) = subpath_start.take() {
                    collapse_closing_anchor(&mut anchors, start);
                }
                let marker = if subpath_idx == 0 {
                    0.0
                } else {
                    SUBPATH_BREAK_MARKER
                };
                subpath_start = Some(anchors.len());
                subpath_idx += 1;
                anchors.push(PathAnchor {
                    x: p.x as f32,
                    y: p.y as f32,
                    handle_in: None,
                    handle_out: None,
                    anchor_type: AnchorType::Sharp,
                    corner_radius: marker,
                });
            }
            PathEl::LineTo(p) => {
                anchors.push(PathAnchor {
                    x: p.x as f32,
                    y: p.y as f32,
                    handle_in: None,
                    handle_out: None,
                    anchor_type: AnchorType::Sharp,
                    corner_radius: 0.0,
                });
            }
            PathEl::QuadTo(c, p) => {
                if let Some(prev) = anchors.last_mut() {
                    let p0 = Point::new(prev.x as f64, prev.y as f64);
                    let c1 = p0 + (c - p0) * (2.0 / 3.0);
                    let c2 = p + (c - p) * (2.0 / 3.0);
                    prev.handle_out = Some(Point2D {
                        x: c1.x as f32,
                        y: c1.y as f32,
                    });
                    anchors.push(PathAnchor {
                        x: p.x as f32,
                        y: p.y as f32,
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
            PathEl::CurveTo(c1, c2, p) => {
                if let Some(prev) = anchors.last_mut() {
                    prev.handle_out = Some(Point2D {
                        x: c1.x as f32,
                        y: c1.y as f32,
                    });
                }
                anchors.push(PathAnchor {
                    x: p.x as f32,
                    y: p.y as f32,
                    handle_in: Some(Point2D {
                        x: c2.x as f32,
                        y: c2.y as f32,
                    }),
                    handle_out: None,
                    anchor_type: AnchorType::Smooth,
                    corner_radius: 0.0,
                });
            }
            PathEl::ClosePath => {
                any_closed = true;
                if let Some(start) = subpath_start.take() {
                    collapse_closing_anchor(&mut anchors, start);
                }
            }
        }
    }
    if let Some(start) = subpath_start.take() {
        if any_closed {
            collapse_closing_anchor(&mut anchors, start);
        }
    }

    VectorPathData {
        anchors,
        closed: any_closed || template.closed,
        width_stops: Vec::new(),
        stroke_cap: template.stroke_cap,
        stroke_join: template.stroke_join,
        miter_limit: template.miter_limit,
    }
}

fn collapse_closing_anchor(anchors: &mut Vec<PathAnchor>, start: usize) {
    if anchors.len() <= start + 1 {
        return;
    }
    let last_idx = anchors.len() - 1;
    let dx = (anchors[last_idx].x - anchors[start].x) as f64;
    let dy = (anchors[last_idx].y - anchors[start].y) as f64;
    if dx * dx + dy * dy <= 1e-6 {
        let last = anchors.pop();
        if let Some(l) = last {
            if anchors[start].handle_in.is_none() {
                anchors[start].handle_in = l.handle_in;
            }
        }
    }
}

/// Edits an anchor's position, type (`Sharp`, `Smooth`, `Smart`), and Bézier handles.
pub fn edit_anchor(
    path: &mut VectorPathData,
    index: usize,
    x: f32,
    y: f32,
    anchor_type: AnchorType,
    handle_in: Option<Point2D>,
    handle_out: Option<Point2D>,
) -> EngineResult<()> {
    if index >= path.anchors.len() {
        return Err(EngineError::InvalidInput {
            message: format!(
                "Anchor index {index} out of bounds (len {})",
                path.anchors.len()
            ),
        });
    }
    if !x.is_finite() || !y.is_finite() {
        return Err(EngineError::InvalidInput {
            message: "Anchor coordinates must be finite".to_string(),
        });
    }

    let prev_anchor_pos = {
        let a = &path.anchors[index];
        Point::new(a.x as f64, a.y as f64)
    };
    let new_pos = Point::new(x as f64, y as f64);
    let delta = new_pos - prev_anchor_pos;

    let sanitize_handle = |h: Option<Point2D>| -> Option<Point2D> {
        h.filter(|p| p.x.is_finite() && p.y.is_finite())
    };
    let in_arg = sanitize_handle(handle_in);
    let out_arg = sanitize_handle(handle_out);

    // Precompute neighbor points within the same subpath for Smart (or Smooth fallback).
    let (prev_pt, next_pt) = neighbor_points(path, index);

    let anchor = &mut path.anchors[index];
    anchor.x = x;
    anchor.y = y;
    anchor.anchor_type = anchor_type;

    match anchor_type {
        AnchorType::Sharp => {
            // Clear omitted handles for clean sharp corners; keep explicitly supplied cusp handles independent.
            anchor.handle_in = in_arg;
            anchor.handle_out = out_arg;
        }
        AnchorType::Smooth => {
            let existing_in = anchor
                .handle_in
                .filter(|p| p.x.is_finite() && p.y.is_finite())
                .map(|p| Point::new(p.x as f64 + delta.x, p.y as f64 + delta.y));
            let existing_out = anchor
                .handle_out
                .filter(|p| p.x.is_finite() && p.y.is_finite())
                .map(|p| Point::new(p.x as f64 + delta.x, p.y as f64 + delta.y));

            match (in_arg, out_arg) {
                (Some(hi), Some(ho)) => {
                    // Align `in` opposite `out` collinearly while preserving `in`'s length.
                    let vo = Point::new(ho.x as f64, ho.y as f64) - new_pos;
                    let vi = Point::new(hi.x as f64, hi.y as f64) - new_pos;
                    if vo.hypot() > EPS {
                        let dir = vo.normalize();
                        let len_in = if vi.hypot() > EPS {
                            vi.hypot()
                        } else {
                            vo.hypot()
                        };
                        anchor.handle_out = Some(ho);
                        anchor.handle_in = Some(to_point2d(new_pos - dir * len_in));
                    } else if vi.hypot() > EPS {
                        let dir = vi.normalize();
                        anchor.handle_in = Some(hi);
                        anchor.handle_out = Some(to_point2d(new_pos - dir * vi.hypot()));
                    } else {
                        anchor.handle_in = Some(hi);
                        anchor.handle_out = Some(ho);
                    }
                }
                (None, Some(ho)) => {
                    let vo = Point::new(ho.x as f64, ho.y as f64) - new_pos;
                    anchor.handle_out = Some(ho);
                    if vo.hypot() > EPS {
                        let dir = vo.normalize();
                        let len_in = existing_in
                            .map(|p| (p - new_pos).hypot())
                            .filter(|l| *l > EPS)
                            .unwrap_or_else(|| vo.hypot());
                        anchor.handle_in = Some(to_point2d(new_pos - dir * len_in));
                    } else {
                        anchor.handle_in = None;
                    }
                }
                (Some(hi), None) => {
                    let vi = Point::new(hi.x as f64, hi.y as f64) - new_pos;
                    anchor.handle_in = Some(hi);
                    if vi.hypot() > EPS {
                        let dir = vi.normalize();
                        let len_out = existing_out
                            .map(|p| (p - new_pos).hypot())
                            .filter(|l| *l > EPS)
                            .unwrap_or_else(|| vi.hypot());
                        anchor.handle_out = Some(to_point2d(new_pos - dir * len_out));
                    } else {
                        anchor.handle_out = None;
                    }
                }
                (None, None) => match (existing_in, existing_out) {
                    (Some(pi), Some(po)) => {
                        let vi = pi - new_pos;
                        let vo = po - new_pos;
                        let avg = vo - vi;
                        if avg.hypot() > EPS {
                            let dir = avg.normalize();
                            let len_in = vi.hypot();
                            let len_out = vo.hypot();
                            anchor.handle_in = Some(to_point2d(new_pos - dir * len_in));
                            anchor.handle_out = Some(to_point2d(new_pos + dir * len_out));
                        } else {
                            let (h_in, h_out) = compute_smart_handles(new_pos, prev_pt, next_pt);
                            anchor.handle_in = h_in;
                            anchor.handle_out = h_out;
                        }
                    }
                    (Some(pi), None) => {
                        let vi = pi - new_pos;
                        anchor.handle_in = Some(to_point2d(pi));
                        anchor.handle_out = if vi.hypot() > EPS {
                            Some(to_point2d(new_pos - vi))
                        } else {
                            None
                        };
                    }
                    (None, Some(po)) => {
                        let vo = po - new_pos;
                        anchor.handle_out = Some(to_point2d(po));
                        anchor.handle_in = if vo.hypot() > EPS {
                            Some(to_point2d(new_pos - vo))
                        } else {
                            None
                        };
                    }
                    (None, None) => {
                        let (h_in, h_out) = compute_smart_handles(new_pos, prev_pt, next_pt);
                        anchor.handle_in = h_in;
                        anchor.handle_out = h_out;
                    }
                },
            }
        }
        AnchorType::Smart => {
            let (h_in, h_out) = compute_smart_handles(new_pos, prev_pt, next_pt);
            anchor.handle_in = h_in;
            anchor.handle_out = h_out;
        }
    }

    Ok(())
}

/// Sets the local corner rounding radius on an anchor (clamped finite and `>= 0.0`).
pub fn set_anchor_corner_radius(
    path: &mut VectorPathData,
    index: usize,
    radius: f32,
) -> EngineResult<()> {
    if index >= path.anchors.len() {
        return Err(EngineError::InvalidInput {
            message: format!(
                "Anchor index {index} out of bounds (len {})",
                path.anchors.len()
            ),
        });
    }
    let clamped = if radius.is_finite() {
        radius.max(0.0)
    } else {
        0.0
    };
    if is_subpath_break(&path.anchors[index]) {
        return Err(EngineError::InvalidInput {
            message: "Cannot assign corner radius directly to a subpath-break anchor".to_string(),
        });
    }
    path.anchors[index].corner_radius = clamped;
    Ok(())
}

fn neighbor_points(path: &VectorPathData, index: usize) -> (Option<Point>, Option<Point>) {
    let mut start = 0usize;
    for sub in split_subpaths(&path.anchors) {
        let end = start + sub.len();
        if index >= start && index < end {
            let local = index - start;
            let n = sub.len();
            if n <= 1 {
                return (None, None);
            }
            let prev = if local > 0 {
                Some(Point::new(sub[local - 1].x as f64, sub[local - 1].y as f64))
            } else if path.closed {
                Some(Point::new(sub[n - 1].x as f64, sub[n - 1].y as f64))
            } else {
                None
            };
            let next = if local + 1 < n {
                Some(Point::new(sub[local + 1].x as f64, sub[local + 1].y as f64))
            } else if path.closed {
                Some(Point::new(sub[0].x as f64, sub[0].y as f64))
            } else {
                None
            };
            return (prev, next);
        }
        start = end;
    }
    (None, None)
}

fn compute_smart_handles(
    curr: Point,
    prev: Option<Point>,
    next: Option<Point>,
) -> (Option<Point2D>, Option<Point2D>) {
    match (prev, next) {
        (Some(p), Some(n)) => {
            let chord = n - p;
            let d_in = (curr - p).hypot();
            let d_out = (n - curr).hypot();
            let dir = if chord.hypot() > EPS {
                chord.normalize()
            } else {
                return (None, None);
            };
            let h_in = if d_in > EPS {
                Some(to_point2d(curr - dir * (d_in * (1.0 / 3.0))))
            } else {
                None
            };
            let h_out = if d_out > EPS {
                Some(to_point2d(curr + dir * (d_out * (1.0 / 3.0))))
            } else {
                None
            };
            (h_in, h_out)
        }
        (Some(p), None) => {
            let v = p - curr;
            if v.hypot() > EPS {
                (Some(to_point2d(curr + v * (1.0 / 3.0))), None)
            } else {
                (None, None)
            }
        }
        (None, Some(n)) => {
            let v = n - curr;
            if v.hypot() > EPS {
                (None, Some(to_point2d(curr + v * (1.0 / 3.0))))
            } else {
                (None, None)
            }
        }
        (None, None) => (None, None),
    }
}

#[inline]
fn to_point2d(p: Point) -> Point2D {
    Point2D {
        x: p.x as f32,
        y: p.y as f32,
    }
}

pub(crate) fn flatten_bezpath_subpaths(bp: &BezPath, tol: f64) -> Vec<(Vec<Point>, bool)> {
    let mut subpaths: Vec<(Vec<Point>, bool)> = Vec::new();
    let mut current: Vec<Point> = Vec::new();
    let mut closed = false;

    kurbo::flatten(bp, tol.max(0.01), |el| match el {
        PathEl::MoveTo(p) => {
            if !current.is_empty() {
                let pts = dedup_points(std::mem::take(&mut current), closed);
                if !pts.is_empty() {
                    subpaths.push((pts, closed));
                }
            }
            closed = false;
            if p.x.is_finite() && p.y.is_finite() {
                current.push(p);
            }
        }
        PathEl::LineTo(p) => {
            if p.x.is_finite() && p.y.is_finite() {
                current.push(p);
            }
        }
        PathEl::ClosePath => {
            closed = true;
            if !current.is_empty() {
                let pts = dedup_points(std::mem::take(&mut current), true);
                if !pts.is_empty() {
                    subpaths.push((pts, true));
                }
            }
            closed = false;
        }
        PathEl::QuadTo(_, _) | PathEl::CurveTo(_, _, _) => {}
    });

    if !current.is_empty() {
        let pts = dedup_points(current, closed);
        if !pts.is_empty() {
            subpaths.push((pts, closed));
        }
    }

    subpaths
}

pub(crate) fn dedup_points(pts: Vec<Point>, closed: bool) -> Vec<Point> {
    let mut out: Vec<Point> = Vec::with_capacity(pts.len());
    for p in pts {
        if let Some(last) = out.last() {
            if (p - *last).hypot() <= EPS {
                continue;
            }
        }
        out.push(p);
    }
    if closed && out.len() >= 2 {
        if let (Some(first), Some(last)) = (out.first(), out.last()) {
            if (*last - *first).hypot() <= EPS {
                out.pop();
            }
        }
    }
    out
}

pub(crate) fn signed_area(pts: &[Point]) -> f64 {
    let n = pts.len();
    if n < 3 {
        return 0.0;
    }
    let mut sum = 0.0_f64;
    for i in 0..n {
        let a = pts[i];
        let b = pts[(i + 1) % n];
        sum += a.x * b.y - b.x * a.y;
    }
    sum * 0.5
}

/// Offsets a path parallel to its original contour by `delta`.
///
/// Positive `delta` expands closed contours outward (regardless of CW/CCW winding); negative
/// `delta` contracts closed contours inward. Returns `Err(EngineError::EmptyBooleanResult)` if a
/// closed contour contracts past zero area.
pub fn offset_path(path: &VectorPathData, delta: f32) -> EngineResult<VectorPathData> {
    if !delta.is_finite() {
        return Err(EngineError::InvalidInput {
            message: "Offset delta must be finite".to_string(),
        });
    }
    if path.anchors.is_empty() {
        return Err(EngineError::InvalidInput {
            message: "Cannot offset an empty path".to_string(),
        });
    }
    if delta.abs() <= 1e-6 {
        return Ok(path.clone());
    }

    let bp = vector_path_to_bezpath(path);
    let subpaths = flatten_bezpath_subpaths(&bp, DEFAULT_STROKE_TOLERANCE);
    if subpaths.is_empty() {
        return Err(EngineError::InvalidInput {
            message: "Path has no finite geometry to offset".to_string(),
        });
    }

    let d = delta as f64;
    let miter_limit = if path.miter_limit.is_finite() {
        (path.miter_limit as f64).max(1.0)
    } else {
        4.0
    };

    let mut out_bp = BezPath::new();
    let mut emitted_any = false;

    for (pts, is_closed) in subpaths {
        let closed = is_closed || path.closed;
        if closed {
            if pts.len() < 3 {
                continue;
            }
            let orig_area = signed_area(&pts);
            if orig_area.abs() <= EPS {
                continue;
            }
            // In screen coordinates (Y-down), positive signed area is clockwise, where outward normal is (uy, -ux).
            let outward_sign = if orig_area >= 0.0 { 1.0 } else { -1.0 };
            let offset_pts = offset_ring(&pts, d, outward_sign, path.stroke_join, miter_limit);
            if offset_pts.len() < 3 {
                continue;
            }
            let new_area = signed_area(&offset_pts);
            if d < 0.0 && (new_area * orig_area <= EPS) {
                continue;
            }
            if new_area.abs() <= EPS {
                continue;
            }
            let ring_bp = polygon_to_bezpath(&offset_pts, true);
            out_bp.extend(ring_bp.elements().iter().copied());
            emitted_any = true;
        } else if pts.len() >= 2 {
            let offset_pts = offset_open(&pts, d, path.stroke_join, miter_limit);
            if offset_pts.len() >= 2 {
                let open_bp = polygon_to_bezpath(&offset_pts, false);
                out_bp.extend(open_bp.elements().iter().copied());
                emitted_any = true;
            }
        }
    }

    if !emitted_any {
        return Err(EngineError::EmptyBooleanResult);
    }
    Ok(bezpath_to_vector_path_data(&out_bp, path))
}

#[inline]
fn outward_normal(dir: Vec2, outward_sign: f64) -> Vec2 {
    let n = dir.normalize();
    Vec2::new(n.y * outward_sign, -n.x * outward_sign)
}

fn line_intersection(p1: Point, d1: Vec2, p2: Point, d2: Vec2) -> Option<Point> {
    let denom = d1.cross(d2);
    if denom.abs() <= 1e-9 {
        return None;
    }
    let t = (p2 - p1).cross(d2) / denom;
    let res = p1 + d1 * t;
    if res.x.is_finite() && res.y.is_finite() {
        Some(res)
    } else {
        None
    }
}

#[derive(Clone, Copy)]
struct OffsetJoinStyle {
    dist: f64,
    outward_sign: f64,
    join: StrokeJoin,
    miter_limit: f64,
}

fn append_join(
    out: &mut Vec<Point>,
    corner: Point,
    d_prev: Vec2,
    n_prev: Vec2,
    d_next: Vec2,
    n_next: Vec2,
    style: OffsetJoinStyle,
) {
    let OffsetJoinStyle {
        dist,
        outward_sign,
        join,
        miter_limit,
    } = style;
    let p_prev = corner + n_prev * dist;
    let p_next = corner + n_next * dist;
    let turn = d_prev.cross(d_next) * outward_sign;
    // Convex (expanding) outer corner when moving along the offset direction turns away from normal.
    let is_convex = (turn * dist) > 0.0;

    if !is_convex {
        if let Some(inter) = line_intersection(p_prev, d_prev, p_next, d_next) {
            if (inter - corner).hypot() <= dist.abs() * miter_limit.max(4.0) {
                out.push(inter);
                return;
            }
        }
        out.push(p_prev);
        out.push(p_next);
        return;
    }

    match join {
        StrokeJoin::Miter => {
            if let Some(inter) = line_intersection(p_prev, d_prev, p_next, d_next) {
                let ratio = (inter - corner).hypot() / dist.abs().max(EPS);
                if ratio <= miter_limit {
                    out.push(inter);
                    return;
                }
            }
            out.push(p_prev);
            out.push(p_next);
        }
        StrokeJoin::Bevel => {
            out.push(p_prev);
            out.push(p_next);
        }
        StrokeJoin::Round => {
            let a0 = n_prev.atan2();
            let a1 = n_next.atan2();
            let mut sweep = a1 - a0;
            while sweep > PI {
                sweep -= TAU;
            }
            while sweep < -PI {
                sweep += TAU;
            }
            let radius = dist.abs();
            let steps = ((sweep.abs() * radius / 4.0).ceil() as usize).clamp(2, 16);
            for s in 0..=steps {
                let frac = s as f64 / steps as f64;
                let a = a0 + sweep * frac;
                let n = Vec2::new(a.cos(), a.sin());
                out.push(corner + n * dist);
            }
        }
    }
}

fn offset_ring(
    pts: &[Point],
    dist: f64,
    outward_sign: f64,
    join: StrokeJoin,
    miter_limit: f64,
) -> Vec<Point> {
    let n = pts.len();
    let style = OffsetJoinStyle {
        dist,
        outward_sign,
        join,
        miter_limit,
    };
    let mut out = Vec::with_capacity(n * 2);
    for i in 0..n {
        let prev = pts[(i + n - 1) % n];
        let curr = pts[i];
        let next = pts[(i + 1) % n];
        let v_prev = curr - prev;
        let v_next = next - curr;
        if v_prev.hypot() <= EPS || v_next.hypot() <= EPS {
            continue;
        }
        let d_prev = v_prev.normalize();
        let d_next = v_next.normalize();
        let n_prev = outward_normal(d_prev, outward_sign);
        let n_next = outward_normal(d_next, outward_sign);
        append_join(&mut out, curr, d_prev, n_prev, d_next, n_next, style);
    }
    dedup_points(out, true)
}

fn offset_open(pts: &[Point], dist: f64, join: StrokeJoin, miter_limit: f64) -> Vec<Point> {
    let n = pts.len();
    let style = OffsetJoinStyle {
        dist,
        outward_sign: 1.0,
        join,
        miter_limit,
    };
    let mut out = Vec::with_capacity(n * 2);
    for i in 0..n {
        if i == 0 {
            let v = pts[1] - pts[0];
            if v.hypot() > EPS {
                out.push(pts[0] + outward_normal(v, 1.0) * dist);
            }
        } else if i + 1 == n {
            let v = pts[n - 1] - pts[n - 2];
            if v.hypot() > EPS {
                out.push(pts[n - 1] + outward_normal(v, 1.0) * dist);
            }
        } else {
            let v_prev = pts[i] - pts[i - 1];
            let v_next = pts[i + 1] - pts[i];
            if v_prev.hypot() <= EPS || v_next.hypot() <= EPS {
                continue;
            }
            let d_prev = v_prev.normalize();
            let d_next = v_next.normalize();
            let n_prev = outward_normal(d_prev, 1.0);
            let n_next = outward_normal(d_next, 1.0);
            append_join(&mut out, pts[i], d_prev, n_prev, d_next, n_next, style);
        }
    }
    dedup_points(out, false)
}

/// Expands a live stroked path (including asymmetric variable-width `WidthStop` envelopes) into a
/// closed filled `VectorPathData`.
///
/// Negative or non-finite `WidthStop` widths are clamped to `>= 0.0`. Zero-length normal segments
/// are skipped cleanly, and degenerate spines or failed contour closures fall back to a uniform
/// stroke contour without panicking.
pub fn expand_stroke(path: &VectorPathData, base_width: f32) -> EngineResult<VectorPathData> {
    let bp = expand_stroke_to_bezpath(path, base_width, DEFAULT_STROKE_TOLERANCE)?;
    let mut result = bezpath_to_vector_path_data(&bp, path);
    result.closed = true;
    result.width_stops.clear();
    Ok(result)
}

fn expand_stroke_to_bezpath(
    path: &VectorPathData,
    base_width: f32,
    tol: f64,
) -> EngineResult<BezPath> {
    if path.anchors.is_empty() {
        return Err(EngineError::InvalidInput {
            message: "Cannot expand an empty path".to_string(),
        });
    }

    let safe_base = if base_width.is_finite() {
        base_width.max(0.0) as f64
    } else {
        0.0
    };

    let mut stops: Vec<WidthStop> = path
        .width_stops
        .iter()
        .map(|s| WidthStop::clamped(s.t, s.left_width, s.right_width))
        .collect();
    stops.sort_by(|a, b| a.t.total_cmp(&b.t));

    let spine = vector_path_to_bezpath(path);
    let subpaths = flatten_bezpath_subpaths(&spine, tol);

    let max_stop_width = stops
        .iter()
        .map(|s| s.left_width.max(s.right_width) as f64)
        .fold(0.0_f64, f64::max);

    if subpaths.is_empty() || stops.is_empty() || max_stop_width <= EPS {
        return Ok(uniform_stroke_fallback(&spine, path, safe_base, tol));
    }

    let miter_limit = if path.miter_limit.is_finite() {
        (path.miter_limit as f64).clamp(1.0, 10.0)
    } else {
        4.0
    };

    let mut out_bp = BezPath::new();
    let mut any_valid = false;

    for (pts, is_closed) in subpaths {
        let closed = is_closed || path.closed;
        if let Some(contour) =
            build_variable_width_contour(&pts, closed, &stops, path.stroke_cap, miter_limit)
        {
            out_bp.extend(contour.elements().iter().copied());
            any_valid = true;
        }
    }

    if !any_valid {
        return Ok(uniform_stroke_fallback(&spine, path, safe_base, tol));
    }
    Ok(out_bp)
}

fn interpolate_width_stop(stops: &[WidthStop], t: f64) -> (f64, f64) {
    let Some(first) = stops.first() else {
        return (0.0, 0.0);
    };
    if t <= first.t || stops.len() == 1 {
        return (
            (first.left_width as f64).max(0.0),
            (first.right_width as f64).max(0.0),
        );
    }
    let Some(last) = stops.last() else {
        return (0.0, 0.0);
    };
    if t >= last.t {
        return (
            (last.left_width as f64).max(0.0),
            (last.right_width as f64).max(0.0),
        );
    }

    for win in stops.windows(2) {
        let s0 = win[0];
        let s1 = win[1];
        if t >= s0.t && t <= s1.t {
            let span = s1.t - s0.t;
            let u = if span <= 1e-9 {
                1.0
            } else {
                ((t - s0.t) / span).clamp(0.0, 1.0)
            };
            let lw = (s0.left_width as f64) * (1.0 - u) + (s1.left_width as f64) * u;
            let rw = (s0.right_width as f64) * (1.0 - u) + (s1.right_width as f64) * u;
            return (
                if lw.is_finite() { lw.max(0.0) } else { 0.0 },
                if rw.is_finite() { rw.max(0.0) } else { 0.0 },
            );
        }
    }
    (0.0, 0.0)
}

fn insert_stop_samples(pts: &[Point], closed: bool, stops: &[WidthStop]) -> Vec<Point> {
    let n = pts.len();
    if n < 2 {
        return pts.to_vec();
    }
    let seg_count = if closed { n } else { n - 1 };
    let mut cum_len = Vec::with_capacity(seg_count + 1);
    cum_len.push(0.0_f64);
    for i in 0..seg_count {
        let seg = (pts[(i + 1) % n] - pts[i]).hypot();
        let prev = cum_len.last().copied().unwrap_or(0.0);
        cum_len.push(prev + if seg.is_finite() { seg } else { 0.0 });
    }
    let total_len = cum_len.last().copied().unwrap_or(0.0);
    if total_len <= 1e-5 {
        return pts.to_vec();
    }

    let mut targets: Vec<f64> = stops
        .iter()
        .map(|s| s.t)
        .filter(|t| *t > 1e-6 && *t < 1.0 - 1e-6)
        .map(|t| t * total_len)
        .collect();
    targets.sort_by(f64::total_cmp);

    let mut out = Vec::with_capacity(n + targets.len());
    let mut ti = 0usize;
    for i in 0..seg_count {
        let p0 = pts[i];
        let p1 = pts[(i + 1) % n];
        let d0 = cum_len[i];
        let d1 = cum_len[i + 1];
        let seg_len = d1 - d0;
        out.push(p0);
        while ti < targets.len() && targets[ti] <= d1 + 1e-9 {
            let td = targets[ti];
            ti += 1;
            if seg_len > EPS && td > d0 + EPS && td < d1 - EPS {
                let u = ((td - d0) / seg_len).clamp(0.0, 1.0);
                out.push(p0 + (p1 - p0) * u);
            }
        }
    }
    if !closed {
        out.push(pts[n - 1]);
    }
    dedup_points(out, closed)
}

fn build_variable_width_contour(
    raw_pts: &[Point],
    closed: bool,
    stops: &[WidthStop],
    cap: StrokeCap,
    miter_limit: f64,
) -> Option<BezPath> {
    let sampled = insert_stop_samples(raw_pts, closed, stops);
    let pts = sampled.as_slice();
    let n = pts.len();
    if n < 2 || (closed && n < 3) {
        return None;
    }

    let mut cum_len = Vec::with_capacity(n + 1);
    cum_len.push(0.0_f64);
    let seg_count = if closed { n } else { n - 1 };
    for i in 0..seg_count {
        let seg = (pts[(i + 1) % n] - pts[i]).hypot();
        let prev = cum_len.last().copied().unwrap_or(0.0);
        cum_len.push(prev + if seg.is_finite() { seg } else { 0.0 });
    }
    let total_len = cum_len.last().copied().unwrap_or(0.0);
    if total_len <= 1e-5 {
        return None;
    }

    let mut left_pts: Vec<Point> = Vec::with_capacity(n);
    let mut right_pts: Vec<Point> = Vec::with_capacity(n);
    let mut start_tangent = Vec2::ZERO;
    let mut end_tangent = Vec2::ZERO;
    let mut start_lw = 0.0;
    let mut start_rw = 0.0;
    let mut end_lw = 0.0;
    let mut end_rw = 0.0;

    for i in 0..n {
        let prev_dir = if i > 0 {
            let v = pts[i] - pts[i - 1];
            if v.hypot() > EPS {
                Some(v.normalize())
            } else {
                None
            }
        } else if closed {
            let v = pts[0] - pts[n - 1];
            if v.hypot() > EPS {
                Some(v.normalize())
            } else {
                None
            }
        } else {
            None
        };

        let next_dir = if i + 1 < n {
            let v = pts[i + 1] - pts[i];
            if v.hypot() > EPS {
                Some(v.normalize())
            } else {
                None
            }
        } else if closed {
            let v = pts[0] - pts[n - 1];
            if v.hypot() > EPS {
                Some(v.normalize())
            } else {
                None
            }
        } else {
            None
        };

        let (normal, scale, tangent) = match (prev_dir, next_dir) {
            (Some(dp), Some(dn)) => {
                let np = Vec2::new(-dp.y, dp.x);
                let nn = Vec2::new(-dn.y, dn.x);
                let bis = np + nn;
                if bis.hypot() <= EPS {
                    // Hairpin reversal: fall back to outgoing normal without dividing by zero.
                    (nn, 1.0, dn)
                } else {
                    let nb = bis.normalize();
                    let cos_half = nb.dot(np).max(0.25);
                    let sc = (1.0 / cos_half).min(miter_limit);
                    (nb, sc, (dp + dn).normalize())
                }
            }
            (None, Some(dn)) => (Vec2::new(-dn.y, dn.x), 1.0, dn),
            (Some(dp), None) => (Vec2::new(-dp.y, dp.x), 1.0, dp),
            (None, None) => continue, // Skip zero-length normal segment.
        };

        let t = (cum_len[i] / total_len).clamp(0.0, 1.0);
        let (lw, rw) = interpolate_width_stop(stops, t);
        if i == 0 {
            start_tangent = tangent;
            start_lw = lw;
            start_rw = rw;
        }
        end_tangent = tangent;
        end_lw = lw;
        end_rw = rw;

        let lp = pts[i] + normal * (lw * scale);
        let rp = pts[i] - normal * (rw * scale);
        if lp.x.is_finite() && lp.y.is_finite() {
            left_pts.push(lp);
        }
        if rp.x.is_finite() && rp.y.is_finite() {
            right_pts.push(rp);
        }
    }

    let left_pts = dedup_points(left_pts, closed);
    let right_pts = dedup_points(right_pts, closed);
    if left_pts.len() < 2 || right_pts.len() < 2 {
        return None;
    }

    if closed {
        if left_pts.len() < 3 || right_pts.len() < 3 {
            return None;
        }
        let left_area = signed_area(&left_pts);
        let right_area = signed_area(&right_pts);
        if (left_area.abs() - right_area.abs()).abs() <= EPS && left_area.abs() <= EPS {
            return None;
        }
        let mut bp = polygon_to_bezpath(&left_pts, true);
        let mut inner = right_pts;
        inner.reverse();
        bp.extend(polygon_to_bezpath(&inner, true).elements().iter().copied());
        Some(bp)
    } else {
        let mut contour = Vec::with_capacity(left_pts.len() + right_pts.len() + 16);
        contour.extend_from_slice(&left_pts);

        // End cap
        let end_pt = pts[n - 1];
        if cap == StrokeCap::Square && end_tangent.hypot() > EPS {
            let ext = (end_lw + end_rw) * 0.5;
            if ext > EPS {
                contour.push(left_pts[left_pts.len() - 1] + end_tangent * ext);
                contour.push(right_pts[right_pts.len() - 1] + end_tangent * ext);
            }
        } else if cap == StrokeCap::Round && end_tangent.hypot() > EPS {
            let radius = (end_lw + end_rw) * 0.5;
            if radius > EPS {
                let l_last = left_pts[left_pts.len() - 1];
                let r_last = right_pts[right_pts.len() - 1];
                let center = Point::new((l_last.x + r_last.x) * 0.5, (l_last.y + r_last.y) * 0.5);
                append_cap_arc(&mut contour, center, l_last, r_last, end_tangent, radius);
            } else {
                contour.push(end_pt);
            }
        }

        for p in right_pts.into_iter().rev() {
            contour.push(p);
        }

        // Start cap
        if cap == StrokeCap::Square && start_tangent.hypot() > EPS {
            let ext = (start_lw + start_rw) * 0.5;
            if ext > EPS {
                contour.push(right_pts_first_fallback(&contour) - start_tangent * ext);
                contour.push(left_pts[0] - start_tangent * ext);
            }
        } else if cap == StrokeCap::Round && start_tangent.hypot() > EPS {
            let radius = (start_lw + start_rw) * 0.5;
            if radius > EPS {
                let r_first = right_pts_first_fallback(&contour);
                let l_first = left_pts[0];
                let center =
                    Point::new((l_first.x + r_first.x) * 0.5, (l_first.y + r_first.y) * 0.5);
                append_cap_arc(
                    &mut contour,
                    center,
                    r_first,
                    l_first,
                    -start_tangent,
                    radius,
                );
            }
        }

        let contour = dedup_points(contour, true);
        if contour.len() < 3 || signed_area(&contour).abs() <= 1e-4 {
            return None;
        }
        Some(polygon_to_bezpath(&contour, true))
    }
}

#[inline]
fn right_pts_first_fallback(contour: &[Point]) -> Point {
    contour.last().copied().unwrap_or(Point::ZERO)
}

fn append_cap_arc(
    contour: &mut Vec<Point>,
    center: Point,
    from: Point,
    to: Point,
    outward: Vec2,
    radius: f64,
) {
    let v_from = from - center;
    let v_to = to - center;
    if v_from.hypot() <= EPS || v_to.hypot() <= EPS {
        return;
    }
    let a0 = v_from.atan2();
    let a1 = v_to.atan2();
    let mut sweep = a1 - a0;
    while sweep > PI {
        sweep -= TAU;
    }
    while sweep < -PI {
        sweep += TAU;
    }
    let mid_a = a0 + sweep * 0.5;
    if Vec2::new(mid_a.cos(), mid_a.sin()).dot(outward) < 0.0 {
        sweep = if sweep >= 0.0 {
            sweep - TAU
        } else {
            sweep + TAU
        };
    }
    let steps = 6usize;
    for s in 1..steps {
        let a = a0 + sweep * (s as f64 / steps as f64);
        contour.push(center + Vec2::new(a.cos(), a.sin()) * radius);
    }
}

fn uniform_stroke_fallback(
    spine: &BezPath,
    path: &VectorPathData,
    safe_base: f64,
    tol: f64,
) -> BezPath {
    let width = if safe_base > EPS { safe_base } else { 1.0 };
    let cap = match path.stroke_cap {
        StrokeCap::Butt => Cap::Butt,
        StrokeCap::Round => Cap::Round,
        StrokeCap::Square => Cap::Square,
    };
    let join = match path.stroke_join {
        StrokeJoin::Miter => Join::Miter,
        StrokeJoin::Round => Join::Round,
        StrokeJoin::Bevel => Join::Bevel,
    };
    let stroke = Stroke {
        width,
        join,
        miter_limit: if path.miter_limit.is_finite() {
            (path.miter_limit as f64).max(1.0)
        } else {
            4.0
        },
        start_cap: cap,
        end_cap: cap,
        ..Stroke::default()
    };

    let stroked = kurbo::stroke(spine, &stroke, &StrokeOpts::default(), tol.max(0.05));
    let subpaths = flatten_bezpath_subpaths(&stroked, tol.max(0.05));
    let has_area = subpaths
        .iter()
        .any(|(pts, _)| pts.len() >= 3 && signed_area(pts).abs() > 1e-4);

    if has_area {
        return stroked;
    }

    // Degenerate / zero-length spine fallback: emit a closed circle centered at the first valid anchor.
    let center = path
        .anchors
        .iter()
        .find(|a| a.x.is_finite() && a.y.is_finite())
        .map(|a| Point::new(a.x as f64, a.y as f64))
        .unwrap_or(Point::ZERO);
    let r = (width * 0.5).max(0.5);
    let ellipse = Ellipse::new(center, Vec2::new(r, r), 0.0);
    ellipse.to_path(tol.max(0.05))
}

/// Applies an `Affine` transform to a `tiny_skia_path`-agnostic `kurbo::BezPath` (used by tests/helpers).
#[allow(dead_code)]
pub(crate) fn transform_bezpath(bp: &mut BezPath, affine: Affine) {
    bp.apply_affine(affine);
}
