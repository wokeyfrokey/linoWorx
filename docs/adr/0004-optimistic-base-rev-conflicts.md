# ADR 0004: Optimistic `base_rev` Concurrency & Atomic Undo Batches

- **Status:** Accepted (2026-12)
- **Context:** S-Pen edits on glass and external MCP write calls from OpenCode can arrive near-simultaneously, risking silent lost updates.
- **Decision:** Maintain a monotonic `revision: u64` on every mutating Rust operation, require `base_rev` on every external MCP write call, return a fresh `diff.json` on mismatch instead of overwriting user edits, and wrap each accepted external batch into one undoable `HistoryNode` (`HistorySource::OpenCodeMcp`).
- **Consequences:** Users remain the final editor and can revert an AI batch in one tap; MCP clients must handle revision-conflict retries cleanly.
