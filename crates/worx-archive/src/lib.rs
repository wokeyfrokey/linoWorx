#![forbid(unsafe_code)]

//! Unified `.worx` ZIP archive format, `v1 -> vN` schema migrations, atomic recovery saves,
//! checkpoint rotation, lossless `chunks/*` passthrough, and read-only legacy `.vui` loading.

mod migrate;
mod zip_io;

pub use migrate::migrate_scene_json;
pub use zip_io::{read_worx_bytes, write_worx_bytes};

use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};
use worx_capability::CapabilityFlag;
use worx_core::{EngineError, EngineResult, Scene, SceneSnapshot, CURRENT_SCHEMA_VERSION};

pub const CONTAINER_VERSION: u32 = 1;
pub const MIN_SUPPORTED_CONTAINER_VERSION: u32 = 1;
pub const MAX_AUTO_CHECKPOINTS: usize = 30;

fn default_container_version() -> u32 {
    CONTAINER_VERSION
}

fn default_min_supported_container_version() -> u32 {
    MIN_SUPPORTED_CONTAINER_VERSION
}

fn default_app_owner() -> String {
    "linoworx".to_string()
}

fn default_document_profile() -> String {
    "vector_ui".to_string()
}

fn default_schema_version() -> u32 {
    CURRENT_SCHEMA_VERSION
}

/// Top-level `manifest.json` stored inside every `.worx` container.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct ArchiveManifest {
    #[serde(default = "default_container_version")]
    pub container_version: u32,
    #[serde(default = "default_min_supported_container_version")]
    pub min_supported_version: u32,
    #[serde(default = "default_app_owner")]
    pub app_owner: String,
    #[serde(default = "default_document_profile")]
    pub document_profile: String,
    #[serde(default)]
    pub required_capabilities: Vec<String>,
    #[serde(default)]
    pub optional_capabilities: Vec<String>,
    #[serde(default = "default_schema_version")]
    pub schema_version: u32,
    #[serde(default)]
    pub revision: u64,
    #[serde(default)]
    #[serde(flatten)]
    pub extra: BTreeMap<String, serde_json::Value>,
}

impl Default for ArchiveManifest {
    fn default() -> Self {
        Self {
            container_version: CONTAINER_VERSION,
            min_supported_version: MIN_SUPPORTED_CONTAINER_VERSION,
            app_owner: default_app_owner(),
            document_profile: default_document_profile(),
            required_capabilities: vec![
                CapabilityFlag::VECTOR.to_string(),
                CapabilityFlag::LAYOUT.to_string(),
                CapabilityFlag::STYLE.to_string(),
            ],
            optional_capabilities: vec![CapabilityFlag::REDLINE_AUDIT.to_string()],
            schema_version: CURRENT_SCHEMA_VERSION,
            revision: 0,
            extra: BTreeMap::new(),
        }
    }
}

/// Read-only Version History entry persisted under `history/<id>.json`.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct CheckpointEntry {
    pub id: String,
    #[serde(default)]
    pub name: Option<String>,
    #[serde(default)]
    pub timestamp_ms: u64,
    #[serde(default)]
    pub revision: u64,
    pub snapshot: SceneSnapshot,
}

/// Complete in-memory representation of a `.worx` archive document.
///
/// Key conventions:
/// - `assets`: relative path under `assets/` (e.g., `"logo.svg"` -> ZIP `assets/logo.svg`).
/// - `passthrough_chunks`: full archive-relative path under `chunks/`
///   (e.g., `"chunks/raster_layer_01.bin"`), copied byte-for-byte on save.
#[derive(Clone, Debug, PartialEq)]
pub struct WorxDocument {
    pub manifest: ArchiveManifest,
    pub scene: SceneSnapshot,
    pub spec_css: String,
    pub baseline_scene_json: Option<String>,
    pub assets: BTreeMap<String, Vec<u8>>,
    pub underlay_png: Option<Vec<u8>>,
    pub checkpoints: Vec<CheckpointEntry>,
    pub named_snapshots: BTreeMap<String, SceneSnapshot>,
    pub include_undo_log: bool,
    pub undo_log_json: Option<String>,
    pub passthrough_chunks: BTreeMap<String, Vec<u8>>,
}

impl WorxDocument {
    /// Builds a new `WorxDocument` from a live `Scene` snapshot.
    pub fn from_scene(scene: &Scene, app_owner: &str, document_profile: &str) -> Self {
        let snapshot = scene.to_snapshot();
        let manifest = ArchiveManifest {
            container_version: CONTAINER_VERSION,
            min_supported_version: MIN_SUPPORTED_CONTAINER_VERSION,
            app_owner: app_owner.to_string(),
            document_profile: document_profile.to_string(),
            required_capabilities: vec![
                CapabilityFlag::VECTOR.to_string(),
                CapabilityFlag::LAYOUT.to_string(),
                CapabilityFlag::STYLE.to_string(),
            ],
            optional_capabilities: vec![CapabilityFlag::REDLINE_AUDIT.to_string()],
            schema_version: snapshot.schema_version,
            revision: scene.revision,
            extra: BTreeMap::new(),
        };
        Self {
            manifest,
            spec_css: scene.css_sheet.clone(),
            baseline_scene_json: scene.baseline_scene_json.clone(),
            scene: snapshot,
            assets: BTreeMap::new(),
            underlay_png: None,
            checkpoints: Vec::new(),
            named_snapshots: BTreeMap::new(),
            include_undo_log: false,
            undo_log_json: None,
            passthrough_chunks: BTreeMap::new(),
        }
    }
}

