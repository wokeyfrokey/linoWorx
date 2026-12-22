use serde_json::json;
use std::io::{Cursor, Write};
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{SystemTime, UNIX_EPOCH};
use worx_archive::{
    load_worx_path, migrate_scene_json, read_legacy_vui_path, read_worx_bytes, record_checkpoint,
    save_named_snapshot, save_recovery_atomic, save_worx_atomic, write_worx_bytes, WorxDocument,
    MAX_AUTO_CHECKPOINTS,
};
use worx_core::{EngineError, NodeKind, Rect, Scene, ShapeKind, CURRENT_SCHEMA_VERSION};
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, ZipArchive, ZipWriter};

static TMP_COUNTER: AtomicU64 = AtomicU64::new(0);

fn unique_temp_dir(prefix: &str) -> PathBuf {
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    let seq = TMP_COUNTER.fetch_add(1, Ordering::Relaxed);
    let dir = std::env::temp_dir().join(format!(
        "worx_archive_{prefix}_{}_{}_{}",
        std::process::id(),
        nanos,
        seq
    ));
    assert!(std::fs::create_dir_all(&dir).is_ok());
    dir
}

fn sample_doc() -> WorxDocument {
    let mut scene = Scene::new();
    let artboard = match scene.create_node(
        "Home",
        NodeKind::Artboard {
            display_scale: 1.0,
            background_argb: 0xFFFF_FFFF,
            ready_status: worx_core::ReadyStatus::Ready,
        },
        None,
        Rect::new(0.0, 0.0, 390.0, 844.0),
        100,
    ) {
        Ok(id) => id,
        Err(err) => panic!("create artboard failed: {err}"),
    };
    let card = match scene.create_node(
        "Card",
        NodeKind::Shape(ShapeKind::Rectangle {
            corner_radii: [12.0; 4],
        }),
        Some(artboard),
        Rect::new(16.0, 24.0, 358.0, 120.0),
        200,
    ) {
        Ok(id) => id,
        Err(err) => panic!("create card failed: {err}"),
    };
    scene.set_css_sheet(":root { --brand: #0A84FF; }", None, 250);
    if let Err(err) = scene.capture_baseline_json() {
        panic!("capture baseline failed: {err}");
    }
    scene
        .extra
        .insert("future_scene_ext".to_string(), json!({"v": 99}));
    if let Some(key) = scene.key_for_id(card) {
        scene.cold[key].extra.insert(
            "sibling_ref".to_string(),
            json!("chunks/raster_layer_01.bin"),
        );
    }

    let mut doc = WorxDocument::from_scene(&scene, "linoworx", "vector_ui");
    doc.manifest.extra.insert(
        "future_manifest_ext".to_string(),
        json!({"suite_channel": "nightly"}),
    );
    doc.assets.insert(
        "icon.svg".to_string(),
        b"<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 24 24\"></svg>".to_vec(),
    );
    doc.underlay_png = Some(vec![
        0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3,
    ]);
    doc.passthrough_chunks.insert(
        "chunks/raster_layer_01.bin".to_string(),
        vec![0xDE, 0xAD, 0xBE, 0xEF, 0x00, 0xFF, 0x42, 0x13, 0x37],
    );
    doc
}

#[test]
fn migrate_frozen_scene_v1_preserves_nodes_and_extra_fields() {
    let fixture = include_str!("fixtures/scene_v1.json");
    let snapshot = match migrate_scene_json(fixture) {
        Ok(s) => s,
        Err(err) => panic!("expected v1 fixture migration to succeed: {err}"),
    };

    assert_eq!(snapshot.schema_version, CURRENT_SCHEMA_VERSION);
    assert_eq!(snapshot.min_supported_version, 1);
    assert_eq!(snapshot.revision, 7);
    assert_eq!(snapshot.roots, vec![1]);
    assert_eq!(snapshot.nodes.len(), 3);
    assert_eq!(snapshot.guides.len(), 1);
    assert_eq!(snapshot.captions.len(), 1);
    assert_eq!(
        snapshot.extra.get("future_suite_ext"),
        Some(&json!({"owner_app": "worx-motion", "timeline_fps": 60}))
    );
    assert_eq!(
        snapshot.extra.get("print_profile_id"),
        Some(&json!("icc-pending"))
    );

    let artboard = &snapshot.nodes[0];
    assert_eq!(
        artboard.extra.get("future_artboard_meta"),
        Some(&json!({"bleed_mm": 3, "origin_app": "worx-print"}))
    );
    let hero_card = &snapshot.nodes[1];
    assert_eq!(
        hero_card.extra.get("raster_layer_chunk"),
        Some(&json!("chunks/raster_layer_01.bin"))
    );
    assert_eq!(
        hero_card.extra.get("future_node_flags"),
        Some(&json!(["locked_preview", "passthrough"]))
    );
    assert_eq!(
        snapshot.captions[0].extra.get("future_caption_tag"),
        Some(&json!("onboarding"))
    );

    // Ensure Scene can restore directly from the migrated snapshot.
    let restored = match Scene::from_snapshot(snapshot) {
        Ok(s) => s,
        Err(err) => panic!("scene restore failed: {err}"),
    };
    assert_eq!(restored.node_count(), 3);
    assert_eq!(
        restored.extra.get("print_profile_id"),
        Some(&json!("icc-pending"))
    );
}

