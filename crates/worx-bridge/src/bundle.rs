use crate::adapter::{adapter_for_stack, TargetStackAdapter};
use crate::diff::{compute_snapshot_diff, SceneDiff};
use crate::normalize::{normalize_snapshot, round2, to_canonical_json};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};
use worx_core::{
    AnnotationCategory, EngineError, EngineResult, FlowConnectorStyle, NodeId, NodeKind,
    ReadyStatus, Scene, SceneSnapshot, SerializedNode,
};

/// Stateless OpenCode MCP protocol version emitted in bundle manifests.
pub const MCP_PROTOCOL_VERSION: &str = "2026-07-28";

/// Serializable summary of a static storyboard flow connector edge.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct FlowSummary {
    pub id: u64,
    pub from_node_id: NodeId,
    pub to_node_id: NodeId,
    pub label: String,
    pub style: String,
}

/// Serializable `Ready for OpenCode` badge state for a Section or Artboard.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct ReadyBadgeEntry {
    pub node_id: NodeId,
    pub name: String,
    pub status: String,
}

/// Serializable summary of a `RedlineNote` pin annotation.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct AnnotationSummary {
    pub node_id: NodeId,
    pub pin_number: u32,
    pub target_node_id: Option<NodeId>,
    pub category: String,
    pub note: String,
    pub resolved: bool,
    pub resolution_summary: Option<String>,
    pub x: f32,
    pub y: f32,
}

/// Deterministic OpenCode handoff bundle manifest (`manifest.json`).
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct BridgeManifest {
    pub mcp_protocol_version: String,
    pub schema_version: u32,
    pub revision: u64,
    pub target_stack: String,
    pub mode: String,
    pub changed_node_ids: Vec<NodeId>,
    pub ready_badges: Vec<ReadyBadgeEntry>,
    pub flows: Vec<FlowSummary>,
    pub annotations: Vec<AnnotationSummary>,
    pub asset_files: Vec<String>,
}

/// Complete deterministic OpenCode handoff bundle ready for folder/ZIP export.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct HandoffBundle {
    pub bundle_id: String,
    pub manifest_json: String,
    pub spec_css: String,
    pub scene_json: String,
    pub diff_json: String,
    pub assets: BTreeMap<String, String>,
    pub handoff_prompt_md: String,
}

/// Builds a byte-for-byte deterministic OpenCode handoff bundle from `scene`.
pub fn export_handoff_bundle(
    scene: &Scene,
    target_stack: &str,
    mode: &str,
    svg_assets: &BTreeMap<String, String>,
) -> EngineResult<HandoffBundle> {
    let adapter = adapter_for_stack(target_stack)?;
    let snapshot = normalize_snapshot(&scene.to_snapshot());
    let diff = compute_snapshot_diff(scene.baseline_scene_json.as_deref(), &snapshot)?;

    let changed_node_ids = collect_changed_node_ids(&diff);
    let ready_badges = collect_ready_badges(&snapshot, &diff, &changed_node_ids);
    let flows = collect_flows(&snapshot);
    let annotations = collect_annotations(&snapshot);
    let asset_files: Vec<String> = svg_assets.keys().cloned().collect();

    let manifest = BridgeManifest {
        mcp_protocol_version: MCP_PROTOCOL_VERSION.to_string(),
        schema_version: snapshot.schema_version,
        revision: snapshot.revision,
        target_stack: adapter.stack_name().to_string(),
        mode: mode.to_string(),
        changed_node_ids,
        ready_badges,
        flows,
        annotations,
        asset_files,
    };

    let bundle_id = format!("rev-{:06}-{}", snapshot.revision, sanitize_slug(mode));
    let manifest_json = to_canonical_json(&manifest)?;
    let scene_json = to_canonical_json(&snapshot)?;
    let diff_json = to_canonical_json(&diff)?;
    let spec_css = snapshot.css_sheet.clone();
    let handoff_prompt_md = render_handoff_prompt(
        &bundle_id,
        adapter.as_ref(),
        &snapshot,
        &manifest,
        &diff,
        &spec_css,
    );

    Ok(HandoffBundle {
        bundle_id,
        manifest_json,
        spec_css,
        scene_json,
        diff_json,
        assets: svg_assets.clone(),
        handoff_prompt_md,
    })
}

