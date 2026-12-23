# SplatLab

**An offline-first Android 3D scanner.**

Planning baseline · 23 December 2026

SplatLab should help someone walk around an object or through a space, see what they have missed, and take a usable 3D asset away from the scan. The long-term goal is one capture that produces a colored point cloud, a Gaussian splat and a textured mesh. Viewing, editing and exporting should work on the phone. Only an explicit sharing action should publish a scan.

**Feasibility decision — build a prototype.** Android implementations demonstrate local Gaussian splat training. Processing time, visual quality and indoor accuracy still need testing. The F0 replay prototype [runs on Windows and Android](../README.md). The Android capture prototype includes a live preview and a local scan library. Tracked capture and depth quality still need physical testing.

## Start here

| If you need to… | Read |
|---|---|
| Review planned features and acceptance criteria | [Product scope and feature matrix](01-product.md) |
| Review Android device requirements and published training results | [Research and evidence](02-research.md) |
| Choose a capture, rendering or training implementation | [Architecture and decisions](03-architecture.md) |
| Implement pose conversion, depth fusion and portable exports | [Scan data and coordinates](04-data.md) |
| Start development on Windows or pick the next task | [Implementation plan](05-implementation.md) |
| Prove quality and performance on the test device | [Validation protocol](06-validation.md) and [run log](benchmark-runs.csv) |
| Check source provenance and component terms | [Dependencies and distribution](07-dependencies.md) |

## First milestone — replay a scan on Windows

Reproduce the [P0 replay experiment](05-implementation.md#p0-desktop-replay) with a synthetic scan. Step through calibrated frames, inspect the colored cloud, rewind and export it twice. Check that the geometry agrees with the known scene and that both runs agree. This milestone needs only a PC.

## Where to run each change

| Run configuration | Use it for |
|---|---|
| **Desktop** (default) | Iterate on shared UI, reconstruction, editing and exports. Replay the same scan after every change without building an APK. Compare training experiments on the desktop GPU. |
| **Android Emulator** | Check Android navigation, permissions, lifecycle and storage with replay data. Try virtual camera tracking where supported. |
| **Android Device** | Record a reusable scan and check real depth, tracking, GPU limits, battery and heat. Repeat when hardware integration changes or before release. |

After replay works, run the [capture and training trials](05-implementation.md) independently. The first useful release can deliver point clouds and datasets while trainer work continues. The Windows app is a development tool. The Android scanner must work offline without a PC.

## Planning boundaries

- **Proposed defaults** — Kotlin Multiplatform and Compose Multiplatform, ARCore, local storage, a replaceable native trainer, original UI, no account for local work. No distribution model, final engine, performance commitment or minimum OS has been chosen.
- **Data ownership** — Keep original captures recoverable. Edits produce revisions. Export and link creation are separate actions.
- **Evidence** — Keep published results separate from measurements made with SplatLab.
