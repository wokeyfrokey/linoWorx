## Summary
- What changed and why?

## Layer & Contract Checks
- [ ] Respects `AGENTS.md` layer boundaries (no CSS regex, Flex/Grid math, or curve math in Kotlin; no `skia-safe` or `Rc<RefCell<T>>` in Rust).
- [ ] No `#[uniffi::export]` added inside Tier 0 `crates/worx-*` crates.
- [ ] No external Rust crate types (`slotmap::NodeKey`, `taffy::NodeId`, `kurbo::BezPath`, `lightningcss` AST) leaked across UniFFI.
- [ ] No `.unwrap()` / `.expect()` introduced on fallible FFI paths.
- [ ] `uniffi/cli` remains gated behind the opt-in `bindgen` feature in `apps/linoworx/engine-ffi/Cargo.toml`.

## Regeneration & Schema Safety
- [ ] If any `#[uniffi::export]` changed: ran `bash scripts/build-android.sh linoworx dev-opt` and committed updated `apps/linoworx/android/src/main/java/com/worx/linoworx/bridge/` files.
- [ ] If serialized `Node` or `.worx` fields changed: bumped `schema_version` / `container_version`, added a migration step, preserved `extra` & `chunks/*`, and added a frozen fixture under `crates/worx-archive/tests/fixtures/`.
- [ ] If `worx-bridge` output changed: updated golden snapshot tests intentionally.

## Verification
- [ ] `cargo fmt --all -- --check` & `cargo clippy --workspace --all-targets -- -D warnings`
- [ ] `cargo test --workspace`
- [ ] `./gradlew testDebugUnitTest` (includes Konsist `ArchitectureTest`)
- [ ] If native code / dependencies changed: verified 16 KB alignment (`zipalign -c -P 16 -v 4 ...`) and kept dependency bumps separate from feature edits.
- [ ] Tested on Galaxy Tab S10 FE+ (if touching S-Pen, `CanvasFrontBufferedRenderer`, DeX shortcuts, or OTA updater).