#[test]
fn migrate_rejects_future_schema_and_min_supported_versions() {
    let future_schema = json!({
        "schema_version": CURRENT_SCHEMA_VERSION + 10,
        "min_supported_version": 1,
        "roots": [],
        "nodes": [],
        "future_payload": { "incompatible": true }
    })
    .to_string();
    assert!(matches!(
        migrate_scene_json(&future_schema),
        Err(EngineError::UnsupportedSchemaVersion { found, .. }) if found == CURRENT_SCHEMA_VERSION + 10
    ));

    let future_min = json!({
        "schema_version": CURRENT_SCHEMA_VERSION,
        "min_supported_version": CURRENT_SCHEMA_VERSION + 2,
        "roots": [],
        "nodes": []
    })
    .to_string();
    assert!(matches!(
        migrate_scene_json(&future_min),
        Err(EngineError::UnsupportedSchemaVersion { found, .. }) if found == CURRENT_SCHEMA_VERSION + 2
    ));
}

#[test]
fn round_trip_preserves_manifest_css_baseline_assets_underlay_snapshots_and_chunks() {
    let mut doc = sample_doc();
    save_named_snapshot(&mut doc, "baseline-milestone");
    let raw_chunk = match doc.passthrough_chunks.get("chunks/raster_layer_01.bin") {
        Some(c) => c.clone(),
        None => panic!("missing test chunk"),
    };

    let bytes1 = match write_worx_bytes(&doc) {
        Ok(b) => b,
        Err(err) => panic!("write_worx_bytes failed: {err}"),
    };
    let bytes2 = match write_worx_bytes(&doc) {
        Ok(b) => b,
        Err(err) => panic!("second write_worx_bytes failed: {err}"),
    };
    // Deterministic ZIP output must be byte-for-byte identical across calls.
    assert_eq!(bytes1, bytes2);

    let loaded = match read_worx_bytes(&bytes1) {
        Ok(d) => d,
        Err(err) => panic!("read_worx_bytes failed: {err}"),
    };

    assert_eq!(loaded.manifest, doc.manifest);
    assert_eq!(
        loaded.manifest.extra.get("future_manifest_ext"),
        Some(&json!({"suite_channel": "nightly"}))
    );
    assert_eq!(loaded.spec_css, doc.spec_css);
    assert_eq!(loaded.baseline_scene_json, doc.baseline_scene_json);
    assert_eq!(loaded.assets, doc.assets);
    assert_eq!(loaded.underlay_png, doc.underlay_png);
    assert_eq!(loaded.named_snapshots, doc.named_snapshots);
    assert_eq!(
        loaded.passthrough_chunks.get("chunks/raster_layer_01.bin"),
        Some(&raw_chunk)
    );
    assert_eq!(loaded.scene, doc.scene);
}

