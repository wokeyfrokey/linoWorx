#![forbid(unsafe_code)]

//! Pure headless vector geometry, boolean operations, variable-width stroke expansion,
//! `usvg`-backed SVG I/O, and plug-and-play icon ingestion for Worx Suite.
//!
//! All `kurbo` and `usvg` types remain strictly encapsulated inside this crate.

mod boolean;
mod geometry;
pub mod icon_ingest;
pub mod svg_io;

pub use boolean::{boolean_op, BooleanOp};
pub use geometry::{
    edit_anchor, expand_stroke, offset_path, set_anchor_corner_radius, shape_to_binary_path,
    vector_path_to_binary_path, SUBPATH_BREAK_MARKER,
};
