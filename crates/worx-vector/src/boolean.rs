use std::collections::{BTreeMap, BTreeSet, HashMap};
use std::f64::consts::TAU;

use kurbo::{Point, Vec2};
use serde::{Deserialize, Serialize};
use worx_core::{EngineError, EngineResult, VectorPathData};

use crate::geometry::{
    bezpath_to_vector_path_data, dedup_points, flatten_bezpath_subpaths, polygon_to_bezpath,
    signed_area, vector_path_to_bezpath,
};

const BOOLEAN_FLATTEN_TOL: f64 = 0.25;
const PARAM_EPS: f64 = 1e-7;
const COORD_SNAP_EPS: f64 = 1e-5;
const GRID_CELL: f64 = 1e-4;
const MIN_AREA: f64 = 1e-5;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum BooleanOp {
    Union,
    Subtract,
    Intersect,
    Exclude,
}

#[derive(Clone, Copy, Debug)]
struct Segment {
    p0: Point,
    p1: Point,
}

impl Segment {
    #[inline]
    fn bbox(&self) -> (f64, f64, f64, f64) {
        (
            self.p0.x.min(self.p1.x),
            self.p0.y.min(self.p1.y),
            self.p0.x.max(self.p1.x),
            self.p0.y.max(self.p1.y),
        )
    }
}

