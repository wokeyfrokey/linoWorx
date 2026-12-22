#![forbid(unsafe_code)]

//! Deterministic OpenCode Handoff Bundle export/import, float-normalized diffs,
//! and pluggable `TargetStackAdapter` implementations.

mod adapter;
mod bundle;
mod diff;
mod normalize;

pub use adapter::{
    adapter_for_stack, ComposeAdapter, GodotAdapter, QmlAdapter, TargetStackAdapter, WebAdapter,
};
pub use bundle::{
    export_handoff_bundle, import_bundle_into_scene, AnnotationSummary, BridgeManifest,
    FlowSummary, HandoffBundle, ReadyBadgeEntry, MCP_PROTOCOL_VERSION,
};
pub use diff::{compute_scene_diff, NodeDiffEntry, SceneDiff};
pub use normalize::round2;

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    use std::collections::BTreeMap;
    use worx_core::{
        AnnotationCategory, DisplayMode, Edges, FlexDirectionKind, FlowConnectorStyle, LayoutSpec,
        NodeKind, ReadyStatus, Rect, RedlineNote, Scene, SceneSnapshot, ShapeKind,
        StoryboardCaption,
    };

    fn assert_keys_sorted(value: &serde_json::Value) {
        match value {
            serde_json::Value::Object(map) => {
                let keys: Vec<&String> = map.keys().collect();
                let mut sorted = keys.clone();
                sorted.sort();
                assert_eq!(keys, sorted, "JSON object keys must be sorted");
                for val in map.values() {
                    assert_keys_sorted(val);
                }
            }
            serde_json::Value::Array(items) => {
                for item in items {
                    assert_keys_sorted(item);
                }
            }
            _ => {}
        }
    }

    #[test]
    fn round2_normalizes_rounding_negative_zero_nan_and_inf() {
        let neg_tiny = round2(-0.001);
        assert_eq!(neg_tiny, 0.0);
        assert!(neg_tiny.is_sign_positive());

        let neg_zero = round2(-0.0);
        assert_eq!(neg_zero, 0.0);
        assert!(neg_zero.is_sign_positive());

        assert_eq!(round2(12.3456), 12.35);
        assert_eq!(round2(-12.344), -12.34);
        assert_eq!(round2(0.004), 0.0);
        assert_eq!(round2(0.005), 0.01);
        assert_eq!(round2(0.006), 0.01);
        assert_eq!(round2(f32::MAX), f32::MAX);
        assert_eq!(round2(f32::NAN), 0.0);
        assert_eq!(round2(f32::INFINITY), 0.0);
        assert_eq!(round2(f32::NEG_INFINITY), 0.0);
    }

    #[test]
    fn target_stack_adapters_emit_stack_specific_snippets_and_reject_unknown() {
        let mut scene = Scene::new();
        let frame_id = scene
            .create_node(
                "Header",
                NodeKind::Frame { is_slot: false },
                None,
                Rect::new(0.0, 0.0, 320.555, 64.124),
                100,
            )
            .expect("create frame");
        scene
            .set_layout(
                frame_id,
                LayoutSpec {
                    display: DisplayMode::Flex,
                    flex_direction: FlexDirectionKind::Row,
                    gap_col: 12.345,
                    padding: Edges::all(16.004),
                    ..LayoutSpec::default()
                },
                110,
            )
            .expect("set layout");
        let node = scene
            .to_snapshot()
            .nodes
            .into_iter()
            .find(|n| n.id == frame_id)
            .expect("frame snapshot");

        let compose = adapter_for_stack("Compose").expect("compose");
        assert_eq!(compose.stack_name(), "compose");
        assert!(compose.layout_hint(&node).contains("Row("));
        assert_eq!(
            compose.token_snippet("--space-md", "16px"),
            "val spaceMd = 16.00.dp"
        );
        assert_eq!(
            compose.token_snippet("--accent", "#0A84FF"),
            "val accent = Color(0xFF0A84FF)"
        );
        assert!(compose.component_guidance().contains("Jetpack Compose"));

        let qml = adapter_for_stack("QML").expect("qml");
        assert_eq!(qml.stack_name(), "qml");
        assert!(qml.layout_hint(&node).contains("RowLayout"));
        assert_eq!(
            qml.token_snippet("--space-md", "16px"),
            "readonly property real spaceMd: 16.00"
        );
        assert!(qml.component_guidance().contains("QtQuick.Layouts"));

        let godot = adapter_for_stack("godot").expect("godot");
        assert_eq!(godot.stack_name(), "godot");
        assert!(godot.layout_hint(&node).contains("HBoxContainer"));
        assert_eq!(
            godot.token_snippet("--space-md", "16px"),
            "const SPACE_MD: float = 16.00"
        );
        assert!(godot.component_guidance().contains("Godot 4"));

        let web = adapter_for_stack("  WeB ").expect("web");
        assert_eq!(web.stack_name(), "web");
        assert!(web.layout_hint(&node).contains("display: flex;"));
        assert_eq!(web.token_snippet("--space-md", "16px"), "--space-md: 16px;");
        assert!(web.component_guidance().contains(":root"));

        let err = adapter_for_stack("flutter").err().expect("unknown stack");
        assert!(matches!(err, worx_core::EngineError::InvalidInput { .. }));
    }

    #[test]
    fn compute_scene_diff_tracks_added_modified_removed_and_css_changed() {
        let mut scene = Scene::new();
        let kept = scene
            .create_node(
                "Card",
                NodeKind::Shape(ShapeKind::Rectangle {
                    corner_radii: [8.0; 4],
                }),
                None,
                Rect::new(10.0, 20.0, 100.0, 50.0),
                100,
            )
            .expect("create card");
        let removed = scene
            .create_node(
                "OldBadge",
                NodeKind::Shape(ShapeKind::Ellipse),
                None,
                Rect::new(0.0, 0.0, 16.0, 16.0),
                110,
            )
            .expect("create badge");
        let pin = scene
            .create_node(
                "Pin1",
                NodeKind::Annotation(RedlineNote {
                    pin_number: 1,
                    target_node_id: Some(kept),
                    category: AnnotationCategory::Spacing,
                    note: "Increase padding".to_string(),
                    resolved: false,
                    resolution_summary: None,
                    stroke_points: Vec::new(),
                }),
                None,
                Rect::new(12.0, 22.0, 1.0, 1.0),
                120,
            )
            .expect("create pin");

        // Before baseline capture, all nodes appear as added.
        let initial_diff = compute_scene_diff(&scene).expect("initial diff");
        assert_eq!(initial_diff.base_revision, None);
        assert_eq!(initial_diff.added.len(), 3);
        assert!(initial_diff.modified.is_empty());
        assert!(initial_diff.removed_ids.is_empty());
        assert!(!initial_diff.css_changed);

        scene.capture_baseline_json().expect("capture baseline");
        let base_rev = scene.revision;

        // Mutate bounds, fill, name, annotation resolved flag, CSS, delete a node, and add a new one.
        scene
            .set_bounds(kept, Rect::new(14.346, 20.0, 100.0, 50.0), None, 200)
            .expect("move card");
        scene
            .set_fill_argb(kept, Some(0xFF0A_84FF), None, 210)
            .expect("fill card");
        scene
            .rename_node(kept, "PrimaryCard", 220)
            .expect("rename card");
        scene
            .resolve_annotation(pin, true, Some("Updated to 16dp".to_string()), 230)
            .expect("resolve pin");
        scene.delete_node(removed, 240).expect("delete old badge");
        scene.set_css_sheet(":root { --gap: 16px; }", None, 250);
        let added = scene
            .create_node(
                "NewChip",
                NodeKind::Shape(ShapeKind::Ellipse),
                None,
                Rect::new(40.0, 40.0, 24.0, 24.0),
                260,
            )
            .expect("create chip");

        let diff = compute_scene_diff(&scene).expect("delta diff");
        assert_eq!(diff.base_revision, Some(base_rev));
        assert!(diff.css_changed);
        assert_eq!(diff.removed_ids, vec![removed]);
        assert_eq!(diff.added.len(), 1);
        assert_eq!(diff.added[0].id, added);

        let card_mod = diff
            .modified
            .iter()
            .find(|m| m.node_id == kept)
            .expect("card modified");
        assert_eq!(card_mod.name, "PrimaryCard");
        assert_eq!(
            card_mod.changes.get("name"),
            Some(&json!({"from": "Card", "to": "PrimaryCard"}))
        );
        assert_eq!(
            card_mod.changes.get("bounds"),
            Some(&json!({"x": {"from": 10.0, "to": 14.35}}))
        );
        assert_eq!(
            card_mod.changes.get("resolved_style"),
            Some(&json!({"fill_argb": {"from": null, "to": 0xFF0A_84FFu32}}))
        );

        let pin_mod = diff
            .modified
            .iter()
            .find(|m| m.node_id == pin)
            .expect("pin modified");
        assert_eq!(
            pin_mod.changes.get("kind"),
            Some(&json!({
                "resolved": {"from": false, "to": true},
                "resolution_summary": {"from": null, "to": "Updated to 16dp"}
            }))
        );
    }

    #[test]
    fn golden_export_handoff_bundle_is_deterministic_and_complete() {
        let mut scene = Scene::new();
        let section = scene
            .create_node(
                "CheckoutFlow",
                NodeKind::Section {
                    ready_status: ReadyStatus::Ready,
                },
                None,
                Rect::new(0.0, 0.0, 900.0, 900.0),
                100,
            )
            .expect("create section");
        let screen_a = scene
            .create_node(
                "01_Screen",
                NodeKind::Artboard {
                    display_scale: 1.0,
                    background_argb: 0xFFFF_FFFF,
                    ready_status: ReadyStatus::Ready,
                },
                Some(section),
                Rect::new(10.126, 20.334, 390.0, 844.0),
                110,
            )
            .expect("create screen a");
        let screen_b = scene
            .create_node(
                "02_Screen",
                NodeKind::Artboard {
                    display_scale: 1.0,
                    background_argb: 0xFFFF_FFFF,
                    ready_status: ReadyStatus::Draft,
                },
                Some(section),
                Rect::new(440.0, 20.0, 390.0, 844.0),
                120,
            )
            .expect("create screen b");
        let btn = scene
            .create_node(
                "PayButton",
                NodeKind::Frame { is_slot: false },
                Some(screen_a),
                Rect::new(16.004, 720.556, 358.0, 48.0),
                130,
            )
            .expect("create button");
        scene
            .set_layout(
                btn,
                LayoutSpec {
                    display: DisplayMode::Flex,
                    flex_direction: FlexDirectionKind::Row,
                    gap_col: 8.336,
                    padding: Edges::all(12.0),
                    ..LayoutSpec::default()
                },
                140,
            )
            .expect("set button layout");
        scene
            .add_flow_connector(screen_a, screen_b, "Tap Pay", FlowConnectorStyle::HappyPath)
            .expect("add flow");
        scene
            .set_caption(StoryboardCaption {
                node_id: screen_a,
                title: "Cart Review".to_string(),
                route: "/cart".to_string(),
                user_intent: "Verify total before paying".to_string(),
                required_states: vec!["Loading".to_string(), "Empty".to_string()],
                notes: "Shows subtotal breakdown".to_string(),
                extra: BTreeMap::new(),
            })
            .expect("set caption");
        let pin = scene
            .create_node(
                "PinRadius",
                NodeKind::Annotation(RedlineNote {
                    pin_number: 1,
                    target_node_id: Some(btn),
                    category: AnnotationCategory::Radius,
                    note: "Use 12dp corner radius".to_string(),
                    resolved: false,
                    resolution_summary: None,
                    stroke_points: vec![(1.234, 5.678, 0.555)],
                }),
                Some(screen_a),
                Rect::new(20.111, 710.999, 1.0, 1.0),
                150,
            )
            .expect("create pin");
        scene.set_css_sheet(
            ":root {\n  --space-md: 16px;\n  --brand-primary: #0A84FF;\n}\n",
            None,
            160,
        );
        scene
            .extra
            .insert("z_key".to_string(), json!({"b": 1.236, "a": -0.001}));

        // Capture baseline, then resolve the pin inside CheckoutFlow so its badge flips to Changed.
        scene.capture_baseline_json().expect("capture baseline");
        scene
            .resolve_annotation(
                pin,
                true,
                Some("Patched RoundedCornerShape(12.dp)".to_string()),
                170,
            )
            .expect("resolve pin");

        let mut assets = BTreeMap::new();
        assets.insert(
            "assets/icon_check.svg".to_string(),
            "<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>".to_string(),
        );
        assets.insert(
            "assets/arrow.svg".to_string(),
            "<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>".to_string(),
        );

        let bundle_1 = export_handoff_bundle(&scene, "compose", "screenshot_audit", &assets)
            .expect("export bundle 1");
        let bundle_2 = export_handoff_bundle(&scene, "COMPOSE", "screenshot_audit", &assets)
            .expect("export bundle 2");

        // Byte-for-byte determinism across repeated exports.
        assert_eq!(bundle_1, bundle_2);
        assert_eq!(
            bundle_1.bundle_id,
            format!("rev-{:06}-screenshot-audit", scene.revision)
        );
        assert_eq!(
            bundle_1.assets.keys().cloned().collect::<Vec<_>>(),
            vec!["assets/arrow.svg", "assets/icon_check.svg"]
        );

        // Verify sorted JSON keys across manifest.json, scene.json, diff.json.
        let manifest_val: serde_json::Value =
            serde_json::from_str(&bundle_1.manifest_json).expect("parse manifest");
        let scene_val: serde_json::Value =
            serde_json::from_str(&bundle_1.scene_json).expect("parse scene");
        let diff_val: serde_json::Value =
            serde_json::from_str(&bundle_1.diff_json).expect("parse diff");
        assert_keys_sorted(&manifest_val);
        assert_keys_sorted(&scene_val);
        assert_keys_sorted(&diff_val);

        // Verify exact 2-decimal float formatting and negative-zero scrubbing.
        assert!(bundle_1.scene_json.contains("\"x\": 10.13"));
        assert!(bundle_1.scene_json.contains("\"y\": 20.33"));
        assert!(bundle_1.scene_json.contains("\"x\": 16.0"));
        assert!(bundle_1.scene_json.contains("\"y\": 720.56"));
        assert!(bundle_1.scene_json.contains("\"gap_col\": 8.34"));
        assert!(bundle_1.scene_json.contains("\"a\": 0.0"));
        assert!(bundle_1.scene_json.contains("\"b\": 1.24"));
        assert!(!bundle_1.scene_json.contains("-0.0"));

        // Verify manifest contract.
        let manifest: BridgeManifest =
            serde_json::from_str(&bundle_1.manifest_json).expect("decode manifest");
        assert_eq!(manifest.mcp_protocol_version, MCP_PROTOCOL_VERSION);
        assert_eq!(manifest.mcp_protocol_version, "2026-07-28");
        assert_eq!(manifest.target_stack, "compose");
        assert_eq!(manifest.mode, "screenshot_audit");
        assert_eq!(manifest.changed_node_ids, vec![pin]);
        assert_eq!(manifest.flows.len(), 1);
        assert_eq!(manifest.flows[0].from_node_id, screen_a);
        assert_eq!(manifest.flows[0].to_node_id, screen_b);
        assert_eq!(manifest.flows[0].label, "Tap Pay");
        assert_eq!(manifest.flows[0].style, "HappyPath");
        assert_eq!(
            manifest.ready_badges,
            vec![
                ReadyBadgeEntry {
                    node_id: section,
                    name: "CheckoutFlow".to_string(),
                    status: "Changed".to_string(),
                },
                ReadyBadgeEntry {
                    node_id: screen_a,
                    name: "01_Screen".to_string(),
                    status: "Changed".to_string(),
                },
                ReadyBadgeEntry {
                    node_id: screen_b,
                    name: "02_Screen".to_string(),
                    status: "Draft".to_string(),
                },
            ]
        );
        assert_eq!(manifest.annotations.len(), 1);
        assert!(manifest.annotations[0].resolved);
        assert_eq!(manifest.annotations[0].x, 20.11);
        assert_eq!(manifest.annotations[0].y, 711.0);
        assert_eq!(
            manifest.annotations[0].resolution_summary.as_deref(),
            Some("Patched RoundedCornerShape(12.dp)")
        );

        // Golden assertions on handoff_prompt_md.
        let expected_prompt_fragments = [
            &format!("# LinoWorx OpenCode Handoff — {}", bundle_1.bundle_id),
            "## Target Stack Guidance (compose)",
            "Jetpack Compose",
            "- `val brandPrimary = Color(0xFF0A84FF)`",
            "- `val spaceMd = 16.00.dp`",
            "- **CheckoutFlow** (#1): `Changed`",
            "- **01_Screen** (#2): `Changed`",
            "- **02_Screen** (#3): `Draft`",
            "- 01_Screen --[\"Tap Pay\"]--> 02_Screen (HappyPath)",
            "- **Cart Review** (`/cart`): Verify total before paying | States: Loading, Empty | Notes: Shows subtotal breakdown",
            "| #1 | #5 | #4 | Radius | (20.11, 711.00) | true | Use 12dp corner radius | Patched RoundedCornerShape(12.dp) |",
            "- `assets/arrow.svg`",
            "- `assets/icon_check.svg`",
        ];
        for fragment in expected_prompt_fragments {
            assert!(
                bundle_1.handoff_prompt_md.contains(fragment),
                "Expected prompt to contain:\n{fragment}\nActual prompt:\n{}",
                bundle_1.handoff_prompt_md
            );
        }
    }

    #[test]
    fn import_bundle_preserves_extra_sets_baseline_and_yields_minimal_delta() {
        let mut source = Scene::new();
        let node_id = source
            .create_node(
                "Hero",
                NodeKind::Shape(ShapeKind::Rectangle {
                    corner_radii: [4.0; 4],
                }),
                None,
                Rect::new(10.0, 20.0, 200.0, 100.0),
                100,
            )
            .expect("create hero");
        source
            .extra
            .insert("future_doc_meta".to_string(), json!({"z": 2, "a": 1.236}));
        let key = source.key_for_id(node_id).expect("key");
        source.cold[key]
            .extra
            .insert("foreign_chunk".to_string(), json!("chunks/ext.bin"));

        let raw_json = serde_json::to_string(&source.to_snapshot()).expect("serialize snapshot");
        let css = ":root { --surface: #121212; }";

        let mut target = Scene::new();
        let new_rev = import_bundle_into_scene(&mut target, &raw_json, css).expect("import bundle");
        assert!(new_rev > source.revision);
        assert_eq!(target.css_sheet, css);
        assert!(target.baseline_scene_json.is_some());
        assert_eq!(
            target.extra.get("future_doc_meta"),
            Some(&json!({"a": 1.24, "z": 2}))
        );
        let tkey = target.key_for_id(node_id).expect("target key");
        assert_eq!(
            target.cold[tkey].extra.get("foreign_chunk"),
            Some(&json!("chunks/ext.bin"))
        );

        // Immediately after import, diff must be completely empty.
        let empty_diff = compute_scene_diff(&target).expect("empty diff");
        assert_eq!(empty_diff.base_revision, Some(new_rev));
        assert_eq!(empty_diff.current_revision, new_rev);
        assert!(empty_diff.added.is_empty());
        assert!(empty_diff.modified.is_empty());
        assert!(empty_diff.removed_ids.is_empty());
        assert!(!empty_diff.css_changed);

        // Moving one node produces a minimal delta for only that node's bounds.x.
        target
            .set_bounds(node_id, Rect::new(26.5, 20.0, 200.0, 100.0), None, 200)
            .expect("move hero");
        let delta = compute_scene_diff(&target).expect("delta after move");
        assert!(delta.added.is_empty());
        assert!(delta.removed_ids.is_empty());
        assert!(!delta.css_changed);
        assert_eq!(delta.modified.len(), 1);
        assert_eq!(delta.modified[0].node_id, node_id);
        assert_eq!(delta.modified[0].changes.len(), 1);
        assert_eq!(
            delta.modified[0].changes.get("bounds"),
            Some(&json!({"x": {"from": 10.0, "to": 26.5}}))
        );

        // Invalid JSON returns typed EngineError instead of panicking.
        let bad_err =
            import_bundle_into_scene(&mut target, "{not json", css).expect_err("bad json");
        assert!(matches!(
            bad_err,
            worx_core::EngineError::InvalidInput { .. }
        ));

        // Verify SceneSnapshot deserialization error path on unsupported schema_version.
        let future_snap = SceneSnapshot {
            schema_version: 99,
            min_supported_version: 99,
            revision: 1,
            css_sheet: String::new(),
            roots: Vec::new(),
            nodes: Vec::new(),
            flow_connectors: Vec::new(),
            captions: Vec::new(),
            guides: Vec::new(),
            extra: BTreeMap::new(),
        };
        let future_json = serde_json::to_string(&future_snap).expect("serialize future");
        let schema_err =
            import_bundle_into_scene(&mut target, &future_json, css).expect_err("schema error");
        assert!(matches!(
            schema_err,
            worx_core::EngineError::UnsupportedSchemaVersion { .. }
        ));
    }
}
