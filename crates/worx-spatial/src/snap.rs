use std::collections::{BTreeMap, HashSet};

use worx_core::{GuideOrientation, NodeId, NodeKey, NodeKind, Rect, Scene};
use worx_render_ir::SnapGuide;

use crate::geometry::{is_finite_rect, optical_center, sanitize_zoom};

const SNAP_THRESHOLD_DP: f32 = 6.0;
const GLOBAL_GUIDE_SPAN_PAD: f32 = 100.0;

#[derive(Clone, Debug)]
struct SnapTarget {
    bounds: Rect,
    optical: Option<worx_core::Point2D>,
    is_artboard: bool,
}

#[derive(Clone, Copy, Debug)]
struct GapMatch {
    gap: f32,
    span_start: f32,
    span_end: f32,
    axis_pos: f32,
}

pub(crate) fn compute_snap_guides(
    scene: &Scene,
    moving_bounds: Rect,
    exclude_ids: &[NodeId],
    spacing_tokens_px: &[(&str, f32)],
    zoom: f32,
    snap_disabled: bool,
) -> Vec<SnapGuide> {
    if snap_disabled || !is_finite_rect(moving_bounds) {
        return Vec::new();
    }

    let safe_zoom = sanitize_zoom(zoom);
    let threshold = SNAP_THRESHOLD_DP / safe_zoom;
    let exclude: HashSet<NodeId> = exclude_ids.iter().copied().collect();

    let mut targets = Vec::new();
    let mut visited = HashSet::new();
    for &root_key in &scene.roots {
        collect_snap_targets(scene, root_key, true, &exclude, &mut visited, &mut targets);
    }

    let m_left = moving_bounds.x;
    let m_right = moving_bounds.right();
    let m_cx = moving_bounds.center().x;
    let m_top = moving_bounds.y;
    let m_bottom = moving_bounds.bottom();
    let m_cy = moving_bounds.center().y;

    // If dragging a single known non-square/triangular node, compute its optical center offset
    // relative to its geometric bbox center so it can optically align with target centers.
    let moving_optical_offset = if exclude_ids.len() == 1 {
        let moving_id = exclude_ids[0];
        scene.key_for_id(moving_id).and_then(|key| {
            let hot = scene.hot.get(key)?;
            let warm = scene.warm.get(key)?;
            let opt = optical_center(&warm.kind, hot.bounds)?;
            let geo = hot.bounds.center();
            Some((opt.x - geo.x, opt.y - geo.y))
        })
    } else {
        None
    };

    let mut raw_guides: Vec<SnapGuide> = Vec::new();

    let mut nearest_left: Option<GapMatch> = None;
    let mut nearest_right: Option<GapMatch> = None;
    let mut nearest_top: Option<GapMatch> = None;
    let mut nearest_bottom: Option<GapMatch> = None;

    for target in &targets {
        let tb = target.bounds;
        let t_left = tb.x;
        let t_right = tb.right();
        let t_cx = tb.center().x;
        let t_top = tb.y;
        let t_bottom = tb.bottom();
        let t_cy = tb.center().y;

        let v_start = moving_bounds.y.min(tb.y);
        let v_end = moving_bounds.bottom().max(tb.bottom());
        let h_start = moving_bounds.x.min(tb.x);
        let h_end = moving_bounds.right().max(tb.right());

        // Vertical edge snaps (left/right).
        if (m_left - t_left).abs() <= threshold || (m_right - t_left).abs() <= threshold {
            raw_guides.push(SnapGuide {
                is_vertical: true,
                position: t_left,
                source_label: "edge-left".to_string(),
                start: v_start,
                end: v_end,
            });
        }
        if (m_left - t_right).abs() <= threshold || (m_right - t_right).abs() <= threshold {
            raw_guides.push(SnapGuide {
                is_vertical: true,
                position: t_right,
                source_label: "edge-right".to_string(),
                start: v_start,
                end: v_end,
            });
        }

        // Horizontal edge snaps (top/bottom).
        if (m_top - t_top).abs() <= threshold || (m_bottom - t_top).abs() <= threshold {
            raw_guides.push(SnapGuide {
                is_vertical: false,
                position: t_top,
                source_label: "edge-top".to_string(),
                start: h_start,
                end: h_end,
            });
        }
        if (m_top - t_bottom).abs() <= threshold || (m_bottom - t_bottom).abs() <= threshold {
            raw_guides.push(SnapGuide {
                is_vertical: false,
                position: t_bottom,
                source_label: "edge-bottom".to_string(),
                start: h_start,
                end: h_end,
            });
        }

        // Geometric center snaps.
        if (m_cx - t_cx).abs() <= threshold {
            raw_guides.push(SnapGuide {
                is_vertical: true,
                position: t_cx,
                source_label: "center-x".to_string(),
                start: v_start,
                end: v_end,
            });
        }
        if (m_cy - t_cy).abs() <= threshold {
            raw_guides.push(SnapGuide {
                is_vertical: false,
                position: t_cy,
                source_label: "center-y".to_string(),
                start: h_start,
                end: h_end,
            });
        }

        // Optical center snaps against non-square/asymmetric target icons or triangles.
        if let Some(opt) = target.optical {
            let geo = tb.center();
            if (opt.x - geo.x).abs() > 0.25 && (m_cx - opt.x).abs() <= threshold {
                raw_guides.push(SnapGuide {
                    is_vertical: true,
                    position: opt.x,
                    source_label: "optical-center".to_string(),
                    start: v_start,
                    end: v_end,
                });
            }
            if (opt.y - geo.y).abs() > 0.25 && (m_cy - opt.y).abs() <= threshold {
                raw_guides.push(SnapGuide {
                    is_vertical: false,
                    position: opt.y,
                    source_label: "optical-center".to_string(),
                    start: h_start,
                    end: h_end,
                });
            }
        }

        // Optical center snap when the moving node itself is a triangle/asymmetric icon.
        if let Some((ox_off, oy_off)) = moving_optical_offset {
            if ox_off.abs() > 0.25 && (m_cx + ox_off - t_cx).abs() <= threshold {
                raw_guides.push(SnapGuide {
                    is_vertical: true,
                    position: t_cx,
                    source_label: "optical-center".to_string(),
                    start: v_start,
                    end: v_end,
                });
            }
            if oy_off.abs() > 0.25 && (m_cy + oy_off - t_cy).abs() <= threshold {
                raw_guides.push(SnapGuide {
                    is_vertical: false,
                    position: t_cy,
                    source_label: "optical-center".to_string(),
                    start: h_start,
                    end: h_end,
                });
            }
        }

        // Skip enclosing artboards/containers when measuring sibling spacing token gaps.
        let contains_moving = tb.x <= moving_bounds.x
            && tb.y <= moving_bounds.y
            && tb.right() >= moving_bounds.right()
            && tb.bottom() >= moving_bounds.bottom();
        if target.is_artboard || contains_moving || spacing_tokens_px.is_empty() {
            continue;
        }

        // Track nearest non-overlapping sibling on each axis for CSS spacing tokens.
        let y_overlap_top = moving_bounds.y.max(tb.y);
        let y_overlap_bot = moving_bounds.bottom().min(tb.bottom());
        if y_overlap_bot > y_overlap_top {
            let axis_y = (y_overlap_top + y_overlap_bot) * 0.5;
            if m_left >= t_right {
                let gap = m_left - t_right;
                update_nearest(
                    &mut nearest_left,
                    GapMatch {
                        gap,
                        span_start: t_right,
                        span_end: m_left,
                        axis_pos: axis_y,
                    },
                );
            } else if t_left >= m_right {
                let gap = t_left - m_right;
                update_nearest(
                    &mut nearest_right,
                    GapMatch {
                        gap,
                        span_start: m_right,
                        span_end: t_left,
                        axis_pos: axis_y,
                    },
                );
            }
        }

        let x_overlap_left = moving_bounds.x.max(tb.x);
        let x_overlap_right = moving_bounds.right().min(tb.right());
        if x_overlap_right > x_overlap_left {
            let axis_x = (x_overlap_left + x_overlap_right) * 0.5;
            if m_top >= t_bottom {
                let gap = m_top - t_bottom;
                update_nearest(
                    &mut nearest_top,
                    GapMatch {
                        gap,
                        span_start: t_bottom,
                        span_end: m_top,
                        axis_pos: axis_x,
                    },
                );
            } else if t_top >= m_bottom {
                let gap = t_top - m_bottom;
                update_nearest(
                    &mut nearest_bottom,
                    GapMatch {
                        gap,
                        span_start: m_bottom,
                        span_end: t_top,
                        axis_pos: axis_x,
                    },
                );
            }
        }
    }

    // Persistent CanvasGuides.
    for guide in &scene.guides {
        if !guide.position.is_finite() {
            continue;
        }
        let ab_bounds = match guide.artboard_id {
            Some(ab_id) => {
                let Some(ab_key) = scene.key_for_id(ab_id) else {
                    continue;
                };
                if !crate::is_effectively_visible(scene, ab_key) {
                    continue;
                }
                let Some(hot) = scene.hot.get(ab_key) else {
                    continue;
                };
                if !is_finite_rect(hot.bounds) {
                    continue;
                }
                Some(hot.bounds)
            }
            None => None,
        };

        match guide.orientation {
            GuideOrientation::Vertical => {
                let hits = (m_left - guide.position).abs() <= threshold
                    || (m_cx - guide.position).abs() <= threshold
                    || (m_right - guide.position).abs() <= threshold;
                if hits {
                    let (start, end) = match ab_bounds {
                        Some(ab) => (
                            ab.y.min(moving_bounds.y),
                            ab.bottom().max(moving_bounds.bottom()),
                        ),
                        None => (
                            moving_bounds.y - GLOBAL_GUIDE_SPAN_PAD,
                            moving_bounds.bottom() + GLOBAL_GUIDE_SPAN_PAD,
                        ),
                    };
                    raw_guides.push(SnapGuide {
                        is_vertical: true,
                        position: guide.position,
                        source_label: format!("guide-{}", guide.id),
                        start,
                        end,
                    });
                }
            }
            GuideOrientation::Horizontal => {
                let hits = (m_top - guide.position).abs() <= threshold
                    || (m_cy - guide.position).abs() <= threshold
                    || (m_bottom - guide.position).abs() <= threshold;
                if hits {
                    let (start, end) = match ab_bounds {
                        Some(ab) => (
                            ab.x.min(moving_bounds.x),
                            ab.right().max(moving_bounds.right()),
                        ),
                        None => (
                            moving_bounds.x - GLOBAL_GUIDE_SPAN_PAD,
                            moving_bounds.right() + GLOBAL_GUIDE_SPAN_PAD,
                        ),
                    };
                    raw_guides.push(SnapGuide {
                        is_vertical: false,
                        position: guide.position,
                        source_label: format!("guide-{}", guide.id),
                        start,
                        end,
                    });
                }
            }
        }
    }

    // CSS spacing token gap snaps for the nearest neighbor on each side.
    for (maybe_gap, is_vertical) in [
        (nearest_left, false),
        (nearest_right, false),
        (nearest_top, true),
        (nearest_bottom, true),
    ] {
        let Some(gm) = maybe_gap else {
            continue;
        };
        if let Some(token_name) = match_spacing_token(gm.gap, spacing_tokens_px, threshold) {
            raw_guides.push(SnapGuide {
                is_vertical,
                position: gm.axis_pos,
                source_label: token_name.to_string(),
                start: gm.span_start,
                end: gm.span_end,
            });
        }
    }

    dedup_and_sort_guides(raw_guides)
}

