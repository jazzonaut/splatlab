# Implementation plan

[Start](README.md) · [Architecture](03-architecture.md) · [Device tests](06-validation.md) · [Dependencies](07-dependencies.md)

Checked tasks have a working desktop implementation. IDs are stable references for issues, commits and benchmark notes. The plan prioritizes a usable offline scanner and early tests of the most uncertain features.

## P0 Desktop replay

- [x] **SL-01** Create the Kotlin Multiplatform project with a Gradle wrapper, shared scan logic, Compose Multiplatform screens and a Windows JVM launcher. Preserve `docs/`. Make **Desktop** the default run configuration. Keep Android plugins and SDK checks out of the desktop-only build. Pin the JDK, Gradle and Kotlin versions.
- [x] **SL-04** Generate F0, an asymmetric colored object seen by two calibrated cameras with known distances and a missing-depth region. Save it using the [scan contract](04-data.md). Test coordinate transforms and invalid depth.
- [x] **SL-26** Read the fixture through the replay source. Add play, pause, single step, rewind and full-speed processing. Display frame ID, tracking state and depth confidence. Fuse a small colored cloud on the CPU, preview it and export PLY.
- [x] **SL-27** Automate the [replay checks](06-validation.md) and document the desktop launch and test commands in the root README. Keep private captures, signing keys, local SDK settings and large outputs outside version control.

**Exit** — on Windows with a JDK and the project wrapper, replay F0 twice and after a rewind. Verify scale, camera orientation and matching output geometry without an Android SDK, APK or phone.

**Verified on Windows** — [Launch and test commands](../README.md) cover desktop replay and headless export. See the [validation record](06-validation.md) for measured results.

## Android integration after P0

