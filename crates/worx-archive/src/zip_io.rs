use crate::migrate::{migrate_scene_json, migrate_scene_value, read_required_u32, value_as_u32};
use crate::{
    ArchiveManifest, CheckpointEntry, WorxDocument, CONTAINER_VERSION,
    MIN_SUPPORTED_CONTAINER_VERSION,
};
use serde_json::Value;
use std::collections::{BTreeMap, BTreeSet};
use std::io::{Cursor, Read, Write};
use worx_core::{EngineError, EngineResult};
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, DateTime, ZipArchive, ZipWriter};

const MANIFEST_ENTRY: &str = "manifest.json";
const SCENE_ENTRY: &str = "scene.json";
const SPEC_CSS_ENTRY: &str = "spec.css";
const BASELINE_SCENE_ENTRY: &str = "baseline_scene.json";
const UNDERLAY_PNG_ENTRY: &str = "underlay.png";
const UNDO_LOG_ENTRY: &str = "undo_log.json";
const ASSETS_PREFIX: &str = "assets/";
const HISTORY_PREFIX: &str = "history/";
const SNAPSHOTS_PREFIX: &str = "snapshots/";
const CHUNKS_PREFIX: &str = "chunks/";

fn deterministic_zip_options() -> SimpleFileOptions {
    SimpleFileOptions::default()
        .compression_method(CompressionMethod::Deflated)
        .last_modified_time(DateTime::default())
        .unix_permissions(0o644)
}

/// Validates a ZIP entry path against absolute paths, drive prefixes, backslashes, NUL bytes,
/// empty segments, `.`, and `..` traversal components.
fn validate_zip_path(raw: &str, allow_trailing_slash: bool) -> EngineResult<&str> {
    if raw.is_empty() {
        return Err(EngineError::ArchiveError {
            message: "ZIP entry path cannot be empty".to_string(),
        });
    }
    if raw.contains('\0') {
        return Err(EngineError::ArchiveError {
            message: format!("ZIP entry path contains NUL byte: {raw:?}"),
        });
    }
    if raw.starts_with('/') || raw.starts_with('\\') || raw.contains('\\') {
        return Err(EngineError::ArchiveError {
            message: format!("Unsafe ZIP entry path: {raw}"),
        });
    }
    let bytes = raw.as_bytes();
    if bytes.len() >= 2 && bytes[0].is_ascii_alphabetic() && bytes[1] == b':' {
        return Err(EngineError::ArchiveError {
            message: format!("Absolute drive path rejected in ZIP entry: {raw}"),
        });
    }

    let trimmed = if allow_trailing_slash {
        raw.strip_suffix('/').unwrap_or(raw)
    } else {
        raw
    };
    if trimmed.is_empty() {
        return Err(EngineError::ArchiveError {
            message: format!("Unsafe ZIP entry path: {raw}"),
        });
    }

    for segment in trimmed.split('/') {
        if segment.is_empty() || segment == "." || segment == ".." {
            return Err(EngineError::ArchiveError {
                message: format!("Path traversal or invalid segment in ZIP entry: {raw}"),
            });
        }
    }
    Ok(raw)
}

/// Validates a single filename segment used inside `history/<id>.json` or `snapshots/<name>.json`.
fn validate_single_segment(name: &str, label: &str) -> EngineResult<()> {
    if name.is_empty()
        || name == "."
        || name == ".."
        || name.contains('/')
        || name.contains('\\')
        || name.contains('\0')
    {
        return Err(EngineError::ArchiveError {
            message: format!("Invalid {label} name for archive entry: {name:?}"),
        });
    }
    Ok(())
}

fn write_entry(
    writer: &mut ZipWriter<Cursor<Vec<u8>>>,
    seen: &mut BTreeSet<String>,
    entry_path: &str,
    data: &[u8],
) -> EngineResult<()> {
    validate_zip_path(entry_path, false)?;
    if !seen.insert(entry_path.to_string()) {
        return Err(EngineError::ArchiveError {
            message: format!("Duplicate ZIP entry path while writing archive: {entry_path}"),
        });
    }
    writer
        .start_file(entry_path, deterministic_zip_options())
        .map_err(|err| EngineError::ArchiveError {
            message: format!("Failed to start ZIP entry '{entry_path}': {err}"),
        })?;
    writer
        .write_all(data)
        .map_err(|err| EngineError::ArchiveError {
            message: format!("Failed to write ZIP entry '{entry_path}': {err}"),
        })?;
    Ok(())
}

