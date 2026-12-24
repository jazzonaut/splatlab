# Scan data and coordinates

[Start](README.md) · [Architecture](03-architecture.md) · [Validation](06-validation.md)

This is a proposed version 1 contract for SplatLab. All example values are synthetic. Version the contract before collecting irreplaceable scans.

## Replay contract

A replay input consists of the manifest and capture directory below. Include calibration and the original poses so replay can bypass live tracking. Keep inputs read-only and write each experiment to a separate output directory. A synthetic fixture uses the same reader as a recorded scan.

1. Validate the schema, frame order, calibration IDs and referenced files. Report the frame ID for malformed data. Allow missing depth when explicitly marked.
2. Emit frames in recorded order. In real time, use timestamp differences for pacing. Pausing, stepping or running at full speed must preserve sample timestamps and frame selection.
3. To rewind, clear fusion, coverage, tracking and depth history, then replay from the beginning to the requested frame. Keep unregistered segments separate.
4. Save the input hash, settings, seed and engine revision with each result. Compare runs using the same input and view. Keep real captures local and use synthetic scenes for shared tests.

## Project storage

```text
scans/<uuid>/
  manifest.json
  capture/
    frames.jsonl
    cameras.json
    rgb/000001.png
    originals/000001.jpg
    depth/000001.u16le
    confidence/000001.u8
  poses/<revision>/poses.jsonl
  results/<revision>/
    points.ply
    splats.ply
    mesh.glb
    provenance.json
  edits/<representation>/<revision>.json
  jobs/<job-id>/state.json
  previews/cover.jpg
```

Keep only files actually produced. Missing depth is a valid state. Store original calibrated frames in sensor orientation with EXIF rotation normalized consistently. Use project-relative paths and immutable identifiers. Record schema version, scan ID, timestamps, mode, app build, device capabilities, units, color space, tracking segments, camera IDs, frame count and completed revisions in the manifest.

All five real-camera modes write one uncropped JPEG per accepted frame in `capture/originals/`, even when depth is unavailable. The six-digit filename comes from `frameId`. The registered PNG shares `imageSize` and `intrinsicsPx` with the depth grid. The JPEG uses `photoSize` in width, height order. The six `photoUv` values give normalized JPEG coordinates of the top-left, top-right and bottom-left registered pixel centers, in that order. Interpolate across the grid and convert to JPEG pixel centers with `u * width - 0.5` and `v * height - 0.5`. Older scans and simulations may omit these fields or the original image.

Example frame, formatted for reading. Store each JSONL record on one line. Nanosecond timestamps are decimal strings for lossless interchange with JavaScript.

```json
{
  "frameId": 1,
  "segment": 0,
  "timestampNs": "1234567890123456",
  "cameraId": "main-0",
  "tracking": "TRACKING",
  "rgb": "capture/rgb/000001.png",
  "imageSize": [1280, 960],
  "intrinsicsPx": {"fx": 900, "fy": 900, "cx": 640, "cy": 480},
  "scanFromCameraGL": {"qxyzw": [0, 0, 0, 1], "tMeters": [0, 0, 0]},
  "depth": {
    "timestampNs": "1234567890123456",
    "file": "capture/depth/000001.u16le",
    "confidence": "capture/confidence/000001.u8",
    "size": [160, 120],
    "calibrationId": "main-0-depth-0"
  }
}
```

`cameras.json` holds the camera model, image domain, calibration parameters, distortion handling, orientation, crop and depth-to-color mapping for each calibration ID. Values above assume registered imagery. Persist per-frame intrinsics when they change. A different crop, lens, resolution or rectification creates a new calibration record. Never substitute display-view dimensions for the CPU image domain.

Write packed depth rows in millimeters, zero for unavailable depth, and packed confidence bytes in the same resolution. Remove row padding while copying. Check dimensions against byte count before use. Store absent depth as `null`. Keep capture time and raw depth sample time separately. Detect repeated depth timestamps so reprojected samples cannot inflate coverage.

## Coordinates

