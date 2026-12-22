use serde_json::Value;
use worx_core::{
    EngineError, EngineResult, SceneSnapshot, CURRENT_SCHEMA_VERSION, MIN_SUPPORTED_SCHEMA_VERSION,
};

/// Parses and migrates a raw `scene.json` string through the explicit `v1 -> vN` pipeline.
///
/// Unknown JSON fields on the root snapshot, nodes, and captions are preserved via
/// `#[serde(flatten)] pub extra: BTreeMap<String, serde_json::Value>`.
pub fn migrate_scene_json(json_str: &str) -> EngineResult<SceneSnapshot> {
    let value: Value = serde_json::from_str(json_str).map_err(|err| EngineError::ArchiveError {
        message: format!("Invalid scene JSON: {err}"),
    })?;
    migrate_scene_value(value)
}

/// Migrates an already-parsed JSON `Value` representing a `SceneSnapshot`.
pub(crate) fn migrate_scene_value(mut value: Value) -> EngineResult<SceneSnapshot> {
    let obj = value
        .as_object_mut()
        .ok_or_else(|| EngineError::ArchiveError {
            message: "scene.json root must be a JSON object".to_string(),
        })?;

    let schema_version = read_required_u32(obj, "schema_version")?;
    let min_supported_version = match obj.get("min_supported_version") {
        Some(v) => value_as_u32(v, "min_supported_version")?,
        None => {
            obj.insert(
                "min_supported_version".to_string(),
                Value::from(MIN_SUPPORTED_SCHEMA_VERSION),
            );
            MIN_SUPPORTED_SCHEMA_VERSION
        }
    };

    if schema_version > CURRENT_SCHEMA_VERSION
        || schema_version < MIN_SUPPORTED_SCHEMA_VERSION
        || min_supported_version > CURRENT_SCHEMA_VERSION
    {
        let found = if schema_version > CURRENT_SCHEMA_VERSION
            || schema_version < MIN_SUPPORTED_SCHEMA_VERSION
        {
            schema_version
        } else {
            min_supported_version
        };
        return Err(EngineError::UnsupportedSchemaVersion {
            found,
            min_supported: MIN_SUPPORTED_SCHEMA_VERSION,
            max_supported: CURRENT_SCHEMA_VERSION,
        });
    }

    let mut current = schema_version;
    while current < CURRENT_SCHEMA_VERSION {
        current = migrate_step(current, obj)?;
    }

    serde_json::from_value(value).map_err(|err| EngineError::ArchiveError {
        message: format!("Failed to deserialize migrated scene snapshot: {err}"),
    })
}

fn migrate_step(from_version: u32, _obj: &mut serde_json::Map<String, Value>) -> EngineResult<u32> {
    // Explicit version-by-version migration steps register here once CURRENT_SCHEMA_VERSION > 1
    // (e.g., `if from_version == 1 { migrate_v1_to_v2(obj)?; return Ok(2); }`).
    Err(EngineError::UnsupportedSchemaVersion {
        found: from_version,
        min_supported: MIN_SUPPORTED_SCHEMA_VERSION,
        max_supported: CURRENT_SCHEMA_VERSION,
    })
}

pub(crate) fn read_required_u32(
    obj: &serde_json::Map<String, Value>,
    field: &str,
) -> EngineResult<u32> {
    let val = obj.get(field).ok_or_else(|| EngineError::ArchiveError {
        message: format!("Missing required integer field '{field}'"),
    })?;
    value_as_u32(val, field)
}

pub(crate) fn value_as_u32(value: &Value, field: &str) -> EngineResult<u32> {
    let raw = value.as_u64().ok_or_else(|| EngineError::ArchiveError {
        message: format!("Field '{field}' must be an unsigned integer"),
    })?;
    u32::try_from(raw).map_err(|_| EngineError::ArchiveError {
        message: format!("Field '{field}' overflows u32: {raw}"),
    })
}
