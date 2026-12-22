# ADR 0005: Independent Version Streams Across Suite, App, Engine, Container, MCP & Onboarding

- **Status:** Accepted (2026-12)
- **Context:** Collapsing every subsystem into a single global version integer forces destructive file migrations or Day-1 onboarding resets on unrelated app or protocol tweaks.
- **Decision:** Track six independent version streams: `worx_platform_ver`, app `versionName`/`versionCode`, `engine_api_version` (from `get_engine_info()`), `container_version`/`schema_version`, MCP protocol version, and `onboardingVersion` (`DataStore`).
- **Consequences:** Slightly more metadata fields to maintain, but safer upgrades and backwards-compatible `.worx` loading across releases.
