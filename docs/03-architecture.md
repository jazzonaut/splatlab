# Shared desktop and Android architecture

[Start](README.md) · [Data contract](04-data.md) · [Plan](05-implementation.md)

## System boundaries

Use Kotlin Multiplatform for shared logic and Compose Multiplatform for shared screens. Launch the same workflow from a Windows JVM app or an Android app. Inject platform services at startup so desktop tests never initialize Android, ARCore or a mobile GPU library.

## Frame sources

- **Synthetic** generates the F0 scene with known geometry and writes it in the [scan format](04-data.md).
- **Replay** reads that directory or a saved real scan on either platform. A playback clock drives interactive review. Tests can consume frames as fast as possible.
- **Live** runs on Android. Copy the selected ARCore samples into the same frame records, persist them and release camera resources promptly.

All three supply calibration, ordered frames and tracking segments through a shared frame source interface. Keep ARCore types inside the Android adapter. Feed the same reconstruction and coverage code from every source. Keep playback controls in the development UI.

```text
Library / capture UI / review / editor / export
                    |
          Project store and job controller
                    |
Sources -> RGB, calibration, poses, depth, confidence -> saved capture
              |                 |                        |
       live coverage       pose validation            photo ZIP
              |                 |                        |
         fused points      optional refinement ------ COLMAP
              |                 |
         depth mesh        3DGS trainer -> splat -> rendered depth -> mesh
              |                 |                                     |
              +-----------------+-------------------------------------+
                                |
                    shared viewer and edit revisions
                                |
                   files / video / optional share
```

Every long-running transformation consumes an immutable input revision and produces a versioned output. The renderer can preview the last successful output while another job runs. A mesh can be produced before splats are available if enough measured depth exists.

## Suggested module ownership

| Boundary | Responsibilities | First implementation |
|---|---|---|
| `desktop` / `app` | Windows and Android entry points | Choose a frame source, file access and compute backend. Request camera permission only for live capture. |
| `shared-ui` | Navigation, library, capture HUD, editor and export UI | Compose screens consume shared state and expose actions to the host. |
| `capture` | ARCore session, tracking, camera calibration, confidence and timestamps | Single session owner, pooled buffers and bounded queues. |
| `scan-core` | Frame records, coordinates, edit operations, job states, artifact versions | Pure Kotlin contracts and desktop unit tests. |
| `storage` | Project manifests, files, atomic commits and recovery | Use a local workspace on Windows and app-private files on Android. Rebuild indexes from manifests. |
| `reconstruction` | Pose validation, point fusion, optional feature matching, meshing | CPU reference first. Move measured hotspots to native code. |
| `trainer` | Capability probe, resource estimates, train, checkpoint, resume, cancel | Isolated Brush trial. Compare an independently built Cross3DGS demo if useful. |
| `viewer` | Scene camera, point, mesh and splat rendering, selection, picking | Native point renderer first. Compare native splats with an upstream Spark web viewer. |
| `export` | PLY, GLB, OBJ, USDZ, datasets and video | Streaming writers, Android document picker and independently tested readers. |
| `share` | Optional authenticated publication, deletion, link management and browser experience | Later service isolated from local capture. |

These names describe responsibilities. Start with shared packages and a Windows launcher. Add the Android entry point after P0. Split Gradle modules when independent compilation or a native boundary warrants it.

## Live Android capture loop

1. Probe Google Play Services for AR, Depth mode and camera configs. Record effective image dimensions, camera ID and the selected mode. Default to the tracked rear main camera. If depth is unavailable, preserve RGB and poses and explain the unavailable preview.
2. On each tracking frame, update the live preview from the camera texture. Sample physical camera pose and anchor pose in that frame. Keep display transforms outside the reconstruction math.
3. Pick keyframes using movement, angular change, overlap, image sharpness and tracking confidence. Record rejection reasons. Adapt spacing to subject distance. Avoid treating pure rotation as evidence of new triangulation baseline.
4. Acquire CPU images only when needed. Copy required planes respecting row and pixel stride. Release images in a finally block. Use a bounded queue and drop nonessential preview updates before slowing tracking. Expose actual drops.
5. Associate confidence and raw depth with the correct capture. Suppress stale measurements. Record coverage from reliable surface observations and view angles. Show holes, weak tracking, excessive motion and low storage.
6. On tracking loss pause ingestion. If the reference frame cannot be recovered, start a separate segment and require registration before fusion. Persist the accepted keyframe set before requesting reconstruction.

