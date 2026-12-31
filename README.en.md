# DouFusion Personal Edition 2.5.0

[Chinese documentation](README.md) · [Previous releases](https://github.com/caoyiming992-crypto/DouFusion/releases/latest) · [Build workflow](.github/workflows/android.yml)

A local Android media library with a Flutter/Prism UI, Room storage, native downloads, collections and Motion Photo support. Android 14+ on ARM64. The optional LSPosed integration targets Douyin 40.6.0 (400601) and experimentally 41.6.0 (410601, unverified on device). Save only content you own or have permission to save. Gallery privacy changes do not protect independent in-app copies. Back up retained originals before uninstalling.

### 2.5.0

Builds require CMake 3.22.1. Run `python tools/model231.py` followed by `python tools/models240.py --fetch` to prepare the pinned offline assets. See the [build instructions](BUILD-媒体库.md).

Use combined search in Chinese, find similar frames, export clips and correct tags in the library. Build missing previews, learn from manual corrections and organize new media on device. Search by multiple tags, jump to matching frames and revisit saved works locally. Cloud analysis is off by default. When enabled, authorized frames go to the selected provider and charges may apply. Back up before upgrading to Room 19 with an identically signed APK.

### Previous release 2.0.1

Release 24 improves download scheduling, checks files during transfer and retains original photo/video pairs for Motion Photos. It also handles recycled comment menus, verifies the selected item at save time and adds a one-shot receiver for an explicit foreground save when background delivery fails. A force-stopped application must be reopened. The library remembers sort and layout preferences and separates folder and tag ordering.

Install the [signed ARM64 release](https://github.com/caoyiming992-crypto/DouFusion/releases/tag/v2.0.1) in place. Open DouFusion once and restart Douyin after updating. Keep application data intact. The Room schema stays at version 13. Device-specific behavior, including actual 40.6.0 comment menus on HyperOS, requires hardware validation.

Use JDK 21, Flutter 3.50.1, Android SDK 36 and NDK 28.2.13676358. Build the Flutter AAR before running Gradle as shown in the workflow. CI produces unsigned artifacts. Release signing keys are kept offline.

GPL-3.0. See [upstream credits](licenses/NOTICE.md) and [Prism UI notices](library_ui/vendor/prism_ui/NOTICE).

On-device analysis is available without an API key. Follow the [model preparation and build instructions](BUILD-媒体库.md) before compiling. Cloud analysis is optional and may incur charges.
