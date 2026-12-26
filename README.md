# Keepy Uppy XR

A 3D room-scale **"Keep the Balloon Up"** game for **Android XR**, designed and tuned specifically for **XREAL AURA** optical see-through glasses.

Relive the childhood joy of keeping floating party balloons off the floor right inside the room you're standing in—complete with realistic floaty balloon aerodynamics, hand swatting, palm updraft wafting, spatial audio, off-screen 70° FOV directional cues, and fun pop/deflate drop effects.

## Highlights

- **Built for XREAL AURA's Optical See-Through Display (70° FOV):**
  - High-luminance glossy clearcoat 3D balloons in 6 vivid colors with subtle emissive radiance so they pop brightly in sunlit rooms.
  - **Off-Screen Directional Cue Arrow:** When a balloon floats outside Aura's ~70° optical view, a glowing 3D chevron appears along the inner FOV edge pointing straight toward the most urgent balloon (turning pulsing red if it's dropping close to the floor).
  - **Floor Shadow Warning Rings:** Subtle glowing rings projected onto the floor beneath each balloon give instant depth perception and turn coral-red as a balloon nears the ground.
- **Realistic Balloon Physics & Hand Wafting:**
  - Buoyancy-countered gentle gravity, strong quadratic air drag (~0.95 m/s floaty descent), vortex-shedding horizontal flutter, self-righting knot-down tilt, elastic squash-and-stretch on impact, and trailing wavy strings.
  - **Direct Hand Swatting:** Bat balloons upward with either bare hand (26-joint ARCore hand tracking) or tap/pinch/puck-click directly on a balloon.
  - **Palm Updraft Wafting:** Sweep or fan your open palm underneath a balloon—without even touching it—to create a rising cushion of air with glowing air-puff rings and airy whoosh audio!
- **Room-Aware & Multi-Balloon Chaos:**
  - Uses ARCore for Jetpack XR plane detection (`FLOOR`, `WALL`, `CEILING`, `TABLE`) so balloons bounce softly off real tables and walls and drop on your real floor (with an instant **Set Floor** fallback calibration).
  - Release up to **6 balloons at once** from the HUD **+ Release New Balloon** button or by pinching your secondary hand.
- **Fun Drop Effects:**
  - **Pop Burst:** Explosive confetti burst of curved latex shards fluttering to the floor with a crisp spatial pop!
  - **Chaotic Deflate:** Wild 1.35s corkscrew sputtering deflation zipping erratically around the room with comedic spatial "pffffrrrt-weeee!" audio!
  - Switch between **Mix**, **Pop**, and **Deflate** anytime on the HUD.
- **Positional 3D Spatial Audio:**
  - Powered by Jetpack SceneCore `SpatialSoundPool`—hear hollow rubbery baps, airy wafts, pops, traveling deflations, and soft off-screen locator pings from each balloon's exact 3D position in your room.

## Installing & Seamless In-Place Updates (No Uninstalling!)

Every GitHub Release attaches a signed release APK (`keepy-uppy-xr-vX.Y.Z.apk`) with:
- A fixed package ID: `com.kilnod.keepyuppyxr`
- The **exact same persistent release signing certificate** (stored in GitHub Actions Secrets)
- A strictly increasing `versionCode` derived deterministically from the SemVer tag (`MAJOR * 10000 + MINOR * 100 + PATCH`)

Because the package ID and signing certificate never change and `versionCode` strictly increments every release, Android installs new releases **right over the existing app without uninstalling** (preserving your high scores and permissions):

1. **In-App Updater:** Tap **Check Updates** on the floating HUD panel inside Keepy Uppy XR—when a new GitHub Release is published, tap **Install vX.Y.Z** to download and update directly on your XREAL AURA compute puck.
2. **Direct Download / Obtainium:** Download the latest `.apk` from [GitHub Releases](https://github.com/kilnod/keepy-uppy-xr/releases) (or track this repo in Obtainium) and open it to upgrade in-place.
3. **ADB Update:**
   ```bash
   adb install -r keepy-uppy-xr-v1.0.0.apk
   ```

## Releasing a New Version

1. Update `version.properties` (or pass a new SemVer tag) and push a tag:
   ```bash
   git tag v1.0.1
   git push origin v1.0.1
   ```
   Or trigger **Actions -> Release Signed APK -> Run workflow** from GitHub and enter a version like `1.0.1`.
2. GitHub Actions automatically runs all JVM unit tests, signs the release APK with the persistent keystore, verifies the signature with `apksigner`, and publishes the installable APK to GitHub Releases.

## Local Development

```bash
# Regenerate procedural 3D glTF (.glb) models and spatial (.wav) audio
python3 scripts/generate_assets.py

# Run JVM physics & updater unit tests
./gradlew :app:testDebugUnitTest

# Build debug APK
./gradlew :app:assembleDebug
```