## Reconstruction choices

Start with a portable CPU reference for fusion. Trial Rust and wgpu for shared compute and rendering on Windows and Android arm64. Compare against the reference before adopting either backend. Keep a CPU replay path for emulator builds without matching native libraries.

**Points and depth mesh.** Unproject depth into the scan frame, sample the matching RGB pixels, reject low-confidence outliers and aggregate into a voxel hash. Use a separate sparse truncated signed distance field (TSDF) for meshing. Weight observations by confidence and viewing conditions. Use capped scene bounds or spatial blocks to control room-scale memory. Mark unknown space explicitly.

**Pose refinement.** Use metric ARCore poses first. If loop closure or reprojection fails, test matching neighboring views and a few revisits, geometric filtering, triangulation and local bundle adjustment. Constrain scale and align any optimized reconstruction with the stored scan frame. XFeat is a candidate subject to quality and runtime tests. Retain the original trajectory and all refinement diagnostics.

**Training.** Give the engine a calibrated pose set and color images. Use fused points or sparse tracks as seeds when supported. Calibrate resolution, Gaussian count, spherical harmonic degree, tile buffers and iteration budget on the test device. Stream training views and free preview allocations before training. Track memory, per-step time, convergence and thermal status. Save an exportable splat and an independent resumable checkpoint if supported. Never advertise resume based only on PLY availability.

**Mesh from splats.** Sample stable viewpoints along and between capture poses. Render depth and opacity, reject transparent or inconsistent surfaces, fuse supported depths, extract an isosurface and remove tiny disconnected components. Simplify while preserving silhouettes. Unwrap UVs and bake colors from the original photos using visibility and exposure weights. Compare with the direct depth mesh. Preserve mesh provenance, holes and uncertainty.

**Editing and video.** Store selections as representation-specific masks over stable IDs. Support reversible actions and materialize them at export. Invalidate or remap masks after topology changes. Render camera paths at deterministic timestamps into a MediaCodec input surface, then mux the stream. Decouple encoded duration from GPU rendering speed.

## Job lifecycle and recovery

```text
capturing -> saved -> queued -> running -> verifying -> ready
                         |         |           |
                         |         +-> paused / failed / canceled
                         +-----------> canceled
```

The capture and each derivative have separate states. A failed mesh job cannot invalidate a valid splat. Write temporary outputs, verify dimensions, lengths and finite values, then atomically commit the manifest revision. Store job ID, source hash, settings, engine version, output hashes, checkpoint and failure reason. On restart offer resume only for a compatible checkpoint. Otherwise offer restart from the saved inputs.

Keep initial long jobs foreground and user-visible. Support cancellation at work boundaries. Lower preview frequency and reduce workload as thermal headroom falls. Pause safely at severe thermal status. Validate [Android thermal signals](https://developer.android.com/games/optimize/adpf/thermal) on the device. Budget for shared CPU and GPU memory, system pressure and driver allocations beyond the managed heap.

## Privacy and sharing

Keep the capture path local. Review Android backup exclusions for scan directories. Omit location by default, strip sensitive metadata from public derivatives, use temporary read grants for sharing and never log image content or bearer URLs. A public preview must show what leaves the device. Publish one selected revision over HTTPS with revocable access. Keep photos and camera poses private unless deliberately included. Account deletion, link expiry, cache invalidation and upload retries belong to the hosting design. No cloud dependency is needed for the first milestones.
