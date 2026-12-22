# ADR 0003: Host-Side OpenCode / MCP Bridge With Offline Bundle Fallback

- **Status:** Accepted (2026-12)
- **Context:** Running local LLMs or heavy multimodal inference directly on the tablet competes with 90–144 Hz rendering, drains battery, and couples the editor to specific model runtimes.
- **Decision:** Run OpenCode and `tools/worx-mcp/` on the host workstation, exchanging deterministic Handoff Bundles (`manifest.json`, `spec.css`, `scene.json`, `diff.json`, `assets/*.svg`, `handoff_prompt.md`, optional `annotated.png`) via SAF/Syncthing offline or `adb reverse` / optional LAN HTTP when connected.
- **Consequences:** The tablet stays lean and fully usable offline; live MCP operations accelerate the loop when the host bridge is running.
