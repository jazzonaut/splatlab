# SplatLab

SplatLab is an offline Android scanner in development. Replay the same synthetic scene on Windows and Android. Desktop development requires no phone, Android SDK or camera.

## Run the desktop app

From PowerShell in the project root, run `.\desktop.bat`. The launcher uses the workspace-local Microsoft OpenJDK 21.0.13.1 installation when present. On a fresh checkout, install JDK 21 and set `JAVA_HOME` or put Java on PATH. The Gradle wrapper downloads dependencies on the first build. The project uses Gradle 8.14.3, Kotlin 2.2.21 and Compose Multiplatform 1.9.3.

The window opens on the completed F0 scan. Drag to orbit. Press **Play** to replay from the beginning, **Pause** to inspect a frame or **Rewind** to clear the cloud. Use **Step** or the slider to inspect individual frames. **Full speed** processes the remaining frames without waiting. **Export PLY** saves the visible scan in its original coordinates with a provenance file under `runs/<timestamp>/`.

F0 shows a stepped block from two cameras. Narrow gaps in the base are intentional missing depth. Frame 5 repeats a depth sample and frame 6 has no depth. Neither should add points. The completed cloud spans 1.2 m along X.

## Test and export without a window

```powershell
.\desktop.bat desktopTest
$env:SPLATLAB_BATCH = '1'
.\desktop.bat
Remove-Item Env:SPLATLAB_BATCH
```

Tests cover projection, known geometry, duplicate and missing depth, rewind, deterministic binary export, malformed input and offscreen rendering. Inspect `build/preview.png` after a test run. With a configured JDK, the equivalent Gradle commands are `.\gradlew.bat desktopTest` and `.\gradlew.bat run`.

## Replay another scan

By default the launcher regenerates `build/fixtures/F0`. Keep your own data elsewhere. To load a compatible local directory, set `$env:SPLATLAB_SCAN = (Resolve-Path .\captures\example).Path` before launch. Clear it with `Remove-Item Env:SPLATLAB_SCAN` to return to F0.

Use the generated files as a working example of the [scan contract](docs/04-data.md). This prototype accepts one tracking segment, rectified RGB and registered depth at identical resolution. Camera entries use the domain `rectified-registered`. The viewer assumes a small scene centered near the origin. Reading and processing run synchronously, so use small fixtures. GPU training is a future milestone.

## Train a desktop baseline

Run `.\desktop.bat train` in PowerShell with `SPLATLAB_SCAN` unset. This generates the 15-view F1 sphere orbit under `build/fixtures/F1`, fits Gaussian colors on the CPU and prints the output folder. No camera or emulator is required.

To try a saved emulator scan, record 4–32 frames with **Simulate depth** enabled, keep the spheres in view and extract the dataset ZIP. Point the launcher at the folder containing `manifest.json`.

```powershell
$env:SPLATLAB_SCAN = (Resolve-Path .\captures\example).Path
.\desktop.bat train
Remove-Item Env:SPLATLAB_SCAN
```

