# Desktop and Android validation protocol

[Start](README.md) · [Task IDs](05-implementation.md) · [CSV run log](benchmark-runs.csv)

**Windows desktop baseline** — F0 produced 13,896 colored points with a 1.2 m X span. Stepped and full-speed replay agreed. Export after rewind was byte-identical. An independent Three.js PLYLoader read the vertex and color buffers. The Compose screen was rendered offscreen. Android performance and quality targets remain unverified.

## Desktop replay checks

Run F0 on every change to frame processing. Compare the ordered frame IDs, accepted depth samples, point count and coordinates for full-speed playback, single stepping and rewind followed by replay. Use the F0 tolerances below for geometry. Check that missing and repeated depth samples add no coverage. Open the exported PLY in an independent viewer.

Once a real capture is available, replay the same immutable dataset on Windows and Android. Compare geometry and held-out views with fixed settings. Investigate differences before changing the algorithm. Report timing separately for each platform.

## Android Emulator checks

Open F0 without camera permission, rotate the screen, background and resume the app, then export and reopen the scan. Verify that denying live camera access leaves replay available. Virtual scenes can exercise session logic. Reserve sensor accuracy, GPU performance, power and thermal checks for physical hardware.

**Android 15 emulator result** — F0 produced the same 13,896 points as Windows. The binary PLY saved through the Android document picker matched the desktop SHA-256 digest. Replay worked with camera access denied, in portrait and landscape, and restored frame 1 after process restart. Instrumentation tests cover navigation, activity recreation, playback and export parity. This virtual device provides no evidence of real sensor quality.

## Capture prototype checks