/// Serializes a `WorxDocument` into a deterministic `.worx` ZIP byte vector.
///
/// Entries are written in a fixed canonical order with fixed ZIP timestamps (`DateTime::default()`):
/// 1. `manifest.json`
/// 2. `scene.json`
/// 3. `spec.css`
/// 4. optional `baseline_scene.json`
/// 5. optional `underlay.png`
/// 6. optional `undo_log.json` (ONLY when `doc.include_undo_log` is `true`)
/// 7. `assets/*` (sorted by relative key)
/// 8. `history/<id>.json` (sorted by checkpoint `id`)
/// 9. `snapshots/<name>.json` (sorted by snapshot name)
/// 10. `chunks/*` verbatim from `doc.passthrough_chunks` (sorted by full `chunks/*` path)
pub fn write_worx_bytes(doc: &WorxDocument) -> EngineResult<Vec<u8>> {
    let cursor = Cursor::new(Vec::new());
    let mut writer = ZipWriter::new(cursor);
    let mut seen = BTreeSet::new();

    let manifest_bytes =
        serde_json::to_vec_pretty(&doc.manifest).map_err(|err| EngineError::ArchiveError {
            message: format!("Failed to serialize manifest.json: {err}"),
        })?;
    write_entry(&mut writer, &mut seen, MANIFEST_ENTRY, &manifest_bytes)?;

    let scene_bytes =
        serde_json::to_vec_pretty(&doc.scene).map_err(|err| EngineError::ArchiveError {
            message: format!("Failed to serialize scene.json: {err}"),
        })?;
    write_entry(&mut writer, &mut seen, SCENE_ENTRY, &scene_bytes)?;

    write_entry(
        &mut writer,
        &mut seen,
        SPEC_CSS_ENTRY,
        doc.spec_css.as_bytes(),
    )?;

    if let Some(ref baseline) = doc.baseline_scene_json {
        write_entry(
            &mut writer,
            &mut seen,
            BASELINE_SCENE_ENTRY,
            baseline.as_bytes(),
        )?;
    }

    if let Some(ref underlay) = doc.underlay_png {
        write_entry(&mut writer, &mut seen, UNDERLAY_PNG_ENTRY, underlay)?;
    }

    if doc.include_undo_log {
        if let Some(ref undo_log) = doc.undo_log_json {
            write_entry(&mut writer, &mut seen, UNDO_LOG_ENTRY, undo_log.as_bytes())?;
        }
    }

    for (rel_key, payload) in &doc.assets {
        validate_zip_path(rel_key, false)?;
        let entry_path = if rel_key.starts_with(ASSETS_PREFIX) {
            rel_key.clone()
        } else {
            format!("{ASSETS_PREFIX}{rel_key}")
        };
        write_entry(&mut writer, &mut seen, &entry_path, payload)?;
    }

    let mut checkpoints_sorted: Vec<&CheckpointEntry> = doc.checkpoints.iter().collect();
    checkpoints_sorted.sort_by(|a, b| a.id.cmp(&b.id));
    for cp in checkpoints_sorted {
        validate_single_segment(&cp.id, "checkpoint")?;
        let entry_path = format!("{HISTORY_PREFIX}{}.json", cp.id);
        let cp_bytes = serde_json::to_vec_pretty(cp).map_err(|err| EngineError::ArchiveError {
            message: format!("Failed to serialize checkpoint '{}': {err}", cp.id),
        })?;
        write_entry(&mut writer, &mut seen, &entry_path, &cp_bytes)?;
    }

    for (name, snapshot) in &doc.named_snapshots {
        validate_single_segment(name, "snapshot")?;
        let entry_path = format!("{SNAPSHOTS_PREFIX}{name}.json");
        let snap_bytes =
            serde_json::to_vec_pretty(snapshot).map_err(|err| EngineError::ArchiveError {
                message: format!("Failed to serialize snapshot '{name}': {err}"),
            })?;
        write_entry(&mut writer, &mut seen, &entry_path, &snap_bytes)?;
    }

    for (chunk_path, payload) in &doc.passthrough_chunks {
        validate_zip_path(chunk_path, false)?;
        if !chunk_path.starts_with(CHUNKS_PREFIX) || chunk_path.len() <= CHUNKS_PREFIX.len() {
            return Err(EngineError::ArchiveError {
                message: format!(
                    "Passthrough chunk key must start with '{CHUNKS_PREFIX}' and include a filename: {chunk_path}"
                ),
            });
        }
        write_entry(&mut writer, &mut seen, chunk_path, payload)?;
    }

    let cursor = writer.finish().map_err(|err| EngineError::ArchiveError {
        message: format!("Failed to finalize .worx ZIP archive: {err}"),
    })?;
    Ok(cursor.into_inner())
}