/// Computes a pure-Rust planar polygon boolean (`Union`, `Subtract`, `Intersect`, `Exclude`) over
/// flattened `kurbo` contours.
///
/// - `Union` on non-overlapping paths merges both subpaths using `SUBPATH_BREAK_MARKER`.
/// - `Intersect` on non-overlapping paths returns `Err(EngineError::EmptyBooleanResult)`.
pub fn boolean_op(
    a: &VectorPathData,
    b: &VectorPathData,
    op: BooleanOp,
) -> EngineResult<VectorPathData> {
    let rings_a = extract_closed_rings(a);
    let rings_b = extract_closed_rings(b);

    if rings_a.is_empty() && rings_b.is_empty() {
        return Err(EngineError::EmptyBooleanResult);
    }
    if rings_a.is_empty() {
        return match op {
            BooleanOp::Union | BooleanOp::Exclude => rings_to_path_data(&rings_b, b),
            BooleanOp::Subtract | BooleanOp::Intersect => Err(EngineError::EmptyBooleanResult),
        };
    }
    if rings_b.is_empty() {
        return match op {
            BooleanOp::Union | BooleanOp::Subtract | BooleanOp::Exclude => {
                rings_to_path_data(&rings_a, a)
            }
            BooleanOp::Intersect => Err(EngineError::EmptyBooleanResult),
        };
    }

    let bbox_a = rings_bbox(&rings_a);
    let bbox_b = rings_bbox(&rings_b);
    let disjoint = bbox_a.2 < bbox_b.0 - COORD_SNAP_EPS
        || bbox_b.2 < bbox_a.0 - COORD_SNAP_EPS
        || bbox_a.3 < bbox_b.1 - COORD_SNAP_EPS
        || bbox_b.3 < bbox_a.1 - COORD_SNAP_EPS;

    if disjoint {
        return match op {
            BooleanOp::Union | BooleanOp::Exclude => {
                let mut merged = rings_a;
                merged.extend(rings_b);
                rings_to_path_data(&merged, a)
            }
            BooleanOp::Subtract => rings_to_path_data(&rings_a, a),
            BooleanOp::Intersect => Err(EngineError::EmptyBooleanResult),
        };
    }

    let mut all_segs: Vec<Segment> = Vec::new();
    for ring in rings_a.iter().chain(rings_b.iter()) {
        for i in 0..ring.len() {
            let p0 = ring[i];
            let p1 = ring[(i + 1) % ring.len()];
            if (p1 - p0).hypot() > COORD_SNAP_EPS {
                all_segs.push(Segment { p0, p1 });
            }
        }
    }

    if all_segs.is_empty() {
        return Err(EngineError::EmptyBooleanResult);
    }

    // 1. Find all pairwise split parameters (crossings, T-junctions, collinear overlaps).
    let seg_count = all_segs.len();
    let bboxes: Vec<(f64, f64, f64, f64)> = all_segs.iter().map(Segment::bbox).collect();
    let mut splits: Vec<Vec<f64>> = vec![vec![0.0, 1.0]; seg_count];

    for i in 0..seg_count {
        for j in (i + 1)..seg_count {
            if !bboxes_overlap(bboxes[i], bboxes[j], COORD_SNAP_EPS) {
                continue;
            }
            let (left, right) = splits.split_at_mut(j);
            collect_segment_splits(all_segs[i], all_segs[j], &mut left[i], &mut right[0]);
        }
    }

    // 2. Snap endpoints into canonical vertex IDs and deduplicate undirected atomic edges.
    let mut pool = VertexPool::new();
    let mut seen_undirected: BTreeSet<(usize, usize)> = BTreeSet::new();
    let mut atomic_edges: Vec<(usize, usize)> = Vec::new();

    for (i, seg) in all_segs.iter().enumerate() {
        let ts = &mut splits[i];
        ts.sort_by(f64::total_cmp);
        let mut dedup_t: Vec<f64> = Vec::with_capacity(ts.len());
        for &t in ts.iter() {
            let clamped = t.clamp(0.0, 1.0);
            if dedup_t
                .last()
                .is_none_or(|prev| (clamped - *prev) > PARAM_EPS)
            {
                dedup_t.push(clamped);
            }
        }

        let d = seg.p1 - seg.p0;
        for win in dedup_t.windows(2) {
            let t0 = win[0];
            let t1 = win[1];
            let p0 = seg.p0 + d * t0;
            let p1 = seg.p0 + d * t1;
            if (p1 - p0).hypot() <= COORD_SNAP_EPS {
                continue;
            }
            let v0 = pool.intern(p0);
            let v1 = pool.intern(p1);
            if v0 == v1 {
                continue;
            }
            let key = if v0 < v1 { (v0, v1) } else { (v1, v0) };
            if seen_undirected.insert(key) {
                atomic_edges.push((v0, v1));
            }
        }
    }

    // Precompute bounding boxes of atomic edges for fast midpoint clearance calculation.
    let atomic_segs: Vec<Segment> = atomic_edges
        .iter()
        .map(|&(v0, v1)| Segment {
            p0: pool.vertices[v0],
            p1: pool.vertices[v1],
        })
        .collect();
    let atomic_bboxes: Vec<(f64, f64, f64, f64)> = atomic_segs.iter().map(Segment::bbox).collect();

    // 3. Classify each atomic edge using left/right midpoint probes against shapes A and B.
    // Surviving directed edges always have the boolean result interior strictly on their LEFT
    // (math coordinates: left normal = (-dy, dx)).
    let mut kept_edges: Vec<(usize, usize)> = Vec::new();
    for (idx, &(v0, v1)) in atomic_edges.iter().enumerate() {
        let seg = atomic_segs[idx];
        let dir = seg.p1 - seg.p0;
        let len = dir.hypot();
        if len <= COORD_SNAP_EPS {
            continue;
        }
        let u = dir / len;
        let n_left = Vec2::new(-u.y, u.x);
        let mid = Point::new((seg.p0.x + seg.p1.x) * 0.5, (seg.p0.y + seg.p1.y) * 0.5);

        let max_eps = (len * 0.1).min(1e-3);
        let mut min_dist = max_eps * 4.0;
        let probe_box = (
            mid.x - min_dist,
            mid.y - min_dist,
            mid.x + min_dist,
            mid.y + min_dist,
        );
        for (other_idx, &ob) in atomic_bboxes.iter().enumerate() {
            if other_idx == idx || !bboxes_overlap(probe_box, ob, 0.0) {
                continue;
            }
            let dist = point_to_segment_dist(mid, atomic_segs[other_idx]);
            if dist < min_dist {
                min_dist = dist;
            }
        }
        let eps = (min_dist * 0.25).min(max_eps).max(1e-9);

        let p_left = mid + n_left * eps;
        let p_right = mid - n_left * eps;

        let out_left = eval_op(
            point_in_rings(p_left, &rings_a),
            point_in_rings(p_left, &rings_b),
            op,
        );
        let out_right = eval_op(
            point_in_rings(p_right, &rings_a),
            point_in_rings(p_right, &rings_b),
            op,
        );

        match (out_left, out_right) {
            (true, false) => kept_edges.push((v0, v1)),
            (false, true) => kept_edges.push((v1, v0)),
            _ => {}
        }
    }

    if kept_edges.is_empty() {
        return Err(EngineError::EmptyBooleanResult);
    }

    // 4. Chain directed edges into closed loops, resolving shared pinch vertices by sharpest-left turn.
    let loops = chain_directed_loops(&kept_edges, &pool.vertices);
    if loops.is_empty() {
        return Err(EngineError::EmptyBooleanResult);
    }

    rings_to_path_data(&loops, a)
}

#[inline]
fn eval_op(in_a: bool, in_b: bool, op: BooleanOp) -> bool {
    match op {
        BooleanOp::Union => in_a || in_b,
        BooleanOp::Subtract => in_a && !in_b,
        BooleanOp::Intersect => in_a && in_b,
        BooleanOp::Exclude => in_a ^ in_b,
    }
}