/// Imports a JSON scene snapshot and CSS sheet into `scene`, preserving unknown `extra` fields
/// and capturing a canonical `baseline_scene_json` for minimal subsequent diffs.
pub fn import_bundle_into_scene(
    scene: &mut Scene,
    scene_json: &str,
    spec_css: &str,
) -> EngineResult<u64> {
    let parsed: SceneSnapshot =
        serde_json::from_str(scene_json).map_err(|e| EngineError::InvalidInput {
            message: format!("Invalid scene_json: {e}"),
        })?;
    let mut normalized = normalize_snapshot(&parsed);
    normalized.css_sheet = spec_css.to_string();

    let mut imported = Scene::from_snapshot(normalized)?;
    imported.revision = scene.revision.max(imported.revision).saturating_add(1);

    let baseline_snapshot = normalize_snapshot(&imported.to_snapshot());
    let baseline_json = to_canonical_json(&baseline_snapshot)?;
    imported.baseline_scene_json = Some(baseline_json);

    let new_rev = imported.revision;
    *scene = imported;
    Ok(new_rev)
}

fn collect_changed_node_ids(diff: &SceneDiff) -> Vec<NodeId> {
    let mut ids = BTreeSet::new();
    for node in &diff.added {
        ids.insert(node.id);
    }
    for entry in &diff.modified {
        ids.insert(entry.node_id);
    }
    for &id in &diff.removed_ids {
        ids.insert(id);
    }
    ids.into_iter().collect()
}

fn collect_ready_badges(
    snapshot: &SceneSnapshot,
    diff: &SceneDiff,
    changed_ids: &[NodeId],
) -> Vec<ReadyBadgeEntry> {
    let changed_set: BTreeSet<NodeId> = changed_ids.iter().copied().collect();
    let node_map: BTreeMap<NodeId, &SerializedNode> =
        snapshot.nodes.iter().map(|n| (n.id, n)).collect();
    let has_baseline = diff.base_revision.is_some();

    let mut badges = Vec::new();
    for node in &snapshot.nodes {
        let ready_status = match node.kind {
            NodeKind::Section { ready_status } | NodeKind::Artboard { ready_status, .. } => {
                ready_status
            }
            _ => continue,
        };

        let status = match ready_status {
            ReadyStatus::Draft => "Draft",
            ReadyStatus::Changed => "Changed",
            ReadyStatus::Ready => {
                if has_baseline && subtree_has_change(node.id, &node_map, &changed_set) {
                    "Changed"
                } else {
                    "Ready"
                }
            }
        };

        badges.push(ReadyBadgeEntry {
            node_id: node.id,
            name: node.name.clone(),
            status: status.to_string(),
        });
    }
    badges
}

fn subtree_has_change(
    root_id: NodeId,
    node_map: &BTreeMap<NodeId, &SerializedNode>,
    changed_set: &BTreeSet<NodeId>,
) -> bool {
    let mut stack = vec![root_id];
    let mut visited = BTreeSet::new();
    while let Some(id) = stack.pop() {
        if !visited.insert(id) {
            continue;
        }
        if changed_set.contains(&id) {
            return true;
        }
        if let Some(node) = node_map.get(&id) {
            for &child_id in &node.children_ids {
                stack.push(child_id);
            }
        }
    }
    false
}

