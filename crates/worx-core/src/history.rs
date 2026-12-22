use crate::node::{
    FlowConnector, LayoutSpec, NodeId, Rect, SerializedNode, VectorPathData, WidthStop,
};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashSet, VecDeque};

pub type HistoryId = u64;

pub const DEFAULT_ACTIVE_HISTORY_CAP: usize = 200;
pub const DEFAULT_ALT_BRANCH_CAP: usize = 100;
pub const DEFAULT_COALESCE_WINDOW_MS: u64 = 500;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum HistorySource {
    #[default]
    User,
    OpenCodeMcp,
    Import,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub enum UndoOp {
    CreateNode {
        node: Box<SerializedNode>,
        index: usize,
    },
    DeleteNode {
        subtree: Vec<SerializedNode>,
        root_id: NodeId,
        parent_id: Option<NodeId>,
        index: usize,
        removed_connectors: Vec<FlowConnector>,
    },
    TransformBatch(Vec<(NodeId, Rect, Rect)>),
    FillChange {
        node_id: NodeId,
        old_argb: Option<u32>,
        new_argb: Option<u32>,
    },
    CssSheetReplace {
        old_css: String,
        new_css: String,
    },
    WidthStopsReplace {
        node_id: NodeId,
        old_stops: Vec<WidthStop>,
        new_stops: Vec<WidthStop>,
    },
    PathReplace {
        node_id: NodeId,
        old_path: VectorPathData,
        new_path: VectorPathData,
    },
    LayoutChange {
        node_id: NodeId,
        old_layout: Box<LayoutSpec>,
        new_layout: Box<LayoutSpec>,
    },
    Reparent {
        node_id: NodeId,
        old_parent: Option<NodeId>,
        old_idx: usize,
        new_parent: Option<NodeId>,
        new_idx: usize,
    },
    VisibilityLock {
        node_id: NodeId,
        old_visible: bool,
        old_locked: bool,
        new_visible: bool,
        new_locked: bool,
    },
    AnnotationResolve {
        node_id: NodeId,
        old_resolved: bool,
        old_summary: Option<String>,
        new_resolved: bool,
        new_summary: Option<String>,
    },
    CssClassChange {
        node_id: NodeId,
        old_class: Option<String>,
        new_class: Option<String>,
    },
    Rename {
        node_id: NodeId,
        old_name: String,
        new_name: String,
    },
    Batch(Vec<UndoOp>),
}

impl UndoOp {
    /// Attempts to coalesce a newer edit into `self` when both share the same `coalesce_key`.
    pub fn try_coalesce(&mut self, newer: &UndoOp) -> bool {
        match (self, newer) {
            (
                UndoOp::CssSheetReplace { new_css, .. },
                UndoOp::CssSheetReplace {
                    new_css: newer_css, ..
                },
            ) => {
                new_css.clone_from(newer_css);
                true
            }
            (UndoOp::TransformBatch(existing), UndoOp::TransformBatch(incoming))
                if existing.len() == incoming.len()
                    && existing
                        .iter()
                        .zip(incoming.iter())
                        .all(|(a, b)| a.0 == b.0) =>
            {
                for (a, b) in existing.iter_mut().zip(incoming.iter()) {
                    a.2 = b.2;
                }
                true
            }
            (
                UndoOp::FillChange {
                    node_id: a,
                    new_argb,
                    ..
                },
                UndoOp::FillChange {
                    node_id: b,
                    new_argb: incoming_argb,
                    ..
                },
            ) if a == b => {
                *new_argb = *incoming_argb;
                true
            }
            (
                UndoOp::WidthStopsReplace {
                    node_id: a,
                    new_stops,
                    ..
                },
                UndoOp::WidthStopsReplace {
                    node_id: b,
                    new_stops: incoming_stops,
                    ..
                },
            ) if a == b => {
                new_stops.clone_from(incoming_stops);
                true
            }
            _ => false,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct HistoryNode {
    pub id: HistoryId,
    pub parent: Option<HistoryId>,
    /// Ordered child branch IDs; `active_child` selects the redo path for `Cycle Future`.
    pub children: Vec<HistoryId>,
    pub active_child: usize,
    pub label: String,
    pub source_tag: HistorySource,
    pub coalesce_key: Option<u64>,
    pub timestamp_ms: u64,
    pub op: UndoOp,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct HistoryRowSummary {
    pub id: HistoryId,
    pub label: String,
    pub source_tag: HistorySource,
    pub timestamp_ms: u64,
    pub is_current: bool,
    pub is_on_active_branch: bool,
    pub branch_count: usize,
    pub active_branch_index: usize,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ScrubPlan {
    pub undo_ids: Vec<HistoryId>,
    pub redo_ids: Vec<HistoryId>,
}

/// Bounded branching undo/redo arena supporting `Cycle Future` and non-destructive history scrubbing.
#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct HistoryArena {
    nodes: BTreeMap<HistoryId, HistoryNode>,
    /// Virtual roots created when the user undoes to base state and makes a new edit.
    root_children: Vec<HistoryId>,
    active_root_child: usize,
    /// Current state pointer; `None` means the initial (pre-edit) state.
    current: Option<HistoryId>,
    next_id: HistoryId,
    active_cap: usize,
    alt_branch_cap: usize,
}

impl Default for HistoryArena {
    fn default() -> Self {
        Self::new(DEFAULT_ACTIVE_HISTORY_CAP, DEFAULT_ALT_BRANCH_CAP)
    }
}

impl HistoryArena {
    pub fn new(active_cap: usize, alt_branch_cap: usize) -> Self {
        Self {
            nodes: BTreeMap::new(),
            root_children: Vec::new(),
            active_root_child: 0,
            current: None,
            next_id: 1,
            active_cap: active_cap.max(1),
            alt_branch_cap,
        }
    }

    pub fn current_id(&self) -> Option<HistoryId> {
        self.current
    }

    pub fn len(&self) -> usize {
        self.nodes.len()
    }

    pub fn is_empty(&self) -> bool {
        self.nodes.is_empty()
    }

    pub fn get(&self, id: HistoryId) -> Option<&HistoryNode> {
        self.nodes.get(&id)
    }

    pub fn push(
        &mut self,
        label: impl Into<String>,
        source_tag: HistorySource,
        coalesce_key: Option<u64>,
        timestamp_ms: u64,
        op: UndoOp,
    ) -> HistoryId {
        if let (Some(curr_id), Some(key)) = (self.current, coalesce_key) {
            if let Some(curr) = self.nodes.get_mut(&curr_id) {
                let within_window =
                    timestamp_ms.saturating_sub(curr.timestamp_ms) <= DEFAULT_COALESCE_WINDOW_MS;
                if curr.coalesce_key == Some(key)
                    && curr.source_tag == source_tag
                    && curr.children.is_empty()
                    && within_window
                    && curr.op.try_coalesce(&op)
                {
                    curr.timestamp_ms = timestamp_ms;
                    return curr_id;
                }
            }
        }

        let id = self.next_id;
        self.next_id = self.next_id.saturating_add(1);

        let parent = self.current;
        let node = HistoryNode {
            id,
            parent,
            children: Vec::new(),
            active_child: 0,
            label: label.into(),
            source_tag,
            coalesce_key,
            timestamp_ms,
            op,
        };
        self.nodes.insert(id, node);

        match parent {
            Some(pid) => {
                if let Some(p) = self.nodes.get_mut(&pid) {
                    p.children.push(id);
                    p.active_child = p.children.len().saturating_sub(1);
                }
            }
            None => {
                self.root_children.push(id);
                self.active_root_child = self.root_children.len().saturating_sub(1);
            }
        }
        self.current = Some(id);
        self.enforce_caps();
        id
    }

    pub fn step_undo(&mut self) -> Option<HistoryNode> {
        let curr_id = self.current?;
        let node = self.nodes.get(&curr_id)?.clone();
        self.current = node.parent;
        Some(node)
    }

    pub fn step_redo(&mut self) -> Option<HistoryNode> {
        let next_id = match self.current {
            Some(curr_id) => {
                let curr = self.nodes.get(&curr_id)?;
                if curr.children.is_empty() {
                    return None;
                }
                let idx = curr.active_child.min(curr.children.len() - 1);
                curr.children[idx]
            }
            None => {
                if self.root_children.is_empty() {
                    return None;
                }
                let idx = self.active_root_child.min(self.root_children.len() - 1);
                self.root_children[idx]
            }
        };
        let node = self.nodes.get(&next_id)?.clone();
        self.current = Some(next_id);
        Some(node)
    }

    /// Switches the active redo branch at `current` to the next sibling branch.
    /// Returns the newly selected branch's child ID, or `None` if there are fewer than 2 branches.
    pub fn cycle_future(&mut self) -> Option<HistoryId> {
        match self.current {
            Some(curr_id) => {
                let curr = self.nodes.get_mut(&curr_id)?;
                if curr.children.len() < 2 {
                    return None;
                }
                curr.active_child = (curr.active_child + 1) % curr.children.len();
                Some(curr.children[curr.active_child])
            }
            None => {
                if self.root_children.len() < 2 {
                    return None;
                }
                self.active_root_child = (self.active_root_child + 1) % self.root_children.len();
                Some(self.root_children[self.active_root_child])
            }
        }
    }

    /// Computes undo and redo steps required to reach `target_id` (`None` = initial state)
    /// and updates branch selection along the path from the lowest common ancestor.
    pub fn plan_scrub_to(&self, target_id: Option<HistoryId>) -> Option<ScrubPlan> {
        if let Some(tid) = target_id {
            if !self.nodes.contains_key(&tid) {
                return None;
            }
        }
        let curr_chain = self.ancestors_from_root(self.current);
        let target_chain = self.ancestors_from_root(target_id);

        let mut lca_len = 0;
        while lca_len < curr_chain.len()
            && lca_len < target_chain.len()
            && curr_chain[lca_len] == target_chain[lca_len]
        {
            lca_len += 1;
        }

        let mut undo_ids = curr_chain[lca_len..].to_vec();
        undo_ids.reverse();
        let redo_ids = target_chain[lca_len..].to_vec();
        Some(ScrubPlan { undo_ids, redo_ids })
    }

    pub fn commit_current_and_branch(&mut self, target_id: Option<HistoryId>) {
        let target_chain = self.ancestors_from_root(target_id);
        let mut prev: Option<HistoryId> = None;
        for step in target_chain {
            match prev {
                None => {
                    if let Some(pos) = self.root_children.iter().position(|id| *id == step) {
                        self.active_root_child = pos;
                    }
                }
                Some(pid) => {
                    if let Some(p) = self.nodes.get_mut(&pid) {
                        if let Some(pos) = p.children.iter().position(|id| *id == step) {
                            p.active_child = pos;
                        }
                    }
                }
            }
            prev = Some(step);
        }
        self.current = target_id;
    }

    pub fn entries_summary(&self) -> Vec<HistoryRowSummary> {
        let active_set: HashSet<HistoryId> = self.active_timeline().into_iter().collect();
        let mut out = Vec::with_capacity(self.nodes.len());
        let mut queue = VecDeque::new();
        for &rid in &self.root_children {
            queue.push_back(rid);
        }
        while let Some(id) = queue.pop_front() {
            if let Some(node) = self.nodes.get(&id) {
                out.push(HistoryRowSummary {
                    id: node.id,
                    label: node.label.clone(),
                    source_tag: node.source_tag,
                    timestamp_ms: node.timestamp_ms,
                    is_current: self.current == Some(node.id),
                    is_on_active_branch: active_set.contains(&node.id),
                    branch_count: node.children.len(),
                    active_branch_index: node.active_child,
                });
                for &child_id in &node.children {
                    queue.push_back(child_id);
                }
            }
        }
        out
    }

    pub fn active_timeline(&self) -> Vec<HistoryId> {
        let mut chain = self.ancestors_from_root(self.current);
        let mut cursor = self.current;
        loop {
            let next = match cursor {
                Some(cid) => self.nodes.get(&cid).and_then(|n| {
                    if n.children.is_empty() {
                        None
                    } else {
                        Some(n.children[n.active_child.min(n.children.len() - 1)])
                    }
                }),
                None => {
                    if self.root_children.is_empty() {
                        None
                    } else {
                        Some(
                            self.root_children
                                [self.active_root_child.min(self.root_children.len() - 1)],
                        )
                    }
                }
            };
            match next {
                Some(nid) => {
                    chain.push(nid);
                    cursor = Some(nid);
                }
                None => break,
            }
        }
        chain
    }

    pub fn active_count(&self) -> usize {
        self.active_timeline().len()
    }

    pub fn alt_branch_count(&self) -> usize {
        self.nodes.len().saturating_sub(self.active_count())
    }

    fn ancestors_from_root(&self, start: Option<HistoryId>) -> Vec<HistoryId> {
        let mut rev = Vec::new();
        let mut cursor = start;
        while let Some(id) = cursor {
            if let Some(node) = self.nodes.get(&id) {
                rev.push(id);
                cursor = node.parent;
            } else {
                break;
            }
        }
        rev.reverse();
        rev
    }

    fn enforce_caps(&mut self) {
        // 1. Prune oldest alternate-branch leaves first if alt count exceeds cap.
        while self.alt_branch_count() > self.alt_branch_cap {
            let active: HashSet<HistoryId> = self.active_timeline().into_iter().collect();
            let candidate = self
                .nodes
                .iter()
                .filter(|(id, node)| !active.contains(id) && node.children.is_empty())
                .map(|(id, _)| *id)
                .next();
            match candidate {
                Some(leaf_id) => self.remove_leaf(leaf_id),
                None => break,
            }
        }

        // 2. Trim oldest root entries along the active line if active chain exceeds active_cap.
        while self.active_count() > self.active_cap {
            let active_root = if self.root_children.is_empty() {
                None
            } else {
                let idx = self.active_root_child.min(self.root_children.len() - 1);
                Some(self.root_children[idx])
            };
            let Some(root_id) = active_root else {
                break;
            };
            let Some(root_node) = self.nodes.remove(&root_id) else {
                break;
            };
            // Drop any sibling alternate roots attached at the same evicted baseline.
            let siblings: Vec<HistoryId> = self
                .root_children
                .drain(..)
                .filter(|id| *id != root_id)
                .collect();
            for sib in siblings {
                self.remove_subtree(sib);
            }
            for &child in &root_node.children {
                if let Some(c) = self.nodes.get_mut(&child) {
                    c.parent = None;
                }
            }
            self.root_children = root_node.children;
            self.active_root_child = if self.root_children.is_empty() {
                0
            } else {
                root_node.active_child.min(self.root_children.len() - 1)
            };
            if self.current == Some(root_id) {
                self.current = None;
            }
        }
    }

    fn remove_leaf(&mut self, leaf_id: HistoryId) {
        let Some(node) = self.nodes.remove(&leaf_id) else {
            return;
        };
        match node.parent {
            Some(pid) => {
                if let Some(p) = self.nodes.get_mut(&pid) {
                    let prev_active = p.children.get(p.active_child).copied();
                    p.children.retain(|id| *id != leaf_id);
                    if let Some(active_id) = prev_active {
                        p.active_child = p
                            .children
                            .iter()
                            .position(|id| *id == active_id)
                            .unwrap_or(0);
                    } else {
                        p.active_child = 0;
                    }
                }
            }
            None => {
                let prev_active = self.root_children.get(self.active_root_child).copied();
                self.root_children.retain(|id| *id != leaf_id);
                if let Some(active_id) = prev_active {
                    self.active_root_child = self
                        .root_children
                        .iter()
                        .position(|id| *id == active_id)
                        .unwrap_or(0);
                } else {
                    self.active_root_child = 0;
                }
            }
        }
    }

    fn remove_subtree(&mut self, root_id: HistoryId) {
        let mut stack = vec![root_id];
        while let Some(id) = stack.pop() {
            if let Some(node) = self.nodes.remove(&id) {
                stack.extend(node.children);
            }
        }
    }
}
