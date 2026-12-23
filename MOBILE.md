# SplatLab for Android

[Download the latest signed APK](https://github.com/jazzonaut/splatlab/releases/latest) from the release assets. Choose the file named `splatlab-<build number>.apk`. Android 8 or later is required. Camera capture depends on ARCore support. Replay and PLY viewing work without camera access.

## Choose scan mode

- **Surface** guides a sideways sweep across a flat subject.
- **Partial object** shows the spread of your viewing angles. Stop when you have the side you want.
- **Full object** shows a 24-segment ring of captured camera directions. Walk around a stationary subject, keeping it centered, then change height for tilted views. Gaps in the ring suggest directions to revisit.
- **Free** keeps the original unstructured capture mode.

In **0.7.0**, tap **3D preview** on the camera screen and start recording. Drag the inset to orbit and pinch to zoom. Check for gaps from the angles you care about. You can pause recording to inspect the draft, then resume to fill gaps. Tap **3D preview** again to hide it.

The draft uses depth or tracking landmarks as they arrive. With too few points, it tries matching the latest four to six overlapping photos. Move sideways slowly, keeping textured details in view. The camera point counter excludes photo estimates. The inset can keep the last successful view if matching fails. Save the scan and tap **Reconstruct** for the full fit and export.

All modes allow early saving. For reconstruction, record at least four overlapping views. The ring estimates viewing directions and cannot confirm the object is complete.

## Live coverage

Tap **Record** with **Coverage** on. Green dots have multiple viewing angles, amber dots need another angle and red dots have weak measurements. Focus on the surfaces you want. The percentage describes sampled areas only, so a full orbit is optional. For RGB-only scans, use the sideways movement guide and save at least four overlapping views.

## Updating

Tap the sliders in the library and choose **Check for updates**. You can also enable **Check daily on launch**. When an update is available, choose **Download update**, then **Install update**. If Android asks, allow installs from SplatLab, return to the app and confirm the update. You can turn the permission off again afterward.

Update checks contact GitHub. Scans stay on your device. The mobile app uses a separate library from development builds. From 0.3.0, use **Open reconstruction demo** to try on-device CPU training, or open a saved scan with at least four views and overlapping camera angles. Tap **Reconstruct**, keep the app open, then choose **View reconstruction** or **Export splat PLY**. The CPU trainer shows the best model so far while fitting colors and checking splat sizes. From 0.4.0, scans with no usable depth can also attempt reconstruction from photo matches. Move sideways while keeping the same textured surfaces visible. The live point count can stay at zero even if a photo draft appears.

## Verifying the app

The mobile package is `dev.splatlab.replay.mobile`. Its signing certificate SHA-256 fingerprint is `f61454d438102d36dd31a70f06e322d82cf2ab35844d1713c0b0a6b878b05065`.
