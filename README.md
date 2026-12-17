# Muse Multi Akun

Aplikasi desktop Windows (Rust + WebView2) untuk mengelola banyak akun
[muse.ai](https://muse.ai) dalam satu jendela. Setiap akun punya sesi
login terpisah yang tersimpan di PC.

## Fitur

- Sidebar akun + dashboard statistik (status login, sisa usage mingguan)
- Nama, email, dan usage akun terdeteksi otomatis setelah login
- Sidebar bisa dikecilkan
- Proxy SSH SOCKS5 tertanam dengan indikator status, log, dan cek IP
  keluar per akun
- UI hot-reload: file di `%APPDATA%\MuseMultiAkun\ui\` dimuat ulang live
- Auto-build watcher lokal + auto-update dari GitHub Releases

## Build

```powershell
cargo build --release
```

## Rilis

Push tag versi yang sama dengan `version` di `Cargo.toml`:

```powershell
git tag v0.3.9
git push origin v0.3.9
```

GitHub Actions akan build dan menerbitkan exe sebagai Release; aplikasi
yang terpasang akan mendeteksi dan mengunduh update-nya sendiri.
