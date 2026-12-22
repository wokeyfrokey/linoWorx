use std::f32::consts::{FRAC_PI_2, TAU};

use worx_core::{
    HotNode, NodeKey, NodeKind, PathAnchor, Point2D, Rect, Scene, ShapeKind, VectorPathData,
};

/// Sentinel matching `worx-vector`'s `SUBPATH_BREAK_MARKER` in `PathAnchor::corner_radius`.
const SUBPATH_BREAK_MARKER: f32 = -1.0;
const MAX_FLATTEN_DEPTH: u8 = 8;
const FLATTEN_TOL_SQ: f32 = 0.25;
const MIN_OPTICAL_OFFSET: f32 = 0.25;
const CORNER_HANDLE_MIN_DIM: f32 = 32.0;
const CORNER_HANDLE_DEFAULT_INSET: f32 = 12.0;

#[inline]
pub(crate) fn is_finite_point(x: f32, y: f32) -> bool {
    x.is_finite() && y.is_finite()
}

#[inline]
pub(crate) fn is_finite_rect(r: Rect) -> bool {
    r.x.is_finite()
        && r.y.is_finite()
        && r.width.is_finite()
        && r.height.is_finite()
        && r.width >= 0.0
        && r.height >= 0.0
        && r.right().is_finite()
        && r.bottom().is_finite()
}

#[inline]
pub(crate) fn sanitize_zoom(zoom: f32) -> f32 {
    if zoom.is_finite() {
        zoom.max(0.05)
    } else {
        1.0
    }
}

#[inline]
pub(crate) fn is_subpath_break(anchor: &PathAnchor) -> bool {
    anchor.corner_radius < 0.0 && (anchor.corner_radius - SUBPATH_BREAK_MARKER).abs() < 1e-3
}

#[inline]
pub(crate) fn point_distance(ax: f32, ay: f32, bx: f32, by: f32) -> f32 {
    (ax - bx).hypot(ay - by)
}

#[inline]
pub(crate) fn point_to_rect_distance(r: Rect, px: f32, py: f32) -> f32 {
    let clamped_x = px.clamp(r.x, r.right());
    let clamped_y = py.clamp(r.y, r.bottom());
    point_distance(px, py, clamped_x, clamped_y)
}

#[inline]
fn point_to_segment_distance(px: f32, py: f32, ax: f32, ay: f32, bx: f32, by: f32) -> f32 {
    let dx = bx - ax;
    let dy = by - ay;
    let len_sq = dx * dx + dy * dy;
    if len_sq <= f32::EPSILON || !len_sq.is_finite() {
        return point_distance(px, py, ax, ay);
    }
    let t = (((px - ax) * dx + (py - ay) * dy) / len_sq).clamp(0.0, 1.0);
    point_distance(px, py, ax + t * dx, ay + t * dy)
}

#[derive(Clone, Debug)]
struct SubpathPolyline {
    points: Vec<Point2D>,
    closed: bool,
}

fn flatten_cubic(
    p0: Point2D,
    p1: Point2D,
    p2: Point2D,
    p3: Point2D,
    depth: u8,
    out: &mut Vec<Point2D>,
) {
    if depth >= MAX_FLATTEN_DEPTH || is_cubic_flat(p0, p1, p2, p3) {
        out.push(p3);
        return;
    }
    let p01 = midpoint(p0, p1);
    let p12 = midpoint(p1, p2);
    let p23 = midpoint(p2, p3);
    let p012 = midpoint(p01, p12);
    let p123 = midpoint(p12, p23);
    let p0123 = midpoint(p012, p123);
    flatten_cubic(p0, p01, p012, p0123, depth + 1, out);
    flatten_cubic(p0123, p123, p23, p3, depth + 1, out);
}

#[inline]
fn midpoint(a: Point2D, b: Point2D) -> Point2D {
    Point2D {
        x: (a.x + b.x) * 0.5,
        y: (a.y + b.y) * 0.5,
    }
}

