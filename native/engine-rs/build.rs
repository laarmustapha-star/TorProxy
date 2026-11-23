fn main() {
    println!("cargo:rerun-if-changed=src/lib.rs");
    println!("cargo:rerun-if-changed=src/engine.rs");
    println!("cargo:rerun-if-changed=src/protect_cb.rs");
    println!("cargo:rerun-if-changed=src/stats.rs");
}
