# ADR 0002: Flat `slotmap` Scene Graph With Hot/Warm/Cold Splits

- **Status:** Accepted (2026-12)
- **Context:** Mutable parent/child scene trees with undo/redo, spatial indexing (`rstar`), and layout mapping (`taffy`) easily cause borrow-checker runtime panics or reference cycles when modeled with `Rc<RefCell<T>>` or raw pointers.
- **Decision:** Store nodes in `slotmap::SlotMap<NodeKey, HotNode>` paired with `SecondaryMap<NodeKey, WarmNode>` and `SecondaryMap<NodeKey, ColdNode>` inside `crates/worx-core`, exporting opaque stable `u64` handles across UniFFI.
- **Consequences:** Predictable ownership, cache-friendly hot render traversals, clean JSON snapshotting, and safe FFI handles; all hierarchy mutations flow strictly through `worx-core`.
