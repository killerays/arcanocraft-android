# Arcanocraft Android

Android package for the touch-friendly Arcanocraft game. The complete HTML game is bundled in the APK and served from a local app asset origin, so the game and its saved worlds work offline. Three.js is bundled locally as well; the app does not need network access.

The Android shell uses the system WebView with hardware acceleration, JavaScript, local storage, immersive full-screen controls, and responsive rotation handling. It keeps the browser game in a separate repository from the Swift/SceneKit iOS app.

## APK

Every push to `main` builds a debug-signed installable APK and uploads it as the `Arcanocraft-Android-APK` workflow artifact. Download `app-debug.apk` from the latest successful workflow run and install it on an Android device.

## Browser version

[Play Arcanocraft in a browser](https://killerays.github.io/arcanocraft-android/). This page is deployed from the same HTML/Three.js engine bundled in the APK and works in mobile Safari; it is not the Swift/SceneKit iOS build.