fn collect_snap_targets(
    scene: &Scene,
    key: NodeKey,
    parent_visible: bool,
    exclude: &HashSet<NodeId>,
    visited: &mut HashSet<NodeKey>,
    out: &mut Vec<SnapTarget>,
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

    if let (Some(id), Some(warm)) = (scene.id_for_key(key), scene.warm.get(key)) {
        let ignorable = matches!(
            warm.kind,
            NodeKind::Page | NodeKind::Annotation(_) | NodeKind::Slice(_)
        );
        if !ignorable && !exclude.contains(&id) && is_finite_rect(hot.bounds) {
            out.push(SnapTarget {
                bounds: hot.bounds,
                optical: optical_center(&warm.kind, hot.bounds),
                is_artboard: matches!(warm.kind, NodeKind::Artboard { .. }),
            });
        }
    }

    for &child_key in &hot.children {
        collect_snap_targets(scene, child_key, true, exclude, visited, out);
    }
}

#[inline]
fn update_nearest(slot: &mut Option<GapMatch>, candidate: GapMatch) {
    if candidate.gap < 0.0 || !candidate.gap.is_finite() {
        return;
    }
    match slot {
        Some(existing) if existing.gap <= candidate.gap => {}
        _ => *slot = Some(candidate),
    }
}

