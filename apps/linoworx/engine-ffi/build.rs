fn main() {
    let target = std::env::var("TARGET").unwrap_or_default();

    // Ensure liblinoworx_engine.so segments align to 16 KB memory pages even on NDK r27
    // (NDK r28+ enables 16 KB alignment by default; kept as defense-in-depth).
    if target.contains("android") {
        println!("cargo:rustc-link-arg=-Wl,-z,max-page-size=16384");
        println!("cargo:rustc-link-arg=-Wl,-z,common-page-size=16384");
    }
}
