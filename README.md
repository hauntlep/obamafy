# Obamify Cam (Android)

Take a photo, and every one of its pixels is rearranged to form a target face.
This uses the algorithm from [obamify](https://github.com/Spu7Nix/obamify) by Spu7Nix (MIT licence, see LICENSE-obamify), ported to Java.

## Use
1. **Target face**: tap the circle at the top right and pick the face you want to turn photos into (e.g. a portrait of Obama). It is remembered.
2. **Take photo** (or **From gallery**). Photos are used at their own resolution (up to 3072 px). *Framing* picks a face close-up (auto-detected, eyes lined up) or the **whole photo** in its own shape.
3. Watch the pixels swap, then fly into place. Play/pause and scrub the preview. Pick a **look** (*Pixel art*, or *Full detail*, where every moving tile is a sharp patch of the original photo), an animation **style** (Smooth, Scatter, Wave, Swirl, Explode, Bounce, Rain), a **direction** (photo→face, face→photo, boomerang), the morph duration and the pause at each end.
4. **Export GIF** (320 to 1080 px, 10 to 50 fps with perfectly even frame timing). It saves to Pictures/Obamify, and **Share GIF** sends it anywhere. **Save final picture** saves a PNG at the photo's full resolution.
5. **Redo** runs the last photo again with new settings, without retaking it.

Settings: *Grid* (64 to 320; how many pixels move) and *Proximity importance* (obamify default 13; higher means more subtle). Your choices are remembered.

## How it stays fast and smooth
- The pixel swapping runs on all CPU cores at once.
- The preview is drawn on its own thread, so scrolling and buttons never stutter.
- GIF frames are rendered and compressed in parallel. Each frame stores only what changed, so files are much smaller.
- Small gaps that open between moving pixels are filled from their neighbours, so GIFs don't flash black specks.

The morph, renderer and GIF code (`Morpher`, `MorphRenderer`, `GifEncoder`, `GifExporter`) are plain Java and can be tested on a computer.

## Build the APK
**GitHub (no setup):** push this folder to a GitHub repo. The included workflow builds it; download `ObamifyCam-apk` from the run's Artifacts.

**Android Studio:** open the folder and choose Build > Build APK(s).

**Command line:** with the Android SDK installed, run `gradle assembleDebug` (Gradle 8.9+). The APK is in `app/build/outputs/apk/debug/`.

Minimum Android version is 10 (API 29). No permissions are needed.
