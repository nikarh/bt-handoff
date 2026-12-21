//! Sets `BT_HANDOFF_VERSION`: the package version plus `BT_HANDOFF_VERSION_SUFFIX`, e.g. `-dev.205+abc1234` for the
//! builds of main (the commits up to it, and the commit), so that `bt-handoff --version` tells which build it is.

fn main() {
    println!("cargo::rerun-if-env-changed=BT_HANDOFF_VERSION_SUFFIX");
    let suffix = std::env::var("BT_HANDOFF_VERSION_SUFFIX").unwrap_or_default();
    let version = std::env::var("CARGO_PKG_VERSION").unwrap_or_default();
    println!("cargo::rustc-env=BT_HANDOFF_VERSION={version}{suffix}");
}
