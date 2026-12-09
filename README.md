# Virtual Display Touch

Aplikasi Android untuk membuat **overlay virtual display full screen** dengan izin **Shizuku**, lalu **memirror layar utama ke SurfaceView** di dalam overlay tersebut.

## Fitur

- **Izin Shizuku**: virtual display dibuat oleh UserService Shizuku (berjalan sebagai `shell`, seperti scrcpy), dan izin overlay (`SYSTEM_ALERT_WINDOW`) juga bisa diberikan otomatis lewat `appops` Shizuku.
- **Resolusi adaptif**: otomatis mengikuti resolusi real display utama.
- **Resolusi custom**: lebar, tinggi, dan densitas (dpi) diisi manual.
- **Pengaturan ukuran live**: slider lebar (%), tinggi (%), geser kiri/kanan, geser atas/bawah — bisa diatur dari panel mengambang di overlay atau dari aplikasi, langsung berlaku.
- **Mirror ke SurfaceView**: Surface dari `SurfaceView` overlay dikirim lewat Binder ke UserService Shizuku, dipakai sebagai target `DisplayManager.createVirtualDisplay` dengan flag mirror (`PUBLIC | PRESENTATION | SECURE | AUTO_MIRROR | TRUSTED`).
- **Rust core**: perhitungan layout (fit/scale/offset) dijalankan di library Rust `libvdt_core.so` via JNI, dengan fallback Kotlin murni bila `.so` tidak ada.

## Struktur

```
app/src/main/java/com/vdt/virtualdisplay/
  MainActivity.kt              UI pengaturan + izin Shizuku
  OverlayService.kt            Overlay full screen + panel kontrol + mirror
  VirtualDisplayServiceImpl.kt UserService Shizuku (shell uid) pembuat virtual display
  ShizukuHelper.kt             Wrapper izin & appops Shizuku
  NativeBridge.kt              JNI bridge ke Rust
  LayoutMath.kt                Fallback perhitungan layout (tanpa Rust)
  Prefs.kt / DisplayFlags.kt
app/src/main/aidl/.../IVirtualDisplayService.aidl
rust/                          Crate Rust (jni 0.21) untuk perhitungan layout
.github/workflows/build.yml    CI: build Rust + APK debug
```

## Build

### GitHub Actions (otomatis)

Push ke `main` (atau jalankan workflow manual) akan memicu [Build APK](.github/workflows/build.yml): Rust dicompile untuk `arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86` via `cargo-ndk`, lalu `gradle assembleDebug`. APK tersedia sebagai artifact `app-debug` pada run workflow.

### Lokal

Butuh JDK 17, Android SDK, Rust, dan `cargo-ndk`:

```bash
cargo install cargo-ndk
./build-rust.sh
gradle assembleDebug
```

Tanpa langkah `build-rust.sh`, aplikasi tetap jalan memakai fallback Kotlin.

## Cara pakai

1. Install **Shizuku** dan aktifkan (Wireless debugging / root).
2. Buka aplikasi, tekan **Izin Shizuku**.
3. Tekan **Izinkan Overlay via Shizuku** agar tidak perlu memberi izin "tampil di atas aplikasi lain" manual.
4. Pilih mode resolusi (Adaptif atau Custom), atur slider bila perlu.
5. Tekan **Mulai Overlay** — overlay full screen muncul berisi mirror layar; panel kontrol bisa digeser dan ditutup.

## Catatan

- Mirror menampilkan seluruh layar termasuk overlay itu sendiri, sehingga bisa terjadi efek "cermin bertumpuk" (hall of mirrors). Ini sifat dasar mirror display.
- Overlay memakai `SurfaceView` transparan; sentuhan di area kosong lolos ke aplikasi di bawah, sentuhan di panel diserap panel.
- Membutuhkan Android 8.0 (API 26) ke atas.