fn temp_path_for(target: &Path) -> EngineResult<PathBuf> {
    let file_name = target
        .file_name()
        .ok_or_else(|| EngineError::ArchiveError {
            message: format!("Invalid archive path: {}", target.display()),
        })?;
    let mut tmp_name = file_name.to_os_string();
    tmp_name.push(".tmp");
    Ok(target.with_file_name(tmp_name))
}

fn recovery_path_for(path: &Path) -> EngineResult<PathBuf> {
    let file_name = path.file_name().ok_or_else(|| EngineError::ArchiveError {
        message: format!("Invalid archive path for recovery copy: {}", path.display()),
    })?;
    let mut recovery_name = file_name.to_os_string();
    recovery_name.push(".recovery");
    Ok(path.with_file_name(recovery_name))
}

/// Atomically writes `doc` to `path` via `<filename>.tmp`, `flush()`, `sync_all()`, and `rename()`.
/// Removes the `.tmp` file if writing or renaming fails.
pub fn save_worx_atomic(path: &Path, doc: &WorxDocument) -> EngineResult<()> {
    let bytes = write_worx_bytes(doc)?;

    if let Some(parent) = path.parent() {
        if !parent.as_os_str().is_empty() {
            fs::create_dir_all(parent).map_err(|err| EngineError::ArchiveError {
                message: format!(
                    "Failed to create parent directory {}: {err}",
                    parent.display()
                ),
            })?;
        }
    }

    let tmp_path = temp_path_for(path)?;
    let write_res = (|| -> std::io::Result<()> {
        let mut file = File::create(&tmp_path)?;
        file.write_all(&bytes)?;
        file.flush()?;
        file.sync_all()?;
        Ok(())
    })();

    if let Err(err) = write_res {
        let _ = fs::remove_file(&tmp_path);
        return Err(EngineError::ArchiveError {
            message: format!("Failed to write temp archive {}: {err}", tmp_path.display()),
        });
    }

    if let Err(err) = fs::rename(&tmp_path, path) {
        let _ = fs::remove_file(&tmp_path);
        return Err(EngineError::ArchiveError {
            message: format!(
                "Failed to rename {} to {}: {err}",
                tmp_path.display(),
                path.display()
            ),
        });
    }

    Ok(())
}

/// Atomically writes a crash-recovery copy to `<path>.recovery`.
pub fn save_recovery_atomic(path: &Path, doc: &WorxDocument) -> EngineResult<PathBuf> {
    let recovery_path = recovery_path_for(path)?;
    save_worx_atomic(&recovery_path, doc)?;
    Ok(recovery_path)
}

/// Loads a `.worx` archive from disk.
pub fn load_worx_path(path: &Path) -> EngineResult<WorxDocument> {
    let bytes = fs::read(path).map_err(|err| EngineError::ArchiveError {
        message: format!("Failed to read archive {}: {err}", path.display()),
    })?;
    read_worx_bytes(&bytes)
}

/// Read-only loader for legacy `.vui` archives (also accepts `.worx`). Never writes `.vui`.
pub fn read_legacy_vui_path(path: &Path) -> EngineResult<WorxDocument> {
    let is_supported_ext = path
        .extension()
        .and_then(|ext| ext.to_str())
        .is_some_and(|ext| ext.eq_ignore_ascii_case("vui") || ext.eq_ignore_ascii_case("worx"));

    if !is_supported_ext {
        return Err(EngineError::ArchiveError {
            message: format!("Expected .vui or .worx extension, got: {}", path.display()),
        });
    }
    load_worx_path(path)
}

fn next_checkpoint_seq(checkpoints: &[CheckpointEntry]) -> u64 {
    let max_existing = checkpoints
        .iter()
        .filter_map(|cp| {
            cp.id
                .rsplit('_')
                .next()
                .and_then(|suffix| suffix.parse::<u64>().ok())
        })
        .max()
        .unwrap_or(0);
    max_existing.saturating_add(1)
}

/// Appends a checkpoint of `doc.scene` and rotates unnamed auto-checkpoints to keep at most
/// `MAX_AUTO_CHECKPOINTS` (30). Named milestone checkpoints are preserved permanently.
pub fn record_checkpoint(
    doc: &mut WorxDocument,
    name: Option<String>,
    timestamp_ms: u64,
) -> String {
    let normalized_name = name.and_then(|raw| {
        let trimmed = raw.trim();
        if trimmed.is_empty() {
            None
        } else {
            Some(trimmed.to_string())
        }
    });

    let seq = next_checkpoint_seq(&doc.checkpoints);
    let id = format!("cp_{seq:06}");
    let revision = doc.manifest.revision.max(doc.scene.revision);

    doc.checkpoints.push(CheckpointEntry {
        id: id.clone(),
        name: normalized_name,
        timestamp_ms,
        revision,
        snapshot: doc.scene.clone(),
    });

    let mut unnamed_count = doc
        .checkpoints
        .iter()
        .filter(|cp| cp.name.is_none())
        .count();
    while unnamed_count > MAX_AUTO_CHECKPOINTS {
        if let Some(pos) = doc.checkpoints.iter().position(|cp| cp.name.is_none()) {
            doc.checkpoints.remove(pos);
            unnamed_count -= 1;
        } else {
            break;
        }
    }

    id
}

/// Stores a permanent named snapshot of `doc.scene` under `snapshots/<name>.json`.
pub fn save_named_snapshot(doc: &mut WorxDocument, name: impl Into<String>) {
    doc.named_snapshots.insert(name.into(), doc.scene.clone());
}