fn is_cubic_flat(p0: Point2D, p1: Point2D, p2: Point2D, p3: Point2D) -> bool {
    let ux = 3.0 * p1.x - 2.0 * p0.x - p3.x;
    let uy = 3.0 * p1.y - 2.0 * p0.y - p3.y;
    let vx = 3.0 * p2.x - 2.0 * p3.x - p0.x;
    let vy = 3.0 * p2.y - 2.0 * p3.y - p0.y;
    let max_d2 = (ux * ux).max(vx * vx) + (uy * uy).max(vy * vy);
    max_d2 <= 16.0 * FLATTEN_TOL_SQ
}

fn append_flattened_segment(a: &PathAnchor, b: &PathAnchor, out: &mut Vec<Point2D>) {
    let p0 = Point2D { x: a.x, y: a.y };
    let p3 = Point2D { x: b.x, y: b.y };
    match (a.handle_out, b.handle_in) {
        (None, None) => out.push(p3),
        (ho, hi) => {
            let p1 = ho.filter(|p| is_finite_point(p.x, p.y)).unwrap_or(p0);
            let p2 = hi.filter(|p| is_finite_point(p.x, p.y)).unwrap_or(p3);
            flatten_cubic(p0, p1, p2, p3, 0, out);
        }
    }
}

fn flatten_vector_path(path: &VectorPathData) -> Vec<SubpathPolyline> {
    let mut subpaths: Vec<SubpathPolyline> = Vec::new();
    let mut current_anchors: Vec<&PathAnchor> = Vec::new();

    let flush = |anchors: &mut Vec<&PathAnchor>, out: &mut Vec<SubpathPolyline>| {
        let Some(first) = anchors.first().copied() else {
            return;
        };
        let mut points = vec![Point2D {
            x: first.x,
            y: first.y,
        }];
        for pair in anchors.windows(2) {
            append_flattened_segment(pair[0], pair[1], &mut points);
        }
        if path.closed && anchors.len() >= 2 {
            if let Some(last) = anchors.last().copied() {
                if last.handle_out.is_some() || first.handle_in.is_some() {
                    append_flattened_segment(last, first, &mut points);
                } else {
                    points.push(Point2D {
                        x: first.x,
                        y: first.y,
                    });
                }
            }
        }
        out.push(SubpathPolyline {
            points,
            closed: path.closed,
        });
        anchors.clear();
    };

    for (idx, anchor) in path.anchors.iter().enumerate() {
        if !is_finite_point(anchor.x, anchor.y) {
            continue;
        }
        if idx > 0 && is_subpath_break(anchor) && !current_anchors.is_empty() {
            flush(&mut current_anchors, &mut subpaths);
        }
        current_anchors.push(anchor);
    }
    flush(&mut current_anchors, &mut subpaths);
    subpaths
}

/// Computes a tight world bounding box encompassing `fallback` and all finite path anchors/handles.
pub(crate) fn vector_path_control_bounds(path: &VectorPathData, fallback: Rect) -> Option<Rect> {
    let mut min_x = f32::INFINITY;
    let mut min_y = f32::INFINITY;
    let mut max_x = f32::NEG_INFINITY;
    let mut max_y = f32::NEG_INFINITY;

    let mut include = |x: f32, y: f32| {
        if is_finite_point(x, y) {
            min_x = min_x.min(x);
            min_y = min_y.min(y);
            max_x = max_x.max(x);
            max_y = max_y.max(y);
        }
    };

    if is_finite_rect(fallback) && (fallback.width > 0.0 || fallback.height > 0.0) {
        include(fallback.x, fallback.y);
        include(fallback.right(), fallback.bottom());
    }
    for anchor in &path.anchors {
        include(anchor.x, anchor.y);
        if let Some(hi) = anchor.handle_in {
            include(hi.x, hi.y);
        }
        if let Some(ho) = anchor.handle_out {
            include(ho.x, ho.y);
        }
    }

    if min_x.is_finite() && min_y.is_finite() && max_x.is_finite() && max_y.is_finite() {
        Some(Rect::new(min_x, min_y, max_x - min_x, max_y - min_y))
    } else if is_finite_rect(fallback) {
        Some(fallback)
    } else {
        None
    }
}

