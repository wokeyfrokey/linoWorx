# LinoWorx Baseline Specification (`v0.1.0` Reference)

> **Status:** Locked v0.1.0 baseline summary consolidated into the repository alongside `Specs-LinoWorx/` and `docs/WORX_SUITE_VISION.md`.
> **Precedence:** Where explicit Worx Suite target upgrades apply (3-tier monorepo `crates/worx-*`, `platform/worx-*`, `apps/linoworx/`, `.worx` container, `BinaryPath` + `geom_rev`, `HitTestMask`, opt-in `bindgen` feature, tabbed right drawer), those upgrades supersede legacy prototype names.

## 1. Core Stack (v0.1.0 Baseline)

### Rust (`edition = "2021"`)
- `uniffi = "0.28"` (`cli` gated behind opt-in `bindgen` feature in `apps/linoworx/engine-ffi/Cargo.toml`)
- `slotmap = "1.0"`
- `taffy = "0.7"`
- `lightningcss = "1.0.0-alpha.63"` *(fallback to `"1.0.0-alpha.72"` authorized only if fresh lockfile resolution fails against `cssparser`/`selectors` on Rust `1.100.0`)*
- `kurbo = "0.11"`
- `usvg = "0.45"`
- `rstar = "0.12"`
- `serde = { version = "1.0", features = ["derive"] }`
- `serde_json = "1.0"`
- `thiserror = "2.0"`
- `zip = "2"` (pure-Rust deflate, no OpenSSL)

### Android / Kotlin
- `compileSdk = 35`, `minSdk = 28`, JVM bytecode target `17`
- `androidx.compose:compose-bom:2025.02.00`
- `androidx.activity:activity-compose:1.10.0`
- `androidx.graphics:graphics-core:1.0.2`
- `androidx.input:input-motionprediction:1.0.0-beta04`
- `io.github.Rosemoe.sora-editor:editor:0.23.5`
- `io.github.Rosemoe.sora-editor:language-textmate:0.23.5`
- `net.java.dev.jna:jna:5.16.0@aar`
- `com.lemonappdev:konsist:0.17.3` (JVM architecture tests; re-pinned from 0.18.1 during Barrier 3 — 0.18.x forces kotlin-stdlib 2.4.21 onto the test classpath, incompatible with the pinned Kotlin 2.0.21)

## 2. Explicit v0.1.0 Non-Goals
- No `skia-safe` in any Rust crate.
- No CMYK/ICC print pipelines, EPS/AI/PDF I/O, or raster brush engines.
- No CRDT/multiplayer or cloud auth/sync.
- No interactive prototyping or document animation/keyframe timelines.
- No raw pointers or `Rc<RefCell<T>>` in the Rust scene graph.
- No local LLM or multimodal inference runtimes on the tablet.

## 3. Core Numeric Constraints
- Undo/redo active stack default cap: `200` entries (plus up to `100` alternate-branch nodes in `worx-core` branching history arena).
- CSS editor debounce: `120 ms` (widening smoothly toward `220 ms` when thermal headroom > `0.85`).
- `taffy` max recursion depth: `64`.
- Initial document `schema_version`: `1` (`min_supported_version = 1`).
- `WidthStop`: `t: f64` (`0.0..=1.0`), `left_width: f32 >= 0.0`, `right_width: f32 >= 0.0`.

## 4. Keyboard Shortcuts
- Tools: `V` (Select), `A` (Node), `P` (Pen), `W` (Width Spline), `T` (Text), `F` (Frame), `M` (Measure), `R` (Redline)
- Actions: `Ctrl+G` (Group), `Ctrl+D` (Duplicate), `Ctrl+Z` (Undo), `Ctrl+Shift+Z` (Redo), `Ctrl+E` (Export OpenCode Handoff Bundle)
- Modes: `1` (Vector), `2` (Layout), `3` (Code/CSS), `4` (Audit), `5` (Export) — disabled while `sora-editor` holds text focus.

## 5. Edge-Case Matrix
| # | Scenario | Required Behavior |
| --- | --- | --- |
| 1 | Palm touch while S-Pen hovering | Ignore `TOOL_TYPE_FINGER` and cancel any active finger pan (with proximity grace + `ACTION_CANCEL` / API 33+ `FLAG_CANCELED` + 100 ms camera snap-back). |
| 2 | Invalid CSS in `sora-editor` | Keep last valid resolved style tree rendered; return `Vec<CssDiagnostic>` (`line`, `column`, `message`) to editor gutter. |
| 3 | Degenerate / self-intersecting `WidthStop` | Clamp `left_width`/`right_width >= 0.0`, skip zero-length normal segments, fall back to uniform stroke preview if contour closure fails. |
| 4 | `boolean_op` on non-overlapping paths | `Union` merges subpaths; `Intersect` returns `EngineError::EmptyBooleanResult` without deleting inputs. |
| 5 | Deeply nested `taffy` container | Enforce max recursion depth `64`, log/return warning, stop traversal cleanly. |

## 6. Core Engine API Semantics
Superseded only where Worx Suite upgrades to `BinaryPath`/`geom_rev`, `HitTestMask`, `.worx` container, and `apps/linoworx/engine-ffi`:
- `create_node` — insert node into `slotmap` scene arena and emit stable `u64` handle.
- `apply_css_sheet` — parse via `lightningcss` (`error_recovery`), resolve `:root` tokens & cascade, return diagnostics while preserving last valid state on syntax error.
- `set_width_stop` — insert/update clamped `WidthStop(t, left_w, right_w)` and regenerate spline envelope.
- `boolean_op` — `Union`, `Subtract`, `Intersect`, `Exclude` via `kurbo`; empty intersect returns `EngineError::EmptyBooleanResult`.
- `hit_test` — `rstar` spatial query honoring `HitTestMask`, visibility, locks, Isolation Mode, and zoom-scaled hit slop.
- `render_frame` — emit flat `Vec<DrawCommand>` using `BinaryPath` + `geom_rev: u64` + `FrameRenderParams`.
- `export_svg` — deterministic standalone `.svg` output (excluding guides, pins, captions).
- `undo` / `redo` — inverse `UndoOp` delta execution without cloning full scene trees.

## 7. Smoke-Test Requirements
- `cargo test --workspace` covers `slotmap` undo/redo, `taffy` flex/grid (including depth > 64 guard), `lightningcss` parsing (including safe-fail diagnostics), and `kurbo` width-spline envelope closure.
- Compiled `arm64-v8a` `.so` (`liblinoworx_engine.so`) exists without `uniffi_bindgen` / CLI symbols.
- Invalid CSS never blanks the canvas.
- Hover snap ring works without blocking FFI on `ACTION_HOVER_MOVE`.
- `export_svg()` matches the visible canvas (excluding guides/pins/captions).
