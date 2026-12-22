# ADR 0001: Render via Android Canvas Instead of Linking `skia-safe`

- **Status:** Accepted (2026-12)
- **Context:** LinoWorx needs crisp, hardware-accelerated 2D rendering on the Galaxy Tab S10 FE+ (`arm64-v8a`) baseline floor and higher-refresh flagships with small APKs and fast Rust compile loops.
- **Decision:** Keep Tier 0 `crates/worx-*` headless and emit flat `Vec<DrawCommand>` lists containing versioned `BinaryPath` + `geom_rev` payloads painted onto Android's built-in Skia-backed `android.graphics.Canvas`.
- **Consequences:** Smaller `.so` size, zero `skia-safe` build bloat, faster NDK iteration, and renderer-agnostic Rust core (portable to desktop, iOS Metal, or Web Canvas later), at the cost of verifying visual parity if new platform renderers are added.