Open `runs/train-<timestamp>/` and compare the **initial**, **trained** and **target** PNGs for each held-out view. The folder also contains the training seed cloud, `splats.ply` and `provenance.json` with the input hash, frame split, settings and scores. The trainer fits color only, with fixed positions, opacity and size. It accepts simulated sphere scans and masks out the room. See [training results](docs/06-validation.md#desktop-training-baseline) for limitations.

## Guided capture

Tap **Start scanning** and follow the instruction below the camera. Photos are taken automatically. The first four marks show the minimum photo count to build a model. Keep moving to cover the sides you want. The direction indicators show where you aimed the camera and cannot guarantee a complete model. Tap **Pause** to inspect the preview, **Resume** to continue or **Save scan** to keep your photos. Open the saved scan in the library and tap **Build 3D model**. Find camera diagnostics in **Options → Scan details** and exports under **Scan tools and exports**.

Tap **Choose scan mode**. The mode stays with the saved scan and appears when you reopen it. Each mode normally waits 0.4 seconds between photos. It can take an intermediate photo after 0.2 seconds to preserve overlap. The limit is 32 photos, or 128 in Room mode. Save at any time after the first frame. Reconstruction needs at least four overlapping tracked views.

**Follow the arrow after the first photo.** Move the phone sideways while keeping the subject in view. You can start in either direction. Follow the curve around objects, slide across a surface in rows, or walk along a wall in Room mode. Amber cues help you return to the last saved view. An aim cue means turn or tilt the phone. Check that the path is clear before stepping.

**Zoom the camera view.** Pinch the live feed from 1× to 3× or tap the zoom number to cycle through 1×, 1.5×, 2× and 3×. Zoom magnifies the preview and overlays. Reconstruction still uses the entire original photo.

**Keep most of the last photo in view.** The app checks each candidate against the last saved photo before storing a new full-resolution JPEG. Room recovery can also reconnect through one of the four preceding photos. It requires at least 65% estimated shared area in both directions and matching detail across multiple regions. It uses camera poses, available depth and brightness-normalized image patches. Without depth, it estimates distance from the matches. This is a geometric estimate, not a reconstruction guarantee. **Options → Scan details** shows the last estimate and match count. If the app asks you to move back, retrace your last step and slow down. Skipped views do not advance coverage or use a photo slot. If **No new photos** appears, follow the prompt and watch for the count to increase. New scan archives include aggregate capture checks in `manifest.json` to help diagnose stalls.

| Mode | Movement | Live guide |
| --- | --- | --- |
| Surface | Keep the phone parallel to a wall, tabletop or artwork. Sweep in overlapping rows. | Distance across the starting plane. Move at least 3 cm across the current camera plane between shots. |
| Partial object | Walk a short arc with the subject centered. Stop when you have the side you need. | Largest angle between captured viewing directions. Move at least 6 cm or move 3 cm and change direction by 5°. |
| Full object | Start facing the side, circle the subject and keep it centered. Move higher or lower for tilted views. | Each ring segment represents a 15° range of camera headings. The first shot sets the start. Walk in either direction. |
| Room | Walk the perimeter, looking at nearby surfaces and corners. | Top-down coverage map, 12 heading marks, upper and lower view counts and return guidance. |
| Free | Explore with overlapping views. | Original movement thresholds and coverage feedback. |

**Yellow stripes** in Full object and Partial object mark visible patches that need another angle. Move sideways while keeping the object in view. Tap the object before starting for a tighter selection. Otherwise the app estimates the foreground around the center. Hide the overlay in **Options → Hide stripes**. It needs usable depth and stays out of saved photos. A clear view does not guarantee a complete scan. Check hidden sides and the top too.

Full object reserves a photo for each main direction and shares eight extra slots between intermediate views and tilted photos (at least 12° change, one per 45° sector). Move at least 3 cm between shots and point within 75° of horizontal. The ring measures camera headings. It cannot verify that the subject stayed centered or that all surfaces were captured. Open **Options** and choose **Show coverage dots** to check for gaps. There is no ring requirement for saving.

## Scan a room

Choose **Room**, start facing a textured wall and tap **Start scanning**. Walk a clear path with overlapping views. The usual spacing is 18 cm or a 14° turn. The app can take closer views when overlap starts to fall. Start with a level pass. Fill the missing heading marks, then tilt up toward corners and down toward the floor. Return to the start facing the same way. Keep one room per scan for best results.

If **Matching last photo** appears, use the **Last photo** inset to line up the same wall or furniture. The app keeps checking even when you are back at the original position. **View matched** means you can move 5–10 cm sideways while keeping most of that view on screen. The inset disappears on a match. If the last view is difficult to line up, revisit a recent view. The camera shows overlap and matching details, and reports a large tracking position change separately. When automatic depth estimates disagree about what is visible, Room mode can check the images independently. Both views still need at least 65% estimated overlap and the retry requires stronger matches across more parts of the picture. **Options → Scan details** reports successful retries.

The map projects observed depth near camera height onto a 10 cm grid. The white dot marks the start, the arrow marks the camera, and the blue line traces recorded positions. Hollow yellow dots become solid green after observing a cell from positions at least 25 cm apart. The ring shows recorded headings. Empty areas may lack observations. Pause to enlarge the map or switch to **3D preview**. Use these estimates for capture guidance only.

Save, reopen the scan and tap **Build 3D model**. The first reconstruction stage can use up to 65,536 splats in a real room. It checks depth against three recent training frames and estimates per-channel brightness corrections from overlapping surfaces. It fuses depth across the walk, reserving validation frames and sampling up to 40 views for color fitting. When several return views agree, it can distribute a small translation correction along the path. Large tracking errors and rotation drift can still cause doubled walls. **View 3D model** opens inside the room. Drag to look around and slide between recorded viewpoints. Toggle **Inside room** to orbit outside.

**Photo textures** is on by default inside saved rooms with calibrated JPEGs and surface depth. Reopen an existing model from its scan to use it without rebuilding. The viewer projects photos onto the measured surfaces, using up to three nearby cameras at a time. Slide to move between them and release to settle on a captured view. Drag to look around. The splats fill uncovered areas. Expect seams or distortion near thin objects and changes in exposure when switching cameras. Turn off **Photo textures** to see the underlying splats. Opening a standalone PLY gives you the splats alone.

**Scan tools and exports → Export dense splat PLY** creates a separate file for desktop Gaussian viewers. It samples up to 16 different viewpoints and writes four small splats per retained depth sample, using higher-resolution color where available. This can improve fine detail but cannot correct depth errors, and overlapping objects may appear doubled. This export supports room depth grids up to 76,800 samples. Allow up to 276 MB. Files above 131,072 splats exceed the mobile viewer limit. The regular trained PLY stays available separately.

**Export textured mesh ZIP** uses connected depth patches and includes the camera images used as textures. Extract the archive and open room.obj alongside room.mtl and the texture files. New room depth captures save full camera JPEGs including background outside the depth map. The mesh maps the grid into these images using the recorded ARCore crop. Older scans use registered PNGs. Thin features, glass and sparse depth can leave holes or overlap. RGB-only scans and tracking landmarks alone cannot supply this mesh. The export streams directly to the chosen destination. Library deletion keeps separately exported copies.

With emulator depth simulation on, Room mode uses a synthetic furnished 5 × 6 m room. The other modes keep their simulated spheres.

## Live scan coverage

In any scan mode, tap **Start scanning**. To see coverage, open **Options → Show coverage dots**. Recording and export are unchanged.

- **Amber** marks a sampled surface seen from one angle. Move sideways while keeping it in view.
- **Green** means another depth observation saw that area from a direction at least 5° away from its first usable view.
- **Red** marks only weak readings so far. Try more light and a slower pass. No dot means no sample is shown there.

The percentage is the fraction of sampled areas with multiple angles. It can drop as you reveal new areas. It does not measure object completeness. Stop when you have covered the part you want. A one-sided scan is fine. The overlay samples 4 cm scene cells or 8 mm object cells from 15 cm to 8 m, with at most 16,000 dots. Values below 64 out of 255 count as weak. Automatic depth has no confidence map and uses all valid estimates. Depth noise, sparse landmarks and tracking drift can affect the estimate. Dots hide when tracking pauses.

**Span** is the largest distance between recorded camera positions. Without live samples the guide instead tracks sideways travel relative to the starting camera direction. The 10 cm target is a starting suggestion for photo matching. Capture at least four overlapping views with visible detail and try **Build 3D model** after saving.

## Clean up a single object

Open a saved object scan, expand **Model options**, leave **Object cleanup on**, choose **High quality** and tap **Build 3D model** or **Build again**. This also works with earlier object-mode recordings, with or without a tap. For a different target, move the slider to a clear view and tap a colorful part of the subject in that photo before reconstructing. **Reset to auto** returns to the original hint. For a pale object, several subjects or a colorful background, turn cleanup off if parts disappear. Export the current PLY first if you want to keep it. A successful rerun replaces the local model and leaves the original frames intact.

Cleanup works best on a single colorful, compact subject against a neutral surface. The trainer finds connected regions with strong color contrast, matches their outlines across camera poses and rejects inconsistent views. It estimates the visible shell from intersecting silhouettes and projects color from the photos. It refines color and selects a checkpoint on reserved views. Look for **Shape from photo outlines** under the result. Small holes, handles and concave surfaces may fill in. Unseen areas and previously discarded photo detail cannot be recovered reliably.

If automatic fitting has too few consistent outlines, the trainer can fall back to depth cleanup or scene reconstruction. If an explicit target cannot be matched, it asks for another selection and keeps the previous model. Multiple boxes use the depth path. Camera dots show recorded depth coverage. The draft uses a coarser version of the photo fit when enough outlines match.

For a new scan, keep the whole subject inside the box. If the distance warning appears, step back toward 50 cm and use even lighting. Move slowly enough to avoid blur. With a selected box, the camera can skip views that have much less detail or coverage than the preceding views.

## Select objects before recording

Open **Guide** from the library or camera for instructions. Reading the guide pauses capture. Tap **Resume** to continue.

1. Choose **Partial object** or **Full object**. Use steady, diffuse light. Keep the subject still and include nearby texture for tracking.
2. Before recording, tap the center of the subject. For a cup, tap the printed front. Move sideways slowly and try again if depth is missing. **Use scene** dismisses a failed pick when no boxes exist.
3. Check the mint dot on the tapped surface. In RGB the bright area with a mint outline shows the selected depth samples. Tap again to reposition the last selection. Fit it with **−** and **+**, including the handle. **Box** shows the optional 3D boundary. Try **Less depth** to halve its depth for a front view. Choose **Add** before tapping another object (up to four). **Undo** removes the newest box. **Trimmed** means the app raised the lower edge above a detected horizontal plane.
4. Tap **Start scanning** to lock the selection with the first saved frame. Check **3D preview** and move around the object. Save, reopen the scan and tap **Build 3D model**.

Boxes stay fixed in 3D. They extend behind the tapped surface. With dense depth the app can drop disconnected surfaces separated by a depth jump. Touching surfaces and other geometry inside the box may remain. A tap needs depth and restricts the saved depth samples. New physical-camera object scans keep the full color image even outside the selection. The live camera still shows the whole scene for tracking. A missing or inaccurate depth reading can leave holes. Skip selection to capture the whole scene or use photo matching. **Surface** and **Free** always capture the scene.

Selected objects use an 8 mm coverage grid and a 4 mm replay grid. The live counter counts coverage dots. The initial mobile splat grid starts at 5 mm and expands as needed to stay under the 8,192 splat limit. These spacings do not guarantee sensor accuracy. Cropped frames set the optional `objectCrop` flag.

## Reconstruct inside SplatLab

**3D preview** starts automatically for object scans. Keep the subject centered and move through an arc. After at least five photos, matching outlines can produce a coarse **Draft** before final color fitting. Drag to orbit, pinch to zoom, or pause for a larger view. Tap **Hide preview** to close it. Until a photo fit is available, the inset can show rough depth or recent photo matches.

Tap **Gaps** to see the estimated shell. Green patches have support from training views at least 12° apart. Amber indicates a narrow range of angles. Gray marks uncertain or unseen patches. The percentage describes revisited patches among visible patches only. Hidden recesses may be missing from the estimate. The camera dots separately describe measured depth.

For **Partial object**, inspect the side you care about when prompted. For **Full object**, follow the white marker around the ring and fill empty sectors, then raise the camera and angle down. The prompts are estimates. Check the draft before saving. Save and tap **Build 3D model** for the full fit and export.

Phone builds from **0.3.0** include an offline CPU trainer. Use **Open reconstruction demo** for a camera-free test. For a real scan, tap **Choose scan mode** and select a mode on an ARCore device. Move slowly around the subject and save at least four tracked views with usable depth. Open the saved scan, optionally select **Quick**, **High quality** or **Maximum quality** in **Model options**, tap **Build 3D model** and keep the app open. Tap **View 3D model** to orbit or **Export splat PLY** to save the model. From **0.4.0**, existing RGB-only scans with four or more tracked frames also offer **Build 3D model**. The app attempts to estimate depth from overlapping photos and recorded camera poses. Keep the subject still, include textured detail and take small sideways steps. Rotating in place, glare, blur and plain surfaces can leave too few matches. The point counter measures live depth or sparse 3D tracking landmarks only. Reconstruction preserves the original files.

During a build, the progress bar stays above the scrolling preview. It shows an estimated overall percentage, completed work in the current stage and elapsed time. The estimate weights depth processing, fitting at each resolution and validation separately. The last 2% covers checking and saving the selected file. Device speed and scene complexity affect timing.

For a real room, **High quality** and **Maximum quality** also check fine texture on the winning model. Where the training photos consistently show different colors across one splat, the app can replace it with two smaller splats. It keeps this change only if image error decreases on photos set aside for validation. To apply this to an existing scan, open it and choose **Build again**. Each splat still carries one color. For the original camera images mapped onto triangles, use **Scan tools and exports → Export textured mesh ZIP**. This archive includes full photos.

| Model quality | Color refinement limit | Splat budget | Best use |
| --- | --- | --- | --- |
| Quick | 192 px for scenes, 480 px for cropped objects | 65,536 | Inspect a scan before investing more time. |
| High quality | 1,280 × 960 | 110,000 for real rooms, 90,000 otherwise | Default mobile reconstruction. |
| Maximum quality | 1,920 × 1,440 | 131,072 | Additional optimization passes on detailed scans. Keep the app open and allow more time and memory. |

High and Maximum start with Quick. When views overlap, they refine camera positions and orientations across a graph of neighboring and revisited views. Reliable patch matches provide exposure and color correction per camera. A separate stereo pass searches inverse depths from about 15 cm to 8 m without requiring existing depth. It checks up to four or five partners, refines coarse matches, and verifies depth by projecting them into another independently estimated map and back. Weakly textured surfaces and pure rotation may yield no new points.

Color fitting uses progressively larger registered images and renders in 64-row strips. Each pass adjusts position, orientation, axis scales, opacity and color, with splitting in high-error regions and pruning of unsupported additions. The app keeps the checkpoint with the lowest validation error, which may be the initial model. The resolution limits are ceilings. Smaller originals and legacy archives cannot supply missing detail. This is a CPU optimizer with degree-zero color. It does not model view-dependent reflections.

The initial non-room depth trainer fuses confidence-weighted depth from 0.15 to 8 m into up to 8,192 spherical Gaussians. The separate photo silhouette path carves a 160³ grid with up to 65,536 visible splats. The trainer fits colors across views at up to 96 pixels on the longest side for simulations, 192 for real scenes and 480 for cropped objects and photo silhouettes and keeps the lowest held-out image error, including the initial depth model. The trainer shows an interactive preview of the best model so far. It compares uniform sizes with several size profiles based on local point spacing and tries two more color passes on the strongest adaptive candidate. It keeps uniform sizes on a tie. For real object scans it also tests small changes to centers and radii against held-out views. Sparse depth can leave holes. Real-device quality and speed still need physical testing.

### Pose refinement and dense stereo

The CPU reconstruction for real rooms and single objects with successful photo cleanup runs offline. The first stage registers the original JPEGs to the saved camera crop, up to 960 × 720 working pixels. Legacy object scans use a centered crop only when it agrees with the registered PNG. Scans without JPEGs use the stored PNGs. The final color fit uses registered training targets.

The solver builds tracks from distinctive normalized patches in at least three views. It triangulates landmarks and alternates robust updates of 3D points and six camera parameters per view. The first pose stays fixed. Depth and tracking priors keep the original metric frame. A bounded inverse-depth sweep then compares each textured pixel with up to three nearby views. It requires two agreeing partners, sufficient parallax and local depth support. Room depth is blended with the sensor estimate according to disparity. Object matches add detail within the photo outlines. Regions with no usable prior, poor overlap or weak texture can still have holes or rely on the original shape estimate.

The model folder includes `poses.csv` with camera-to-scan GL poses in metres, quaternions in XYZW order and intrinsics for the matching images or the registered scan grid after graph refinement. Original poses stay in the scan. The room mesh runs its own fit over all eligible depth cameras. The PLY trainer reserves separate validation views for checkpoint selection. The live draft and separate room OBJ exporter keep their own processing paths.

For a three-preset benchmark, set `SPLATLAB_QUALITY_SCANS` to a directory containing extracted apple and room scans and run `.\gradlew.bat desktopTest --tests "*QualityReplayTest*" --rerun-tasks`. The two evaluation splits exclude photos before fitting or model selection. Compare recorded, Quick, High and Maximum views in `build/quality-replay` and `build/quality-final`. Their CSV files include image error, PSNR, gradient error, opacity coverage and agreement with available recorded depth. Recorded depth is an estimate. Full-input models are in `build/quality-full`.

For private desktop replay, set `SPLATLAB_PHONE_SCANS` to a directory of extracted scan folders. Optional reference files named `<scanId>-model.ply` in that directory enable three-panel comparisons of recorded, reference and reconstructed views. Run `.\gradlew.bat desktopTest --tests "*LocalScanTest.replayPhoneScans" --rerun-tasks` with JDK 21. Outputs are under `build/local-scan`. Use a new directory for reference files to preserve earlier results.

### Optional Brush training on the emulator

The experimental Android debug build embeds a headless Brush trainer on the x86_64 Android 15 emulator. Use the [native build prerequisites](tools/brush/README.md#build-prerequisites), then run `.\android.bat trainer` from PowerShell 7. Close any standalone Brush emulator using the same AVD first. Once the native library exists, `.\android.bat emulator` also includes it. Release builds exclude this library.

1. Choose **Open reconstruction demo** to generate a 15-frame simulated orbit locally, or select a saved depth scan in the library.
2. Select **200 steps** for a preview or **2000 steps** for a longer run. Tap **Build 3D model** and keep SplatLab open. The app builds the dataset, trains and selects a checkpoint locally.
3. Choose **View 3D model** to orbit the result or **Export splat PLY** to save a copy. A cancelled rerun keeps the previous result.

The [emulator validation](docs/06-validation.md#in-app-reconstruction) used simulated depth. Physical ARM64 training and background resume remain open. The API 30 camera emulator does not support this trainer. The demo needs no camera permission, ZIP transfer or separate Brush app.

## Test Brush on the emulator

The [standalone Brush trial](tools/brush/README.md) uses 114 synthetic 288 × 216 training images on three full 360° orbits at −30°, 0° and +30°, a 16,384-splat cap and 2,000 training steps by default. The default sphere scene starts with 6,214 points fused from the training views. The [desk scene](tools/brush/README.md#desk-scene) uses 5,459 points and adds wood grain, cast shadows, thin legs and overlapping books. Six separate cameras guide checkpoint selection. Generate its F1 ZIP with `.\desktop.bat train`. Use the Android 15 emulator with Vulkan enabled. After training, Brush displays the checkpoint with the highest mean validation PSNR and saves it as `best.ply`. The monitor also saves a scene-bounded copy as `foreground.ply` for viewing. The final step stays available as `export_2000.ply`. The [validation notes](docs/06-validation.md#brush-android-emulator-trial) cover the compatibility changes and measured results.

## Run on Android

For a phone, install the signed mobile APK once. Use **Settings → App updates → Check for updates** for subsequent [GitHub releases](docs/mobile-updates.md). The sliders icon opens Settings. Automatic daily checks are optional and off by default. Scanning and replay still work offline.

From PowerShell in this workspace, run `.\android.bat emulator`. The launcher builds the debug APK, starts or reuses the SplatLab_API35 virtual device on port 5560, installs the app and opens it. Select **Open replay**. The first launch shows the finished cloud. Press **Play** to start over. Back returns to the home screen. **Export PLY** opens Android's document picker. Camera permission is requested for new scans and camera diagnostics.

Android generates F0 in memory using the same Kotlin code that creates the Windows files. The app remembers the last frame locally. Desktop remains the entry point for custom scan directories.

| Command | Purpose |
|---|---|
| `.\android.bat` | Build `android/app/build/outputs/apk/debug/app-debug.apk` |
| `.\android.bat emulator` | Run on the local Android 15 emulator |
| `.\android.bat camera` | Launch the tracked virtual room on the separate Android 11 emulator |
| `.\android.bat motion` | Move the running camera through the room and return to the start |
| `.\android.bat device <adb-serial>` | Deploy to one device already paired over Wi-Fi or USB |
| `.\android.bat :app:lintDebug` | Analyze the Android app |
| `.\android.bat :app:connectedDebugAndroidTest` | Run replay and export tests with the emulator running |

### Inspect a Gaussian reconstruction

Run `.\android.bat emulator` and choose **Open splat PLY** → **Downloads** → **foreground.ply**. To copy the latest monitored Brush result to the running SplatLab emulator, use PowerShell from the project root.

```powershell
$best = Get-ChildItem runs/brush-*/foreground.ply | Sort-Object LastWriteTime -Descending | Select-Object -First 1
.\.tools\sdk\platform-tools\adb.exe -s emulator-5560 push $best.FullName /sdcard/Download/foreground.ply
```

Drag to orbit. Pinch or use **−** and **+** to zoom. **Reset** restores the starting view. **Library** closes the viewer. This preview uses OpenGL ES 3 and accepts binary little-endian degree-zero Gaussian PLY files with up to 131,072 splats, including Brush exports and the desktop baseline's `splats.ply`. For ordinary colored point clouds, open the original scan in the library.

### Capture a short scan

1. On a device with Google Play Services for AR, tap **Choose scan mode** and select a mode. Allow camera access. The first ARCore installation may need a connection.
   Object modes request continuous autofocus on phones. A bright preview can still have a long exposure. In dim light, take small steps and pause briefly after each one. When exposure reaches 22 ms, the scanner starts checking for a steadier moment to take the photo. It continues checking image quality during continuous motion. The torch can help but may cause reflections. The focus button switches between automatic and fixed focus. ARCore chooses the focus area. Some cameras ignore focus changes. Tap **Light off** to illuminate the scene if the active camera supports flash.

   If **No photos yet** appears, open **Options → Scan details**. It shows tracking, exposure, the last photo check and counts of capture checks, even before the first photo and while paused. A single photo can take several checks. The scanner retries when the camera image is unavailable, the frame expires, camera buffers are busy or the image timestamp cannot be matched to the frame. Timing errors show the measured offsets. If the camera keeps reporting these errors, save any photos you have and reopen the scanner. Slow exposure alone no longer triggers a torch suggestion.

   **Camera stalled** means the camera timestamp has stopped advancing for three seconds. Scanning continues when new frames arrive. **Tracking ended** means the scan cannot continue in the same coordinates. Save any photos already captured and start a new scan. If saving fails, keep the scan open and use **Retry save** after addressing the error.

   Include edges or patterns in at least two parts of the picture. Each saved photo needs enough usable detail to match the next one. In Room mode, the path and directions come from saved camera positions. Guidance still works when no depth dots are available.

   If detail is faint, the scanner adjusts edge detection to local contrast and noise. After repeated failures it can retry matching with noise reduction while keeping the same saved photo and the 65% overlap minimum. This processing affects only the comparison. The original photos stay unchanged. Saved scans include counts under `captureChecks` in `manifest.json`. These distinguish `cameraUnavailable`, `frameExpired`, `cameraBusy` and `timestampMismatch` from tracking, motion and image quality checks.
2. Wait for tracking, tap **Start scanning** and move slowly. Follow the guidance for the selected mode. The screen stays awake during recording, including brief tracking interruptions. **Pause** stops recording while tracking continues and restores the normal screen timeout. Saving, opening the guide, reaching the frame limit or leaving the scanner also restores the timeout. If tracking drops, frame capture waits and resumes automatically. Add light, include textured edges or printed details around the object, and return slowly to a previously tracked view.
3. Open **Options** for the camera, depth and depth confidence views. Color ramps from blue to red with increasing distance or confidence. Regions without depth show the original camera image. The app requests automatic depth where supported and uses it when raw samples are sparse or missing. If depth images are unavailable, the app projects visible ARCore landmarks onto the camera image. These sparse samples are marked `arcore-features` and carry tracking confidence. Automatic depth has no measured confidence map. In this case Confidence shows RGB with an explanation. In exported frames, `depth.source` is `arcore-automatic` for full depth and the confidence bytes are a binary validity mask.
4. Tap **Save scan** before leaving. Recording stops at 128 accepted frames for rooms or 32 otherwise. Unsaved camera photos are staged in the app cache. Saved scans stay in private app storage.
5. Open a saved scan to browse images. **View point cloud** and **Export PLY** require valid depth. **Export dataset ZIP** also works with RGB and poses alone. The ZIP includes camera images and positions, so choose a private destination.

To replay on Windows, extract the ZIP into a new directory and set `SPLATLAB_SCAN` as above. For COLMAP use `sparse/0` as the model path and `capture/rgb` as the image path. This pose-only model has no matches or triangulated points.

The prototype keeps up to 150,000 occupied cells per replay (50 mm for rooms, 10 mm for other scenes and 4 mm for selected objects) and stores registered color frames up to 320 × 240 pixels for real rooms and other scenes or 480 × 320 for physical-camera object modes. A tracking gap pauses ingestion until the original anchor tracks again. Outside Room mode, frame selection requires 400 ms and either 3 cm of translation or about 5 degrees of rotation. The point count describes occupied cells.

**Storage and privacy** — All five camera modes select the largest rear-camera CPU image size offered by ARCore. Every accepted real frame saves a full-size JPEG in `capture/originals/`, including RGB-only and tracking-only frames. The app records the original dimensions in `photoSize` and the crop mapping in `photoUv`. Registered PNGs in `capture/rgb/` remain small for depth alignment and replay. Reconstruction creates working copies from the JPEGs without changing the saved resolution. Both sets of photos may include background outside the selection and are included in a dataset ZIP. Deleting a library entry removes these images, depth and confidence data, camera metadata, intermediate work and saved reconstructions from the app. Independently exported files remain where you saved them.

### Test tracking without a phone

1. Run `.\android.bat camera`. The first boot may take a minute. If a previous camera emulator is still running, close it before starting the updated launcher.
2. Leave **Settings → Simulate depth** enabled, choose **Free**, grant camera permission, wait for the camera to be ready and tap **Start scanning**. Use **Options** to cycle through RGB, depth and confidence.
3. In PowerShell run `.\android.bat motion`. This plays the emulator's horizontal-plane movement and resets the view. Alternatively, hold Alt and use WASD in the emulator. Keep textured objects in view. If the floor fills the view, tracking may pause until the camera returns.
4. Check that the frame and point counts increase. Tap **Save scan**, reopen the **Simulated** entry under **Saved scans**, then choose **View point cloud**. Drag to orbit and use **Export PLY** to save the reconstruction. **Export dataset ZIP** on the scan detail screen saves the inputs for Windows replay.

The emulator defaults to **Simulate depth**. ARCore tracks camera movement against the virtual room. The app adds three colored spheres fixed to the first tracked pose, renders their depth and confidence at 160 × 120, and fuses them through the same CPU path as sensor samples. The room itself has no depth. Turning the switch off restores ordinary emulator RGB and pose capture. Physical devices retain the normal ARCore path.

Saved simulated scans carry the source `simulated-spheres-v1` in the manifest and PLY header. This test exercises point-cloud reconstruction, replay and export. Physical sensor alignment, scale and drift still need hardware testing.

The camera launcher uses Android Emulator 34.2.16 with SwiftShader, OpenGL ES 3 and Vulkan disabled. The main SDK emulator stays available for API 35 replay. On a new checkout, install the Android 30 default x86_64 image and create `SplatLab_API30` with `avdmanager create avd -n SplatLab_API30 -k "system-images;android-30;default;x86_64" -d medium_phone`. Run `.\android\setup-camera.ps1` once to download and verify the Windows emulator and Google Play Services for AR 1.53 emulator APK. The launcher installs the service if missing on this AVD.

### New Windows checkout

The workspace-local SDK and virtual device are ignored by Git. On a new machine use JDK 21, set `ANDROID_HOME` to an Android SDK and install platform-tools, SDK platform 36, Build Tools 35.0.0, emulator and the Android 35 default x86_64 image. Create the AVD with `avdmanager create avd -n SplatLab_API35 -k "system-images;android-35;default;x86_64" -d medium_phone`. Alternatively, open the `android` directory in Android Studio and choose a virtual or paired device. The separate Android build uses AGP 8.11.2, Kotlin 2.2.21, Compose Multiplatform 1.9.3 and optional ARCore 1.53.0. The debug application ID is provisional.

See the [implementation plan](docs/05-implementation.md) and [validation protocol](docs/06-validation.md).
