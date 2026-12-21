# Arcanocraft Android

Android package for the touch-friendly Arcanocraft game. The complete HTML game is bundled in the APK and served locally, so solo play and saved worlds work offline. Three.js is bundled locally; internet access is not needed for solo play.

The Android shell uses the system WebView with hardware acceleration, JavaScript, local storage, immersive full-screen controls, and responsive rotation handling. It keeps the browser game in a separate repository from the Swift/SceneKit iOS app.

## Local multiplayer

Choose “Alojar en este dispositivo” from the main menu on Android. The Android device runs the game server and shows an invitation address; other players open that address on the same Wi‑Fi network. Keep the host app open while playing. Guests use the host’s world seed, receive the room’s saved block changes when available, and see animated, blocky characters carrying their selected hotbar items. Live block edits are relayed through the host. Mob/combat and inventory simulation still run independently on each player. The GitHub Pages browser build can join an Android-hosted room, but a browser tab cannot host the server itself.

## APK

The installable debug-signed Android APK is available here: [Download APK (v0.1.0)](https://github.com/killerays/arcanocraft-android/releases/download/v0.1.0/app-debug.apk). See [all GitHub releases](https://github.com/killerays/arcanocraft-android/releases) for release notes. Every push to `main` also builds an APK workflow artifact for testing.

## Browser version

[Play Arcanocraft in a browser](https://killerays.github.io/arcanocraft-android/). This page is deployed from the same HTML/Three.js engine bundled in the APK and works in mobile Safari; it is not the Swift/SceneKit iOS build.