fn extract_closed_rings(path: &VectorPathData) -> Vec<Vec<Point>> {
    if path.anchors.is_empty() {
        return Vec::new();
    }
    let bp = vector_path_to_bezpath(path);
    flatten_bezpath_subpaths(&bp, BOOLEAN_FLATTEN_TOL)
        .into_iter()
        .filter_map(|(pts, _)| {
            let clean = dedup_points(pts, true);
            if clean.len() >= 3 && signed_area(&clean).abs() > MIN_AREA {
                Some(clean)
            } else {
                None
            }
        })
        .collect()
}

fn rings_bbox(rings: &[Vec<Point>]) -> (f64, f64, f64, f64) {
    let mut min_x = f64::INFINITY;
    let mut min_y = f64::INFINITY;
    let mut max_x = f64::NEG_INFINITY;
    let mut max_y = f64::NEG_INFINITY;
    for ring in rings {
        for p in ring {
            min_x = min_x.min(p.x);
            min_y = min_y.min(p.y);
            max_x = max_x.max(p.x);
            max_y = max_y.max(p.y);
        }
    }
    (min_x, min_y, max_x, max_y)
}

#[inline]
fn bboxes_overlap(a: (f64, f64, f64, f64), b: (f64, f64, f64, f64), pad: f64) -> bool {
    a.0 <= b.2 + pad && a.2 >= b.0 - pad && a.1 <= b.3 + pad && a.3 >= b.1 - pad
}

fn collect_segment_splits(
    a: Segment,
    b: Segment,
    splits_a: &mut Vec<f64>,
    splits_b: &mut Vec<f64>,
) {
    let da = a.p1 - a.p0;
    let db = b.p1 - b.p0;
    let len_a = da.hypot();
    let len_b = db.hypot();
    if len_a <= COORD_SNAP_EPS || len_b <= COORD_SNAP_EPS {
        return;
    }

    let denom = da.cross(db);
    let tol_parallel = 1e-9 * len_a * len_b;

    if denom.abs() > tol_parallel {
        let diff = b.p0 - a.p0;
        let t = diff.cross(db) / denom;
        let u = diff.cross(da) / denom;
        let t_slack = COORD_SNAP_EPS / len_a;
        let u_slack = COORD_SNAP_EPS / len_b;
        if t >= -t_slack && t <= 1.0 + t_slack && u >= -u_slack && u <= 1.0 + u_slack {
            if t > PARAM_EPS && t < 1.0 - PARAM_EPS {
                splits_a.push(t);
            }
            if u > PARAM_EPS && u < 1.0 - PARAM_EPS {
                splits_b.push(u);
            }
        }
    } else {
        // Collinear / parallel segments: check perpendicular distance and project endpoints.
        let perp_dist = (b.p0 - a.p0).cross(da).abs() / len_a;
        if perp_dist <= COORD_SNAP_EPS {
            let da_sq = da.dot(da);
            let db_sq = db.dot(db);
            for p in [b.p0, b.p1] {
                let t = (p - a.p0).dot(da) / da_sq;
                if t > PARAM_EPS && t < 1.0 - PARAM_EPS {
                    splits_a.push(t);
                }
            }
            for p in [a.p0, a.p1] {
                let u = (p - b.p0).dot(db) / db_sq;
                if u > PARAM_EPS && u < 1.0 - PARAM_EPS {
                    splits_b.push(u);
                }
            }
        }
    }
}

fn point_to_segment_dist(p: Point, seg: Segment) -> f64 {
    let d = seg.p1 - seg.p0;
    let len_sq = d.dot(d);
    if len_sq <= 1e-18 {
        return (p - seg.p0).hypot();
    }
    let t = ((p - seg.p0).dot(d) / len_sq).clamp(0.0, 1.0);
    let proj = seg.p0 + d * t;
    (p - proj).hypot()
}

/// Even-odd point-in-polygon classification over multiple rings (handles holes natively).
fn point_in_rings(p: Point, rings: &[Vec<Point>]) -> bool {
    let mut inside = false;
    for ring in rings {
        let n = ring.len();
        for i in 0..n {
            let a = ring[i];
            let b = ring[(i + 1) % n];
            let straddles = (a.y > p.y) != (b.y > p.y);
            if straddles {
                let x_cross = a.x + (p.y - a.y) * (b.x - a.x) / (b.y - a.y);
                if p.x < x_cross {
                    inside = !inside;
                }
            }
        }
    }
    inside
}

struct VertexPool {
    vertices: Vec<Point>,
    grid: HashMap<(i64, i64), Vec<usize>>,
}

impl VertexPool {
    fn new() -> Self {
        Self {
            vertices: Vec::new(),
            grid: HashMap::new(),
        }
    }

