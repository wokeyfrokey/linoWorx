#![forbid(unsafe_code)]

pub mod error;
pub mod flags;
pub mod history;
pub mod node;
pub mod scene;

pub use error::{EngineError, EngineResult};
pub use flags::DirtyFlags;
pub use history::{
    HistoryArena, HistoryId, HistoryNode, HistoryRowSummary, HistorySource, UndoOp,
    DEFAULT_ACTIVE_HISTORY_CAP, DEFAULT_ALT_BRANCH_CAP, DEFAULT_COALESCE_WINDOW_MS,
};
pub use node::{
    AlignKind, AnchorType, AnnotationCategory, BlendModeTag, CanvasGuide, ColdNode, DisplayMode,
    Edges, FlexDirectionKind, FlexWrapKind, FlowConnector, FlowConnectorStyle, GridTrack,
    GuideOrientation, HotNode, JustifyContentKind, LayerEffect, LayoutSpec, NodeId, NodeKey,
    NodeKind, PathAnchor, Point2D, PositionMode, ReadyStatus, Rect, RedlineNote, ResolvedStyle,
    SceneSnapshot, SerializedNode, ShapeKind, SizingRule, SliceData, SliceFormat,
    StoryboardCaption, StrokeCap, StrokeJoin, TextAlign, TextData, VectorPathData, WarmNode,
    WidthStop,
};
pub use scene::{McpMutation, Scene, CURRENT_SCHEMA_VERSION, MIN_SUPPORTED_SCHEMA_VERSION};

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn crud_reparent_and_cycle_rejection() {
        let mut scene = Scene::new();
        let artboard = scene
            .create_node(
                "Home",
                NodeKind::Artboard {
                    display_scale: 1.0,
                    background_argb: 0xFFFF_FFFF,
                    ready_status: ReadyStatus::Draft,
                },
                None,
                Rect::new(0.0, 0.0, 390.0, 844.0),
                100,
            )
            .expect("create artboard");
        let frame = scene
            .create_node(
                "Card",
                NodeKind::Frame { is_slot: false },
                Some(artboard),
                Rect::new(16.0, 24.0, 358.0, 120.0),
                200,
            )
            .expect("create frame");
        let err = scene
            .reparent_node(artboard, Some(frame), 0, 300)
            .expect_err("cycle must fail");
        assert_eq!(err.code(), "CYCLE_DETECTED");
        assert_eq!(scene.child_ids(artboard).expect("children"), vec![frame]);
    }

    #[test]
    fn dirty_flags_geom_rev_and_width_stop_clamping() {
        let mut scene = Scene::new();
        let path_id = scene
            .create_node(
                "Stroke",
                NodeKind::Path(VectorPathData::default()),
                None,
                Rect::new(0.0, 0.0, 100.0, 20.0),
                10,
            )
            .expect("create path");
        let key = scene.key_for_id(path_id).expect("key");
        scene.clear_dirty_flags(DirtyFlags::ALL);
        let rev_before = scene.hot[key].geom_rev;

        scene
            .set_width_stops(
                path_id,
                vec![WidthStop::clamped(1.5, -4.0, f32::NAN)],
                None,
                20,
            )
            .expect("width stops");
        assert!(scene.hot[key].geom_rev > rev_before);
        assert!(scene.hot[key].dirty.contains(DirtyFlags::GEOMETRY));
        if let NodeKind::Path(ref p) = scene.warm[key].kind {
            assert_eq!(p.width_stops[0].t, 1.0);
            assert_eq!(p.width_stops[0].left_width, 0.0);
            assert_eq!(p.width_stops[0].right_width, 0.0);
        } else {
            panic!("expected path node");
        }
    }

    #[test]
    fn branching_history_cycle_future_coalesce_and_cap() {
        let mut scene = Scene::new();
        let id = scene
            .create_node(
                "Box",
                NodeKind::Shape(ShapeKind::Rectangle {
                    corner_radii: [8.0; 4],
                }),
                None,
                Rect::new(0.0, 0.0, 50.0, 50.0),
                1000,
            )
            .expect("create");
        scene
            .set_fill_argb(id, Some(0xFF11_1111), Some(42), 1100)
            .expect("fill 1");
        // Coalesces within 500ms window
        scene
            .set_fill_argb(id, Some(0xFF22_2222), Some(42), 1200)
            .expect("fill 2");
        assert_eq!(scene.history.active_count(), 2);

        // Undo fill, then branch with a new fill
        scene.undo().expect("undo fill");
        scene
            .set_fill_argb(id, Some(0xFF33_3333), None, 2000)
            .expect("branch fill");
        scene.undo().expect("undo branch");
        let switched = scene.cycle_future();
        assert!(switched.is_some());
        scene.redo().expect("redo original branch");
        let key = scene.key_for_id(id).expect("key");
        assert_eq!(scene.warm[key].resolved_style.fill_argb, Some(0xFF22_2222));

        // Verify scrub to initial state and back
        let curr = scene.history.current_id();
        scene.scrub_history(None).expect("scrub to root");
        assert_eq!(scene.node_count(), 0);
        scene.scrub_history(curr).expect("scrub back");
        assert_eq!(scene.node_count(), 1);

        // Verify 200-step active cap
        for i in 0..230u64 {
            scene
                .set_fill_argb(id, Some(i as u32), None, 5000 + i * 1000)
                .expect("fill cap");
        }
        assert!(scene.history.active_count() <= DEFAULT_ACTIVE_HISTORY_CAP);
    }

    #[test]
    fn mcp_batch_optimistic_base_rev_and_single_undo() {
        let mut scene = Scene::new();
        let node_id = scene
            .create_node(
                "Btn",
                NodeKind::Frame { is_slot: false },
                None,
                Rect::new(0.0, 0.0, 120.0, 44.0),
                100,
            )
            .expect("create");
        let base_rev = scene.revision;

        let conflict = scene
            .apply_mcp_batch(
                base_rev.saturating_add(9),
                "Stale write",
                vec![McpMutation::PatchCssSheet(":root { --a: 1; }".into())],
                200,
            )
            .expect_err("stale rev must conflict");
        assert_eq!(conflict.code(), "REVISION_CONFLICT");

        let new_rev = scene
            .apply_mcp_batch(
                base_rev,
                "OpenCode: update button",
                vec![
                    McpMutation::PatchCssSheet(":root { --accent: #0A84FF; }".into()),
                    McpMutation::SetFill {
                        node_id,
                        color_argb: Some(0xFF0A_84FF),
                    },
                ],
                300,
            )
            .expect("mcp batch");
        assert!(new_rev > base_rev);
        assert_eq!(scene.css_sheet, ":root { --accent: #0A84FF; }");

        // Single undo reverts both CSS and fill atomically.
        let undone = scene.undo().expect("undo batch");
        assert_eq!(undone.as_deref(), Some("OpenCode: update button"));
        assert!(scene.css_sheet.is_empty());
        let key = scene.key_for_id(node_id).expect("key");
        assert_eq!(scene.warm[key].resolved_style.fill_argb, None);
    }

    #[test]
    fn snapshot_round_trip_preserves_extra_fields_and_ids() {
        let mut scene = Scene::new();
        let id = scene
            .create_node(
                "Logo",
                NodeKind::Shape(ShapeKind::Ellipse),
                None,
                Rect::new(10.0, 20.0, 48.0, 48.0),
                50,
            )
            .expect("create");
        scene
            .extra
            .insert("future_suite_flag".into(), json!({"enabled": true}));
        let key = scene.key_for_id(id).expect("key");
        scene.cold[key]
            .extra
            .insert("raster_preview_ref".into(), json!("chunks/preview_01.bin"));

        let json_str = serde_json::to_string(&scene.to_snapshot()).expect("serialize");
        let parsed: SceneSnapshot = serde_json::from_str(&json_str).expect("deserialize");
        let restored = Scene::from_snapshot(parsed).expect("restore");
        assert!(restored.key_for_id(id).is_some());
        assert_eq!(
            restored.extra.get("future_suite_flag"),
            Some(&json!({"enabled": true}))
        );
        let rkey = restored.key_for_id(id).expect("restored key");
        assert_eq!(
            restored.cold[rkey].extra.get("raster_preview_ref"),
            Some(&json!("chunks/preview_01.bin"))
        );
    }
}
