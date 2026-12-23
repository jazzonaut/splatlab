# Research and evidence

[Start](README.md) · [Feature matrix](01-product.md) · [Component sources](07-dependencies.md)

## Android device requirements

Check [ARCore’s device table](https://developers.google.com/ar/devices) for Depth API support and verify it at runtime. Confirm GPU capabilities, Vulkan limits and driver version on the test device. [Raw Depth](https://developers.google.com/ar/develop/java/depth/raw-depth) supplies per-pixel confidence. Blank surfaces may yield zero confidence. [Camera configuration](https://developers.google.com/ar/develop/java/camera-configs) depends on the device and session. Verify actual RGB resolution, camera ID, focus, timestamp alignment and concurrent tracking. Sensor megapixels are an unreliable predictor of tracked capture resolution.

## Evidence for Android training

[Brush](https://github.com/ArthurBrussee/brush) documents an Android build with Rust, Burn and WebGPU-compatible technology. [Cross3DGS](https://github.com/unclearness/cross3dgs) provides an Android path from ARCore video through CPU COLMAP, Vulkan training and a viewer. The [Cross3DGS paper, section 6.5](https://arxiv.org/html/2611.22240v1) reports 28–46 minutes from frame extraction to viewing on its mobile demonstration runs. Structure from motion took 19–30 minutes and training took 7–18 minutes. Different devices and settings were used. Measure SplatLab separately on the target hardware.

**Experiment motivated by the results.** Compare direct ARCore poses, selectively refined poses and full structure from motion on the same frames. Determine whether reducing pose-processing time preserves geometry and held-out image quality. Start with [device validation](06-validation.md).

## Optional pose refinement trial

Export an upstream [XFeat model](07-dependencies.md) to an Android-compatible runtime. Document normalization and resize transforms, then compare descriptors and match inliers against an upstream desktop run on the same images.