fn collect_flows(snapshot: &SceneSnapshot) -> Vec<FlowSummary> {
    snapshot
        .flow_connectors
        .iter()
        .map(|fc| FlowSummary {
            id: fc.id,
            from_node_id: fc.from_node_id,
            to_node_id: fc.to_node_id,
            label: fc.label.clone(),
            style: flow_style_name(fc.style).to_string(),
        })
        .collect()
}

fn collect_annotations(snapshot: &SceneSnapshot) -> Vec<AnnotationSummary> {
    let mut out = Vec::new();
    for node in &snapshot.nodes {
        if let NodeKind::Annotation(ref note) = node.kind {
            out.push(AnnotationSummary {
                node_id: node.id,
                pin_number: note.pin_number,
                target_node_id: note.target_node_id,
                category: annotation_category_name(note.category).to_string(),
                note: note.note.clone(),
                resolved: note.resolved,
                resolution_summary: note.resolution_summary.clone(),
                x: round2(node.bounds.x),
                y: round2(node.bounds.y),
            });
        }
    }
    out.sort_by_key(|a| (a.pin_number, a.node_id));
    out
}

fn flow_style_name(style: FlowConnectorStyle) -> &'static str {
    match style {
        FlowConnectorStyle::HappyPath => "HappyPath",
        FlowConnectorStyle::Warning => "Warning",
        FlowConnectorStyle::Error => "Error",
    }
}

fn annotation_category_name(category: AnnotationCategory) -> &'static str {
    match category {
        AnnotationCategory::Spacing => "Spacing",
        AnnotationCategory::Radius => "Radius",
        AnnotationCategory::Color => "Color",
        AnnotationCategory::Typography => "Typography",
        AnnotationCategory::Alignment => "Alignment",
        AnnotationCategory::Copy => "Copy",
        AnnotationCategory::Bug => "Bug",
        AnnotationCategory::General => "General",
    }
}

fn sanitize_slug(input: &str) -> String {
    let mut slug = String::new();
    let mut prev_dash = false;
    for ch in input.trim().chars() {
        if ch.is_ascii_alphanumeric() {
            slug.push(ch.to_ascii_lowercase());
            prev_dash = false;
        } else if (ch == '_' || ch == '-' || ch.is_whitespace()) && !prev_dash && !slug.is_empty() {
            slug.push('-');
            prev_dash = true;
        }
    }
    while slug.ends_with('-') {
        slug.pop();
    }
    if slug.is_empty() {
        "default".to_string()
    } else {
        slug
    }
}

