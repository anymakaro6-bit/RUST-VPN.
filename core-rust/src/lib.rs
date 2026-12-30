//! Shared Rust logic for RUST VPN.
//! Protocol transport is provided by the separately integrated sing-box engine.

/// Application version exposed to platform bindings.
pub const CORE_VERSION: &str = env!("CARGO_PKG_VERSION");

/// Returns the Rust core version.
pub fn version() -> &'static str {
    CORE_VERSION
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn version_is_present() {
        assert!(!version().is_empty());
    }
}
