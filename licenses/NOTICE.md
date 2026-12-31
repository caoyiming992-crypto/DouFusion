# Third-party source and compatibility references

The combined project is provided under GPL-3.0; see LICENSE in the project root.

- DYDownloader v0.0.7 by halcyra and contributors. Upstream commit f11ad5331c3dec6bb9c36a31bb554c4f82c34342. Its app, UI, parsers, downloader, Room models, previews and Motion Photo writer are the baseline.
- Dou+ by ldykxmm and contributors. Upstream commit f1eda1c3725ab2db46809133ad7777786df088ce. The upstream README declares MIT without a standalone license file. The save row layout and download-only URL path rule are adapted. DouPlus-UPSTREAM-README.md preserves the original notice.
- FreedomPlus by hsien926, xiaodesetingyongzhanghao and contributors. Commit 480a8ab47cde4ead701643b7347cb468825edbce, GPL-3.0. The 40.6.0 SerializedName approach, live comment media type, host comment gallery boundaries and startup fault-isolation findings informed the adapter. The source of this adaptation is included in the project.
- DouAi by yudigaga. Commit e8ca581b364bd30aaf851e074464d1c511a18590. The public 40.6.0 contract was consulted for factual host class and method signatures; its implementation and assets are not redistributed.
- Xposed API 82 is compile-only and is resolved from the Xposed repository.

## Offline landmarks

The APK uses the landmark heads from Google's [Pose Landmarker Lite](https://huggingface.co/litert-community/MediaPipe-PoseLandmarker-Lite) and [Hand Landmarker](https://huggingface.co/litert-community/MediaPipe-HandLandmarker-Full) with [LiteRT](https://github.com/google-ai-edge/LiteRT) 1.4.0. Copyright Google LLC and contributors, [Apache License 2.0](model-Apache-2.0.txt). The model bundles are unpacked at build time. See [pinned sources and checksums](../tools/landmarks250.json).
