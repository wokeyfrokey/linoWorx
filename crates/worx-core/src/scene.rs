use crate::error::{EngineError, EngineResult};
use crate::flags::DirtyFlags;
use crate::history::{HistoryArena, HistoryId, HistoryRowSummary, HistorySource, UndoOp};
use crate::node::{
    BlendModeTag, CanvasGuide, ColdNode, FlowConnector, HotNode, LayoutSpec, NodeId, NodeKey,
    NodeKind, Rect, ResolvedStyle, SceneSnapshot, SerializedNode, StoryboardCaption,
    VectorPathData, WarmNode, WidthStop,
};
use slotmap::{SecondaryMap, SlotMap};
use std::collections::{BTreeMap, HashSet};

pub const CURRENT_SCHEMA_VERSION: u32 = 1;
pub const MIN_SUPPORTED_SCHEMA_VERSION: u32 = 1;

/// High-level MCP mutation command wrapped into a single atomic `UndoOp::Batch`.
#[derive(Clone, Debug, PartialEq)]
pub enum McpMutation {
    PatchCssSheet(String),
    SetFill {
        node_id: NodeId,
        color_argb: Option<u32>,
    },
    SetBounds {
        node_id: NodeId,
        bounds: Rect,
    },
    ResolveAnnotation {
        node_id: NodeId,
        resolved: bool,
        summary: Option<String>,
    },
    SetCssClass {
        node_id: NodeId,
        css_class: Option<String>,
    },
}

/// Flat `slotmap` scene arena with Hot/Warm/Cold splits, branching undo/redo, and optimistic revisions.
#[derive(Clone, Debug)]
pub struct Scene {
    pub hot: SlotMap<NodeKey, HotNode>,
    pub warm: SecondaryMap<NodeKey, WarmNode>,
    pub cold: SecondaryMap<NodeKey, ColdNode>,
    id_to_key: BTreeMap<NodeId, NodeKey>,
    key_to_id: SecondaryMap<NodeKey, NodeId>,
    next_node_id: NodeId,
    pub roots: Vec<NodeKey>,
    pub flow_connectors: Vec<FlowConnector>,
    pub captions: BTreeMap<NodeId, StoryboardCaption>,
    pub guides: Vec<CanvasGuide>,
    pub css_sheet: String,
    pub revision: u64,
    pub baseline_scene_json: Option<String>,
    pub history: HistoryArena,
    pub next_pin_number: u32,
    pub next_connector_id: u64,
    pub next_guide_id: u64,
    pub extra: BTreeMap<String, serde_json::Value>,
}

impl Default for Scene {
    fn default() -> Self {
        Self::new()
    }
}

impl Scene {
    pub fn new() -> Self {
        Self {
            hot: SlotMap::with_key(),
            warm: SecondaryMap::new(),
            cold: SecondaryMap::new(),
            id_to_key: BTreeMap::new(),
            key_to_id: SecondaryMap::new(),
            next_node_id: 1,
            roots: Vec::new(),
            flow_connectors: Vec::new(),
            captions: BTreeMap::new(),
            guides: Vec::new(),
            css_sheet: String::new(),
            revision: 0,
            baseline_scene_json: None,
            history: HistoryArena::default(),
            next_pin_number: 1,
            next_connector_id: 1,
            next_guide_id: 1,
            extra: BTreeMap::new(),
        }
    }

    pub fn node_count(&self) -> usize {
        self.hot.len()
    }

    pub fn key_for_id(&self, id: NodeId) -> Option<NodeKey> {
        self.id_to_key.get(&id).copied()
    }

    pub fn id_for_key(&self, key: NodeKey) -> Option<NodeId> {
        self.key_to_id.get(key).copied()
    }

