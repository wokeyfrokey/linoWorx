use crate::normalize::{normalize_snapshot, to_canonical_value};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{BTreeMap, BTreeSet};
use worx_core::{EngineError, EngineResult, NodeId, Scene, SceneSnapshot, SerializedNode};

/// Minimal field-level diff entry for a single modified node.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct NodeDiffEntry {
    pub node_id: NodeId,
    pub name: String,
    pub changes: BTreeMap<String, Value>,
}

/// Deterministic delta between `scene.baseline_scene_json` and the current normalized scene.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct SceneDiff {
    pub base_revision: Option<u64>,
    pub current_revision: u64,
    pub added: Vec<SerializedNode>,
    pub modified: Vec<NodeDiffEntry>,
    pub removed_ids: Vec<NodeId>,
    pub css_changed: bool,
}

/// Computes a deterministic, float-normalized diff against `scene.baseline_scene_json`.
///
/// When `baseline_scene_json` is `None`, all current nodes are reported as `added`.
pub fn compute_scene_diff(scene: &Scene) -> EngineResult<SceneDiff> {
    let current = normalize_snapshot(&scene.to_snapshot());
    compute_snapshot_diff(scene.baseline_scene_json.as_deref(), &current)
}

pub(crate) fn compute_snapshot_diff(
    baseline_json: Option<&str>,
    current: &SceneSnapshot,
) -> EngineResult<SceneDiff> {
    let Some(raw_baseline) = baseline_json else {
        return Ok(SceneDiff {
            base_revision: None,
            current_revision: current.revision,
            added: current.nodes.clone(),
            modified: Vec::new(),
            removed_ids: Vec::new(),
            css_changed: !current.css_sheet.is_empty(),
        });
    };

    let parsed: SceneSnapshot =
        serde_json::from_str(raw_baseline).map_err(|e| EngineError::InvalidInput {
            message: format!("Invalid baseline_scene_json: {e}"),
        })?;
    let baseline = normalize_snapshot(&parsed);

    let base_map: BTreeMap<NodeId, &SerializedNode> =
        baseline.nodes.iter().map(|n| (n.id, n)).collect();
    let curr_map: BTreeMap<NodeId, &SerializedNode> =
        current.nodes.iter().map(|n| (n.id, n)).collect();

    let mut added = Vec::new();
    let mut modified = Vec::new();
    let mut removed_ids = Vec::new();

    for (&id, &curr_node) in &curr_map {
        match base_map.get(&id) {
            None => added.push(curr_node.clone()),
            Some(&base_node) => {
                let changes = diff_serialized_nodes(base_node, curr_node)?;
                if !changes.is_empty() {
                    modified.push(NodeDiffEntry {
                        node_id: id,
                        name: curr_node.name.clone(),
                        changes,
                    });
                }
            }
        }
    }

    for &id in base_map.keys() {
        if !curr_map.contains_key(&id) {
            removed_ids.push(id);
        }
    }

    Ok(SceneDiff {
        base_revision: Some(baseline.revision),
        current_revision: current.revision,
        added,
        modified,
        removed_ids,
        css_changed: baseline.css_sheet != current.css_sheet,
    })
}

fn diff_serialized_nodes(
    base_node: &SerializedNode,
    curr_node: &SerializedNode,
) -> EngineResult<BTreeMap<String, Value>> {
    let base_val = to_canonical_value(base_node)?;
    let curr_val = to_canonical_value(curr_node)?;
    let (Value::Object(base_obj), Value::Object(curr_obj)) = (base_val, curr_val) else {
        return Err(EngineError::Internal {
            message: "Expected SerializedNode to serialize as a JSON object".to_string(),
        });
    };

    Ok(diff_json_maps(&base_obj, &curr_obj))
}

fn diff_json_maps(
    base_obj: &serde_json::Map<String, Value>,
    curr_obj: &serde_json::Map<String, Value>,
) -> BTreeMap<String, Value> {
    let mut keys = BTreeSet::new();
    keys.extend(base_obj.keys().cloned());
    keys.extend(curr_obj.keys().cloned());

    let mut changes = BTreeMap::new();
    for key in keys {
        let base_entry = base_obj.get(&key);
        let curr_entry = curr_obj.get(&key);
        if base_entry == curr_entry {
            continue;
        }
        let delta = match (base_entry, curr_entry) {
            (Some(Value::Object(b)), Some(Value::Object(c))) if !has_variant_tag_change(b, c) => {
                let nested = diff_json_maps(b, c);
                if nested.is_empty() {
                    continue;
                }
                let mut map = serde_json::Map::new();
                for (nk, nv) in nested {
                    map.insert(nk, nv);
                }
                Value::Object(map)
            }
            (b, c) => json!({
                "from": b.cloned().unwrap_or(Value::Null),
                "to": c.cloned().unwrap_or(Value::Null),
            }),
        };
        changes.insert(key, delta);
    }
    changes
}

fn has_variant_tag_change(
    base_obj: &serde_json::Map<String, Value>,
    curr_obj: &serde_json::Map<String, Value>,
) -> bool {
    for tag in ["type", "shape_type", "mode", "unit"] {
        if (base_obj.contains_key(tag) || curr_obj.contains_key(tag))
            && base_obj.get(tag) != curr_obj.get(tag)
        {
            return true;
        }
    }
    false
}