/// Evaluates the world position along `path` at normalized arc-length parameter `t` in `0.0..=1.0`.
pub(crate) fn sample_path_at_t(path: &VectorPathData, t: f64) -> Option<Point2D> {
    let subpaths = flatten_vector_path(path);
    if subpaths.is_empty() {
        return None;
    }
    let clamped_t = if t.is_finite() {
        t.clamp(0.0, 1.0)
    } else {
        0.0
    };

    let mut total_len = 0.0f64;
    for sp in &subpaths {
        for seg in sp.points.windows(2) {
            total_len += point_distance(seg[0].x, seg[0].y, seg[1].x, seg[1].y) as f64;
        }
    }

    if total_len <= f64::EPSILON {
        return subpaths.first().and_then(|sp| sp.points.first().copied());
    }

    let target = clamped_t * total_len;
    let mut accum = 0.0f64;
    let mut last_pt = None;
    for sp in &subpaths {
        for seg in sp.points.windows(2) {
            let a = seg[0];
            let b = seg[1];
            let seg_len = point_distance(a.x, a.y, b.x, b.y) as f64;
            last_pt = Some(b);
            if seg_len <= f64::EPSILON {
                continue;
            }
            if accum + seg_len >= target {
                let frac = ((target - accum) / seg_len).clamp(0.0, 1.0) as f32;
                return Some(Point2D {
                    x: a.x + (b.x - a.x) * frac,
                    y: a.y + (b.y - a.y) * frac,
                });
            }
            accum += seg_len;
        }
    }

    last_pt
}

fn point_in_closed_subpaths(subpaths: &[SubpathPolyline], px: f32, py: f32) -> bool {
    let mut inside = false;
    for sp in subpaths {
        if !sp.closed || sp.points.len() < 3 {
            continue;
        }
        for seg in sp.points.windows(2) {
            let a = seg[0];
            let b = seg[1];
            let crosses = (a.y > py) != (b.y > py);
            if crosses {
                let dy = b.y - a.y;
                if dy.abs() > f32::EPSILON {
                    let intersect_x = a.x + (py - a.y) * (b.x - a.x) / dy;
                    if px < intersect_x {
                        inside = !inside;
                    }
                }
            }
        }
    }
    inside
}

/// Returns the Euclidean distance from `(px, py)` to the centerline (or `0.0` inside a filled closed path).
pub(crate) fn distance_to_vector_path(
    path: &VectorPathData,
    filled: bool,
    fallback_bounds: Rect,
    px: f32,
    py: f32,
) -> f32 {
    let subpaths = flatten_vector_path(path);
    if subpaths.is_empty() {
        return if is_finite_rect(fallback_bounds) {
            point_to_rect_distance(fallback_bounds, px, py)
        } else {
            f32::INFINITY
        };
    }

    if filled && path.closed && point_in_closed_subpaths(&subpaths, px, py) {
        return 0.0;
    }

    let mut min_dist = f32::INFINITY;
    for sp in &subpaths {
        if sp.points.len() == 1 {
            let p = sp.points[0];
            min_dist = min_dist.min(point_distance(px, py, p.x, p.y));
            continue;
        }
        for seg in sp.points.windows(2) {
            let d = point_to_segment_distance(px, py, seg[0].x, seg[0].y, seg[1].x, seg[1].y);
            min_dist = min_dist.min(d);
        }
    }
    min_dist
}