#[test]
fn include_undo_log_is_omitted_when_false_and_persisted_when_true() {
    let mut doc = sample_doc();
    doc.undo_log_json = Some(r#"[{"op":"create","id":1}]"#.to_string());
    doc.include_undo_log = false;

    let bytes_without = match write_worx_bytes(&doc) {
        Ok(b) => b,
        Err(err) => panic!("write without undo log failed: {err}"),
    };
    let mut archive_without = match ZipArchive::new(Cursor::new(&bytes_without)) {
        Ok(a) => a,
        Err(err) => panic!("open zip failed: {err}"),
    };
    let names_without: Vec<String> = (0..archive_without.len())
        .filter_map(|i| {
            archive_without
                .by_index(i)
                .ok()
                .map(|e| e.name().to_string())
        })
        .collect();
    assert!(!names_without.iter().any(|n| n == "undo_log.json"));

    let loaded_without = match read_worx_bytes(&bytes_without) {
        Ok(d) => d,
        Err(err) => panic!("read without undo log failed: {err}"),
    };
    assert!(!loaded_without.include_undo_log);
    assert_eq!(loaded_without.undo_log_json, None);

    doc.include_undo_log = true;
    let bytes_with = match write_worx_bytes(&doc) {
        Ok(b) => b,
        Err(err) => panic!("write with undo log failed: {err}"),
    };
    let loaded_with = match read_worx_bytes(&bytes_with) {
        Ok(d) => d,
        Err(err) => panic!("read with undo log failed: {err}"),
    };
    assert!(loaded_with.include_undo_log);
    assert_eq!(loaded_with.undo_log_json, doc.undo_log_json);
}

#[test]
fn record_checkpoint_caps_unnamed_to_30_while_preserving_named_milestones() {
    let mut doc = sample_doc();
    let mut named_ids = Vec::new();
    let mut last_auto_ids = Vec::new();

    for i in 0..38u64 {
        let ts = 1_000 + i * 100;
        if i == 0 || i == 15 || i == 37 {
            let label = format!("Milestone {i}");
            let id = record_checkpoint(&mut doc, Some(label), ts);
            named_ids.push(id);
        } else {
            let id = record_checkpoint(&mut doc, None, ts);
            last_auto_ids.push(id);
        }
    }

    // Total unnamed checkpoints added = 35; cap must retain exactly 30 newest unnamed.
    let unnamed: Vec<_> = doc
        .checkpoints
        .iter()
        .filter(|c| c.name.is_none())
        .collect();
    assert_eq!(unnamed.len(), MAX_AUTO_CHECKPOINTS);
    let expected_kept_auto = &last_auto_ids[last_auto_ids.len() - MAX_AUTO_CHECKPOINTS..];
    let actual_kept_auto: Vec<String> = unnamed.iter().map(|c| c.id.clone()).collect();
    assert_eq!(actual_kept_auto, expected_kept_auto);

    // Every named milestone survives intact.
    for nid in &named_ids {
        assert!(doc
            .checkpoints
            .iter()
            .any(|c| &c.id == nid && c.name.is_some()));
    }

    // Verify checkpoints survive full ZIP round-trip.
    let bytes = match write_worx_bytes(&doc) {
        Ok(b) => b,
        Err(err) => panic!("write checkpoints failed: {err}"),
    };
    let loaded = match read_worx_bytes(&bytes) {
        Ok(d) => d,
        Err(err) => panic!("read checkpoints failed: {err}"),
    };
    assert_eq!(loaded.checkpoints, doc.checkpoints);
}

#[test]
fn atomic_save_and_recovery_leave_no_tmp_artifacts() {
    let dir = unique_temp_dir("atomic");
    let master_path = dir.join("design.worx");
    let doc = sample_doc();

    if let Err(err) = save_worx_atomic(&master_path, &doc) {
        panic!("save_worx_atomic failed: {err}");
    }
    let recovery_path = match save_recovery_atomic(&master_path, &doc) {
        Ok(p) => p,
        Err(err) => panic!("save_recovery_atomic failed: {err}"),
    };

    assert!(master_path.exists());
    assert!(recovery_path.exists());
    assert_eq!(recovery_path, dir.join("design.worx.recovery"));

    let entries: Vec<String> = match std::fs::read_dir(&dir) {
        Ok(rd) => rd
            .filter_map(|e| e.ok())
            .filter_map(|e| e.file_name().into_string().ok())
            .collect(),
        Err(err) => panic!("read_dir failed: {err}"),
    };
    assert!(!entries.iter().any(|name| name.ends_with(".tmp")));

    let loaded_master = match load_worx_path(&master_path) {
        Ok(d) => d,
        Err(err) => panic!("load master failed: {err}"),
    };
    let loaded_recovery = match load_worx_path(&recovery_path) {
        Ok(d) => d,
        Err(err) => panic!("load recovery failed: {err}"),
    };
    assert_eq!(loaded_master, doc);
    assert_eq!(loaded_recovery, doc);

    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn read_legacy_vui_path_reads_vui_and_rejects_other_extensions() {
    let dir = unique_temp_dir("vui");
    let vui_path = dir.join("legacy.vui");
    let txt_path = dir.join("not_archive.txt");
    let doc = sample_doc();

    if let Err(err) = save_worx_atomic(&vui_path, &doc) {
        panic!("save legacy .vui failed: {err}");
    }
    let _ = std::fs::write(&txt_path, b"hello");

    let loaded = match read_legacy_vui_path(&vui_path) {
        Ok(d) => d,
        Err(err) => panic!("read_legacy_vui_path failed: {err}"),
    };
    assert_eq!(loaded, doc);

    assert!(matches!(
        read_legacy_vui_path(&txt_path),
        Err(EngineError::ArchiveError { .. })
    ));

    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn read_worx_bytes_rejects_path_traversal_and_unsupported_container_version() {
    let cursor = Cursor::new(Vec::new());
    let mut writer = ZipWriter::new(cursor);
    let opts = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
    if let Err(err) = writer.start_file("../evil", opts) {
        panic!("start_file failed: {err}");
    }
    if let Err(err) = writer.write_all(b"pwned") {
        panic!("write_all failed: {err}");
    }
    let evil_zip = match writer.finish() {
        Ok(c) => c.into_inner(),
        Err(err) => panic!("finish failed: {err}"),
    };
    assert!(matches!(
        read_worx_bytes(&evil_zip),
        Err(EngineError::ArchiveError { .. })
    ));

    let mut future_doc = sample_doc();
    future_doc.manifest.container_version = 99;
    let future_bytes = match write_worx_bytes(&future_doc) {
        Ok(b) => b,
        Err(err) => panic!("write future container failed: {err}"),
    };
    assert!(matches!(
        read_worx_bytes(&future_bytes),
        Err(EngineError::UnsupportedSchemaVersion { found: 99, .. })
    ));
}
