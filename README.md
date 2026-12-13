# Obamify Cam (Android)

Take a photo, and every one of its pixels is rearranged to form a target face.
This uses the algorithm from [obamify](https://github.com/Spu7Nix/obamify) by Spu7Nix (MIT licence, see LICENSE-obamify), ported to Java.

## Use
1. **Set target face**: pick the face you want to turn photos into (e.g. a portrait of Obama) from your gallery. It is remembered.
2. **Take photo** (or **From gallery**). Faces are auto-detected and cropped so the eyes line up.
3. Watch the pixels swap, then fly into place. Use play/pause and the scrub bar to preview. Pick an animation **style** (Smooth, Scatter, Wave, Swirl, Explode, Bounce, Rain), a **direction** (photo→face, face→photo, boomerang), the morph duration and the pause at each end.
4. **Export GIF** with your chosen size and frame rate. It saves to Pictures/Obamify, and **Share GIF** sends it anywhere. **Save final image** saves a PNG.

Sliders: *Resolution* (64–192; 128 takes roughly 10–30 s on a phone) and *Proximity importance* (obamify default 13; higher means more subtle).

## Build the APK
**GitHub (no setup):** push this folder to a GitHub repo. The included workflow builds it; download `ObamifyCam-apk` from the run's Artifacts.

**Android Studio:** open the folder and choose Build > Build APK(s).

**Command line:** with the Android SDK installed, run `gradle assembleDebug` (Gradle 8.9+). The APK is in `app/build/outputs/apk/debug/`.

Minimum Android version is 10 (API 29). No permissions are needed.