/// Returns the visual-mass centroid when it differs meaningfully from the geometric bbox center.
///
/// Covers triangles/polygons, stars, arrows, and non-symmetric vector paths (e.g., play icons)
/// so snapping can offer subtle `"optical-center"` alignment hints.
pub(crate) fn optical_center(kind: &NodeKind, bounds: Rect) -> Option<Point2D> {
    if !is_finite_rect(bounds) || bounds.width <= 0.0 || bounds.height <= 0.0 {
        return None;
    }
    let geo = bounds.center();
    let candidate = match kind {
        NodeKind::Shape(ShapeKind::Polygon { sides, .. }) => {
            if *sides < 3 {
                return None;
            }
            let cx = bounds.x + bounds.width * 0.5;
            let cy = bounds.y + bounds.height * 0.5;
            let rx = bounds.width * 0.5;
            let ry = bounds.height * 0.5;
            let verts: Vec<Point2D> = (0..*sides)
                .map(|i| {
                    let angle = -FRAC_PI_2 + TAU * (i as f32 / *sides as f32);
                    Point2D {
                        x: cx + rx * angle.cos(),
                        y: cy + ry * angle.sin(),
                    }
                })
                .collect();
            let centroid = polygon_area_centroid(&verts)?;
            let (min_x, max_x, min_y, max_y) = vertex_bounds(&verts)?;
            let tight_cx = (min_x + max_x) * 0.5;
            let tight_cy = (min_y + max_y) * 0.5;
            Some(Point2D {
                x: geo.x + (centroid.x - tight_cx),
                y: geo.y + (centroid.y - tight_cy),
            })
        }
        NodeKind::Shape(ShapeKind::Star {
            points,
            inner_ratio,
        }) => {
            if *points < 3 {
                return None;
            }
            let ratio = if inner_ratio.is_finite() {
                inner_ratio.clamp(0.05, 0.99)
            } else {
                0.5
            };
            let cx = bounds.x + bounds.width * 0.5;
            let cy = bounds.y + bounds.height * 0.5;
            let rx = bounds.width * 0.5;
            let ry = bounds.height * 0.5;
            let total = points.saturating_mul(2);
            let verts: Vec<Point2D> = (0..total)
                .map(|i| {
                    let r_scale = if i % 2 == 0 { 1.0 } else { ratio };
                    let angle = -FRAC_PI_2 + TAU * (i as f32 / total as f32);
                    Point2D {
                        x: cx + rx * r_scale * angle.cos(),
                        y: cy + ry * r_scale * angle.sin(),
                    }
                })
                .collect();
            let centroid = polygon_area_centroid(&verts)?;
            let (min_x, max_x, min_y, max_y) = vertex_bounds(&verts)?;
            let tight_cx = (min_x + max_x) * 0.5;
            let tight_cy = (min_y + max_y) * 0.5;
            Some(Point2D {
                x: geo.x + (centroid.x - tight_cx),
                y: geo.y + (centroid.y - tight_cy),
            })
        }
        NodeKind::Shape(ShapeKind::Arrow {
            head_width,
            head_length,
        }) => {
            let safe_hw = if head_width.is_finite() {
                head_width.clamp(0.0, bounds.height)
            } else {
                bounds.height
            };
            let safe_hl = if head_length.is_finite() {
                head_length.clamp(0.0, bounds.width)
            } else {
                bounds.width * 0.35
            };
            let shaft_h = (safe_hw * 0.4).min(bounds.height);
            let shaft_half = shaft_h * 0.5;
            let head_half = (safe_hw * 0.5).max(shaft_half);
            let cy = bounds.y + bounds.height * 0.5;
            let shaft_end_x = (bounds.right() - safe_hl).max(bounds.x);
            let verts = [
                Point2D {
                    x: bounds.x,
                    y: cy - shaft_half,
                },
                Point2D {
                    x: shaft_end_x,
                    y: cy - shaft_half,
                },
                Point2D {
                    x: shaft_end_x,
                    y: cy - head_half,
                },
                Point2D {
                    x: bounds.right(),
                    y: cy,
                },
                Point2D {
                    x: shaft_end_x,
                    y: cy + head_half,
                },
                Point2D {
                    x: shaft_end_x,
                    y: cy + shaft_half,
                },
                Point2D {
                    x: bounds.x,
                    y: cy + shaft_half,
                },
            ];
            polygon_area_centroid(&verts)
        }
        NodeKind::Path(path) => {
            let subpaths = flatten_vector_path(path);
            let first = subpaths.first()?;
            if path.closed && first.points.len() >= 3 {
                polygon_area_centroid(&first.points)
            } else if !first.points.is_empty() {
                let mut sx = 0.0f32;
                let mut sy = 0.0f32;
                for p in &first.points {
                    sx += p.x;
                    sy += p.y;
                }
                let n = first.points.len() as f32;
                Some(Point2D {
                    x: sx / n,
                    y: sy / n,
                })
            } else {
                None
            }
        }
        _ => None,
    }?;

    if !is_finite_point(candidate.x, candidate.y) {
        return None;
    }
    if (candidate.x - geo.x).abs() > MIN_OPTICAL_OFFSET
        || (candidate.y - geo.y).abs() > MIN_OPTICAL_OFFSET
    {
        Some(candidate)
    } else {
        None
    }
}

