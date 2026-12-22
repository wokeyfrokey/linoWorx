# ADR 0006: Worx Suite Three-Tier Monorepo With Thin Per-App UniFFI Facades

- **Status:** Accepted (2026-12)
- **Context:** Shipping multiple future creative tools from one bloated `.so` wastes binary size and couples releases, while copying repositories forks foundational mechanics.
- **Decision:** Place pure headless Rust domain crates in `crates/worx-*` (zero `#[uniffi::export]` macros) and reusable Kotlin modules in `platform/worx-*`, then compose only needed crates inside thin per-app `apps/<app>/engine-ffi/` UniFFI facades that gate `uniffi/cli` behind an opt-in `bindgen` feature.
- **Consequences:** Lean per-app `.so` libraries (no CLI codegen bloat), zero duplication across apps, and strict Konsist/Cargo layer boundaries.
