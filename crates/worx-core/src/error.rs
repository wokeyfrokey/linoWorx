use thiserror::Error;

pub type EngineResult<T> = Result<T, EngineError>;

#[derive(Error, Debug, Clone, PartialEq)]
pub enum EngineError {
    #[error("Node not found: {node_id}")]
    NodeNotFound { node_id: u64 },

    #[error("Invalid parent node {parent_id} for child {child_id}: {reason}")]
    InvalidParent {
        child_id: u64,
        parent_id: u64,
        reason: String,
    },

    #[error("Hierarchy cycle detected involving node {node_id}")]
    CycleDetected { node_id: u64 },

    #[error("Invalid input: {message}")]
    InvalidInput { message: String },

    #[error("CSS parse error at line {line}, column {column}: {message}")]
    CssParseError {
        line: u32,
        column: u32,
        message: String,
    },

    #[error("Layout recursion depth exceeded max {max_depth} at node {node_id}")]
    LayoutDepthExceeded { max_depth: usize, node_id: u64 },

    #[error("Boolean operation produced an empty path")]
    EmptyBooleanResult,

    #[error("Operation '{operation}' is not permitted in mode '{mode}'")]
    ModeViolation { operation: String, mode: String },

    #[error(
        "Revision conflict: expected base_rev {expected_rev}, current revision is {current_rev}"
    )]
    RevisionConflict { expected_rev: u64, current_rev: u64 },

    #[error("Archive error: {message}")]
    ArchiveError { message: String },

    #[error(
        "Unsupported schema version {found} (supported min {min_supported}, max {max_supported})"
    )]
    UnsupportedSchemaVersion {
        found: u32,
        min_supported: u32,
        max_supported: u32,
    },

    #[error("SVG error: {message}")]
    SvgError { message: String },

    #[error("Internal engine error: {message}")]
    Internal { message: String },
}

impl EngineError {
    pub fn code(&self) -> &'static str {
        match self {
            Self::NodeNotFound { .. } => "NODE_NOT_FOUND",
            Self::InvalidParent { .. } => "INVALID_PARENT",
            Self::CycleDetected { .. } => "CYCLE_DETECTED",
            Self::InvalidInput { .. } => "INVALID_INPUT",
            Self::CssParseError { .. } => "CSS_PARSE_ERROR",
            Self::LayoutDepthExceeded { .. } => "LAYOUT_DEPTH_EXCEEDED",
            Self::EmptyBooleanResult => "EMPTY_BOOLEAN_RESULT",
            Self::ModeViolation { .. } => "MODE_VIOLATION",
            Self::RevisionConflict { .. } => "REVISION_CONFLICT",
            Self::ArchiveError { .. } => "ARCHIVE_ERROR",
            Self::UnsupportedSchemaVersion { .. } => "UNSUPPORTED_SCHEMA_VERSION",
            Self::SvgError { .. } => "SVG_ERROR",
            Self::Internal { .. } => "INTERNAL",
        }
    }

    pub fn node_id(&self) -> Option<u64> {
        match self {
            Self::NodeNotFound { node_id }
            | Self::CycleDetected { node_id }
            | Self::LayoutDepthExceeded { node_id, .. } => Some(*node_id),
            Self::InvalidParent { child_id, .. } => Some(*child_id),
            _ => None,
        }
    }

    pub fn location(&self) -> Option<(u32, u32)> {
        match self {
            Self::CssParseError { line, column, .. } => Some((*line, *column)),
            _ => None,
        }
    }
}