    pub fn iter_node_ids(&self) -> impl Iterator<Item = NodeId> + '_ {
        self.id_to_key.keys().copied()
    }

    pub fn root_ids(&self) -> Vec<NodeId> {
        self.roots
            .iter()
            .filter_map(|k| self.key_to_id.get(*k).copied())
            .collect()
    }

    pub fn child_ids(&self, parent_id: NodeId) -> EngineResult<Vec<NodeId>> {
        let key = self.require_key(parent_id)?;
        let hot = self
            .hot
            .get(key)
            .ok_or(EngineError::NodeNotFound { node_id: parent_id })?;
        Ok(hot
            .children
            .iter()
            .filter_map(|k| self.key_to_id.get(*k).copied())
            .collect())
    }

    pub fn parent_id(&self, node_id: NodeId) -> EngineResult<Option<NodeId>> {
        let key = self.require_key(node_id)?;
        let hot = self
            .hot
            .get(key)
            .ok_or(EngineError::NodeNotFound { node_id })?;
        Ok(hot.parent.and_then(|pk| self.key_to_id.get(pk).copied()))
    }

    pub fn create_node(
        &mut self,
        name: impl Into<String>,
        kind: NodeKind,
        parent_id: Option<NodeId>,
        bounds: Rect,
        timestamp_ms: u64,
    ) -> EngineResult<NodeId> {
        let parent_key = match parent_id {
            Some(pid) => Some(self.require_key(pid)?),
            None => None,
        };
        let id = self.next_node_id;
        self.next_node_id = self.next_node_id.saturating_add(1);

        let mut normalized_kind = kind;
        if let NodeKind::Annotation(ref mut note) = normalized_kind {
            if note.pin_number == 0 {
                note.pin_number = self.next_pin_number;
                self.next_pin_number = self.next_pin_number.saturating_add(1);
            } else if note.pin_number >= self.next_pin_number {
                self.next_pin_number = note.pin_number.saturating_add(1);
            }
        }
        let clip_default = matches!(normalized_kind, NodeKind::Artboard { .. });
        let hot = HotNode {
            parent: parent_key,
            children: Vec::new(),
            bounds,
            visible: true,
            locked: false,
            clip_children: clip_default,
            is_mask: false,
            isolated: false,
            dirty: DirtyFlags::ALL,
            geom_rev: 1,
            opacity: 1.0,
            blend_mode: BlendModeTag::Normal,
        };
        let warm = WarmNode {
            kind: normalized_kind,
            layout: LayoutSpec::default(),
            resolved_style: ResolvedStyle::default(),
            inline_style: BTreeMap::new(),
            css_class: None,
        };
        let cold = ColdNode {
            name: name.into(),
            expanded: true,
            extra: BTreeMap::new(),
        };

        let key = self.hot.insert(hot);
        self.warm.insert(key, warm);
        self.cold.insert(key, cold);
        self.id_to_key.insert(id, key);
        self.key_to_id.insert(key, id);

        let index = match parent_key {
            Some(pk) => {
                if let Some(parent_hot) = self.hot.get_mut(pk) {
                    let idx = parent_hot.children.len();
                    parent_hot.children.push(key);
                    parent_hot.dirty.insert(DirtyFlags::LAYOUT);
                    idx
                } else {
                    0
                }
            }
            None => {
                let idx = self.roots.len();
                self.roots.push(key);
                idx
            }
        };

        let serialized = self.serialize_node(key)?;
        self.bump_revision();
        self.history.push(
            format!("Create {}", serialized.name),
            HistorySource::User,
            None,
            timestamp_ms,
            UndoOp::CreateNode {
                node: Box::new(serialized),
                index,
            },
        );
        Ok(id)
    }

    pub fn delete_node(&mut self, node_id: NodeId, timestamp_ms: u64) -> EngineResult<()> {
        let key = self.require_key(node_id)?;
        let (parent_id, index) = self.locate_in_parent(key)?;
        let subtree = self.collect_subtree_serialized(key)?;
        let subtree_ids: HashSet<NodeId> = subtree.iter().map(|n| n.id).collect();
        let removed_connectors: Vec<FlowConnector> = self
            .flow_connectors
            .iter()
            .filter(|c| {
                subtree_ids.contains(&c.from_node_id) || subtree_ids.contains(&c.to_node_id)
            })
            .cloned()
            .collect();

        let label = self
            .cold
            .get(key)
            .map(|c| format!("Delete {}", c.name))
            .unwrap_or_else(|| format!("Delete node {node_id}"));

        self.remove_subtree_internal(key);
        self.flow_connectors.retain(|c| {
            !subtree_ids.contains(&c.from_node_id) && !subtree_ids.contains(&c.to_node_id)
        });
        self.bump_revision();
        self.history.push(
            label,
            HistorySource::User,
            None,
            timestamp_ms,
            UndoOp::DeleteNode {
                subtree,
                root_id: node_id,
                parent_id,
                index,
                removed_connectors,
            },
        );
        Ok(())
    }

    pub fn reparent_node(
        &mut self,
        node_id: NodeId,
        new_parent_id: Option<NodeId>,
        new_index: usize,
        timestamp_ms: u64,
    ) -> EngineResult<()> {
        let key = self.require_key(node_id)?;
        if let Some(npid) = new_parent_id {
            let npkey = self.require_key(npid)?;
            if npkey == key || self.is_descendant(npkey, key) {
                return Err(EngineError::CycleDetected { node_id });
            }
        }
        let (old_parent, old_idx) = self.locate_in_parent(key)?;
        let bounded_idx = self.apply_reparent_internal(node_id, new_parent_id, new_index)?;
        self.bump_revision();
        self.history.push(
            "Move layer",
            HistorySource::User,
            None,
            timestamp_ms,
            UndoOp::Reparent {
                node_id,
                old_parent,
                old_idx,
                new_parent: new_parent_id,
                new_idx: bounded_idx,
            },
        );
        Ok(())
    }

    pub fn set_bounds(
        &mut self,
        node_id: NodeId,
        new_bounds: Rect,
        coalesce_key: Option<u64>,
        timestamp_ms: u64,
    ) -> EngineResult<()> {
        self.apply_transform_batch(vec![(node_id, new_bounds)], coalesce_key, timestamp_ms)
    }

    pub fn apply_transform_batch(
        &mut self,
        updates: Vec<(NodeId, Rect)>,
        coalesce_key: Option<u64>,
        timestamp_ms: u64,
    ) -> EngineResult<()> {
        if updates.is_empty() {
            return Ok(());
        }
        let mut records = Vec::with_capacity(updates.len());
        for (node_id, new_bounds) in updates {
            let key = self.require_key(node_id)?;
            let hot = self
                .hot
                .get_mut(key)
                .ok_or(EngineError::NodeNotFound { node_id })?;
            let old_bounds = hot.bounds;
            hot.bounds = new_bounds;
            hot.geom_rev = hot.geom_rev.saturating_add(1);
            hot.dirty.insert(
                DirtyFlags::LAYOUT
                    .union(DirtyFlags::GEOMETRY)
                    .union(DirtyFlags::SPATIAL)
                    .union(DirtyFlags::PAINT),
            );
            records.push((node_id, old_bounds, new_bounds));
        }
        self.bump_revision();
        self.history.push(
            if records.len() == 1 {
                "Transform node"
            } else {
                "Transform selection"
            },
            HistorySource::User,
            coalesce_key,
            timestamp_ms,
            UndoOp::TransformBatch(records),
        );
        Ok(())
    }

    pub fn set_fill_argb(
        &mut self,
        node_id: NodeId,
        new_argb: Option<u32>,
        coalesce_key: Option<u64>,
        timestamp_ms: u64,
    ) -> EngineResult<()> {
        let key = self.require_key(node_id)?;
        let old_argb = self
            .warm
            .get(key)
            .ok_or(EngineError::NodeNotFound { node_id })?
            .resolved_style
            .fill_argb;
        self.set_fill_internal(node_id, new_argb)?;
        self.bump_revision();
        self.history.push(
            "Change fill",
            HistorySource::User,
            coalesce_key,
            timestamp_ms,
            UndoOp::FillChange {
                node_id,
                old_argb,
                new_argb,
            },
        );
        Ok(())
    }

    pub fn set_visibility_lock(
        &mut self,
        node_id: NodeId,
        visible: bool,
        locked: bool,
        timestamp_ms: u64,
    ) -> EngineResult<()> {
        let key = self.require_key(node_id)?;
        let hot = self
            .hot
            .get_mut(key)
            .ok_or(EngineError::NodeNotFound { node_id })?;
        let (old_visible, old_locked) = (hot.visible, hot.locked);
        hot.visible = visible;
        hot.locked = locked;
        hot.dirty
            .insert(DirtyFlags::SPATIAL.union(DirtyFlags::PAINT));
        self.bump_revision();
        self.history.push(
            "Update visibility/lock",
            HistorySource::User,
            None,
            timestamp_ms,
            UndoOp::VisibilityLock {
                node_id,
                old_visible,
                old_locked,
                new_visible: visible,
                new_locked: locked,
            },
        );
        Ok(())
    }

    pub fn set_width_stops(
        &mut self,
        node_id: NodeId,
        stops: Vec<WidthStop>,
        coalesce_key: Option<u64>,
        timestamp_ms: u64,
    ) -> EngineResult<()> {
        let key = self.require_key(node_id)?;
        let old_stops = match &self
            .warm
            .get(key)
            .ok_or(EngineError::NodeNotFound { node_id })?
            .kind
        {
            NodeKind::Path(p) => p.width_stops.clone(),
            other => {
                return Err(EngineError::InvalidInput {
                    message: format!("Expected Path node, got {}", other.type_name()),
                });
            }
        };
        let mut clamped: Vec<WidthStop> = stops
            .into_iter()
            .map(|s| WidthStop::clamped(s.t, s.left_width, s.right_width))
            .collect();
        clamped.sort_by(|a, b| a.t.total_cmp(&b.t));

        self.set_width_stops_internal(node_id, clamped.clone())?;
        self.bump_revision();
        self.history.push(
            "Edit width profile",
            HistorySource::User,
            coalesce_key,
            timestamp_ms,
            UndoOp::WidthStopsReplace {
                node_id,
                old_stops,
                new_stops: clamped,
            },
        );
        Ok(())
    }

    pub fn replace_path_data(
        &mut self,
        node_id: NodeId,
        new_path: VectorPathData,
        timestamp_ms: u64,
    ) -> EngineResult<()> {
        let key = self.require_key(node_id)?;
        let old_path = match &self
            .warm
            .get(key)
            .ok_or(EngineError::NodeNotFound { node_id })?
            .kind
        {
            NodeKind::Path(p) => p.clone(),
            other => {
                return Err(EngineError::InvalidInput {
                    message: format!("Expected Path node, got {}", other.type_name()),
                });
            }
        };
        self.set_path_internal(node_id, new_path.clone())?;
        self.bump_revision();
        self.history.push(
            "Edit vector path",
            HistorySource::User,
            None,
            timestamp_ms,
            UndoOp::PathReplace {
                node_id,
                old_path,
                new_path,
            },
        );
        Ok(())
    }

    pub fn set_layout(
        &mut self,
        node_id: NodeId,
        new_layout: LayoutSpec,
        timestamp_ms: u64,
    ) -> EngineResult<()> {
        let key = self.require_key(node_id)?;
        let old_layout = self
            .warm
            .get(key)
            .ok_or(EngineError::NodeNotFound { node_id })?
            .layout
            .clone();
        self.set_layout_internal(node_id, new_layout.clone())?;
        self.bump_revision();
        self.history.push(
            "Update layout",
            HistorySource::User,
            None,
            timestamp_ms,
            UndoOp::LayoutChange {
                node_id,
                old_layout: Box::new(old_layout),
                new_layout: Box::new(new_layout),
            },
        );
        Ok(())
    }

    pub fn set_css_sheet(
        &mut self,
        new_css: impl Into<String>,
        coalesce_key: Option<u64>,
        timestamp_ms: u64,
    ) {
        let new_css = new_css.into();
        let old_css = std::mem::replace(&mut self.css_sheet, new_css.clone());
        self.mark_all_dirty(
            DirtyFlags::STYLE
                .union(DirtyFlags::LAYOUT)
                .union(DirtyFlags::PAINT),
        );
        self.bump_revision();
        self.history.push(
            "Edit CSS sheet",
            HistorySource::User,
            coalesce_key,
            timestamp_ms,
            UndoOp::CssSheetReplace { old_css, new_css },
        );
    }

    pub fn set_css_class(
        &mut self,
        node_id: NodeId,
        css_class: Option<String>,
        timestamp_ms: u64,
    ) -> EngineResult<()> {
        let key = self.require_key(node_id)?;
        let old_class = self
            .warm
            .get(key)
            .ok_or(EngineError::NodeNotFound { node_id })?
            .css_class
            .clone();
        self.set_css_class_internal(node_id, css_class.clone())?;
        self.bump_revision();
        self.history.push(
            "Bind CSS class",
            HistorySource::User,
            None,
            timestamp_ms,
            UndoOp::CssClassChange {
                node_id,
                old_class,
                new_class: css_class,
            },
        );
        Ok(())
    }

    pub fn rename_node(
        &mut self,
        node_id: NodeId,
        new_name: impl Into<String>,
        timestamp_ms: u64,
    ) -> EngineResult<()> {
        let key = self.require_key(node_id)?;
        let new_name = new_name.into();
        let cold = self
            .cold
            .get_mut(key)
            .ok_or(EngineError::NodeNotFound { node_id })?;
        let old_name = std::mem::replace(&mut cold.name, new_name.clone());
        self.bump_revision();
        self.history.push(
            "Rename layer",
            HistorySource::User,
            None,
            timestamp_ms,
            UndoOp::Rename {
                node_id,
                old_name,
                new_name,
            },
        );
        Ok(())
    }

    pub fn resolve_annotation(
        &mut self,
        node_id: NodeId,
        resolved: bool,
        summary: Option<String>,
        timestamp_ms: u64,
    ) -> EngineResult<()> {
        let (old_resolved, old_summary) =
            self.set_annotation_resolved_internal(node_id, resolved, summary.clone())?;
        self.bump_revision();
        self.history.push(
            if resolved {
                "Resolve redline"
            } else {
                "Reopen redline"
            },
            HistorySource::User,
            None,
            timestamp_ms,
            UndoOp::AnnotationResolve {
                node_id,
                old_resolved,
                old_summary,
                new_resolved: resolved,
                new_summary: summary,
            },
        );
        Ok(())
    }

    /// Executes an optimistic `base_rev`-validated batch from OpenCode MCP as ONE undoable entry.
    pub fn apply_mcp_batch(
        &mut self,
        base_rev: u64,
        label: impl Into<String>,
        mutations: Vec<McpMutation>,
        timestamp_ms: u64,
    ) -> EngineResult<u64> {
        if base_rev != self.revision {
            return Err(EngineError::RevisionConflict {
                expected_rev: base_rev,
                current_rev: self.revision,
            });
        }
        if mutations.is_empty() {
            return Ok(self.revision);
        }

        // Validate all target node IDs before mutating anything so failures stay atomic.
        for mutation in &mutations {
            match mutation {
                McpMutation::PatchCssSheet(_) => {}
                McpMutation::SetFill { node_id, .. }
                | McpMutation::SetBounds { node_id, .. }
                | McpMutation::ResolveAnnotation { node_id, .. }
                | McpMutation::SetCssClass { node_id, .. } => {
                    self.require_key(*node_id)?;
                }
            }
        }

        let mut ops = Vec::with_capacity(mutations.len());
        for mutation in mutations {
            match mutation {
                McpMutation::PatchCssSheet(new_css) => {
                    let old_css = std::mem::replace(&mut self.css_sheet, new_css.clone());
                    self.mark_all_dirty(
                        DirtyFlags::STYLE
                            .union(DirtyFlags::LAYOUT)
                            .union(DirtyFlags::PAINT),
                    );
                    ops.push(UndoOp::CssSheetReplace { old_css, new_css });
                }
                McpMutation::SetFill {
                    node_id,
                    color_argb,
                } => {
                    let key = self.require_key(node_id)?;
                    let old_argb = self
                        .warm
                        .get(key)
                        .ok_or(EngineError::NodeNotFound { node_id })?
                        .resolved_style
                        .fill_argb;
                    self.set_fill_internal(node_id, color_argb)?;
                    ops.push(UndoOp::FillChange {
                        node_id,
                        old_argb,
                        new_argb: color_argb,
                    });
                }
                McpMutation::SetBounds { node_id, bounds } => {
                    let key = self.require_key(node_id)?;
                    let hot = self
                        .hot
                        .get_mut(key)
                        .ok_or(EngineError::NodeNotFound { node_id })?;
                    let old_bounds = hot.bounds;
                    hot.bounds = bounds;
                    hot.geom_rev = hot.geom_rev.saturating_add(1);
                    hot.dirty.insert(
                        DirtyFlags::LAYOUT
                            .union(DirtyFlags::GEOMETRY)
                            .union(DirtyFlags::SPATIAL)
                            .union(DirtyFlags::PAINT),
                    );
                    ops.push(UndoOp::TransformBatch(vec![(node_id, old_bounds, bounds)]));
                }
                McpMutation::ResolveAnnotation {
                    node_id,
                    resolved,
                    summary,
                } => {
                    let (old_resolved, old_summary) =
                        self.set_annotation_resolved_internal(node_id, resolved, summary.clone())?;
                    ops.push(UndoOp::AnnotationResolve {
                        node_id,
                        old_resolved,
                        old_summary,
                        new_resolved: resolved,
                        new_summary: summary,
                    });
                }
                McpMutation::SetCssClass { node_id, css_class } => {
                    let key = self.require_key(node_id)?;
                    let old_class = self
                        .warm
                        .get(key)
                        .ok_or(EngineError::NodeNotFound { node_id })?
                        .css_class
                        .clone();
                    self.set_css_class_internal(node_id, css_class.clone())?;
                    ops.push(UndoOp::CssClassChange {
                        node_id,
                        old_class,
                        new_class: css_class,
                    });
                }
            }
        }

        self.bump_revision();
        self.history.push(
            label,
            HistorySource::OpenCodeMcp,
            None,
            timestamp_ms,
            UndoOp::Batch(ops),
        );
        Ok(self.revision)
    }

    pub fn undo(&mut self) -> EngineResult<Option<String>> {
        let Some(node) = self.history.step_undo() else {
            return Ok(None);
        };
        self.apply_op(&node.op, false)?;
        self.bump_revision();
        Ok(Some(node.label))
    }

    pub fn redo(&mut self) -> EngineResult<Option<String>> {
        let Some(node) = self.history.step_redo() else {
            return Ok(None);
        };
        self.apply_op(&node.op, true)?;
        self.bump_revision();
        Ok(Some(node.label))
    }

    pub fn cycle_future(&mut self) -> Option<HistoryId> {
        self.history.cycle_future()
    }

    pub fn scrub_history(&mut self, target_id: Option<HistoryId>) -> EngineResult<()> {
        let plan = self
            .history
            .plan_scrub_to(target_id)
            .ok_or(EngineError::InvalidInput {
                message: format!("Unknown history entry id: {target_id:?}"),
            })?;
        for uid in plan.undo_ids {
            if let Some(op) = self.history.get(uid).map(|n| n.op.clone()) {
                self.apply_op(&op, false)?;
            }
        }
        for rid in plan.redo_ids {
            if let Some(op) = self.history.get(rid).map(|n| n.op.clone()) {
                self.apply_op(&op, true)?;
            }
        }
        self.history.commit_current_and_branch(target_id);
        self.bump_revision();
        Ok(())
    }

    pub fn history_summaries(&self) -> Vec<HistoryRowSummary> {
        self.history.entries_summary()
    }

    pub fn mark_all_dirty(&mut self, flags: DirtyFlags) {
        for hot in self.hot.values_mut() {
            hot.dirty.insert(flags);
        }
    }

    pub fn clear_dirty_flags(&mut self, flags: DirtyFlags) {
        for hot in self.hot.values_mut() {
            hot.dirty.remove(flags);
        }
    }

    pub fn capture_baseline_json(&mut self) -> EngineResult<String> {
        let json = serde_json::to_string_pretty(&self.to_snapshot()).map_err(|e| {
            EngineError::Internal {
                message: format!("Failed to serialize baseline snapshot: {e}"),
            }
        })?;
        self.baseline_scene_json = Some(json.clone());
        Ok(json)
    }

    pub fn to_snapshot(&self) -> SceneSnapshot {
        let mut nodes = Vec::with_capacity(self.hot.len());
        for (&id, &key) in &self.id_to_key {
            if let Ok(sn) = self.serialize_node(key) {
                debug_assert_eq!(sn.id, id);
                nodes.push(sn);
            }
        }
        SceneSnapshot {
            schema_version: CURRENT_SCHEMA_VERSION,
            min_supported_version: MIN_SUPPORTED_SCHEMA_VERSION,
            revision: self.revision,
            css_sheet: self.css_sheet.clone(),
            roots: self.root_ids(),
            nodes,
            flow_connectors: self.flow_connectors.clone(),
            captions: self.captions.values().cloned().collect(),
            guides: self.guides.clone(),
            extra: self.extra.clone(),
        }
    }

    pub fn from_snapshot(snapshot: SceneSnapshot) -> EngineResult<Self> {
        if snapshot.schema_version > CURRENT_SCHEMA_VERSION
            || snapshot.min_supported_version > CURRENT_SCHEMA_VERSION
        {
            return Err(EngineError::UnsupportedSchemaVersion {
                found: snapshot.schema_version,
                min_supported: MIN_SUPPORTED_SCHEMA_VERSION,
                max_supported: CURRENT_SCHEMA_VERSION,
            });
        }

        let mut scene = Self::new();
        scene.css_sheet = snapshot.css_sheet;
        scene.revision = snapshot.revision;
        scene.flow_connectors = snapshot.flow_connectors;
        scene.guides = snapshot.guides;
        scene.extra = snapshot.extra;
        for caption in snapshot.captions {
            scene.captions.insert(caption.node_id, caption);
        }

        let mut max_id = 0u64;
        let mut max_pin = 0u32;
        for sn in &snapshot.nodes {
            max_id = max_id.max(sn.id);
            if let NodeKind::Annotation(ref note) = sn.kind {
                max_pin = max_pin.max(note.pin_number);
            }
            let hot = HotNode {
                parent: None,
                children: Vec::new(),
                bounds: sn.bounds,
                visible: sn.visible,
                locked: sn.locked,
                clip_children: sn.clip_children,
                is_mask: sn.is_mask,
                isolated: sn.isolated,
                dirty: DirtyFlags::ALL,
                geom_rev: 1,
                opacity: sn.opacity,
                blend_mode: sn.blend_mode,
            };
            let warm = WarmNode {
                kind: sn.kind.clone(),
                layout: sn.layout.clone(),
                resolved_style: sn.resolved_style.clone(),
                inline_style: sn.inline_style.clone(),
                css_class: sn.css_class.clone(),
            };
            let cold = ColdNode {
                name: sn.name.clone(),
                expanded: sn.expanded,
                extra: sn.extra.clone(),
            };
            let key = scene.hot.insert(hot);
            scene.warm.insert(key, warm);
            scene.cold.insert(key, cold);
            scene.id_to_key.insert(sn.id, key);
            scene.key_to_id.insert(key, sn.id);
        }

        // Reconstruct parent/child relationships deterministically.
        for sn in &snapshot.nodes {
            let Some(&key) = scene.id_to_key.get(&sn.id) else {
                continue;
            };
            let mut child_keys = Vec::with_capacity(sn.children_ids.len());
            for &cid in &sn.children_ids {
                if let Some(&ckey) = scene.id_to_key.get(&cid) {
                    child_keys.push(ckey);
                    if let Some(chot) = scene.hot.get_mut(ckey) {
                        chot.parent = Some(key);
                    }
                }
            }
            if let Some(hot) = scene.hot.get_mut(key) {
                hot.children = child_keys;
                hot.parent = sn
                    .parent_id
                    .and_then(|pid| scene.id_to_key.get(&pid).copied());
            }
        }

        for &rid in &snapshot.roots {
            if let Some(&rkey) = scene.id_to_key.get(&rid) {
                if !scene.roots.contains(&rkey) {
                    scene.roots.push(rkey);
                }
            }
        }
        // Fallback if snapshot omitted `roots`.
        if scene.roots.is_empty() && !scene.id_to_key.is_empty() {
            for (&_id, &key) in &scene.id_to_key {
                if scene.hot.get(key).is_some_and(|h| h.parent.is_none()) {
                    scene.roots.push(key);
                }
            }
        }

        scene.next_node_id = max_id.saturating_add(1);
        scene.next_pin_number = max_pin.saturating_add(1);
        scene.next_connector_id = scene
            .flow_connectors
            .iter()
            .map(|c| c.id)
            .max()
            .unwrap_or(0)
            .saturating_add(1);
        scene.next_guide_id = scene
            .guides
            .iter()
            .map(|g| g.id)
            .max()
            .unwrap_or(0)
            .saturating_add(1);
        Ok(scene)
    }

    pub fn add_flow_connector(
        &mut self,
        from_node_id: NodeId,
        to_node_id: NodeId,
        label: impl Into<String>,
        style: crate::node::FlowConnectorStyle,
    ) -> EngineResult<u64> {
        self.require_key(from_node_id)?;
        self.require_key(to_node_id)?;
        let id = self.next_connector_id;
        self.next_connector_id = self.next_connector_id.saturating_add(1);
        self.flow_connectors.push(FlowConnector {
            id,
            from_node_id,
            to_node_id,
            label: label.into(),
            style,
        });
        self.bump_revision();
        Ok(id)
    }

    pub fn set_caption(&mut self, caption: StoryboardCaption) -> EngineResult<()> {
        self.require_key(caption.node_id)?;
        self.captions.insert(caption.node_id, caption);
        self.bump_revision();
        Ok(())
    }

    fn require_key(&self, node_id: NodeId) -> EngineResult<NodeKey> {
        self.id_to_key
            .get(&node_id)
            .copied()
            .ok_or(EngineError::NodeNotFound { node_id })
    }

    fn bump_revision(&mut self) {
        self.revision = self.revision.saturating_add(1);
    }

    fn locate_in_parent(&self, key: NodeKey) -> EngineResult<(Option<NodeId>, usize)> {
        let hot = self.hot.get(key).ok_or(EngineError::NodeNotFound {
            node_id: self.key_to_id.get(key).copied().unwrap_or(0),
        })?;
        match hot.parent {
            Some(pk) => {
                let pid = self.key_to_id.get(pk).copied();
                let idx = self
                    .hot
                    .get(pk)
                    .and_then(|p| p.children.iter().position(|c| *c == key))
                    .unwrap_or(0);
                Ok((pid, idx))
            }
            None => {
                let idx = self.roots.iter().position(|r| *r == key).unwrap_or(0);
                Ok((None, idx))
            }
        }
    }

    fn is_descendant(&self, candidate: NodeKey, ancestor: NodeKey) -> bool {
        let mut cursor = Some(candidate);
        while let Some(k) = cursor {
            if k == ancestor {
                return true;
            }
            cursor = self.hot.get(k).and_then(|h| h.parent);
        }
        false
    }

    fn serialize_node(&self, key: NodeKey) -> EngineResult<SerializedNode> {
        let id = self
            .key_to_id
            .get(key)
            .copied()
            .ok_or(EngineError::NodeNotFound { node_id: 0 })?;
        let hot = self
            .hot
            .get(key)
            .ok_or(EngineError::NodeNotFound { node_id: id })?;
        let warm = self
            .warm
            .get(key)
            .ok_or(EngineError::NodeNotFound { node_id: id })?;
        let cold = self
            .cold
            .get(key)
            .ok_or(EngineError::NodeNotFound { node_id: id })?;

        let parent_id = hot.parent.and_then(|pk| self.key_to_id.get(pk).copied());
        let children_ids = hot
            .children
            .iter()
            .filter_map(|ck| self.key_to_id.get(*ck).copied())
            .collect();

        Ok(SerializedNode {
            id,
            parent_id,
            children_ids,
            name: cold.name.clone(),
            expanded: cold.expanded,
            bounds: hot.bounds,
            visible: hot.visible,
            locked: hot.locked,
            clip_children: hot.clip_children,
            is_mask: hot.is_mask,
            isolated: hot.isolated,
            opacity: hot.opacity,
            blend_mode: hot.blend_mode,
            kind: warm.kind.clone(),
            layout: warm.layout.clone(),
            resolved_style: warm.resolved_style.clone(),
            inline_style: warm.inline_style.clone(),
            css_class: warm.css_class.clone(),
            extra: cold.extra.clone(),
        })
    }

    fn collect_subtree_serialized(&self, root_key: NodeKey) -> EngineResult<Vec<SerializedNode>> {
        let mut out = Vec::new();
        let mut stack = vec![root_key];
        while let Some(k) = stack.pop() {
            out.push(self.serialize_node(k)?);
            if let Some(h) = self.hot.get(k) {
                for &c in &h.children {
                    stack.push(c);
                }
            }
        }
        Ok(out)
    }

    fn remove_subtree_internal(&mut self, root_key: NodeKey) {
        if let Some(parent_key) = self.hot.get(root_key).and_then(|h| h.parent) {
            if let Some(parent_hot) = self.hot.get_mut(parent_key) {
                parent_hot.children.retain(|c| *c != root_key);
                parent_hot.dirty.insert(DirtyFlags::LAYOUT);
            }
        } else {
            self.roots.retain(|r| *r != root_key);
        }

        let mut stack = vec![root_key];
        while let Some(k) = stack.pop() {
            if let Some(hot) = self.hot.remove(k) {
                stack.extend(hot.children);
            }
            self.warm.remove(k);
            self.cold.remove(k);
            if let Some(id) = self.key_to_id.remove(k) {
                self.id_to_key.remove(&id);
            }
        }
    }

    fn restore_subtree_internal(
        &mut self,
        subtree: &[SerializedNode],
        root_id: NodeId,
        parent_id: Option<NodeId>,
        index: usize,
    ) -> EngineResult<()> {
        for sn in subtree {
            if self.id_to_key.contains_key(&sn.id) {
                continue;
            }
            let hot = HotNode {
                parent: None,
                children: Vec::new(),
                bounds: sn.bounds,
                visible: sn.visible,
                locked: sn.locked,
                clip_children: sn.clip_children,
                is_mask: sn.is_mask,
                isolated: sn.isolated,
                dirty: DirtyFlags::ALL,
                geom_rev: 1,
                opacity: sn.opacity,
                blend_mode: sn.blend_mode,
            };
            let warm = WarmNode {
                kind: sn.kind.clone(),
                layout: sn.layout.clone(),
                resolved_style: sn.resolved_style.clone(),
                inline_style: sn.inline_style.clone(),
                css_class: sn.css_class.clone(),
            };
            let cold = ColdNode {
                name: sn.name.clone(),
                expanded: sn.expanded,
                extra: sn.extra.clone(),
            };
            let k = self.hot.insert(hot);
            self.warm.insert(k, warm);
            self.cold.insert(k, cold);
            self.id_to_key.insert(sn.id, k);
            self.key_to_id.insert(k, sn.id);
        }

        for sn in subtree {
            let Some(&k) = self.id_to_key.get(&sn.id) else {
                continue;
            };
            let child_keys: Vec<NodeKey> = sn
                .children_ids
                .iter()
                .filter_map(|cid| self.id_to_key.get(cid).copied())
                .collect();
            for &ck in &child_keys {
                if let Some(ch) = self.hot.get_mut(ck) {
                    ch.parent = Some(k);
                }
            }
            if let Some(h) = self.hot.get_mut(k) {
                h.children = child_keys;
            }
        }

        let rkey = self.require_key(root_id)?;
        match parent_id {
            Some(pid) => {
                let pkey = self.require_key(pid)?;
                if let Some(rh) = self.hot.get_mut(rkey) {
                    rh.parent = Some(pkey);
                }
                if let Some(ph) = self.hot.get_mut(pkey) {
                    let insert_at = index.min(ph.children.len());
                    ph.children.insert(insert_at, rkey);
                    ph.dirty.insert(DirtyFlags::LAYOUT);
                }
            }
            None => {
                if let Some(rh) = self.hot.get_mut(rkey) {
                    rh.parent = None;
                }
                let insert_at = index.min(self.roots.len());
                self.roots.insert(insert_at, rkey);
            }
        }
        Ok(())
    }

    fn apply_reparent_internal(
        &mut self,
        node_id: NodeId,
        new_parent_id: Option<NodeId>,
        new_index: usize,
    ) -> EngineResult<usize> {
        let key = self.require_key(node_id)?;
        if let Some(old_pkey) = self.hot.get(key).and_then(|h| h.parent) {
            if let Some(old_p) = self.hot.get_mut(old_pkey) {
                old_p.children.retain(|c| *c != key);
                old_p.dirty.insert(DirtyFlags::LAYOUT);
            }
        } else {
            self.roots.retain(|r| *r != key);
        }

        let inserted_at = match new_parent_id {
            Some(npid) => {
                let npkey = self.require_key(npid)?;
                if let Some(h) = self.hot.get_mut(key) {
                    h.parent = Some(npkey);
                    h.dirty
                        .insert(DirtyFlags::LAYOUT.union(DirtyFlags::SPATIAL));
                }
                let np = self
                    .hot
                    .get_mut(npkey)
                    .ok_or(EngineError::NodeNotFound { node_id: npid })?;
                let idx = new_index.min(np.children.len());
                np.children.insert(idx, key);
                np.dirty.insert(DirtyFlags::LAYOUT);
                idx
            }
            None => {
                if let Some(h) = self.hot.get_mut(key) {
                    h.parent = None;
                    h.dirty
                        .insert(DirtyFlags::LAYOUT.union(DirtyFlags::SPATIAL));
                }
                let idx = new_index.min(self.roots.len());
                self.roots.insert(idx, key);
                idx
            }
        };
        Ok(inserted_at)
    }

    fn set_fill_internal(&mut self, node_id: NodeId, color_argb: Option<u32>) -> EngineResult<()> {
        let key = self.require_key(node_id)?;
        let warm = self
            .warm
            .get_mut(key)
            .ok_or(EngineError::NodeNotFound { node_id })?;
        warm.resolved_style.fill_argb = color_argb;
        if let Some(hot) = self.hot.get_mut(key) {
            hot.dirty.insert(DirtyFlags::STYLE.union(DirtyFlags::PAINT));
        }
        Ok(())
    }

    fn set_width_stops_internal(
        &mut self,
        node_id: NodeId,
        stops: Vec<WidthStop>,
    ) -> EngineResult<()> {
        let key = self.require_key(node_id)?;
        let warm = self
            .warm
            .get_mut(key)
            .ok_or(EngineError::NodeNotFound { node_id })?;
        if let NodeKind::Path(ref mut p) = warm.kind {
            p.width_stops = stops;
        }
        if let Some(hot) = self.hot.get_mut(key) {
            hot.geom_rev = hot.geom_rev.saturating_add(1);
            hot.dirty.insert(
                DirtyFlags::GEOMETRY
                    .union(DirtyFlags::SPATIAL)
                    .union(DirtyFlags::PAINT),
            );
        }
        Ok(())
    }

    fn set_path_internal(&mut self, node_id: NodeId, path: VectorPathData) -> EngineResult<()> {
        let key = self.require_key(node_id)?;
        let warm = self
            .warm
            .get_mut(key)
            .ok_or(EngineError::NodeNotFound { node_id })?;
        warm.kind = NodeKind::Path(path);
        if let Some(hot) = self.hot.get_mut(key) {
            hot.geom_rev = hot.geom_rev.saturating_add(1);
            hot.dirty.insert(
                DirtyFlags::GEOMETRY
                    .union(DirtyFlags::SPATIAL)
                    .union(DirtyFlags::PAINT),
            );
        }
        Ok(())
    }

    fn set_layout_internal(&mut self, node_id: NodeId, layout: LayoutSpec) -> EngineResult<()> {
        let key = self.require_key(node_id)?;
        let warm = self
            .warm
            .get_mut(key)
            .ok_or(EngineError::NodeNotFound { node_id })?;
        warm.layout = layout;
        if let Some(hot) = self.hot.get_mut(key) {
            hot.dirty.insert(
                DirtyFlags::LAYOUT
                    .union(DirtyFlags::SPATIAL)
                    .union(DirtyFlags::PAINT),
            );
        }
        Ok(())
    }

    fn set_css_class_internal(
        &mut self,
        node_id: NodeId,
        css_class: Option<String>,
    ) -> EngineResult<()> {
        let key = self.require_key(node_id)?;
        let warm = self
            .warm
            .get_mut(key)
            .ok_or(EngineError::NodeNotFound { node_id })?;
        warm.css_class = css_class;
        if let Some(hot) = self.hot.get_mut(key) {
            hot.dirty.insert(
                DirtyFlags::STYLE
                    .union(DirtyFlags::LAYOUT)
                    .union(DirtyFlags::PAINT),
            );
        }
        Ok(())
    }

    fn set_annotation_resolved_internal(
        &mut self,
        node_id: NodeId,
        resolved: bool,
        summary: Option<String>,
    ) -> EngineResult<(bool, Option<String>)> {
        let key = self.require_key(node_id)?;
        let warm = self
            .warm
            .get_mut(key)
            .ok_or(EngineError::NodeNotFound { node_id })?;
        match warm.kind {
            NodeKind::Annotation(ref mut note) => {
                let old_resolved = note.resolved;
                let old_summary = note.resolution_summary.clone();
                note.resolved = resolved;
                note.resolution_summary = summary;
                if let Some(hot) = self.hot.get_mut(key) {
                    hot.dirty.insert(DirtyFlags::PAINT);
                }
                Ok((old_resolved, old_summary))
            }
            ref other => Err(EngineError::InvalidInput {
                message: format!("Expected Annotation node, got {}", other.type_name()),
            }),
        }
    }

    fn apply_op(&mut self, op: &UndoOp, forward: bool) -> EngineResult<()> {
        match op {
            UndoOp::CreateNode { node, index } => {
                if forward {
                    self.restore_subtree_internal(
                        std::slice::from_ref(node.as_ref()),
                        node.id,
                        node.parent_id,
                        *index,
                    )?;
                } else if let Some(k) = self.id_to_key.get(&node.id).copied() {
                    self.remove_subtree_internal(k);
                }
            }
            UndoOp::DeleteNode {
                subtree,
                root_id,
                parent_id,
                index,
                removed_connectors,
            } => {
                if forward {
                    if let Some(k) = self.id_to_key.get(root_id).copied() {
                        let ids: HashSet<NodeId> = subtree.iter().map(|n| n.id).collect();
                        self.remove_subtree_internal(k);
                        self.flow_connectors.retain(|c| {
                            !ids.contains(&c.from_node_id) && !ids.contains(&c.to_node_id)
                        });
                    }
                } else {
                    self.restore_subtree_internal(subtree, *root_id, *parent_id, *index)?;
                    for conn in removed_connectors {
                        if !self.flow_connectors.iter().any(|c| c.id == conn.id) {
                            self.flow_connectors.push(conn.clone());
                        }
                    }
                }
            }
            UndoOp::TransformBatch(records) => {
                for &(node_id, old_b, new_b) in records {
                    let target = if forward { new_b } else { old_b };
                    let key = self.require_key(node_id)?;
                    if let Some(hot) = self.hot.get_mut(key) {
                        hot.bounds = target;
                        hot.geom_rev = hot.geom_rev.saturating_add(1);
                        hot.dirty.insert(
                            DirtyFlags::LAYOUT
                                .union(DirtyFlags::GEOMETRY)
                                .union(DirtyFlags::SPATIAL)
                                .union(DirtyFlags::PAINT),
                        );
                    }
                }
            }
            UndoOp::FillChange {
                node_id,
                old_argb,
                new_argb,
            } => {
                self.set_fill_internal(*node_id, if forward { *new_argb } else { *old_argb })?;
            }
            UndoOp::CssSheetReplace { old_css, new_css } => {
                self.css_sheet = if forward {
                    new_css.clone()
                } else {
                    old_css.clone()
                };
                self.mark_all_dirty(
                    DirtyFlags::STYLE
                        .union(DirtyFlags::LAYOUT)
                        .union(DirtyFlags::PAINT),
                );
            }
            UndoOp::WidthStopsReplace {
                node_id,
                old_stops,
                new_stops,
            } => {
                self.set_width_stops_internal(
                    *node_id,
                    if forward {
                        new_stops.clone()
                    } else {
                        old_stops.clone()
                    },
                )?;
            }
            UndoOp::PathReplace {
                node_id,
                old_path,
                new_path,
            } => {
                self.set_path_internal(
                    *node_id,
                    if forward {
                        new_path.clone()
                    } else {
                        old_path.clone()
                    },
                )?;
            }
            UndoOp::LayoutChange {
                node_id,
                old_layout,
                new_layout,
            } => {
                self.set_layout_internal(
                    *node_id,
                    if forward {
                        *new_layout.clone()
                    } else {
                        *old_layout.clone()
                    },
                )?;
            }
            UndoOp::Reparent {
                node_id,
                old_parent,
                old_idx,
                new_parent,
                new_idx,
            } => {
                if forward {
                    self.apply_reparent_internal(*node_id, *new_parent, *new_idx)?;
                } else {
                    self.apply_reparent_internal(*node_id, *old_parent, *old_idx)?;
                }
            }
            UndoOp::VisibilityLock {
                node_id,
                old_visible,
                old_locked,
                new_visible,
                new_locked,
            } => {
                let key = self.require_key(*node_id)?;
                if let Some(hot) = self.hot.get_mut(key) {
                    hot.visible = if forward { *new_visible } else { *old_visible };
                    hot.locked = if forward { *new_locked } else { *old_locked };
                    hot.dirty
                        .insert(DirtyFlags::SPATIAL.union(DirtyFlags::PAINT));
                }
            }
            UndoOp::AnnotationResolve {
                node_id,
                old_resolved,
                old_summary,
                new_resolved,
                new_summary,
            } => {
                self.set_annotation_resolved_internal(
                    *node_id,
                    if forward {
                        *new_resolved
                    } else {
                        *old_resolved
                    },
                    if forward {
                        new_summary.clone()
                    } else {
                        old_summary.clone()
                    },
                )?;
            }
            UndoOp::CssClassChange {
                node_id,
                old_class,
                new_class,
            } => {
                self.set_css_class_internal(
                    *node_id,
                    if forward {
                        new_class.clone()
                    } else {
                        old_class.clone()
                    },
                )?;
            }
            UndoOp::Rename {
                node_id,
                old_name,
                new_name,
            } => {
                let key = self.require_key(*node_id)?;
                if let Some(cold) = self.cold.get_mut(key) {
                    cold.name = if forward {
                        new_name.clone()
                    } else {
                        old_name.clone()
                    };
                }
            }
            UndoOp::Batch(ops) => {
                if forward {
                    for sub in ops {
                        self.apply_op(sub, true)?;
                    }
                } else {
                    for sub in ops.iter().rev() {
                        self.apply_op(sub, false)?;
                    }
                }
            }
        }
        Ok(())
    }
}