fn vertex_bounds(verts: &[Point2D]) -> Option<(f32, f32, f32, f32)> {
    let first = verts.first()?;
    let (mut min_x, mut max_x, mut min_y, mut max_y) = (first.x, first.x, first.y, first.y);
    for p in &verts[1..] {
        min_x = min_x.min(p.x);
        max_x = max_x.max(p.x);
        min_y = min_y.min(p.y);
        max_y = max_y.max(p.y);
    }
    Some((min_x, max_x, min_y, max_y))
}

fn polygon_area_centroid(verts: &[Point2D]) -> Option<Point2D> {
    if verts.len() < 3 {
        return None;
    }
    let mut double_area = 0.0f64;
    let mut cx = 0.0f64;
    let mut cy = 0.0f64;
    let n = verts.len();
    for i in 0..n {
        let a = verts[i];
        let b = verts[(i + 1) % n];
        let cross = (a.x as f64) * (b.y as f64) - (b.x as f64) * (a.y as f64);
        double_area += cross;
        cx += (a.x as f64 + b.x as f64) * cross;
        cy += (a.y as f64 + b.y as f64) * cross;
    }
    if double_area.abs() <= 1e-6 || !double_area.is_finite() {
        return None;
    }
    let factor = 1.0 / (3.0 * double_area);
    let ox = (cx * factor) as f32;
    let oy = (cy * factor) as f32;
    if is_finite_point(ox, oy) {
        Some(Point2D { x: ox, y: oy })
    } else {
        None
    }
}