Use column vectors. `T_A_B` maps coordinates from B into A. Positions are in meters. Scan frame S is right-handed and fixed to the chosen reference anchor. In the physical ARCore camera frame G, +X points right, +Y up, and the camera looks along −Z. For a computer-vision camera C, +X points right, +Y down and +Z forward.

1. Read the anchor transform `T_W_S` and [physical camera pose](https://developers.google.com/ar/reference/java/com/google/ar/core/Camera) `T_W_G` in the same frame. Compute `T_S_G = inverse(T_W_S) × T_W_G`. ARCore can adjust [world coordinates](https://developers.google.com/ar/reference/java/com/google/ar/core/Pose) between frames.
2. Define `F = diag(1, −1, −1, 1)`. Convert the camera basis once. `T_S_C = T_S_G × F`. Compute the COLMAP extrinsic `T_C_S = inverse(T_S_C)`.
3. For registered depth pixels, use the matching calibrated intrinsics. With optical-axis depth `z = depth_mm / 1000`, form `p_C = ((u − cx) z / fx, (v − cy) z / fy, z, 1)`. Then `p_S = T_S_C × p_C`. Do not normalize the ray before scaling by optical-axis depth.
4. To project, transform `p_S` by `T_C_S`, require positive Z, then apply intrinsics and the documented distortion model. For rectified images use `u = fx X/Z + cx` and `v = fy Y/Z + cy`. Map depth to RGB using actual crop, rotation and calibration. Only scale intrinsics directly when both domains share the same field of view and alignment.
5. Store quaternions internally as `[x,y,z,w]`. Export COLMAP rotations from the world-to-camera matrix as `[qw,qx,qy,qz]`. Translation is `t = −R × cameraCenter`. Choose a consistent pixel-center convention and include any half-pixel conversion when adapting image domains.

**Unit tests.** With the example identity pose, the principal point at 2 m lands at `(0,0,−2)` in S. A pixel 90 px right moves X by +0.2 m. A pixel 90 px down moves Y by −0.2 m. Translate the camera center to `(1,0,0)` and verify the center observation lands at `(1,0,−2)`. Add a nonidentity rotation, a portrait display, asymmetric focal lengths and a cropped image. A point behind the camera must be rejected. Check round-trip projection and the exported camera center independently.

## Interchange agreements

| Output | Proposed contract and verification |
|---|---|
| Plain PLY | Binary little-endian vertices with float XYZ in meters and uchar RGB in sRGB. Optional normals use named properties. Declare the frame in a sidecar and check bounds and colors in CloudCompare or Blender. |
| Splat PLY | Pin the target reader and Gaussian property convention, including opacity logits, log scales, rotation ordering, spherical harmonic layout and degree. Validate using an independent splat viewer. Preserve trainer checkpoints separately. |
| Image ZIP | Include images, calibration, recorded poses, units and optional depth/confidence sidecars. Keep sensitive metadata out of public derivatives. |
| COLMAP ZIP | Write `images/` and `sparse/0/{cameras,images,points3D}.txt` per the [official format](https://colmap.github.io/format.html). Give each registered image its second observations line, even when empty. Use PINHOLE only for matching rectified imagery. A pose-only export with empty tracks must be labeled. Test actual importer support. |
| Full sparse dataset | Triangulate valid tracks. Ensure every point references a real image and a zero-based observation index and every observation points back to its track. Include depth and normals as documented extensions with units and orientation. |
| GLB / OBJ / USDZ | Use a known-size asymmetric fixture with labeled axes and a UV checker. Validate winding, handedness, texture orientation, alpha and scale. Package MTL and textures beside OBJ. Verify USDZ independently. |
| Video | H.264 MP4 as initial target. Derive monotonic presentation timestamps from frame index. Confirm encoded duration and rotation in another player. |

See the [ARCore Frame reference](https://developers.google.com/ar/reference/java/com/google/ar/core/Frame) and [Raw Depth example](https://codelabs.developers.google.com/codelabs/arcore-rawdepthapi) for image access and reprojection. Preserve rejected-frame counts, invalid-depth counts and metadata needed to replay a failure. Never silently stretch a preview to make misaligned inputs look correct.
