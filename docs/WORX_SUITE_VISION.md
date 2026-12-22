# Worx Suite — Future Architecture Vision & Philosophy (`docs/WORX_SUITE_VISION.md`)

> **STATUS: FUTURE CONTEXT ONLY — DO NOT IMPLEMENT**
> **Role:** Non-executable architectural reference and long-term philosophy for **Worx Suite** and its foundation product, **LinoWorx**.
> **Audience:** Human maintainers and AI coding agents (e.g., OpenCode).
> **Rule #1:** Do **not** scaffold unscheduled apps, refactor an existing single-app repo into a monorepo, or implement `[FUTURE — DO NOT IMPLEMENT]` items solely because they appear in this document. Follow the active repository layout and `AGENTS.md` unless a prompt explicitly instructs you to execute a phase from this plan.
> **Version:** 1.0 (Vision Snapshot — December 2026)

## Table of Contents

1. [How Agents and Maintainers Must Read This Document](#1-how-agents-and-maintainers-must-read-this-document)
2. [Core Philosophy & Product Boundaries](#2-core-philosophy--product-boundaries)
3. [Legacy Seed-Spec to Target Naming Map](#3-legacy-seed-spec-to-target-naming-map)
4. [Three-Tier Worx Suite Architecture (Target State)](#4-three-tier-worx-suite-architecture-target-state)
5. [LinoWorx Foundation Scope vs. Unscheduled Future Apps](#5-linoworx-foundation-scope-vs-unscheduled-future-apps)
6. [Cross-Suite Interoperability Contracts](#6-cross-suite-interoperability-contracts)
7. [Hardware Scaling Philosophy (Floor-to-Flagship Tablets)](#7-hardware-scaling-philosophy-floor-to-flagship-tablets)
8. [Independent Versioning & Maintenance Principles](#8-independent-versioning--maintenance-principles)
9. [Future Evolution Gates (Milestones M0–M8)](#9-future-evolution-gates-milestones-m0m8)
10. [Explicit Instructions for AI Coding Agents](#10-explicit-instructions-for-ai-coding-agents)

---

## 1. How Agents and Maintainers Must Read This Document

This file records **why** Worx Suite is shaped the way it is so future decisions stay cohesive without forcing premature abstraction today.

| Statement Category | Meaning | Action Allowed Without Explicit Prompt? |
| :--- | :--- | :--- |
| **`[ACTIVE BASELINE]`** | Design constraints locked for **LinoWorx** (vector + UI layout + CSS + OpenCode bridge). | Follow when modifying LinoWorx code. |
| **`[FUTURE TARGET]`** | Planned Worx Suite structure, naming, or multi-app foundation layout. | Use for naming consistency and design reviews only; **do not** migrate files proactively. |
| **`[FUTURE — DO NOT IMPLEMENT]`** | Unscheduled sibling apps, crates, or features reserved as conceptual slots. | **No.** Do not create stubs, dependencies, flags, or UI entries. |

---

## 2. Core Philosophy & Product Boundaries

Worx Suite is conceived as a **modular creative workshop**, not a monolithic mega-app and not a collection of copy-pasted repositories:

1. **Shared Platform, Lean Individual Apps:** Every creative tool shares foundational mechanics (scene arena, binary render IR, `.worx` container archiving, stylus input/palm rejection, glassmorphic tablet shell, storage, onboarding, and diagnostics). Each product app stays focused on its own craft and links **only** the foundation crates it actually needs.
2. **Headless Rust Core + Native Platform Shell:** All state, geometry, layout, CSS parsing, SVG I/O, spatial indexing, and deterministic OpenCode diffing live in platform-agnostic Rust crates. Rendering and hardware input stay in native Kotlin/Android (`android.graphics.Canvas`, `CanvasFrontBufferedRenderer`, `sora-editor`) to avoid shipping `skia-safe` bloat inside the NDK library and to keep the core portable to future desktop, iPadOS (Swift UniFFI), or Web (`wasm-bindgen`) shells.
3. **Host-Side AI Consolidation (Offline-First):** Heavy LLM and multimodal inference run on the host workstation via **OpenCode** (with an optional local MCP server), not on the tablet battery/SoC. File-based Handoff Bundles work offline first; live MCP accelerates the loop when connected.
4. **Tablet-Native Ergonomics With Desktop Escape Hatches:** The **Samsung Galaxy Tab S10 FE+** is the **baseline performance floor**, not a hardcoded ceiling. S-Pen / active-stylus drawing, strict finger-vs-stylus separation, resting-palm protection, and thumb-side modifier pucks come first, paired with full physical keyboard support in Samsung DeX.
5. **Deterministic Outputs & Safe Evolution:** Serialized files preserve unknown fields for forward/cross-app safety, diffs sort keys deterministically to keep AI tokens lean, and independent contracts use separate version numbers so minor changes do not trigger destructive migrations.
6. **Hard Negative Boundaries (LinoWorx Core):**
   * Do **NOT** compile or link `skia-safe` into any Rust NDK library.
   * Do **NOT** use raw pointers or `Rc<RefCell<T>>` inside the Rust scene graph.
   * Do **NOT** run local LLM or multimodal inference on the tablet.
   * Do **NOT** add CMYK/ICC print pipelines, EPS/AI/PDF import-export, raster brush engines, real-time multiplayer CRDT collaboration, cloud auth/sync, or animation timelines inside **LinoWorx**.
   * Do **NOT** place `#[uniffi::export]` FFI macros inside shared Tier 0 `crates/worx-*` libraries.

---

## 3. Legacy Seed-Spec to Target Naming Map

Earlier single-app planning documents (v0.1.0 and v0.2.0 specs) used prototype names before **Worx Suite** and **LinoWorx** were named. Do **not** assume an active codebase has already been renamed unless `Cargo.toml` and `settings.gradle.kts` confirm it.

| Concept | Early Seed Spec (v0.1.0 / v0.2.0) | Target Worx Suite Name (`[FUTURE TARGET]`) |
| :--- | :--- | :--- |
| Suite / Monorepo | `vector-ui-studio/` | `worx-suite/` |
| Foundation App Name | Vector & UI Design Studio | **LinoWorx** |
| Android `applicationId` | `com.studio.designer` | `com.worx.linoworx` |
| Rust Shared Library | `libstudio_engine.so` | `liblinoworx_engine.so` |
| Engine Crate Path | `engine/` | `crates/worx-*` (pure Rust) + `apps/linoworx/engine-ffi/` (UniFFI wrapper) |
| Android Module Path | `app/` | `platform/worx-*` (libraries) + `apps/linoworx/android/` (app shell) |
| Master Document Format | `.vui` (interim draft) / JSON snapshot | `.worx` (unified suite ZIP container; `.vui` read-only legacy alias if any files exist) |
| Shared Tablet Folder | `Documents/VectorUIStudio/` | `Documents/WorxSuite/` |
| Host OpenCode MCP Server | `tools/studio-mcp/` | `tools/worx-mcp/` |
| Dev Signing Keystore | `studio-dev.keystore` | `worx-suite-dev.keystore` |
| Rolling GitHub Release Tag | `dev-latest` | `linoworx-dev-latest` (per-app `<app>-dev-latest`) |

> **NOTE:** Treat the names in the *actual repository* (`Cargo.toml`, `settings.gradle.kts`, `AndroidManifest.xml`) as ground truth during edits. This table exists strictly to prevent naming confusion across specs.

---

## 4. Three-Tier Worx Suite Architecture (Target State)

To share foundations without creating a single bloated `.so` binary or duplicating repositories, the target monorepo separates pure domain libraries, thin per-app UniFFI facades, and independent Android app shells.

### 4.1 Target Directory Layout (`[FUTURE TARGET]`)

```text
worx-suite/
├── Cargo.toml                              # Workspace root (dev-opt + release profiles)
├── Cargo.lock                              # Committed lockfile for reproducible builds
├── rust-toolchain.toml                     # Pinned Rust, rustfmt, clippy, aarch64-linux-android
├── settings.gradle.kts                     # Multi-module Gradle build (:platform:* + :apps:*)
├── gradle/libs.versions.toml               # Single source of truth for Android dependency versions
├── AGENTS.md                               # Active repo rules for human and AI maintainers
├── docs/
│   ├── WORX_SUITE_VISION.md                # This file (future context only)
│   └── adr/                                # Immutable Architecture Decision Records (0001–0007)
├── scripts/
│   ├── build-android.sh                    # Parameterized: build-android.sh <app> [profile]
│   ├── inject-tab.sh                       # Parameterized: inject-tab.sh <app> <ui|full|release>
│   └── verify.sh                           # Shared fmt, clippy, tests, drift, Konsist, 16 KB check
│
├── crates/                                 # TIER 0 (Rust) — Pure headless libs; NO UniFFI macros
│   ├── worx-core/                          # SlotMap arena, Hot/Warm/Cold SecondaryMaps, DirtyFlags, undo/redo, revision, EngineError
│   ├── worx-render-ir/                     # DrawCommand, BinaryPath + geom_rev, FrameRenderParams, ColorSpace tags
│   ├── worx-archive/                       # Unified .worx ZIP container, migrations, atomic recovery, passthrough chunks
│   ├── worx-style/                         # lightningcss adapter, :root tokens, cascade, CssDiagnostic
│   ├── worx-layout/                        # taffy Flexbox/Grid solver (max traversal depth 64)
│   ├── worx-vector/                        # kurbo Beziers, booleans, width-spline envelopes, usvg SVG I/O
│   ├── worx-spatial/                       # rstar R-tree hit-testing, viewport culling, snap candidates
│   ├── worx-bridge/                        # OpenCode diff.json, RedlineNote, TargetStackAdapter, handoff_prompt.md
│   └── worx-capability/                    # Runtime capability flags & cross-app command/intent descriptors
│
├── platform/                               # TIER 0 (Kotlin / Android) — Reusable Gradle library modules
│   ├── worx-render-android/                # Canvas + BinaryPath pool, RenderNode cache, DeviceCapabilityProfiler, ADPF/ARR
│   ├── worx-input-android/                 # Vendor-neutral stylus router, 3-layer palm funnel, FrontBufferInk, ModifierPuck
│   ├── worx-ui-kit/                        # Glassmorphic pills, ModeSwitcher, Appearance Stack, WorxTheme, DeX shortcuts
│   ├── worx-code-editor/                   # sora-editor wrapper, CssSymbolBar, inline visual scrubbers, diagnostics
│   ├── worx-storage-android/               # SAF WorxSuite/ folder, atomic onPause() save, read-only Version History UI
│   ├── worx-opencode-android/              # BundleExporter, ScreenshotImporter, McpLiveEndpoint, BridgeDrawer
│   ├── worx-onboarding/                    # FirstRunSetup, SpenCalibrationPad, PlaygroundQuestHud, ContextualTipHost
│   └── worx-devtools/                      # GitHubReleaseUpdater, DevToolsDrawer, thermal/FPS/EngineError ring buffer
│
├── apps/                                   # TIER 1 & TIER 2 — Independent creative applications
│   ├── linoworx/                           # Foundation app (Vector & UI Design Studio + OpenCode Bridge)
│   │   ├── engine-ffi/                     # Thin UniFFI crate compiling liblinoworx_engine.so
│   │   │   ├── Cargo.toml                  # Gates uniffi/cli behind opt-in `bindgen` feature
│   │   │   ├── build.rs                    # 16 KB ELF linker flags for Android targets
│   │   │   ├── uniffi-bindgen.rs           # Host-side CLI wrapper calling uniffi::uniffi_bindgen_main()
│   │   │   └── src/lib.rs                  # Public #[uniffi::export] facade over worx-* crates
│   │   └── android/                        # applicationId = "com.worx.linoworx"
│   │       ├── build.gradle.kts
│   │       └── src/main/
│   │           ├── assets/onboarding_playground.worx
│   │           ├── jniLibs/arm64-v8a/liblinoworx_engine.so
│   │           └── java/com/worx/linoworx/ # MainActivity, LinoWorxViewModel, LinoWorxModes, bridge/
│   │
│   └── _template/                          # [FUTURE] Copy-ready skeleton for App #2+
│       ├── engine-ffi/
│       └── android/
│
└── tools/
    └── worx-mcp/                           # [FUTURE] Unified host-side OpenCode MCP server
```

### 4.2 Dependency & Layer Boundary Rules

| Layer / Boundary | Owning Module(s) | Hard Prohibition |
| :--- | :--- | :--- |
| Rust crate dependency direction | `crates/worx-*` | Depend downward only (`worx-core`, `worx-render-ir`). Feature crates (`style`, `layout`, `vector`) stay decoupled and are composed in `worx-bridge` or `apps/<app>/engine-ffi`. |
| UniFFI FFI exposure | `apps/<app>/engine-ffi/src/lib.rs` | Do **NOT** put `#[uniffi::export]` in `crates/worx-*`. Do **NOT** leak `slotmap::NodeKey`, `taffy::NodeId`, `kurbo::BezPath`, or `lightningcss` AST types across UniFFI. Do **NOT** let panics (`.unwrap()` / `.expect()`) unwind across FFI; return typed `EngineError` values. |
| Kotlin UI vs. generated FFI | `platform/worx-ui-kit`, `apps/<app>/android/.../bridge/` | UI composables talk only to ViewModel/state, never directly to `uniffi.*` or `bridge/` (enforced later by Konsist tests). Never hand-edit generated UniFFI bindings. |
| Scene, layout, CSS, curve math | `worx-core`, `worx-layout`, `worx-style`, `worx-vector` | Do **NOT** mutate document hierarchy, compute Flex/Grid layout, parse CSS with regex, or run curve clipping in Kotlin. |
| Live render path vs. SVG export | `worx-render-ir` vs. `worx-vector` | Keep ASCII SVG path strings strictly for `.svg` export and OpenCode bundles; use versioned `BinaryPath` + `geom_rev: u64` in the live render loop to eliminate per-frame string parsing and GC churn. |
| Stylus hover thread | `platform/worx-input-android` | Do **NOT** block the UI thread on Rust FFI during `ACTION_HOVER_MOVE`. Render hover/preview cues in `CanvasFrontBufferedRenderer` from lightweight cached snapshots. |
| Build tool isolation | `apps/<app>/engine-ffi/Cargo.toml` | Gate `uniffi/cli` behind an opt-in Cargo feature (`bindgen`) so the CLI code generator is never compiled into shipped `.so` libraries. |

### 4.3 Planned Architecture Decision Records (`docs/adr/`)

1. `0001-no-skia-safe-in-rust.md` — Render via Android's built-in `Canvas` using flat `DrawCommand` lists instead of linking `skia-safe` into Rust.
2. `0002-flat-slotmap-arena.md` — Store nodes in a flat `slotmap` arena with `SecondaryMap` hot/warm/cold splits and `u64` FFI handles instead of `Rc<RefCell<T>>`.
3. `0003-offline-first-opencode-bridge.md` — Run OpenCode and MCP on the host workstation with offline bundle fallback.
4. `0004-optimistic-base-rev-conflicts.md` — Guard external MCP writes with monotonic `base_rev` and wrap accepted batches into one undoable `HistoryEntry`.
5. `0005-separate-version-streams.md` — Version platform, app, engine API, container/schema, MCP protocol, and onboarding independently.
6. `0006-worx-suite-monorepo-thin-ffi.md` — Pair shared pure-Rust `worx-*` crates with thin per-app `*-ffi` UniFFI facades instead of a single mega-`.so` or copied repos.
7. `0007-unified-worx-container-passthrough.md` — Share one `.worx` archive across apps with lossless passthrough preservation for unknown app chunks.

---

## 5. LinoWorx Foundation Scope vs. Unscheduled Future Apps

| Product / Slot | Status | Reused Tier 0 Crates | Future Extension Crate (Not Built) |
| :--- | :--- | :--- | :--- |
| **LinoWorx** (`com.worx.linoworx`) — Vector & UI Design Studio + OpenCode Bridge | **`[ACTIVE BASELINE]`** | `core`, `render-ir`, `archive`, `style`, `layout`, `vector`, `spatial`, `bridge`, `capability` | None — stays lean and excludes CMYK/ICC, PDF/EPS, raster brushes, and timelines. |
| **Raster / Photo Studio Slot** | **`[FUTURE — DO NOT IMPLEMENT]`** | `core`, `render-ir`, `archive`, `spatial`, `worx-input-android`, `worx-ui-kit` | `worx-raster` (tiled pixels, GPU brush engine, adjustment layers) |
| **Page / Print Layout Slot** | **`[FUTURE — DO NOT IMPLEMENT]`** | `core`, `render-ir`, `archive`, `style`, `layout`, `vector`, `spatial` | `worx-print` (CMYK/ICC color management, PDF/EPS pipelines, spreads) |
| **Motion / Animation Slot** | **`[FUTURE — DO NOT IMPLEMENT]`** | `core`, `render-ir`, `archive`, `vector`, `style`, `layout` | `worx-timeline` (keyframes, easing curves, playback clock) |

### 5.1 Locked Baseline Dependency Snapshot (v0.1.0 Reference)

These are the baseline versions referenced when LinoWorx was locked. Treat upgrades (`uniffi`, `lightningcss`, `sora-editor`, `graphics-core`, `input-motionprediction`, NDK r28+, API 36) strictly as **isolated maintenance PRs**, never bundled with feature work.

* **Rust (`engine/` / `worx-*`):** `uniffi = "0.28"` (move `cli` behind `bindgen`), `slotmap = "1.0"`, `taffy = "0.7"`, `lightningcss = "1.0.0-alpha.63"`, `kurbo = "0.11"`, `usvg = "0.45"`, `rstar = "0.12"`, `serde = "1.0"`, `serde_json = "1.0"`, `thiserror = "2.0"`.
* **Android / Kotlin:** `compileSdk = 35` (plan migration to API 36 before Google Play distribution), `minSdk = 28`, NDK r27+ (`27.2.12479018` recommended; add 16 KB ELF linker flags in `build.rs` or move to NDK r28+), OpenJDK 17, `compose-bom:2025.02.00`, `activity-compose:1.10.0`, `graphics-core:1.0.2`, `input-motionprediction:1.0.0-beta04`, `sora-editor:0.23.5`, `language-textmate:0.23.5`, `jna:5.16.0` (`.aar`), and `konsist:0.17.3` (JVM architecture tests; re-pinned down from 0.18.1 — 0.18.x forces kotlin-stdlib 2.4.21 onto the unit-test classpath, which the frozen Kotlin 2.0.21 baseline compiler cannot read).
* **Platform Packaging Guardrail:** Align native `.so` binaries to **16 KB memory pages** at both link time (`-Wl,-z,max-page-size=16384`, `-Wl,-z,common-page-size=16384`) and APK packaging time (`useLegacyPackaging = false` with AGP 8.5.1+), verified via `zipalign -c -P 16 -v 4`, ahead of Google Play's February 1, 2027 enforcement date.

---

## 6. Cross-Suite Interoperability Contracts

These three contracts ensure future Worx Suite apps feel like one ecosystem rather than isolated tools.

### 6.1 Unified `.worx` Archive Format (`[FUTURE TARGET]`)

Every Worx app reads and writes a ZIP archive with extension `.worx` containing `manifest.json`, `scene.json`, `spec.css`, `baseline_scene.json`, `assets/*.svg`, optional `underlay.png`, `history/` checkpoints, and optional app-specific binary chunks (`chunks/*`).

```json
{
  "container_version": 1,
  "min_supported_version": 1,
  "app_owner": "linoworx",
  "document_profile": "vector_ui",
  "required_capabilities": ["vector", "layout", "style"],
  "optional_capabilities": ["redline_audit"],
  "schema_version": 1,
  "revision": 42
}
```

* **Lossless Passthrough Rule:** If App A opens a `.worx` document containing unknown fields or `chunks/*` owned by App B (for example, LinoWorx opening a future raster studio file), `worx-archive` preserves unknown JSON keys via `#[serde(default)]` + `#[serde(flatten)] pub extra: BTreeMap<String, serde_json::Value>` and copies unknown binary chunks untouched on save. Uneditable layers render from cached previews as locked layers.
* **Three-Layer Save Safety:**
  1. Atomic crash-recovery working copy (`.worx.recovery`: write `.tmp`, flush, rename) on ~3 s idle and `onPause()`.
  2. Read-only Version History checkpoints inside `history/` (auto-checkpoint every ~20 min active editing, before import/export/MCP writes, plus named manual milestones).
  3. Explicit Save vs. Export boundary inside SAF storage.

### 6.2 Shared Workspace Hub (`Documents/WorxSuite/`)

```text
Documents/WorxSuite/
├── shared/
│   ├── device_stylus.json      # Calibrated AXIS_PRESSURE floor/ceiling, curve, Left/Right handedness
│   ├── tokens/                 # Reusable :root semantic design-token CSS sheets
│   └── fonts/                  # User-imported fonts accessible across Worx apps
├── projects/                   # User .worx master files (outside APK cache; survives reinstalls/OTA)
└── opencode_bridge/            # Active OpenCode Handoff Bundles (.opencode/ui_bridge/ mirror)
```

### 6.3 Cross-App Handoff & Unified OpenCode MCP (`[FUTURE — DO NOT IMPLEMENT YET]`)

* **Suite Intent Contract:** `com.worx.action.OPEN_DOC` carrying the SAF document URI and optional `focus_node_id`. The sending app commits an atomic `.worx.recovery` checkpoint prior to handoff.
* **Shared Signing Key (`worx-suite-dev.keystore`):** Signing all `com.worx.*` APKs with one persistent keystore (stored outside Git and injected via CI secrets) preserves in-place USB/OTA updates and enables Android signature-level permissions for trusted sibling-app IPC.
* **Host-Side OpenCode MCP Router (`tools/worx-mcp/`):** Configured in `opencode.jsonc` under `mcp.servers` with `protocol: "auto"` to probe stateless Streamable HTTP/stdio MCP compatibility and fall back cleanly.

```jsonc
{
  "$schema": "[https://opencode.ai/config.json](https://opencode.ai/config.json)",
  "mcp": {
    "servers": {
      "worx-suite": {
        "type": "local",
        "command": ["node", "tools/worx-mcp/index.js"],
        "cwd": ".",
        "environment": {
          "BRIDGE_DIR": ".opencode/ui_bridge",
          "TABLET_URL": "[http://127.0.0.1:8765](http://127.0.0.1:8765)"
        },
        "protocol": "auto"
      }
    }
  }
}
```

* **MCP Conflict Rule:** Every MCP write tool must supply `base_rev` matching Rust's monotonic `revision: u64`. On mismatch, return the fresh `diff.json` instead of overwriting user edits. Accepted write batches wrap into a single undoable `HistoryEntry` with a non-blocking review banner on the tablet.
* **App-Namespaced Tools:** Suite discovery (`worx_list_apps`, `worx_active_doc`, `worx://active/manifest.json`) plus app-prefixed tools (`linoworx_get_node`, `linoworx_patch_css`, `linoworx_upsert_node`, `linoworx_add_annotation`, `linoworx_resolve_annotation`, `linoworx_export_bundle`).

---

## 7. Hardware Scaling Philosophy (Floor-to-Flagship Tablets)

Do **not** hardcode device names (`Build.MODEL`), fixed refresh rates, or fixed RAM assumptions. Scale from a single portable `arm64-v8a` binary using runtime capability probing (`DeviceCapabilityProfile`):

| Hardware Dimension | Baseline Floor (Tab S10 FE+) | Scaling Strategy for Higher / Future Tablets |
| :--- | :--- | :--- |
| **Refresh & Frame Budget** | 90 Hz (~11.11 ms budget) | Read peak Hz from `display.supportedModes` (not idle `refreshRate`). Target 6–8 ms work budget on baseline so 120 Hz (~8.33 ms) and 144 Hz+ (~6.94 ms) panels run smoothly. |
| **Memory & Texture Caps** | 8–12 GB RAM; `4096 px` underlay cap | Scale `underlayCapPx` (4096 → 6144 → 8192 px), `RenderNode` cache budget, and batch export workers dynamically from `ActivityManager.MemoryInfo.totalMem`. |
| **Core Topology & Scheduling** | Mixed prime/mid/efficiency ARMv9 cores, 4 MB L3 | Never pin threads manually. Use `SecondaryMap` hot/warm/cold splits, 1 dedicated Rust worker thread (avoid saturating efficiency cores), and null-checked ADPF `PerformanceHintManager` sessions (API 31+). |
| **Color Gamut** | sRGB / DCI-P3 check | Enable `DISPLAY_P3` window color mode only when `display.isWideColorGamut` is `true`. |
| **Dynamic Quality & Thermals** | Passive cooling | Poll `PowerManager.getThermalHeadroom(0)` from a single thread at intervals of 10+ seconds; step `effect_quality` (`2 → 1 → 0`) gradually instead of hitting OS throttling cliffs. Keep user override toggle in DevTools. |
| **Stylus Hardware** | Non-Bluetooth S Pen, `BUTTON_STYLUS_PRIMARY` | Build solely on vendor-neutral Android `MotionEvent` APIs (`TOOL_TYPE_STYLUS`, `AXIS_PRESSURE`, `AXIS_TILT`, `BUTTON_STYLUS_PRIMARY` latched on `ACTION_DOWN` to bypass hover Air Command interception). Never require a Samsung-only SDK. |
| **API Level Guards** | `minSdk = 28` | Guard `RenderNode` (API 29+), `Surface.setFrameRate` (API 30+), ADPF hints (API 31+), `FLAG_CANCELED` on `ACTION_POINTER_UP` (API 33+), and Adaptive Refresh Rate checks cleanly. |

**Compiler Profiles (`Cargo.toml` target configuration):**
* `dev-opt`: `inherits = "dev"`, `opt-level = 2`, `debug = false`, `lto = false`, `codegen-units = 16` (fast Tab S10 FE+ iteration).
* `release`: `opt-level = 3`, `lto = "thin"`, `codegen-units = 1`, `strip = "symbols"` (archive unstripped `.so` separately), `panic = "unwind"` (prevents unexpected Rust panics from hard-aborting the Android process across UniFFI).
* Avoid hardcoding `-C target-cpu=cortex-a720` or `-C target-cpu=cortex-x925` in shared builds; keep portable `aarch64-linux-android` baseline (optional runtime feature detection only if profiling proves a need).

---

## 8. Independent Versioning & Maintenance Principles

Never collapse all subsystems into one global version number. Maintain six separate version streams:

| Version Stream | Owner File | Bump Trigger |
| :--- | :--- | :--- |
| **`worx_platform_ver`** | Root `Cargo.toml` / `gradle/libs.versions.toml` | Breaking or notable change in shared `crates/worx-*` or `platform/worx-*`. |
| **App Release (`versionName` / `versionCode`)** | `apps/<app>/android/build.gradle.kts` / CI | Any APK published for that specific Worx app. |
| **`engine_api_version`** | `get_engine_info()` in `apps/<app>/engine-ffi` | Breaking change to any `#[uniffi::export]` contract. |
| **`container_version` / `schema_version`** | `crates/worx-archive` & `manifest.json` | Change to `.worx` archive structure or serialized `Node` fields (requires migration + frozen fixture test). |
| **OpenCode / MCP Protocol** | `tools/worx-mcp/` & `manifest.json` | Change to MCP tools, resources, or Handoff Bundle layout. |
| **`onboardingVersion`** | `platform/worx-onboarding` (`DataStore`) | Adding a new contextual tip / feature tour without resetting Day-1 user calibration. |

**Three-Tier Developer Update Loop (Target Ergonomics):**
* **Tier 1 (Live specs/assets):** `adb push` or `adb reverse tcp:8765 tcp:8765` into watched bridge folder (no APK reinstall).
* **Tier 2 (Kotlin/UI only):** `scripts/inject-tab.sh <app> ui` (skips `cargo-ndk`).
* **Tier 3 (Rust/UniFFI + APK):** `scripts/inject-tab.sh <app> full` (`dev-opt` + binding regen + `adb install -r -d`).
* **Cloud OTA:** Rolling per-app GitHub Releases (`<app>-dev-latest`) signed with the shared persistent keystore so USB and OTA builds stay interchangeable.

---

## 9. Future Evolution Gates (Milestones M0–M8)

Reference roadmap showing the intended vertical-slice build order. Do **not** skip ahead to later milestones unless explicitly requested.

| Milestone | Scope | Exit Gate |
| :--- | :--- | :--- |
| **M0 — Foundation & CI** | `worx-suite` layout, toolchain pins, `bindgen` gate, 16 KB ELF flags, ADRs `0001–0007`, `scripts/{build-android,inject-tab,verify}.sh`, CI workflow. | Stub `liblinoworx_engine.so` builds, passes `verify.sh`, passes 16 KB `zipalign`. |
| **M1 — Walking Skeleton** | `worx-core` (`SecondaryMap` + `DirtyFlags`), `worx-render-ir` (`BinaryPath` + `geom_rev`), `apps/linoworx/engine-ffi`, `StudioCanvasView` (`RenderNode`), Konsist `ArchitectureTest`, `linoworx-dev-latest` CI release. | Renders Rust-emitted shapes on Tab S10 FE+ with working undo and in-place OTA update. |
| **M2 — Headless Core Engines** | `worx-layout`, `worx-style`, `worx-vector`, `worx-spatial`, frozen v1 fixtures, golden SVG/CSS tests. | `cargo test --workspace` passes unit, golden, and degenerate-input tests cleanly. |
| **M3 — 90 Hz S-Pen & Palm UX** | `worx-input-android` (3-layer palm funnel, side-button latch, `FrontBufferInkController`, `OverlayReticleRenderer`, `ModifierPuck`, DeX shortcuts). | Hover snap rings feel fluid on Tab S10 FE+ with resting palm ignored and reliable `Alt` / side-button behavior. |
| **M4 — Workspace UI & CSS Editor** | `StudioScaffold`, `ModeSwitcher` (`Vector`, `Layout`, `Code`, `Audit`, `Export`), Isolation Mode, `InspectorDrawer`, `sora-editor` + `CssSymbolBar` + scrubbers. | End-to-end vector icon + Flex/Grid frame + live CSS editing + valid `.svg` export. |
| **M5 — `.worx` Save & Recovery** | `worx-archive` (passthrough chunks, migrations), atomic `.worx.recovery`, read-only Version History checkpoints inside SAF `Documents/WorxSuite/`. | Force-stop restores exact canvas; APK reinstall/OTA leaves all `.worx` files untouched. |
| **M6 — Offline OpenCode Bundles** | `worx-bridge` (`diff.json`, `TargetStackAdapter`, `handoff_prompt.md`), `RedlineNote` pins, screenshot underlay (`underlayCapPx`), `BundleExporter` (`Ctrl+E`). | Code → Visual → Code and Screenshot → Redline → Prompt loops work end-to-end offline. |
| **M7 — Live MCP & DevTools** | `tools/worx-mcp/`, `base_rev` enforcement, single-`HistoryEntry` AI undo batch banner, `worx-devtools` updater + ring-buffered `EngineError` viewer. | Valid `base_rev` patch applies as 1 undo step; stale `base_rev` returns fresh `diff.json`. |
| **M8 — Onboarding & Hardening** | `worx-onboarding` (`FirstRunSetup`, `SpenCalibrationPad`, `onboarding_playground.worx` quests, DeX-aware contextual tips), Home Gallery, `cargo-deny`/`cargo-audit`, accessibility pass. | Fresh install completes/skips setup, preserves `DataStore` across OTA, passes full `verify.sh`. |

---

## 10. Explicit Instructions for AI Coding Agents

When this document is present in your context:

1. **Do not confuse vision with current repo state.** Always inspect the actual repository tree, `Cargo.toml`, `settings.gradle.kts`, and `AGENTS.md` before referencing or editing paths.
2. **Do not execute unrequested refactors.** Never migrate `engine/`/`app/` into `crates/`/`platform/`/`apps/`, create `apps/_template/`, create `tools/worx-mcp/`, or stub `worx-raster`, `worx-print`, or `worx-timeline` unless the current user prompt explicitly assigns that task.
3. **Do not treat `[FUTURE — DO NOT IMPLEMENT]` items as missing TODOs or bugs.** Leave them untouched.
4. **Stay inside the active task scope while honoring the philosophy.** When writing new LinoWorx code inside an existing Tier 0 module (or code explicitly meant to be reusable), avoid hardcoding device names, product-only branding, or ASCII SVG strings inside hot render paths—without over-engineering speculative abstractions for apps that do not exist yet.
5. **Preserve hard prohibitions unconditionally.** Never introduce `skia-safe` in Rust, `Rc<RefCell<T>>` in scene graphs, CSS regex parsing or Flex/Grid layout math in Kotlin, un-gated `uniffi/cli` inside `.so` targets, `.unwrap()` across FFI, or dependency bumps mixed into feature commits.