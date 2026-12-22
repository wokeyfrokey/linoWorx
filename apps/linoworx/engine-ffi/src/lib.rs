uniffi::setup_scaffolding!();

/// Independent UniFFI engine API contract version (Wave 0 stub; expanded in Barrier 1).
#[uniffi::export]
pub fn engine_api_version_stub() -> u32 {
    1
}