fn read_manifest_bytes(raw: &[u8]) -> EngineResult<ArchiveManifest> {
    let value: Value = serde_json::from_slice(raw).map_err(|err| EngineError::ArchiveError {
        message: format!("Invalid manifest.json: {err}"),
    })?;
    let obj = value.as_object().ok_or_else(|| EngineError::ArchiveError {
        message: "manifest.json root must be a JSON object".to_string(),
    })?;

    let container_version = read_required_u32(obj, "container_version")?;
    let min_supported_version = match obj.get("min_supported_version") {
        Some(v) => value_as_u32(v, "min_supported_version")?,
        None => MIN_SUPPORTED_CONTAINER_VERSION,
    };

    if container_version > CONTAINER_VERSION
        || container_version < MIN_SUPPORTED_CONTAINER_VERSION
        || min_supported_version > CONTAINER_VERSION
    {
        let found = if container_version > CONTAINER_VERSION
            || container_version < MIN_SUPPORTED_CONTAINER_VERSION
        {
            container_version
        } else {
            min_supported_version
        };
        return Err(EngineError::UnsupportedSchemaVersion {
            found,
            min_supported: MIN_SUPPORTED_CONTAINER_VERSION,
            max_supported: CONTAINER_VERSION,
        });
    }

    serde_json::from_value(value).map_err(|err| EngineError::ArchiveError {
        message: format!("Failed to deserialize manifest.json: {err}"),
    })
}

fn read_checkpoint_bytes(entry_name: &str, raw: &[u8]) -> EngineResult<CheckpointEntry> {
    let mut value: Value =
        serde_json::from_slice(raw).map_err(|err| EngineError::ArchiveError {
            message: format!("Invalid checkpoint JSON in '{entry_name}': {err}"),
        })?;
    let obj = value
        .as_object_mut()
        .ok_or_else(|| EngineError::ArchiveError {
            message: format!("Checkpoint '{entry_name}' must be a JSON object"),
        })?;
    let id = obj
        .get("id")
        .and_then(Value::as_str)
        .ok_or_else(|| EngineError::ArchiveError {
            message: format!("Checkpoint '{entry_name}' is missing string field 'id'"),
        })?
        .to_string();
    let name = match obj.get("name") {
        None | Some(Value::Null) => None,
        Some(Value::String(s)) => Some(s.clone()),
        Some(_) => {
            return Err(EngineError::ArchiveError {
                message: format!("Checkpoint '{entry_name}' field 'name' must be a string or null"),
            });
        }
    };
    let timestamp_ms = match obj.get("timestamp_ms") {
        None => 0,
        Some(v) => v.as_u64().ok_or_else(|| EngineError::ArchiveError {
            message: format!("Checkpoint '{entry_name}' field 'timestamp_ms' must be an integer"),
        })?,
    };
    let revision = match obj.get("revision") {
        None => 0,
        Some(v) => v.as_u64().ok_or_else(|| EngineError::ArchiveError {
            message: format!("Checkpoint '{entry_name}' field 'revision' must be an integer"),
        })?,
    };
    let snapshot_val = obj
        .remove("snapshot")
        .ok_or_else(|| EngineError::ArchiveError {
            message: format!("Checkpoint '{entry_name}' is missing 'snapshot'"),
        })?;
    let snapshot = migrate_scene_value(snapshot_val)?;

    Ok(CheckpointEntry {
        id,
        name,
        timestamp_ms,
        revision,
        snapshot,
    })
}

fn bytes_to_utf8(entry_name: &str, raw: Vec<u8>) -> EngineResult<String> {
    String::from_utf8(raw).map_err(|err| EngineError::ArchiveError {
        message: format!("Entry '{entry_name}' is not valid UTF-8: {err}"),
    })
}

