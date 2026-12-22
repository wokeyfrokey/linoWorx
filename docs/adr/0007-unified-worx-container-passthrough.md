# ADR 0007: Unified `.worx` Archive Format With Lossless Passthrough Chunks

- **Status:** Accepted (2026-12)
- **Context:** Documents created across Worx Suite apps must remain forward-compatible and survive edits by apps that do not understand every sibling chunk or JSON field.
- **Decision:** Standardize on the `.worx` ZIP archive (`manifest.json`, `scene.json`, `spec.css`, `baseline_scene.json`, `assets/*.svg`, optional `underlay.png`, `history/`, `chunks/*`). Preserve unknown JSON fields via `#[serde(default)]` + `#[serde(flatten)] pub extra: BTreeMap<String, serde_json::Value>` and copy unknown binary `chunks/*` untouched on save. Keep `.vui` as a read-only legacy alias only.
- **Consequences:** Atomic crash-recovery writes (`.worx.recovery`), rotated checkpoints, and lossless cross-app round-trips without premature sibling-app stubs.