fn render_handoff_prompt(
    bundle_id: &str,
    adapter: &dyn TargetStackAdapter,
    snapshot: &SceneSnapshot,
    manifest: &BridgeManifest,
    diff: &SceneDiff,
    spec_css: &str,
) -> String {
    let mut md = String::new();
    let base_rev_str = diff
        .base_revision
        .map_or_else(|| "none".to_string(), |r| r.to_string());
    let node_names: BTreeMap<NodeId, &str> = snapshot
        .nodes
        .iter()
        .map(|n| (n.id, n.name.as_str()))
        .collect();

    md.push_str(&format!("# LinoWorx OpenCode Handoff — {bundle_id}\n\n"));
    md.push_str(&format!(
        "- **Target Stack:** `{}`\n",
        manifest.target_stack
    ));
    md.push_str(&format!("- **Mode:** `{}`\n", manifest.mode));
    md.push_str(&format!(
        "- **MCP Protocol Version:** `{}`\n",
        manifest.mcp_protocol_version
    ));
    md.push_str(&format!(
        "- **Schema Version:** `{}`\n",
        manifest.schema_version
    ));
    md.push_str(&format!(
        "- **Revision:** `{}` (base: `{base_rev_str}`)\n\n",
        manifest.revision
    ));

    md.push_str(&format!(
        "## Target Stack Guidance ({})\n\n{}\n\n",
        adapter.stack_name(),
        adapter.component_guidance()
    ));

    md.push_str("## Design Tokens\n\n");
    let tokens = extract_root_tokens(spec_css);
    if tokens.is_empty() {
        md.push_str("_No `:root` CSS tokens detected._\n\n");
    } else {
        for (name, value) in &tokens {
            md.push_str(&format!("- `{}`\n", adapter.token_snippet(name, value)));
        }
        md.push('\n');
    }

    md.push_str("## Diff Summary\n\n");
    md.push_str(&format!(
        "- Added: {} | Modified: {} | Removed: {} | CSS changed: {}\n",
        diff.added.len(),
        diff.modified.len(),
        diff.removed_ids.len(),
        diff.css_changed
    ));
    for node in &diff.added {
        md.push_str(&format!("- [ADDED] `{}` (#{})\n", node.name, node.id));
    }
    for entry in &diff.modified {
        let fields: Vec<&str> = entry.changes.keys().map(String::as_str).collect();
        md.push_str(&format!(
            "- [MODIFIED] `{}` (#{}): {}\n",
            entry.name,
            entry.node_id,
            fields.join(", ")
        ));
    }
    for id in &diff.removed_ids {
        md.push_str(&format!("- [REMOVED] #{id}\n"));
    }
    md.push('\n');

    md.push_str("## Layout Hints\n\n");
    let hint_nodes = collect_layout_hint_nodes(snapshot, diff);
    if hint_nodes.is_empty() {
        md.push_str("_No layout nodes present._\n\n");
    } else {
        for node in hint_nodes {
            md.push_str(&format!(
                "- `{}` (#{}): `{}`\n",
                node.name,
                node.id,
                adapter.layout_hint(node)
            ));
        }
        md.push('\n');
    }

    md.push_str("## Ready & Changed Sections\n\n");
    if manifest.ready_badges.is_empty() {
        md.push_str("_No sections or artboards present._\n\n");
    } else {
        for badge in &manifest.ready_badges {
            md.push_str(&format!(
                "- **{}** (#{}): `{}`\n",
                badge.name, badge.node_id, badge.status
            ));
        }
        md.push('\n');
    }

    md.push_str("## Storyboard Flows\n\n");
    if manifest.flows.is_empty() {
        md.push_str("_No flow connectors defined._\n\n");
    } else {
        for flow in &manifest.flows {
            let from_fallback = format!("node_{}", flow.from_node_id);
            let to_fallback = format!("node_{}", flow.to_node_id);
            let from_name = node_names
                .get(&flow.from_node_id)
                .copied()
                .unwrap_or(&from_fallback);
            let to_name = node_names
                .get(&flow.to_node_id)
                .copied()
                .unwrap_or(&to_fallback);
            let escaped_label = flow.label.replace('"', "\\\"");
            md.push_str(&format!(
                "- {from_name} --[\"{escaped_label}\"]--> {to_name} ({})\n",
                flow.style
            ));
        }
        md.push('\n');
    }

    if !snapshot.captions.is_empty() {
        md.push_str("### Screen Captions\n\n");
        for cap in &snapshot.captions {
            let states = if cap.required_states.is_empty() {
                "none".to_string()
            } else {
                cap.required_states.join(", ")
            };
            md.push_str(&format!(
                "- **{}** (`{}`): {} | States: {} | Notes: {}\n",
                cap.title, cap.route, cap.user_intent, states, cap.notes
            ));
        }
        md.push('\n');
    }

    md.push_str("## Redline Annotations\n\n");
    if manifest.annotations.is_empty() {
        md.push_str("_No redline pins recorded._\n\n");
    } else {
        md.push_str(
            "| Pin | Node | Target | Category | Pos (x, y) | Resolved | Note | Summary |\n",
        );
        md.push_str("| --- | --- | --- | --- | --- | --- | --- | --- |\n");
        for ann in &manifest.annotations {
            let target = ann
                .target_node_id
                .map_or_else(|| "-".to_string(), |id| format!("#{id}"));
            let summary = ann
                .resolution_summary
                .as_deref()
                .map(escape_md_cell)
                .unwrap_or_else(|| "-".to_string());
            md.push_str(&format!(
                "| #{} | #{} | {} | {} | ({:.2}, {:.2}) | {} | {} | {} |\n",
                ann.pin_number,
                ann.node_id,
                target,
                ann.category,
                round2(ann.x),
                round2(ann.y),
                if ann.resolved { "true" } else { "false" },
                escape_md_cell(&ann.note),
                summary
            ));
        }
        md.push('\n');
    }

    md.push_str("## Assets\n\n");
    if manifest.asset_files.is_empty() {
        md.push_str("_No SVG assets exported._\n\n");
    } else {
        for asset in &manifest.asset_files {
            md.push_str(&format!("- `{asset}`\n"));
        }
        md.push('\n');
    }

    md.push_str("## Files Included\n\n");
    md.push_str("- `manifest.json`\n");
    md.push_str("- `spec.css`\n");
    md.push_str("- `scene.json`\n");
    md.push_str("- `diff.json`\n");
    md.push_str("- `handoff_prompt.md`\n");
    for asset in &manifest.asset_files {
        md.push_str(&format!("- `{asset}`\n"));
    }

    md
}

