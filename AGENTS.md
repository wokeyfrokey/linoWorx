# AGENTS.md — Worx Suite / LinoWorx

## Mandatory Reading First
Before editing code, read:
1. `docs/WORX_SUITE_VISION.md` — Worx Suite philosophy, 3-tier layout, `.worx` container rules, hardware scaling, and `[FUTURE — DO NOT IMPLEMENT]` guards.
2. `docs/LINOWORX_BASELINE_V010.md` — locked v0.1.0 baseline constraints, edge-case matrix, non-goals, and smoke-test requirements.
3. Relevant ADRs in `docs/adr/0001..0007`.

Do **NOT** modify files inside `Specs-LinoWorx/` (kept as immutable archive).

## Active Repository Layout (3-Tier Monorepo at Repo Root)
- `crates/worx-*` — **Tier 0 Rust**: Pure headless libraries (`core`, `render-ir`, `capability`, `style`, `layout`, `vector`, `spatial`, `archive`, `bridge`). NO `#[uniffi::export]` macros, NO `skia-safe`, NO `Rc<RefCell<T>>`.
- `platform/worx-*` — **Tier 0 Kotlin/Android**: Reusable library modules (`contracts`, `render-android`, `input-android`, `ui-kit`, `code-editor`, `storage-android`, `opencode-android`, `onboarding`, `devtools`). Depend only on `:platform:worx-contracts`, never `uniffi.*` or `bridge/`.
- `apps/linoworx/` — **Tier 1 App**:
  - `engine-ffi/` — Thin UniFFI facade (`liblinoworx_engine.so`), gates `uniffi/cli` behind opt-in `bindgen` feature, adds 16 KB ELF linker flags in `build.rs`.
  - `android/` — `com.worx.linoworx` Compose shell (`LinoWorxViewModel` is the sole adapter between `bridge/` and `worx-contracts`).
- `tools/worx-mcp/` — Host-side OpenCode MCP server (`opencode.jsonc`, `protocol: "auto"`). *(Explicitly authorized in Wave 3; all other `[FUTURE — DO NOT IMPLEMENT]` slots remain untouched.)*

## Hard Layer Boundary Table
| Layer / Boundary | Owner | Hard Prohibition |
| --- | --- | --- |
| Rust crate dependency direction | `crates/worx-*` | Depend downward only (`worx-core`, `worx-render-ir`, `worx-capability`). Compose feature crates inside `apps/<app>/engine-ffi`. |
| UniFFI FFI boundary | `apps/linoworx/engine-ffi/src/lib.rs` | No `#[uniffi::export]` in `crates/worx-*`. No `slotmap::NodeKey`, `taffy::NodeId`, `kurbo::BezPath`, or `lightningcss` AST across UniFFI. No `.unwrap()` / `.expect()` on fallible FFI paths. |
| Kotlin UI / Platform vs. FFI | `platform/worx-*`, `apps/linoworx/android` | Never import `uniffi.*` or `com.worx.linoworx.bridge.*` outside `LinoWorxViewModel`/approved bridge adapter (enforced by Konsist). Never hand-edit generated `bridge/` files. |
| Scene, layout, CSS, curve math | `worx-core`, `worx-layout`, `worx-style`, `worx-vector` | No CSS regex parsing, Flex/Grid math, hierarchy mutations, or curve clipping in Kotlin. |
| Live render vs. SVG export | `worx-render-ir` vs. `worx-vector` | Use versioned `BinaryPath` + `geom_rev: u64` in live `DrawCommand` loop; keep SVG path strings strictly in `.svg` export and `worx-bridge`. |
| Stylus hover thread | `platform/worx-input-android` | Zero blocking Rust FFI calls during `ACTION_HOVER_MOVE`. |
| Build-tool isolation | `apps/linoworx/engine-ffi/Cargo.toml` | Gate `uniffi/cli` behind opt-in `bindgen = ["uniffi/cli"]` so CLI codegen never links into `liblinoworx_engine.so`. |
| Hardware scaling | `DeviceCapabilityProfile` | No hardcoded `Build.MODEL`, fixed refresh rates, or fixed RAM caps. |

## Independent Version Streams
1. **`worx_platform_ver`** — Root `Cargo.toml` & `gradle/libs.versions.toml`
2. **App release (`versionName` / `versionCode`)** — `apps/linoworx/android/build.gradle.kts` / CI
3. **`engine_api_version`** — `get_engine_info()` in `apps/linoworx/engine-ffi`
4. **`container_version` / `schema_version`** — `crates/worx-archive` & `crates/worx-core` (`manifest.json` / `scene.json`)
5. **MCP protocol version** — `tools/worx-mcp/` & `manifest.json`
6. **`onboardingVersion`** — `platform/worx-onboarding` (`DataStore`)

## Determinism & Migration Rules
- Sort JSON keys (`BTreeMap`) and normalize floats to 2 decimal places in `worx-bridge`.
- Preserve unknown JSON fields with `#[serde(default)]` + `#[serde(flatten)] pub extra: BTreeMap<String, serde_json::Value>`.
- Preserve unknown `.worx` binary `chunks/*` untouched on save.
- Any serialized `Node` or `.worx` change requires bumping `schema_version`, adding a migration step, and adding a frozen fixture under `crates/worx-archive/tests/fixtures/`.
- Keep dependency upgrades in isolated PRs separate from feature work.

## Standard Commands
- Full verification: `bash scripts/verify.sh`
- Rust only: `cargo fmt --all -- --check && cargo clippy --workspace --all-targets -- -D warnings && cargo test --workspace`
- Build Android `.so` + UniFFI bindings: `bash scripts/build-android.sh linoworx dev-opt`
- Kotlin unit & Konsist tests: `./gradlew testDebugUnitTest`
- Inject UI-only changes: `bash scripts/inject-tab.sh linoworx ui`
- Inject full Rust + UniFFI + APK: `bash scripts/inject-tab.sh linoworx full`
- 16 KB alignment check: `zipalign -c -P 16 -v 4 apps/linoworx/android/build/outputs/apk/debug/linoworx-debug.apk`