- [x] **SL-02** Add the Android app and **Android Emulator** and **Android Device** run configurations. Use the SDK command-line tools or Android Studio. Pin Android plugin, SDK and ARCore versions. Add the NDK, CMake and Rust tooling when needed for native trials. Choose a permanent application ID before publishing.
- [x] **SL-28** Run F0 in the emulator with the shared UI and CPU backend. Test navigation, rotation, permission denial, persistence and export. In Android Studio, optionally use [Compose Live Edit](https://developer.android.com/develop/ui/compose/tooling/iterative-development) for supported UI edits. Rebuild for structural or native changes. Optionally try an [ARCore virtual scene](https://developers.google.com/ar/develop/java/emulator).
- [ ] **SL-03** For hardware sessions, pair once using [wireless debugging](https://developer.android.com/tools/adb#wireless) on a trusted network or use USB. Deploy from Android Studio. Check Google Play Services for AR, depth support, camera configurations, CPU image sizes, Vulkan limits, GPU and driver on a debug screen.

### Optional hardware checks

From PowerShell after SDK installation, with one authorized device attached, use the following checks. Set `ANDROID_HOME` if using a custom SDK location.

```powershell
$Sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$Adb = Join-Path $Sdk 'platform-tools\adb.exe'
& $Adb devices -l
& $Adb shell getprop ro.product.model
& $Adb shell getprop ro.build.version.release
& $Adb shell getprop ro.product.cpu.abilist
& $Adb shell dumpsys thermalservice
```

### Android build checks

Run from the root on Windows. The emulator command builds and starts the app. Run the final command once the emulator has booted.

```powershell
.\android.bat :app:assembleDebug :app:lintDebug
.\android.bat emulator
.\android.bat :app:connectedDebugAndroidTest
```

**Status** — [Android replay](../README.md#run-on-android) works without camera access. The diagnostics screen reports the Android version, device model and advertised Vulkan version. Camera configurations and raw depth require an installed ARCore service and camera access. Physical device validation, GPU limits and driver inspection remain open under SL-03.

## P1A — Capture to export

**In progress.** [Capture instructions](../README.md#capture-a-short-scan) cover the preview, recording controls, local library and exports. The [validation record](06-validation.md) separates emulator, fixture and hardware results. Tasks below stay open wherever a physical check or feature is outstanding.

- [ ] **SL-05** Implement camera permission, ARCore install and session lifecycle, depth capability selection, rear main-camera preview and tracking state. Start with one lens. Verify background, resume and rotation.
- [ ] **SL-06** Acquire RGB, raw depth and confidence. Validate row and pixel strides, matching timestamps, calibration and units. Close acquired images promptly. Show false-color depth and confidence overlays for alignment checks.
- [ ] **SL-07** Implement frame selection, anchor-relative poses and the versioned project writer. Transfer one saved scan to a private Windows workspace and replay it without camera access. Compare it with Android replay on the same input. Reject cross-segment fusion when alignment is unknown.
- [ ] **SL-08** Extend the P0 fusion code to a bounded colored voxel cloud for live capture. Add object orbit guidance and Free mode. Record tracking gaps and coverage. On a stationary camera, repeated depth frames must not create spurious coverage.
- [x] **SL-09** Add the scan library, point viewer and permission-safe export. Generate PLY and an image/pose dataset. Test a pose-only COLMAP import. If downstream readers require tracks, add triangulation before calling the output trainer-ready.

**Exit** — a physical object scanned in airplane mode can be reopened after app restart and independently inspected at the correct scale. Preserve a reusable fixture for P2.

## P1B — Local trainer feasibility, run alongside P1A

- [x] **SL-10** Create a small posed dataset that the team owns with calibration, seed points and held-out views. Verify it in a desktop trainer. Keep an immutable hash and fixed input scale.
  - [F1 desktop baseline](06-validation.md#desktop-training-baseline) verified with a fixed-geometry CPU trainer. Mobile feasibility remains open.
- [ ] **SL-11** Build the upstream Brush Android example separately in release mode. Probe GPU buffer limits and shader support. Train a small bounded scene on the test device before writing integration code. Capture errors, peak memory, battery and stage times.
  - [Emulator trial](06-validation.md#brush-android-emulator-trial) passed three bounded runs with a patched x86_64 release. Physical GPU, thermal and battery testing remain open.
- [ ] **SL-12** If the first route fails or a comparison is needed, evaluate the standalone Cross3DGS Android demo under its published terms. Isolate frame extraction, pose estimation and optimization time. Review distribution terms before making it a project dependency.
- [ ] **SL-13** Compare at least three runs per candidate on the same input. Export a splat, validate it in an independent viewer and record quality on unseen views. Choose a trainer only after documenting quality, resource limits and licensing.

**Exit** — a measured local path exists or a specific blocker is documented. If it fails, keep shipping the P1A capture and export path. A desktop comparison is diagnostic and cannot qualify as an offline mobile pass.

## P2 — Integrate reconstruction

- [ ] **SL-14** Feed captured poses and fused seeds into the successful trainer. Compare direct ARCore, selective refinement and full structure from motion. Preserve metric scale and the mapping back to photo IDs.
  - The [optional emulator build](06-validation.md#in-app-reconstruction) trains saved scans directly from their camera poses and fused depth. Pose refinement, structure-from-motion comparison and physical GPU testing remain open.
- [ ] **SL-15** Introduce native job control, cancellation, progress, ETA, memory caps and thermal backoff. Test interrupted writes, resume or safe restart, and stale checkpoints.
  - Foreground progress, cancellation and retention of the previous result are implemented. Thermal backoff, ETA, background recovery and memory profiling remain open.
- [ ] **SL-16** Implement local splat viewing, limited-memory loading, orbit, walk, photo navigation and PLY export. Reopen edited results outside the app. Keep the same viewpoint when switching representations.
  - Android preview supports local degree-zero PLY import, orbit, zoom and reset. See [viewer validation](06-validation.md#android-splat-viewer). Walk mode, photo navigation and switching representations remain open.

**Exit** — a new capture becomes an offline splat, survives app restart and exports without a computer.

## P3 — Mesh and room work

- [ ] **SL-17** Fuse measured depth into a sparse TSDF. Generate a live decimated room preview. Track wall gaps, floor consistency and drift. Distinguish inferred planes from measurements.
- [ ] **SL-18** Generate a separate mesh from reliable rendered splat depth. Compare to the direct depth path on small objects and rooms. Record holes, silhouette and thin-geometry failures.
- [ ] **SL-19** Add surface cleanup, simplification, UV charts, texture baking, GLB and OBJ packages. Test normals and UVs with the asymmetric fixture. Add USDZ after confirming interoperability and packaging cost.

**Exit** — a textured model opens with correct scale, orientation and materials. The app identifies the source of each mesh.

## P4 — Editor and video

- [ ] **SL-20** Add measurement, brush, lasso, box, keep, delete, undo and revision export for each representation. Test occlusion and topology changes.
- [ ] **SL-21** Build path recording, orbit, takeoff and custom keyframes. Add 9:16, 1:1 and 16:9 export, duration control and cancellation. Verify offline playback.
- [ ] **SL-22** Test ultrawide configurations. If simultaneous tracking fails, keep single-lens capture and evaluate separately calibrated RGB reconstruction as a later experiment.

## P5 — Sharing and release

- [ ] **SL-23** Build an original browser viewer using independently obtained dependencies. Validate first-person navigation, third-person collision behavior, phone controls and graceful low-memory fallback.
- [ ] **SL-24** Design authentication, private uploads, explicit publishing, expiration, deletion, quotas and hosting costs. Verify revocation from a different browser and confirm source captures remain local.
- [ ] **SL-25** Run the full device matrix, compare reference outputs, audit third-party terms and notices, test camera and storage consent, review backup policy and document unresolved gaps.

**Release rule** — report actual supported features and measured limitations per device. Maintain a device and driver matrix for supported Android configurations.