/// Generates interactive `LAYOUT_HANDLES` positions (corner-radius dots, padding bands, gap strips).
pub(crate) fn layout_handle_points(
    scene: &Scene,
    key: NodeKey,
    hot: &HotNode,
    kind: &NodeKind,
) -> Vec<Point2D> {
    let mut handles = Vec::new();
    let bounds = hot.bounds;
    if !is_finite_rect(bounds) || bounds.width <= 0.0 || bounds.height <= 0.0 {
        return handles;
    }
    let Some(warm) = scene.warm.get(key) else {
        return handles;
    };

    // Corner-radius dots for frames and rectangles large enough to avoid crowding the center.
    let corner_radii = match kind {
        NodeKind::Frame { .. } => Some(warm.resolved_style.corner_radii),
        NodeKind::Shape(ShapeKind::Rectangle { corner_radii }) => Some(*corner_radii),
        _ => None,
    };
    if let Some(radii) = corner_radii {
        let min_dim = bounds.width.min(bounds.height);
        if min_dim >= CORNER_HANDLE_MIN_DIM {
            let max_inset = (min_dim * 0.5 - 4.0).max(CORNER_HANDLE_DEFAULT_INSET);
            let inset = |raw: f32| {
                let safe = if raw.is_finite() { raw.max(0.0) } else { 0.0 };
                safe.max(CORNER_HANDLE_DEFAULT_INSET).min(max_inset)
            };
            let [tl, tr, br, bl] = [
                inset(radii[0]),
                inset(radii[1]),
                inset(radii[2]),
                inset(radii[3]),
            ];
            handles.push(Point2D {
                x: bounds.x + tl,
                y: bounds.y + tl,
            });
            handles.push(Point2D {
                x: bounds.right() - tr,
                y: bounds.y + tr,
            });
            handles.push(Point2D {
                x: bounds.right() - br,
                y: bounds.bottom() - br,
            });
            handles.push(Point2D {
                x: bounds.x + bl,
                y: bounds.bottom() - bl,
            });
        }
    }

    // Padding handles centered inside non-zero padding bands.
    let is_container = matches!(
        kind,
        NodeKind::Artboard { .. } | NodeKind::Frame { .. } | NodeKind::Section { .. }
    );
    if is_container {
        let pad = warm.layout.padding;
        let center = bounds.center();
        if pad.top.is_finite() && pad.top > 0.0 {
            handles.push(Point2D {
                x: center.x,
                y: bounds.y + (pad.top * 0.5).min(bounds.height * 0.5),
            });
        }
        if pad.bottom.is_finite() && pad.bottom > 0.0 {
            handles.push(Point2D {
                x: center.x,
                y: bounds.bottom() - (pad.bottom * 0.5).min(bounds.height * 0.5),
            });
        }
        if pad.left.is_finite() && pad.left > 0.0 {
            handles.push(Point2D {
                x: bounds.x + (pad.left * 0.5).min(bounds.width * 0.5),
                y: center.y,
            });
        }
        if pad.right.is_finite() && pad.right > 0.0 {
            handles.push(Point2D {
                x: bounds.right() - (pad.right * 0.5).min(bounds.width * 0.5),
                y: center.y,
            });
        }

        // Gap handles positioned between consecutive visible layout children.
        let gap_col = if warm.layout.gap_col.is_finite() {
            warm.layout.gap_col.max(0.0)
        } else {
            0.0
        };
        let gap_row = if warm.layout.gap_row.is_finite() {
            warm.layout.gap_row.max(0.0)
        } else {
            0.0
        };
        if (gap_col > 0.0 || gap_row > 0.0) && hot.children.len() >= 2 {
            let mut child_rects: Vec<Rect> = hot
                .children
                .iter()
                .filter_map(|&ck| {
                    let ch = scene.hot.get(ck)?;
                    let cw = scene.warm.get(ck)?;
                    if !ch.visible
                        || matches!(cw.kind, NodeKind::Annotation(_) | NodeKind::Slice(_))
                        || !is_finite_rect(ch.bounds)
                    {
                        return None;
                    }
                    Some(ch.bounds)
                })
                .collect();

            if gap_col > 0.0 && child_rects.len() >= 2 {
                child_rects.sort_by(|a, b| a.x.total_cmp(&b.x).then_with(|| a.y.total_cmp(&b.y)));
                for pair in child_rects.windows(2) {
                    let (a, b) = (pair[0], pair[1]);
                    let overlap_top = a.y.max(b.y);
                    let overlap_bot = a.bottom().min(b.bottom());
                    if overlap_bot > overlap_top && b.x > a.right() {
                        handles.push(Point2D {
                            x: (a.right() + b.x) * 0.5,
                            y: (overlap_top + overlap_bot) * 0.5,
                        });
                    }
                }
            }
            if gap_row > 0.0 && child_rects.len() >= 2 {
                child_rects.sort_by(|a, b| a.y.total_cmp(&b.y).then_with(|| a.x.total_cmp(&b.x)));
                for pair in child_rects.windows(2) {
                    let (a, b) = (pair[0], pair[1]);
                    let overlap_left = a.x.max(b.x);
                    let overlap_right = a.right().min(b.right());
                    if overlap_right > overlap_left && b.y > a.bottom() {
                        handles.push(Point2D {
                            x: (overlap_left + overlap_right) * 0.5,
                            y: (a.bottom() + b.y) * 0.5,
                        });
                    }
                }
            }
        }
    }

    handles
}
