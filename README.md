# Virtual Display Touch

Aplikasi Android dengan **pill sidebar** menempel di sisi layar: tap pill → daftar aplikasi → aplikasi diluncurkan di **jendela ala freeform** yang bisa digeser dan di-resize — **tanpa freeform AOSP**.

## Cara kerja

- **Pill sidebar**: jendela overlay kecil (`TYPE_APPLICATION_OVERLAY`) menempel di tepi kanan/kiri, bisa digeser vertikal dengan snap magnetik (`PillService.kt`).
- **Daftar aplikasi**: panel overlay berisi daftar aplikasi launcher (ikon + label), dimuat lewat `PackageManager`.
- **Jendela freeform-alami**: setiap aplikasi diluncurkan di **display virtual** sendiri yang dibuat oleh UserService Shizuku (berjalan sebagai UID shell, seperti scrcpy/Dextop), lalu dirender ke `SurfaceView` di dalam jendela overlay milik aplikasi. Jendela punya title bar (drag), tombol tutup, dan grip resize — posisi dan ukuran sepenuhnya dikontrol aplikasi, tidak bergantung pada dukungan freeform vendor.
- **Pembuatan display**: jalur utama Binder hidden API `IDisplayManager.createVirtualDisplay(VirtualDisplayConfig, ...)` via refleksi (teknik Dextop), ladder flag `PUBLIC|TRUSTED|SUPPORTS_TOUCH` → `+ALWAYS_UNLOCKED` → `+OWN_DISPLAY_GROUP` (Android 13+), fallback ke API publik `DisplayManager.createVirtualDisplay`.
- **Peluncuran aplikasi**: `ActivityOptions.setLaunchDisplayId(displayId)` + `startActivity` dari UserService shell.
- **Input sentuh**: sentuhan pada SurfaceView dimap ke koordinat display virtual (`MotionEvent.transform`), lalu diinjeksi lewat Binder hidden `IInputManager.injectInputEvent` + `InputEvent.setDisplayId` dari proses shell (Dextop `InputDispatcher` technique).
- **Rust core**: perhitungan ukuran jendela awal (fit ke layar) dijalankan di library Rust `libvdt_core.so` via JNI, dengan fallback Kotlin murni bila `.so` tidak ada.

## Struktur

```
app/src/main/java/com/vdt/virtualdisplay/
  MainActivity.kt              UI izin Shizuku + start/stop pill
  PillService.kt               Pill sidebar + panel daftar aplikasi + foreground service
  AppWindowController.kt       Controller jendela + AppWindow (drag, resize, inject touch)
  VirtualDisplayServiceImpl.kt UserService Shizuku (shell uid): display, launch, inject
  ShizukuHelper.kt             Wrapper izin & appops Shizuku
  NativeBridge.kt              JNI bridge ke Rust
  LayoutMath.kt                Fallback perhitungan layout (tanpa Rust)
  Prefs.kt / DisplayFlags.kt / VdtApp.kt
app/src/main/aidl/.../IVirtualDisplayService.aidl
rust/                          Crate Rust (jni 0.21) untuk perhitungan layout
.github/workflows/build.yml    CI: build Rust + APK debug
```

## Build

### GitHub Actions (otomatis)

Push ke `main` (atau jalankan workflow manual) memicu [Build APK](.github/workflows/build.yml): Rust dicompile untuk 4 ABI via `cargo-ndk`, lalu `gradle assembleDebug`. APK tersedia sebagai artifact `app-debug`.

### Lokal

```bash
cargo install cargo-ndk
./build-rust.sh
gradle assembleDebug
```

## Cara pakai

1. Install **Shizuku** dan aktifkan (Wireless debugging / root).
2. Buka aplikasi, tekan **Izin Shizuku**, lalu **Izinkan Overlay via Shizuku**.
3. Tekan **Mulai Pill** — pill kecil muncul menempel di sisi layar.
4. Tap pill → daftar aplikasi → pilih aplikasi → jendela muncul di tengah layar.
5. Drag title bar untuk memindah, drag grip pojok kanan-bawah untuk resize, tap × untuk menutup.
6. Pill bisa digeser dan otomatis snap ke tepi kanan/kiri.

## Catatan

- Jendela bukan window Android asli: aplikasi berjalan di display virtual, sentuhan diinjeksi dari proses shell. Perilaku IME/rotasi bisa berbeda dari freeform asli.
- Aplikasi dengan `resizeableActivity=false` bisa tampil dengan ukuran tetap di dalam jendela.
- Membutuhkan Android 9+ (peluncuran lintas display), Android 13+ untuk ladder flag penuh.
- Aplikasi yang diluncurkan tampil sebagai konten sendiri di display virtual (bukan mirror), sehingga tidak ada efek cermin bertumpuk.
