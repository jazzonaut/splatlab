# Product scope and feature matrix

[Start](README.md) · [Research](02-research.md) · [Delivery order](05-implementation.md)

## Target experience

From a local library, choose **Object 360**, **Free** or **Room**. Confirm that the subject is still and well lit. Move slowly while the preview shows covered areas and flags weak tracking. Review coverage before finishing. Save immediately, then choose a fast preview or a higher-quality reconstruction. The scan detail screen exposes every available representation, the capture photos, estimated accuracy, cleanup tools and export actions. A canceled or failed job should leave the capture and any completed outputs available.

The rankings below are initial engineering judgments. **High** means a known implementation route exists. **Test** means device, quality or performance evidence is missing. **Partial** means the feature depends on sensor data that may be unavailable. These rows track Android delivery. Desktop replay exercises a subset of the workflow.

## Capture and reconstruction

| Planned capability | Outlook | SplatLab approach and proof of completion |
|---|---|---|
| Camera-only Object 360 | High | Display an orbit guide around a stationary subject. Save views from multiple heights. Confirm the back of the subject has coverage. |
| Free capture for objects and spaces | High | Track arbitrary paths, allow pause and flag lost tracking. Verify a loop can return to its starting point. |
| Indoor guidance and live room mesh | Partial | Fuse high-confidence depth and display uncovered regions. Compare wall and floor completeness with measured room geometry. Never advertise LiDAR measurements. |
| Main and ultrawide capture | Test | Probe camera IDs and calibration with tracking enabled. Ship main-camera capture first. Expose ultrawide only after a tracked reprojection test. |
| Live point coverage and guidance | High | Show observed voxels or surface patches, viewpoint diversity and tracking warnings. An empty region must remain visible as a gap. |
| Offline point cloud | High | Fuse RGB and depth in metric coordinates. Reopen a PLY in an independent viewer. |
| Offline Gaussian splat training | Test | Optimize the representation from posed images on the phone. Verify held-out views, memory and elapsed time on consecutive runs. |
| Mesh from measured depth | Test | Fuse depth in a sparse signed-distance volume and extract the surface. Retain the depth source in metadata. |
| Textured mesh from the trained splat | Test | Render multi-view depth with visibility checks, fuse, mesh and bake texture from photos. Test silhouette, holes and thin objects. This is a separate deliverable from the depth mesh. |
| ETA and progress | High | Show real stages and counts. Estimate remaining time from observed work after warm-up. Expose cancel, resume and errors. |

## Viewer, editing and delivery

| Planned capability | Outlook | SplatLab approach and proof of completion |
|---|---|---|
| Library, thumbnails and storage control | High | List local scans and sizes. Reopen after process death. Explain what can be regenerated before deleting a derivative. |
| Points, splats and mesh switch | High | Preserve camera and scale when switching. Test orbit, pan, zoom, walk and reset. |
| Measurements and photo viewpoints | Test | Pick two reliable surfaces, display distance in meters, flag uncertainty, and navigate to the photo pose. Test against a physical ruler. |
| Brush, lasso and box | High | Support visible-only and through-selection modes. Delete or keep selection, undo, reopen and export the edited result. Test each representation. |
| Point and Gaussian PLY | High | Separate vertex-only and splat schemas. Validate both with independent readers. |
| GLB, OBJ + materials and USDZ | High for GLB/OBJ, test USDZ | Preserve scale, normals and UVs. Load GLB and OBJ in Blender, USDZ in an Apple-compatible viewer. |
| Photos, capture ZIP and COLMAP ZIP | High | Include calibrated cameras, poses, photos and optional depth and normals with conventions. Label sparse tracks and pose-only datasets accurately. |
| Orbit, takeoff, recorded path and custom routes | High | Keyframe camera motion, preview duration, and encode offline at 9:16, 1:1 and 16:9. Reopen the video outside SplatLab. |
| Browser links and third-person navigation | High with a backend | Publish only a selected derivative. Test anonymous viewing, walk and third-person controls, revocation and expiry in a second browser. |
| Local work without an account | High | Exercise capture through export in airplane mode after installing required services. Request authentication only for hosted actions. |

## Scope choices

**First usable build.** Main-lens capture, local library, live colored cloud, replay, plain PLY and a calibrated image ZIP. Include tracking and low-storage recovery. Keep the UI small until these outputs are reliable.

**Full feature set.** Add on-device splats, both mesh paths, editing, remaining formats, videos and opt-in browser sharing. Compare results with the same physical scenes. Opening a splat cannot establish the ability to train one. Evaluate mesh quality separately from point cloud quality.

**Separate product decisions.** Decide hosting costs, account policy, pricing, localization and other device support separately. A remote trainer would change the offline promise and requires a separate product decision.

Use [the device protocol](06-validation.md) to promote each feature from planned to implemented, device-verified, then compared against a documented baseline. Record the device, scene, build and result for each claim.