    fn cell(p: Point) -> (i64, i64) {
        (
            (p.x / GRID_CELL).floor() as i64,
            (p.y / GRID_CELL).floor() as i64,
        )
    }

    fn intern(&mut self, p: Point) -> usize {
        let (cx, cy) = Self::cell(p);
        for dx in -1..=1 {
            for dy in -1..=1 {
                if let Some(bucket) = self.grid.get(&(cx + dx, cy + dy)) {
                    for &vid in bucket {
                        if (self.vertices[vid] - p).hypot() <= COORD_SNAP_EPS {
                            return vid;
                        }
                    }
                }
            }
        }
        let id = self.vertices.len();
        self.vertices.push(p);
        self.grid.entry((cx, cy)).or_default().push(id);
        id
    }
}

fn chain_directed_loops(edges: &[(usize, usize)], vertices: &[Point]) -> Vec<Vec<Point>> {
    let mut outgoing: BTreeMap<usize, Vec<usize>> = BTreeMap::new();
    for (idx, &(u, _)) in edges.iter().enumerate() {
        outgoing.entry(u).or_default().push(idx);
    }

    let mut used = vec![false; edges.len()];
    let mut loops: Vec<Vec<Point>> = Vec::new();
    let max_steps = edges.len().saturating_add(2);

    for start_idx in 0..edges.len() {
        if used[start_idx] {
            continue;
        }
        let (start_u, first_v) = edges[start_idx];
        used[start_idx] = true;

        let mut pts = vec![vertices[start_u], vertices[first_v]];
        let mut prev_u = start_u;
        let mut curr = first_v;
        let mut closed_ok = false;

        for _ in 0..max_steps {
            if curr == start_u {
                closed_ok = true;
                break;
            }
            let Some(candidates) = outgoing.get(&curr) else {
                break;
            };
            let back_angle = (vertices[prev_u] - vertices[curr]).atan2();
            let mut best_edge: Option<usize> = None;
            let mut best_turn = f64::INFINITY;

            for &ei in candidates {
                if used[ei] {
                    continue;
                }
                let next_v = edges[ei].1;
                let out_angle = (vertices[next_v] - vertices[curr]).atan2();
                // Pick the smallest clockwise sweep from `back` toward the LEFT (interior) side.
                let mut turn = back_angle - out_angle;
                while turn <= 0.0 {
                    turn += TAU;
                }
                while turn > TAU {
                    turn -= TAU;
                }
                if turn < best_turn {
                    best_turn = turn;
                    best_edge = Some(ei);
                }
            }

            let Some(next_ei) = best_edge else {
                break;
            };
            used[next_ei] = true;
            prev_u = curr;
            curr = edges[next_ei].1;
            if curr != start_u {
                pts.push(vertices[curr]);
            } else {
                closed_ok = true;
                break;
            }
        }

        if !closed_ok {
            continue;
        }
        let simplified = simplify_collinear(&pts);
        if simplified.len() >= 3 && signed_area(&simplified).abs() > MIN_AREA {
            loops.push(simplified);
        }
    }

    loops
}

fn simplify_collinear(pts: &[Point]) -> Vec<Point> {
    let mut current = dedup_points(pts.to_vec(), true);
    if current.len() < 3 {
        return current;
    }

    loop {
        let n = current.len();
        if n < 3 {
            break;
        }
        let mut next = Vec::with_capacity(n);
        let mut removed = false;
        for i in 0..n {
            let prev = current[(i + n - 1) % n];
            let curr = current[i];
            let nxt = current[(i + 1) % n];
            let v1 = curr - prev;
            let v2 = nxt - curr;
            let l1 = v1.hypot();
            let l2 = v2.hypot();
            if l1 <= COORD_SNAP_EPS || l2 <= COORD_SNAP_EPS {
                removed = true;
                continue;
            }
            let cross = v1.cross(v2).abs();
            let dot = v1.dot(v2);
            if cross <= 1e-6 * l1 * l2 && dot >= 0.0 {
                removed = true;
                continue;
            }
            next.push(curr);
        }
        current = next;
        if !removed {
            break;
        }
    }

    current
}

fn rings_to_path_data(
    rings: &[Vec<Point>],
    template: &VectorPathData,
) -> EngineResult<VectorPathData> {
    if rings.is_empty() {
        return Err(EngineError::EmptyBooleanResult);
    }
    let mut bp = kurbo::BezPath::new();
    for ring in rings {
        let ring_bp = polygon_to_bezpath(ring, true);
        bp.extend(ring_bp.elements().iter().copied());
    }
    let mut out = bezpath_to_vector_path_data(&bp, template);
    out.closed = true;
    out.width_stops.clear();
    Ok(out)
}
