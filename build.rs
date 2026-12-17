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

    #[cfg(target_os = "windows")]
    {
        if icon.is_file() {
            let mut res = winresource::WindowsResource::new();
            res.set_icon(icon.to_str().expect("path app.ico tidak valid UTF-8"));
            res.compile().expect("gagal meng-embed app.ico ke resource exe");
        }
    }
}