fn match_spacing_token<'a>(
    gap: f32,
    spacing_tokens_px: &'a [(&'a str, f32)],
    threshold: f32,
) -> Option<&'a str> {
    let mut best: Option<(&'a str, f32, f32)> = None;
    for &(name, val) in spacing_tokens_px {
        if !val.is_finite() || val < 0.0 {
            continue;
        }
        let delta = (gap - val).abs();
        if delta > threshold {
            continue;
        }
        let replace = match best {
            None => true,
            Some((best_name, best_val, best_delta)) => {
                delta < best_delta - f32::EPSILON
                    || ((delta - best_delta).abs() <= f32::EPSILON
                        && (val < best_val - f32::EPSILON
                            || ((val - best_val).abs() <= f32::EPSILON && name < best_name)))
            }
        };
        if replace {
            best = Some((name, val, delta));
        }
    }
    best.map(|(name, _, _)| name)
}

fn dedup_and_sort_guides(guides: Vec<SnapGuide>) -> Vec<SnapGuide> {
    let mut merged: BTreeMap<(bool, i64, String), SnapGuide> = BTreeMap::new();
    for g in guides {
        let q_pos = (g.position * 100.0).round() as i64;
        let key = (g.is_vertical, q_pos, g.source_label.clone());
        match merged.get_mut(&key) {
            Some(existing) => {
                existing.start = existing.start.min(g.start);
                existing.end = existing.end.max(g.end);
            }
            None => {
                merged.insert(key, g);
            }
        }
    }

    let mut out: Vec<SnapGuide> = merged.into_values().collect();
    out.sort_by(|a, b| {
        a.is_vertical
            .cmp(&b.is_vertical)
            .then_with(|| a.position.total_cmp(&b.position))
            .then_with(|| a.source_label.cmp(&b.source_label))
            .then_with(|| a.start.total_cmp(&b.start))
            .then_with(|| a.end.total_cmp(&b.end))
    });
    out
}
