# Brush emulator trial

This is a standalone build of [Brush at f0c682c](https://github.com/ArthurBrussee/brush/tree/f0c682ccd370c4d1b7fa6ef60c02531587de82d2) for Windows development. The example uses its own Android package `com.splats.app`. The separate SplatLab debug integration uses the same pinned source and can run without this example app.

## Run

Use PowerShell 7 from the SplatLab root with `SPLATLAB_SCAN` and `SPLATLAB_BRUSH_SCENE` unset. Close any running SplatLab_API35 instance first. The camera emulator uses API 30 with Vulkan disabled.

```powershell
.\desktop.bat train
.\tools\brush\trial.ps1 boot
# Wait for the Android home screen.
.\tools\brush\trial.ps1 probe
.\tools\brush\trial.ps1 build
$trial = Get-ChildItem runs/train-*/brush-f1.zip | Sort-Object LastWriteTime -Descending | Select-Object -First 1
.\tools\brush\trial.ps1 run -Zip $trial.FullName
.\tools\brush\trial.ps1 monitor -Seconds 1800
```

The desktop launcher produces a ZIP only when the input digest matches F1. The desktop baseline keeps its 15 original 96 × 72 frames and 2,685 seeds. For Brush, the launcher renders fresh 288 × 216 RGB images and writes separate Nerfstudio transforms for training and validation. The RGB files also appear in `brush-rgb/` beside the ZIP.

- **Training** uses 38 views per ring at −30°, 0° and +30° elevation, for 114 views total. The camera stays 1.6 m from the orbit center. Each ring retains the 12 original front directions spanning −49° to +49° and adds 26 directions from 55° through 305° at 10° intervals. There is no duplicate endpoint.
- **Initialization** fuses simulated depth at 96 × 72 from the 114 training poses into 25 mm cells. The resulting 6,214 points are saved as `brush-seeds.ply` and packaged as `seeds.ply` in the ZIP.
- **Validation** uses the original level views (IDs 3, 8 and 13) plus views at azimuth/elevation pairs 80°/+15°, 170°/−15° and 260°/+15° (IDs 124–126). These six views supply neither training pixels nor depth seeds.

Select **File** in Brush, then **Downloads** and **brush-f1.zip**. Verify **2,000 steps** (or your requested budget) and a **16,384 splat cap** (shown as **16k**) before starting. Cancel if defaults appear. The trial requests degree 0, no LOD levels, a 32 MiB scene batch cache and seed 42. The cache and splat caps do not bound total process memory.

Set `$env:SPLATLAB_BRUSH_STEPS = '8'` before `.\desktop.bat train` for a short test with the new images and cap. Choose a whole number from 1 to 2,000. Run `Remove-Item Env:SPLATLAB_BRUSH_STEPS` to restore the 2,000-step default. Generate and load a fresh ZIP for each budget. The APK can stay the same.

Start monitoring before training. The monitor saves training events in `training.log`, the latest Android log buffer in `brush.log`, sampled PSS and simulated battery levels under `runs`. The default timeout is 30 minutes. Wait for the monitor to finish before starting another run. The emulator reuses the output directory. Each monitored run has a separate local folder.

## Desk scene

The desk uses the same camera calibration, 114 training views, six validation views, and training budget as the spheres. Rays intersect the wooden desk, handles, lamp and books to generate RGB and registered depth. A fixed directional light casts shadows. Training starts with 5,459 fused points. Only the original F1 camera rig is reused. The default sphere scene remains available with the scene variable unset.

After the emulator and Brush build are ready, run these commands from the project root.

```powershell
$env:SPLATLAB_BRUSH_SCENE = 'desk'
try { .\desktop.bat train } finally { Remove-Item Env:SPLATLAB_BRUSH_SCENE }
$trial = Get-ChildItem runs/train-*/brush-desk.zip | Sort-Object LastWriteTime -Descending | Select-Object -First 1
.\tools\brush\trial.ps1 run -Scene desk -Zip $trial.FullName
# In Brush, choose File → Downloads → brush-desk.zip.
.\tools\brush\trial.ps1 monitor -Scene desk -Seconds 1800
# Press Start in Brush once the monitor prints the run folder.
```

Use `-Scene desk` for both commands. The monitor records `scene.txt` with the exported PLY so the coverage check automatically renders the right reference. Keep this file when copying the model for offline evaluation. If it is missing, set `SPLATLAB_BRUSH_SCENE` to `desk` for that evaluation.

## Automatic checkpoint selection

Brush evaluates six held-out views every 100 steps and at the final step. Each time mean PSNR improves, Android writes `checkpoint_<step>.ply`. Equal scores keep the earlier step. Both PSNR and SSIM must be finite. SSIM is reported alongside PSNR and does not affect the ranking. Training continues to the full budget.

At completion the viewer switches to the winning model and shows its step. The monitor retrieves these files under `runs/brush-<timestamp>/`.

- `best.ply` contains the original selected splats.
- `foreground.ply` is the local viewing copy. The monitor keeps splat centers within 1 m of the synthetic orbit target (0, 0, −1.6 m). This bounds both synthetic scenes and excludes distant background splats that can disrupt orbit framing. Use this filter only with these fixtures.
- `selection.json` records the winning step, budget, scores, splat count and source checkpoint.
- `export_2000.ply` contains the final model. Shorter runs use their actual final step in the filename. Neither PLY includes optimizer state for resuming training.
- `eval_<step>/capture/rgb/` contains the six validation images. Expect 20 sets at 2,000 steps.

The monitor recomputes the winner from the evaluation log, checks the SHA-256 of `best.ply` against the numbered checkpoint on Android and validates both PLY files. Missing evaluations or no valid scores fail verification. Run `.\tools\brush\test-selection.ps1` to test the ranking checks without an emulator.

The probe runs a 256-thread compute shader with shared memory, a barrier and a storage buffer. It checks every result and saves Vulkan capabilities to `build/brush/vk.json`. Training also requires the full Burn and CubeCL shader pipeline.

## Compare camera coverage

Evaluate each synthetic PLY from the project root using the same offline desktop renderer. Set the path to the model you want to measure.

```powershell
$best = Get-ChildItem runs/brush-*/foreground.ply | Sort-Object LastWriteTime -Descending | Select-Object -First 1
$env:SPLATLAB_EVALUATE_PLY = $best.FullName
try { .\desktop.bat run } finally { Remove-Item Env:SPLATLAB_EVALUATE_PLY }
```

To measure unfiltered exports, use `best.ply` instead. For older monitored F1 runs, run `.\tools\brush\foreground.ps1 -Folder <run-folder>` on a verified Brush export to apply the same bound.

Each `runs/coverage-*/` folder contains RGB renders, synthetic reference images and `scores.csv`. The evaluation renders five elevations (0°, ±20° and ±40°) at 12 azimuths (−35°, 0°, +35° and 60° through 300° in 30° increments). The three original level validation cameras are controls. The other 57 cameras are excluded from training, seed generation and checkpoint selection. Their mean per-view PSNR measures performance around the orbit. Use this same CPU renderer and black background for both models. Brush reports a separate score using its own renderer and the six validation cameras.

## Native SplatLab build

Run `.\tools\brush\trial.ps1 native` to build just the optional shared library. The [bridge patch](bridge.patch) switches the final Rust crate to the [JNI entry point](splatlab.rs) when compiled with the `splatlab` configuration. The ordinary standalone build retains the original UI. The library uses the same SwiftShader compatibility and checkpoint patches. The native command places a stripped x86_64 library under `build/brush/jniLibs`, which Gradle includes in the debug APK. Rebuild it after changing the Rust bridge or clearing the root build directory. Use `.\android.bat trainer` to build and launch in one command.

The integration uses a private, per-scan job directory. Captured GL poses and per-image calibration are written to Nerfstudio transforms with the photo IDs retained. Starting with the third frame, every fifth view is withheld from both training and initialization. Distinct training depth timestamps feed 25 mm seed cells. The trainer evaluates every 100 steps and at completion. SplatLab verifies the selected PLY and metadata before publishing them together. The working directory is disposable. A new successful run replaces the previous saved model. Keep this experimental build local pending distribution review.

## Build prerequisites

Use the local JDK 21, the Android SDK with platform 34 and build tools 34.0.0, NDK r25c at `.tools/android-ndk-r25c`, and the Android debug keystore generated by the SplatLab debug build under `.tools/android-user`. Use the x86_64 SplatLab_API35 AVD created by `.\android.bat emulator`. The trial targets emulator-5564 by default.

Install Git and the Rust GNU host toolchain with the x86_64-linux-android target. The tested Rust version is 1.100.1. Set CARGO_HOME to the workspace's `.tools/cargo` and RUSTUP_HOME to `.tools/rustup` during installation. The build uses a separate package cache at `.tools/trialcargo`.

The build checks out the pinned source under `.tools/brush` and applies [the Android patch](android.patch) and [automatic selection](checkpoint.patch). The Android patch adapts the file picker to JNI 0.22, matches GameActivity 4.4.0, shares the Burn device with the viewer and adds Android diagnostics. It replaces subgroup scans with shared-memory and serial operations for SwiftShader. Keep that fallback isolated from physical GPU trials. It uses Cargo's locked dependency versions, the NDK Clang linker and a small adapter for GNU dlltool flags on Windows. The native release uses optimization level 2 with LTO disabled. Gradle assembles the release shell and the script signs the APK with the local debug key for emulator testing. Keep the APK local pending a license review.

The first build needs network access and substantial disk space. Generated datasets, binaries, logs and third-party checkouts stay outside version control. The emulator uses software rendering. Battery, performance and thermal conclusions require a physical device.