- On Android 11 with Emulator 34.2.16 and Google Play Services for AR 1.53, a virtual room scan saved 22 tracked RGB frames with changing camera poses. The library reopened the scan after process restart. A repeat run using the motion command saved 11 tracked frames at 11 distinct camera positions. Tracking can pause when the floor fills the view. The virtual scene supplies no raw depth. [Repeat the motion test](../README.md#test-tracking-without-a-phone).
- The recording test used F0 with known poses, wrote a private scan on Android and exported the dataset. On Windows the extracted files reproduced every reference point. PyCOLMAP 4.2.1 imported ten poses, recovering the expected first and last camera centers at (0, 0, 2) and (2, 0, 0) metres. The pose-only model contains zero tracks.
- Desktop tests cover padded plane buffers, motion thresholds, segment rejection and the voxel limit. Set `SPLATLAB_TEST_DATASET` to an extracted Android F0 directory before running `.\desktop.bat desktopTest --rerun-tasks` to include the cross-platform comparison.

### Simulated depth check

Run the [virtual camera workflow](../README.md#test-tracking-without-a-phone) with simulation enabled. The ray caster uses these scan-space spheres in metres.

| Color | Center (X, Y, Z) | Radius |
|---|---|---|
| Teal | (0, 0, −1.60) | 0.36 |
| Gold | (−0.48, 0.24, −1.90) | 0.26 |
| Coral | (0.36, −0.20, −1.28) | 0.17 |

Only the nearest visible front surface supplies depth. A miss has zero depth and confidence. Confidence decreases toward grazing angles. The background keeps its camera color and contributes no points. No simulated depth is emitted while tracking is lost.

An eight-frame motion run produced 9,441 points. The maximum absolute distance from a point to the nearest sphere surface was 0.573 mm. The PLY exported by Android matched the Windows replay output byte for byte. Frame and point counts depend on motion and tracking. This geometry check measures the simulated projection and fusion pipeline. It cannot establish physical depth accuracy.

## Desktop training baseline

[Run the desktop trainer](../README.md#train-a-desktop-baseline) with JDK 21. F1 uses 15 calibrated 96 × 72 views at 7° intervals on a 1.6 m orbit. The pinned scan SHA-256 is `068e841eb831243042d44dc150009c074380a0fa7d1c3220c1cc06d0d74c0185`. The desktop test checks the digest and byte-identical retraining. The split holds out the third frame of each five, starting with IDs 3, 8 and 13 for F1. Only training frames contribute to seed fusion and optimization.

The CPU reference downsamples replay points to 25 mm cells. It initializes neutral gray, projects isotropic Gaussians with a 12 mm standard deviation and 0.8 opacity, then fits RGB with six full-batch updates. PLY stores degree-zero spherical harmonics, log scale in metres, logit opacity and identity rotation in WXYZ order. Independent splat viewer validation remains open.

| Input | Train / held out | Gaussians | Initial PSNR | Trained PSNR |
|---|---:|---:|---:|---:|
| F1 | 12 / 3 | 2,685 | 16.22 dB | 22.90 dB |
| Saved simulated emulator scan | 6 / 2 | 1,959 | 19.13 dB | 25.94 dB |

Scores use pooled squared error over all held-out sRGB channels with zero-depth background set to black. Background area affects the score, so compare within each row. Per-view updates initially darkened silhouettes on F1 (15.72 dB). Combining gradients across views improved the result, though grid patterns remain. These views informed development and are unsuitable as a final independent benchmark. The measurements establish a desktop reference only. This baseline does not test Android GPU training, geometry optimization or real scenes.

## Brush Android emulator trial

[Reproduce SL-11](../tools/brush/README.md) using the isolated x86_64 release on API 35. The native library used Rust 1.100.1, optimization level 2, no LTO and NDK r25c. The signed release shell ran outside SplatLab. The initial smoke tests used the F1 split above with 2,685 seeds, 8 updates, a 4,096 splat cap, SH degree 0 and seed 42. The ZIP SHA-256 was `1afd0d8a8090d56a710ba186be3368ae724de2f7823d7342e868ced2318f5d71`.

SwiftShader exposed Vulkan 1.2, 1 GiB per storage buffer, 16 storage bindings per stage, 32 KiB of workgroup memory and 256 invocations per workgroup. All 256 probe results matched. The initial Brush build failed on JNI 0.22 and the first APK failed GameActivity registration. Updating the JNI calls and matching the native GameActivity version resolved both. Sharing Burn's device with the viewer avoided a request for a 64 KiB uniform binding on a 16 KiB adapter.

The original sort shaders failed WGSL validation on the first training attempt because subgroup operations were unavailable. The [trial patch](../tools/brush/android.patch) uses shared memory and a serial scan within each group. The standalone trial and optional SplatLab debug trainer share this emulator fallback.

| Run | Load (s) | Training (s) | Start to completion (s) | Peak sampled PSS (MiB) | PSNR (dB) | SSIM |
|---|---:|---:|---:|---:|---:|---:|
| 1 | 0.164 | 7.589 | 8.437 | 149.83 | 20.090 | 0.7581 |
| 2 | 0.138 | 7.525 | 8.221 | 152.90 | 20.101 | 0.7587 |
| 3 | 0.148 | 6.916 | 7.622 | 152.91 | 20.102 | 0.7588 |

Load runs from the training configuration message to DoneLoading. Total time ends at DoneTraining and excludes app startup and file selection. Brush reported training duration and evaluation metrics on the three validation views. The 2,685 exported splats each had 14 finite float attributes. File hashes differed across runs. Gaps remained visible after eight steps. This test establishes execution and export only. Independent viewer validation and physical GPU testing remain open.

PSS samples cover the Android process and can miss transient peaks. Host software rendering costs are excluded. The emulated battery stayed at 100% on AC power. No hardware power or thermal conclusions follow from these runs.

### Longer F1 training

The original 500-step comparison used 96 × 72 inputs. Two emulator runs used the same starting points, seed, camera split and 4,096 splat cap. The longer run saved renders every 100 steps. Scores below are Brush averages over the same three held-out views. Only the eight-step baseline used a separate run.

| Steps | PSNR (dB) | SSIM |
|---:|---:|---:|
| 8 | 20.09 | 0.758 |
| 100 | 22.84 | 0.868 |
| 200 | 23.56 | 0.900 |
| 300 | 23.60 | 0.906 |
| 400 | 23.87 | 0.910 |
| 500 | 24.03 | 0.913 |

The 500-step run took 53.29 seconds of training and reached 164.41 MiB sampled peak PSS. All 4,096 exported splats passed the finite-value checks. The dark grid visible at eight steps largely disappeared. The 96 × 72 validation images still show soft edges. These results cover a small synthetic scene on SwiftShader.

### Higher-resolution Brush trial

The current ZIP uses 288 × 216 views with a 16,384-splat limit. The previous ZIP used 96 × 72 and 4,096. Both trials ran 500 updates with the same camera poses, split, random seed and byte-identical initial seed cloud. The new ZIP SHA-256 is `bf1b669b059990f0439b9df0264e7f033b887dcc29766b5e71a66300f04c43f6`.

The new run exported 4,145 finite splats, only 49 above the previous cap. Brush reported 27.27 dB PSNR and 0.955 SSIM at the new resolution. Training took 160.94 seconds compared with 53.29 seconds previously. Desktop tests ran concurrently for part of the trial, so timing is approximate.

To compare the same rays, sample each new render at (3x + 1, 3y + 1) for every original pixel (x, y). The reference RGB values matched exactly. PSNR from pooled 8-bit RGB errors across views 3, 8 and 13 increased from 23.98 to 27.33 dB. Every view improved. This comparison measures both changes together and cannot isolate the effect of the higher cap.

### 2,000-step Brush trial

The emulator trial now defaults to 2,000 updates with a 30-minute monitor timeout. The previous 500-step archive and the longer trial had identical images, seeds and transforms. Only the step count in `args.txt` changed. The new ZIP SHA-256 is `a3a39b2ab0bb78abc3ae446d3e276ad30f15912c2f71caf607553a5ab5b46c13`.

| Run and evaluation | Brush PSNR (dB) | Brush SSIM |
|---|---:|---:|
| Previous 500-step run | 27.27 | 0.955 |
| Longer run at 500 | 28.22 | 0.961 |
| At 1,000 | 31.74 | 0.980 |
| At 1,600 | 33.63 | 0.986 |
| At 1,900 | 31.52 | 0.986 |
| Final at 2,000 | 28.04 | 0.971 |

The highest mean PSNR occurred at step 1,600. Mean SSIM peaked at 1,900. The monitor retrieved all 60 evaluation images and verified 10,768 splats in the final PLY. This run predates automatic selection, so intermediate evaluations saved renders only. Brush reported 675.95 seconds of training and peak sampled PSS was 165.88 MiB.

View 13 lost much of the gold sphere at 1,700 and recovered by 2,000. The final center view (8) darkened substantially. Comparing the final PNGs to the original RGB references, per-view PSNR versus the previous run changed from 28.12 to 33.03 dB for view 3, 27.59 to 19.36 dB for view 8 and 26.10 to 31.73 dB for view 13. Brush averages per-view scores. Pooling squared errors across all pixels before converting to decibels gave 27.18 dB previously and 23.71 dB at 2,000. Longer training produced mixed results on this scene.

### Automatic checkpoint selection

Run `brush-20261223-152845` used the same F1 ZIP on the Android 15 emulator. Brush evaluated three held-out views at each of 20 checkpoints and selected the highest mean PSNR. These views guide model selection, so their scores are validation results. Generalization to other scenes remains untested.

| Model | Step | Splats | Mean PSNR (dB) | Mean SSIM |
| --- | ---: | ---: | ---: | ---: |
| Selected (`best.ply`) | 1700 | 9898 | 33.91 | 0.9870 |
| Final (`export_2000.ply`) | 2000 | 11043 | 31.35 | 0.9850 |

The monitor independently ranked the scores, matched the selected file to its numbered checkpoint by SHA-256 and verified both PLY exports. Brush reported 463.56 seconds of training. Peak sampled PSS was 172.18 MiB. The benchmark row records the selected model's metrics and the full training budget.

### Android splat viewer

On the API 35 SwiftShader emulator, SplatLab opened the selected `best.ply` from run `brush-20261223-152845` through Downloads. Its independent OpenGL ES 3 renderer loaded 9,898 Gaussians. Dragging changed the view, zooming to 125% enlarged it, and resetting reproduced the original viewport pixel for pixel. Screen rotation and backgrounding preserved the orbit. A point-cloud PLY displayed an error and the viewer reopened the Gaussian file successfully.

The three spheres are clear from the front. Elevated views reveal streaks near the tops of the spheres. This visual check does not establish accuracy on unseen views. The emulator test suite covers pinch, reset and zoom out. Desktop tests cover field order, rotation, color, opacity, truncation, invalid attributes and count limits.

### Training at three elevations

Run `brush-20261223-154752` added 24 simulated images at ±30° to the original 12 level training images. The original 15 RGB files, validation transforms, seed cloud and training settings matched the previous ZIP byte for byte. The Android 15 emulator completed 2,000 steps in 505.24 seconds of training with peak sampled PSS of 181.03 MiB. Brush chose step 1,700 (32.17 dB, SSIM 0.9828) over step 2,000 (30.81 dB, SSIM 0.9817) on the three level validation views.

The raw selected export contained four large dark splats outside the synthetic scene. They distorted viewer framing and obscured some views. The [F1 monitor](../tools/brush/README.md) now saves a separate foreground copy bounded to a 1 m radius around the orbit center. This leaves 9,887 of 9,891 splats in the new model and all 9,898 in the earlier one. The Android viewer opened both files and the foreground copy restored normal orbit framing.

The desktop coverage check compared the selected models at azimuths −35°, 0° and +35°. Scores are mean per-view PSNR in dB. The three level controls informed checkpoint selection and are excluded from the unseen average.

| Elevation | Previous foreground | New foreground |
| --- | ---: | ---: |
| −40° | 25.43 | 30.63 |
| −20° | 29.93 | 32.65 |
| 0° controls | 33.90 | 32.80 |
| +20° | 28.39 | 32.51 |
| +40° | 23.94 | 30.96 |
| 12 unseen cameras | 26.92 | 31.69 |

Before filtering, the new model averaged 25.71 dB on the unseen cameras. With the same bounds applied to both exports, all 12 angled views improved and the mean level score decreased by 1.10 dB. The bounds were introduced after inspecting the raw result. This comparison covers one run per setup on a known synthetic scene.

### Full 360° training orbit

The [Brush trial](../tools/brush/README.md) now uses 114 synthetic training views across three complete rings and six validation cameras. Run `brush-20261223-160248` on the Android 15 emulator used the same scene, 288 × 216 images, 16,384-splat limit and 2,000-step budget as the previous three front arcs. Fusing training depth from every direction increased initialization from 2,685 to 6,214 points. Two independent ZIP builds had the same SHA-256 recorded in the benchmark CSV.

Step 2,000 won with 34.41 dB mean validation PSNR and 0.9863 SSIM. Training took 676.90 seconds and sampled PSS peaked at 212.19 MiB. All 20 evaluations produced six images each. The selected, final and foreground PLY files were byte-identical with 16,384 splats. The Android viewer opened the model and a full rotation showed both sides, the rear and the return to the front.

The same desktop renderer compared foreground exports from the previous and current runs. The 57 unseen cameras exclude all training and checkpoint selection poses. The front group covers −35°, 0° and +35° azimuth at ±20° and ±40° elevation. Side and rear groups include level views as well. Rear azimuths are 150°, 180° and 210°. Side azimuths are 60°, 90°, 120°, 240°, 270° and 300°.

| Unseen views | Front arcs (dB) | Full orbit (dB) |
| --- | ---: | ---: |
| Front (12) | 31.69 | 33.74 |
| Sides (30) | 25.06 | 34.93 |
| Rear (15) | 21.29 | 36.03 |
| All (57) | 25.46 | 34.97 |

PSNR improved on all 57 cameras. The level rear view at 180° went from 20.23 to 38.30 dB. The comparison measures the combined effect of broader imagery, expanded seed coverage and additional validation views on one synthetic scene. Physical capture remains untested.

### Miniature desk

[Reproduce the desk trial](../tools/brush/README.md#desk-scene) with the full 360° rig. The desk adds textured wood, stacked books, a lamp, projecting handles and four narrow legs. Two independent builds produced the same ZIP digest. Training used 114 images, 5,459 depth seeds and six validation cameras. The scene uses perfect synthetic poses, depth and a black background.

Run `brush-20261223-161942` on the Android 15 emulator took 585.03 seconds of training and reached 197.74 MiB sampled peak PSS. Brush selected step 1,400 with 30.41 dB validation PSNR and 0.9537 SSIM. By step 1,700 the lamp and legs darkened substantially in view 13. Step 2,000 scored 24.92 dB and 0.9104 SSIM. The monitor retrieved 120 validation images and verified that the viewing copy retained all 16,368 selected splats.

The desktop renderer compared two checkpoints from this run. The same 57 cameras were excluded from training, seeding and checkpoint selection. All 57 improved over the early checkpoint.

| Unseen views | Step 100 PSNR (dB) | Step 1,400 PSNR (dB) |
| --- | ---: | ---: |
| Front (12) | 24.39 | 30.49 |
| Sides (30) | 25.30 | 31.76 |
| Rear (15) | 25.58 | 31.70 |
| All (57) | 25.18 | 31.48 |

The Android viewer displayed the selected export from the front, above and behind. Drawer handles, the lamp stem and the books remained distinct. Fine page texture and grain softened. The result covers a single bounded synthetic scene. It does not measure phone performance or real scan quality.

### In-app reconstruction

The [Android debug trainer](../README.md#reconstruct-inside-splatlab) ran in the SplatLab process on the API 35 x86_64 emulator. It read saved scan files, prepared per-frame intrinsics, metric camera transforms and depth seeds, evaluated checkpoints and opened the selected result in the built-in viewer. Neither test used an external trainer app, ZIP input or imported PLY. See local artifacts in `runs/in-app-20261223-1637`.

| Input | Train / validation frames | Steps | Selected splats | Validation PSNR | SSIM | Native call through publication |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| On-device synthetic orbit | 12 / 3 | 200 | 3,318 | 24.49 dB | 0.9170 | 49.7 s |
| Saved ARCore recording with simulated depth | 6 / 2 | 200 | 2,086 | 29.86 dB | 0.9758 | 30.7 s |

Both runs selected step 200. The second input was an earlier eight-frame emulator recording restored to the API 35 library for this test. Simulated depth masks out the virtual room. The two datasets have different viewpoints and do not support a direct quality comparison. At this short budget the spheres show visible grain, especially at the edges.

Rotating during training preserved progress. Cancelling a 2,000-step rerun left the previous preview intact. After restarting the app, the demo result reopened and its exported PLY matched the stored copy by SHA-256. The 2,000-step in-app run was intentionally cancelled, so only 200-step runs were verified to completion. The Android instrumentation suite includes a saved-scan training and viewer test for builds with the trainer.

The capture emulator runs API 30. Training currently requires the separate API 35 emulator. A live camera-to-model session on one physical device, real sensor depth and sustained mobile GPU memory, battery and thermal behavior remain unverified.

## Physical device questions

1. **Can this phone produce consistent geometry?** Complete SL-05 through SL-09 with a measured object and closed path. Inspect scale, alignment and gaps before adding a learned model.
2. **Can the GPU train a small scene sustainably?** Run SL-10 through SL-13 against precomputed poses. If this fails, inspect allocation and shader failures before spending time on pose refinement.
3. **Which stage limits quality or time?** Replay the same recorded inputs with alternate pose sources. Compare held-out views, drift and stage timings.

## Scene kit

| ID | Setup | What to check |
|---|---|---|
| F0 | Deterministic synthetic scene from SL-04 | Axes, camera centers, units, invalid depth and non-square intrinsics. No device needed. |
| O1 | Matte, textured object roughly 30–50 cm wide, scale marker beside it, diffuse light, two orbits at different heights | Object completeness, silhouette, geometry, exposure, close focus and orbit guidance. |
| O2 | Shiny or thin object with a patterned background | Floaters, incorrect depth, disocclusion and selection at boundaries. Report failures openly. |
| R1 | Furnished room, measured doorway and diagonal, return to the start | Drift, wall duplication, known-distance error and memory growth. |
| R2 | Blank wall, corner and floor with a few textured objects | Depth confidence, false completeness and holes. Compare raw samples with inferred surfaces. |
| E1 | Static outdoor subject in stable light | Exposure changes, long-range depth loss and tracking robustness. Avoid people and private details. |

Record the object measurements and measurement method before scanning. For reference comparisons use the same scene, lighting, path, capture duration and framing. Record device model, app version and mode. Compare camera-only runs first. Report LiDAR-assisted results in a separate group. Keep different device captures distinct from replay tests on identical images.

## Reproducible device run procedure

1. Pin app commit, native engine commit, build type, OS, ARCore version, GPU driver, camera config, dataset hash and seed. Use release builds for timing. Log ambient conditions, charging state, battery and free storage. Use the same display brightness and power mode.
2. Install required services before the offline test. Disable networking and verify capture, processing, editing, export and reopen. A working development machine may collect logs over USB. Record charging behavior since USB changes thermal conditions.
3. Capture a cold baseline. Run three consecutive trials without artificial cooling to expose sustained behavior. Report individual values, median and worst case. Repeat after cooldown for comparison. Document every failure and avoid pooling different settings.
4. Timestamp capture stop, frame preparation, pose solve, training, first interactive splat, meshing, texture baking, validation and export. Use a monotonic clock. For overlapping stages report wall time separately from the sum of stage durations. Mark missing values blank.
5. Record app process proportional set size (PSS), native and GPU allocation estimates, frame times, peak thermal state, battery percentage-point loss and any driver errors. PSS can miss device allocations. Use [Android thermal monitoring](https://developer.android.com/games/optimize/adpf/thermal) during each run. Pause at severe heat and record the interruption.
6. Reopen outputs after force-stopping the app. Check an external reader for each artifact. Keep redacted logs, hashes and side-by-side views under the run ID. Store private scenes outside source control.

Use [benchmark-runs.csv](benchmark-runs.csv) for one row per attempt, including failures. Set `environment` to `desktop`, `emulator` or `device`. Leave inapplicable fields empty and omit personal device names and serial numbers. Use UTC ISO 8601 dates, seconds for timing, MiB for memory, pixels for reprojection error and millimeters for distance. Store an identifier or relative path to a separate settings file in `config_ref`. `ready_s` measures capture stop to first interactive target output, or trial start to output for a replay. Use `run_type` to distinguish `capture`, `replay`, `trainer-only` and `reference`. Set `result` to `pass`, `fail`, `interrupted` or `unsupported`.

## First training experiment

- Start from about 48 posed views of O1 at a maximum long edge of 800 pixels. Keep every eighth view for evaluation and exclude it from optimization. Use the same training views and initial point set across engines where possible.
- Begin with a small cap such as 50,000 Gaussians and 500 updates if supported. Check for finite loss, successful export and a legible scene. Run one short smoke test before repeated timings.
- Increase one variable at a time, for example to 100,000 Gaussians or 1,500 updates. Record engine-specific settings including densification, color basis, seed and resolution. A failed Vulkan allocation is a result. Preserve the device limit and requested byte count.
- For the integrated trial compare direct ARCore poses, a subset with local refinement and a full solve. Use identical input images, holdouts, training budget and renderer. Record whether holdout poses used independent localization. Do not compare image metrics across inconsistent color spaces or crops.

## Proposed acceptance checks

| Test | Initial target | Failure response |
|---|---|---|
| F0 geometry | Reproject synthetic points within 0.1 px and recover expected metric coordinates within 1 mm | Fix frame, axis, crop and pixel-center transforms first. |
| O1 and R1 scale | Starting target of ≤5% median absolute relative error across at least five measured distances per scene. Report maximum error and missing picks. | Inspect calibration, alignment, subject motion and drift. Restrict measurement claims until validated. |
| Preview | Aim for a 30 fps preview with 95th percentile frame time ≤50 ms on O1, no unbounded queue growth | Reduce preview updates or point count and measure again. |
| O1 local training | Three successive completed offline runs, independent PLY reload, no crash, invalid parameters or severe heat. Five minutes to an interactive splat is an exploratory target. | Separate pose-solving cost from training. Reduce workload and report quality tradeoffs. |
| Visual fidelity | Compare fixed held-out views, structural similarity (SSIM), PSNR, holes, seams, floaters and thin features | Establish a baseline before choosing cutoffs. Compare surface quality separately from appearance. |
| Export | Every sample opens with correct scale, orientation, colors, material paths and camera order | Keep broken exporters experimental. Save the minimal failing fixture. |
| Recovery | Permission denied, tracking lost, storage full, process killed, canceled export and interrupted training preserve the last valid revision | Test atomic recovery and retry. Never present incomplete output as ready. |
| Sharing | No upload during local flows. Only selected data appears in a share. A revoked URL stops working for new requests. | Disable publishing until the failure is resolved. |

Calculate distance error as `100 × abs(measured − reference) / reference` for nonzero references. Report the sample count and signed bias too. A visually appealing reconstruction can still have incorrect scale.

## Decision record for each comparison

Record the build, dataset, hypothesis, method, result, competing explanation, next change and run IDs. Promote a feature to **compared** only with an equivalent reference test. If the device or reference scene is unavailable, mark the comparison **unverified**. Keep the product matrix current as decisions change.

## Object reconstruction regression checks

The desktop tests exercise clipped and blurred views, enclosed foreground details, multiple boxes, low contrast and a 480 × 270 input. To run the optional local check, set the SPLATLAB_TEST_SCAN environment variable to a trusted unpacked dataset folder containing manifest.json and capture, then run desktopTest with --rerun-tasks. LocalScanTest writes the two PLY files to build/local-scan. The Android instrumentation equivalent reads an optional object-fixture folder inside the debug app's private cache.

For an independent comparison, render both PLYs with identical camera poses and compare projected alpha against hand-marked foreground on the same recorded pixels. Exclude pixels missing from the original crop. The trainer's cleanup and box errors use different target masks and cannot be compared directly. Keep private datasets and generated reports outside version control.
