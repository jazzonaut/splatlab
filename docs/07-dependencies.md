# Dependencies and distribution decisions

[Start](README.md) · [Research](02-research.md) · [Engine trials](05-implementation.md)

The entries below are candidates reviewed on 23 December 2026. Revisions identify upstream snapshots for repeatable research. The desktop build uses Kotlin and Compose Multiplatform with kotlinx.serialization. Distribution review remains open. Review the exact release, bundled third-party notices, models and assets before adoption.

## Selection record

| Component | Role and current recommendation | Published terms and open work |
|---|---|---|
| Kotlin Multiplatform and Compose Multiplatform | Share scan logic and screens between Windows JVM and Android. | Pin compatible plugins and confirm the desktop build works without the Android SDK. |
| Rust and wgpu | Evaluate portable GPU processing and rendering behind the engine interface. | Check Windows and Android builds, driver support, packaging and crate licenses before adoption. |
| [ARCore](https://developers.google.com/ar/develop/java/enable-arcore) and [Raw Depth](https://developers.google.com/ar/develop/java/depth/raw-depth) | First capture provider. Probe depth and camera configurations at runtime. | Review Google Play Services for AR installation, disclosure and distribution guidance. Verify local operation after provisioning. |
| [Brush](https://github.com/ArthurBrussee/brush/tree/f0c682ccd370c4d1b7fa6ef60c02531587de82d2) | First standalone on-device training trial. Rust plus Burn and WebGPU-compatible compute. | Upstream labels the project Apache-2.0. Review pinned crates, Android packaging, attribution and renderer dependencies. |
| [Cross3DGS](https://github.com/unclearness/cross3dgs/tree/2264739fb698098f9355adb117ff47bce35e9f90) | Alternative Vulkan trial and reference for Android end-to-end testing. | Authors offer AGPL v3 or later and a commercial license. Decide compatible distribution terms before integrating. The choice of business model is open. |
| [COLMAP](https://github.com/colmap/colmap) | Validate datasets on desktop and compare full pose solving against direct ARCore poses. | Review the particular build and linked solver, feature extractor and imaging dependencies before embedding. Exporting the [documented format](https://colmap.github.io/format.html) can be implemented independently. |
| [XFeat](https://github.com/verlab/accelerated_features/tree/e92685f57f8318b18725c5c8c0bd28c7fe188d9a) | Optional feature extraction if measured drift or pose quality justifies it. | Upstream repository identifies Apache-2.0. Verify the chosen weights and conversion toolchain separately. Test [ONNX Runtime Mobile](https://onnxruntime.ai/docs/get-started/with-mobile.html) on the test device. |
| [MoGe](https://github.com/microsoft/MoGe/tree/7ff472ddecc2f05fa2efc5396337b3e0de5f7247) | Optional research on monocular geometry. Exclude its published weights from the proposed baseline. | Upstream distinguishes MIT code, Apache-2.0 DINOv2 code and [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/) weights. Resolve intended use or choose another checkpoint before distribution. |
| [Spark](https://github.com/sparkjsdev/spark/tree/71a53cd8e92351ff247288136e7bec4b4d5ac4cf) and [Three.js](https://github.com/mrdoob/three.js/tree/fff8d415c00aacea54bbf5ad04928a7a94cf069f) | Browser sharing and a viewer prototype. Source clean upstream packages. Compare WebGL memory use with native rendering. | Both upstream projects identify MIT licenses. Check viewer add-ons, included WebAssembly, fonts and other assets separately. |

## Standalone trials

Keep experiments outside the SplatLab application until a candidate passes [validation](06-validation.md). Record the actual versions, changes, errors, model output and per-stage timings. Avoid importing an entire example project into the production tree.

**Brush.** Follow the pinned [Android build instructions](https://github.com/ArthurBrussee/brush/blob/f0c682ccd370c4d1b7fa6ef60c02531587de82d2/README.md#android). Configure the SDK and NDK paths. Add the Rust Android target and cargo-ndk. Compile the native library in release mode separately from the Android Gradle build. The README references an older directory layout. In this snapshot the [app build file](https://github.com/ArthurBrussee/brush/blob/f0c682ccd370c4d1b7fa6ef60c02531587de82d2/apps/brush-app/app/build.gradle) specifies compile SDK 34, minimum SDK 33 and NDK 25.2.9519653. Its Gradle wrapper lives in `apps/brush-app`. From the upstream checkout root, try the following Windows commands with `ANDROID_HOME` and `ANDROID_NDK_HOME` configured. These paths were checked against the repository. The [x86_64 emulator build](../tools/brush/README.md) requires compatibility changes to the pinned source. The following arm64 commands remain untested.

```powershell
rustup target add aarch64-linux-android
cargo install cargo-ndk
Set-Location -LiteralPath .\apps\brush-app
cargo ndk -t arm64-v8a -o app/src/main/jniLibs/ build --release --lib
.\gradlew.bat installDebug
```

This installs the upstream debug shell with an optimized native library for smoke testing. Use a comparable optimized app build for performance claims. The emulator trial verified ZIP selection and local training. Verify the production GPU path on hardware before designing a SplatLab bridge.

**Cross3DGS.** The pinned [end-to-end guide](https://github.com/unclearness/cross3dgs/blob/2264739fb698098f9355adb117ff47bce35e9f90/android/E2E_README.md) distinguishes the training example from the complete capture app. Its Android prerequisites include JDK 17, SDK 36, NDK 28.2.13676358, CMake 3.31.6, arm64, Vulkan 1.1 and ARCore for capture. The end-to-end build needs the COLMAP submodule and bootstrapped vcpkg. Use the upstream script in its own checkout. Compare their demo preset of 250,000 Gaussians and 3,000 updates with a smaller first trial if supported. Their larger benchmark is a different workload.

## Production integration checklist

- [ ] Select intended distribution and hosting model. Review component compatibility for the client and any service separately.
- [ ] Record upstream URL, exact tag or commit, digest, transitive licenses, notices, local patches and update owner for each shipped dependency.
- [ ] Record model weight provenance, training-data restrictions where documented, conversion process, runtime format, test fixture and quality deltas independently from code licensing.
- [ ] Keep original SplatLab artwork, UI copy, tutorial footage and examples separate from all reference material. Use owned or appropriately licensed scenes for testing and publication.
- [ ] Keep third-party app packages, account records, proprietary scripts, extracted models and assets out of the app, repository and CI artifacts. Build from public upstream sources and original SplatLab code.
- [ ] Audit requested permissions, backup exclusions, deletion behavior, telemetry defaults, hosted-link revocation, offline startup and store disclosures against the implemented app.

The precise trainer, shipping license, cloud provider, monetization plan and additional supported phones remain open. Record each decision with a rationale and measured evidence.
