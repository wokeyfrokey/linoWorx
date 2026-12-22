#![forbid(unsafe_code)]

use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;

/// Cross-suite Android intent action for handing off a `.worx` document between Worx apps.
pub const OPEN_DOC_ACTION: &str = "com.worx.action.OPEN_DOC";
pub const OPEN_DOC_EXTRA_URI: &str = "com.worx.extra.DOC_URI";
pub const OPEN_DOC_EXTRA_FOCUS_NODE_ID: &str = "com.worx.extra.FOCUS_NODE_ID";

#[derive(Clone, Debug, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
pub struct CapabilityFlag(pub String);

impl CapabilityFlag {
    pub const VECTOR: &'static str = "vector";
    pub const LAYOUT: &'static str = "layout";
    pub const STYLE: &'static str = "style";
    pub const REDLINE_AUDIT: &'static str = "redline_audit";
    pub const OPENCODE_BRIDGE: &'static str = "opencode_bridge";
    pub const STORYBOARD: &'static str = "storyboard";
    pub const ICON_INGEST: &'static str = "icon_ingest";
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct CapabilitySet {
    pub flags: BTreeSet<String>,
}

impl CapabilitySet {
    pub fn linoworx_defaults() -> Self {
        let flags = [
            CapabilityFlag::VECTOR,
            CapabilityFlag::LAYOUT,
            CapabilityFlag::STYLE,
            CapabilityFlag::REDLINE_AUDIT,
            CapabilityFlag::OPENCODE_BRIDGE,
            CapabilityFlag::STORYBOARD,
            CapabilityFlag::ICON_INGEST,
        ]
        .into_iter()
        .map(str::to_string)
        .collect();
        Self { flags }
    }

    pub fn supports(&self, required: &[String]) -> Vec<String> {
        required
            .iter()
            .filter(|req| !self.flags.contains(req.as_str()))
            .cloned()
            .collect()
    }
}

/// Serializable descriptor for the cross-suite `com.worx.action.OPEN_DOC` handoff contract.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct OpenDocDescriptor {
    pub action: String,
    pub doc_uri: String,
    pub focus_node_id: Option<u64>,
    pub source_app: String,
}

impl OpenDocDescriptor {
    pub fn new(
        doc_uri: impl Into<String>,
        focus_node_id: Option<u64>,
        source_app: impl Into<String>,
    ) -> Self {
        Self {
            action: OPEN_DOC_ACTION.to_string(),
            doc_uri: doc_uri.into(),
            focus_node_id,
            source_app: source_app.into(),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn linoworx_capability_checks() {
        let caps = CapabilitySet::linoworx_defaults();
        let ok = vec!["vector".into(), "layout".into(), "style".into()];
        assert!(caps.supports(&ok).is_empty());

        let missing = caps.supports(&["vector".into(), "future_cmyk".into()]);
        assert_eq!(missing, vec!["future_cmyk".to_string()]);
    }

    #[test]
    fn open_doc_descriptor_uses_suite_action() {
        let desc = OpenDocDescriptor::new("content://docs/demo.worx", Some(42), "linoworx");
        assert_eq!(desc.action, OPEN_DOC_ACTION);
        assert_eq!(desc.focus_node_id, Some(42));
    }
}
