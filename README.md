# Virtual Display Touch

Android full-screen display mirror using a Shizuku UserService and a dedicated SurfaceView.

## Rendering model

- The shell UserService creates a virtual display that mirrors the default display.
- The render overlay and its control panel are marked secure.
- The virtual display is deliberately **not secure**, so Android excludes the secure overlay from mirrored content. This prevents the SurfaceView from capturing its own output and creating an endless mirror-within-mirror effect.
- The render window is non-touchable, allowing normal touch input to pass through to the app underneath. The floating control panel is a separate touchable window.
- The SurfaceHolder buffer is fixed to the configured virtual-display resolution. Resizing or moving the preview changes only the view bounds, not the virtual-display buffer.

## Features

- Shizuku shell UserService; root is not required when Shizuku is running with wireless debugging.
- Adaptive source resolution or custom width, height, and density.
- Live preview scaling and horizontal/vertical positioning.
- Explicit Stop cleanup for the virtual display, overlay windows, and Shizuku UserService.
- Rust JNI geometry core with a Kotlin fallback.

## Build

Pushes to main or manual workflow dispatch run the Build APK workflow. It compiles the Rust core for Android ABIs, builds the debug APK, and uploads it as the app-debug artifact.

## Use

1. Start Shizuku and grant the app Shizuku permission.
2. Grant overlay permission.
3. Choose adaptive or custom resolution.
4. Start the overlay. The preview is non-touchable so taps pass through to the underlying display; the separate control panel remains interactive.
5. Press Stop in the app or notification to release the display and remove both overlay windows.

## Important limitation

Touch input is captured only inside the preview bounds and injected by the Shizuku shell service after inverse scaling and offset mapping to the physical default-display coordinates. This first implementation supports single-pointer gestures; multi-touch is not implemented. Device-level testing is still required because ROMs may restrict InputManager injection.

Android 8.0 (API 26) or newer is required.