/// Reads and validates a `.worx` ZIP archive from memory.
///
/// Rejects unsafe entry paths (`..`, absolute paths, drive prefixes, backslashes, NUL bytes),
/// validates `container_version` and `min_supported_version` against `CONTAINER_VERSION`,
/// migrates `scene.json` (and embedded snapshot JSON entries), and preserves all unknown
/// `chunks/*` binary entries byte-for-byte inside `passthrough_chunks`.
pub fn read_worx_bytes(bytes: &[u8]) -> EngineResult<WorxDocument> {
    let reader = Cursor::new(bytes);
    let mut archive = ZipArchive::new(reader).map_err(|err| EngineError::ArchiveError {
        message: format!("Invalid .worx ZIP archive: {err}"),
    })?;

    let mut seen = BTreeSet::new();
    let mut manifest_raw: Option<Vec<u8>> = None;
    let mut scene_raw: Option<Vec<u8>> = None;
    let mut spec_css = String::new();
    let mut baseline_scene_json: Option<String> = None;
    let mut assets: BTreeMap<String, Vec<u8>> = BTreeMap::new();
    let mut underlay_png: Option<Vec<u8>> = None;
    let mut checkpoints: Vec<CheckpointEntry> = Vec::new();
    let mut named_snapshots: BTreeMap<String, worx_core::SceneSnapshot> = BTreeMap::new();
    let mut include_undo_log = false;
    let mut undo_log_json: Option<String> = None;
    let mut passthrough_chunks: BTreeMap<String, Vec<u8>> = BTreeMap::new();

    for index in 0..archive.len() {
        let mut entry = archive
            .by_index(index)
            .map_err(|err| EngineError::ArchiveError {
                message: format!("Failed to read ZIP entry at index {index}: {err}"),
            })?;
        let name = entry.name().to_string();
        let is_dir = entry.is_dir() || name.ends_with('/');
        validate_zip_path(&name, is_dir)?;
        if is_dir {
            continue;
        }
        if !seen.insert(name.clone()) {
            return Err(EngineError::ArchiveError {
                message: format!("Duplicate ZIP entry path in archive: {name}"),
            });
        }

        let mut buf = Vec::new();
        entry
            .read_to_end(&mut buf)
            .map_err(|err| EngineError::ArchiveError {
                message: format!("Failed to decompress ZIP entry '{name}': {err}"),
            })?;

        if name == MANIFEST_ENTRY {
            manifest_raw = Some(buf);
        } else if name == SCENE_ENTRY {
            scene_raw = Some(buf);
        } else if name == SPEC_CSS_ENTRY {
            spec_css = bytes_to_utf8(&name, buf)?;
        } else if name == BASELINE_SCENE_ENTRY {
            baseline_scene_json = Some(bytes_to_utf8(&name, buf)?);
        } else if name == UNDERLAY_PNG_ENTRY {
            underlay_png = Some(buf);
        } else if name == UNDO_LOG_ENTRY {
            include_undo_log = true;
            undo_log_json = Some(bytes_to_utf8(&name, buf)?);
        } else if let Some(asset_key) = name.strip_prefix(ASSETS_PREFIX) {
            if !asset_key.is_empty() {
                assets.insert(asset_key.to_string(), buf);
            }
        } else if let Some(history_rel) = name.strip_prefix(HISTORY_PREFIX) {
            if history_rel.ends_with(".json") && !history_rel.contains('/') {
                checkpoints.push(read_checkpoint_bytes(&name, &buf)?);
            }
        } else if let Some(snapshot_rel) = name.strip_prefix(SNAPSHOTS_PREFIX) {
            if let Some(snap_name) = snapshot_rel.strip_suffix(".json") {
                if !snap_name.is_empty() && !snap_name.contains('/') {
                    let snap_str = bytes_to_utf8(&name, buf)?;
                    let snapshot = migrate_scene_json(&snap_str)?;
                    named_snapshots.insert(snap_name.to_string(), snapshot);
                }
            }
        } else if name.starts_with(CHUNKS_PREFIX) {
            passthrough_chunks.insert(name, buf);
        }
    }

    let manifest_bytes = manifest_raw.ok_or_else(|| EngineError::ArchiveError {
        message: "Archive is missing required manifest.json".to_string(),
    })?;
    let manifest = read_manifest_bytes(&manifest_bytes)?;

    let scene_bytes = scene_raw.ok_or_else(|| EngineError::ArchiveError {
        message: "Archive is missing required scene.json".to_string(),
    })?;
    let scene_str = bytes_to_utf8(SCENE_ENTRY, scene_bytes)?;
    let scene = migrate_scene_json(&scene_str)?;

    checkpoints.sort_by(|a, b| {
        a.timestamp_ms
            .cmp(&b.timestamp_ms)
            .then_with(|| a.id.cmp(&b.id))
    });

    Ok(WorxDocument {
        manifest,
        scene,
        spec_css,
        baseline_scene_json,
        assets,
        underlay_png,
        checkpoints,
        named_snapshots,
        include_undo_log,
        undo_log_json,
        passthrough_chunks,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn zip_path_validation_rejects_unsafe_paths() {
        for bad in [
            "",
            "../evil",
            "assets/../../evil",
            "/etc/passwd",
            "\\windows\\system32",
            "chunks\\..\\secret",
            "C:/secret.bin",
            "assets/./icon.svg",
            "assets//icon.svg",
            "bad\0name",
        ] {
            assert!(
                matches!(
                    validate_zip_path(bad, false),
                    Err(EngineError::ArchiveError { .. })
                ),
                "expected rejection for {bad:?}"
            );
        }

        assert!(validate_zip_path("manifest.json", false).is_ok());
        assert!(validate_zip_path("chunks/sub/raster_01.bin", false).is_ok());
        assert!(validate_zip_path("assets/", true).is_ok());
        assert!(validate_zip_path("assets/", false).is_err());
    }

    #[test]
    fn single_segment_validation_rejects_separators_and_traversal() {
        for bad in ["", ".", "..", "a/b", "a\\b", "bad\0id"] {
            assert!(validate_single_segment(bad, "snapshot").is_err());
        }
        assert!(validate_single_segment("Before Hero Refactor", "snapshot").is_ok());
        assert!(validate_single_segment("cp_000001", "checkpoint").is_ok());
    }
}