fn collect_layout_hint_nodes<'a>(
    snapshot: &'a SceneSnapshot,
    diff: &SceneDiff,
) -> Vec<&'a SerializedNode> {
    let mut ids: BTreeSet<NodeId> = diff.added.iter().map(|n| n.id).collect();
    for entry in &diff.modified {
        ids.insert(entry.node_id);
    }

    let mut nodes: Vec<&SerializedNode> = if ids.is_empty() {
        snapshot
            .nodes
            .iter()
            .filter(|n| matches!(n.kind, NodeKind::Artboard { .. } | NodeKind::Frame { .. }))
            .collect()
    } else {
        snapshot
            .nodes
            .iter()
            .filter(|n| ids.contains(&n.id) && !matches!(n.kind, NodeKind::Annotation(_)))
            .collect()
    };
    nodes.sort_by_key(|n| n.id);
    nodes
}

fn extract_root_tokens(css: &str) -> BTreeMap<String, String> {
    let cleaned = strip_css_comments(css);
    let mut tokens = BTreeMap::new();
    let mut search_from = 0usize;

    while let Some(rel_idx) = cleaned[search_from..].find(":root") {
        let start = search_from + rel_idx + ":root".len();
        let after_root = &cleaned[start..];
        let trimmed_len = after_root.len() - after_root.trim_start().len();
        let brace_pos = start + trimmed_len;
        if !cleaned[brace_pos..].starts_with('{') {
            search_from = start;
            continue;
        }
        let body_start = brace_pos + 1;
        let Some(rel_end) = cleaned[body_start..].find('}') else {
            break;
        };
        let body = &cleaned[body_start..body_start + rel_end];
        for decl in body.split(';') {
            let Some((raw_name, raw_value)) = decl.split_once(':') else {
                continue;
            };
            let name = raw_name.trim();
            let value = raw_value.trim();
            if name.starts_with("--") && !value.is_empty() {
                tokens.insert(name.to_string(), value.to_string());
            }
        }
        search_from = body_start + rel_end + 1;
    }

    tokens
}

fn strip_css_comments(css: &str) -> String {
    let mut out = String::with_capacity(css.len());
    let mut rest = css;
    while let Some(start) = rest.find("/*") {
        out.push_str(&rest[..start]);
        let after_open = &rest[start + 2..];
        if let Some(end) = after_open.find("*/") {
            rest = &after_open[end + 2..];
        } else {
            return out;
        }
    }
    out.push_str(rest);
    out
}

fn escape_md_cell(value: &str) -> String {
    value
        .replace('|', "\\|")
        .replace('\r', "")
        .replace('\n', " ")
}
