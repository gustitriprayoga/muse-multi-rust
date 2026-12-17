use std::env;
use std::fs;
use std::path::PathBuf;

fn main() {
    println!("cargo:rerun-if-changed=src/assets/app.ico");
    let out = PathBuf::from(env::var("OUT_DIR").expect("OUT_DIR tidak ada"));
    let icon = PathBuf::from("src/assets/app.ico");
    let dest = out.join("app.ico");
    if icon.is_file() {
        fs::copy(&icon, &dest).expect("gagal menyalin app.ico ke OUT_DIR");
    } else {
        // Tanpa aset ikon, build tetap jalan; main.rs memakai fallback tanpa ikon.
        fs::write(&dest, b"").expect("gagal menulis placeholder kosong app.ico");
    }

    let target_os = env::var("CARGO_CFG_TARGET_OS").unwrap_or_default();
    if target_os == "windows" && icon.is_file() {
        let icon_abs = icon.canonicalize().unwrap_or_else(|_| icon.clone());
        let icon_path = icon_abs
            .to_str()
            .expect("path app.ico tidak valid UTF-8");
        let size = fs::metadata(&icon).map(|m| m.len()).unwrap_or(0);
        println!("cargo:warning=Embedding Windows icon {icon_path} ({size} bytes)");
        let mut res = winresource::WindowsResource::new();
        res.set_icon(icon_path);
        res.compile().expect("gagal meng-embed app.ico ke resource exe");
    }
}
