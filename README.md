# Tilt Pit (Android)

A 3D falling-block game: look down into a pit, tilt the phone to steer blocks,
and let the front camera track your head so the pit shifts in perspective.

Native Kotlin + OpenGL ES 2, gravity sensor for tilt, CameraX + ML Kit
(on-device, offline) for face tracking. Min Android 8.0.

## Build without a computer (GitHub Actions)
1. Put this project in a GitHub repository (all files, including `.github/` and `gradlew`).
2. GitHub builds it automatically: open the repo's **Actions** tab, open the latest
   "Build APK" run, and download **TiltPit-apk** at the bottom.
3. Unzip it on your phone and tap `app-debug.apk`. Allow "install unknown apps" when asked.

## Build with Android Studio
Open this folder in Android Studio, let it sync, plug in your phone (USB debugging on), press Run.

## Controls
- Tilt: steer the block (Re-center sets your current grip as neutral)
- Turn / Tip / Roll: rotate around each axis; Drop: slam down
- Swipe to move, tap to turn (works without tilt too)
