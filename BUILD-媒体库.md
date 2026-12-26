# DouFusion 2.4.3 构建与兼容

使用 Flutter stable 3.50.1 和 JDK 21。Android SDK 平台 36、Build Tools 36 与 NDK 28.2.13676358、CMake 3.22.1 用于此构建。Flutter 模块通过预编译的 AAR 嵌入 Android 宿主。

先按下方说明准备本机模型，然后在项目根目录执行下列命令。AAR 本地仓库由 Flutter 生成，Android Gradle 工程从其中读取模块。

```powershell
Set-Location library_ui
flutter pub get
flutter analyze --no-pub
flutter test --no-pub
flutter build aar --no-debug --no-profile --target-platform android-arm64,android-x64
Set-Location ..
.\gradlew.bat :app:testReleaseUnitTest :app:lintRelease :app:assembleRelease
.\gradlew.bat -Parm64Only=true :app:assembleRelease
```

包名为 `org.doufusion.personal`，版本名 2.4.3，versionCode 33。覆盖安装使用旧版相同的签名证书，签名凭据由持有者单独提供。ARM64 交付使用 `-Parm64Only=true`，通用包可用于 x86_64 模拟器验收。

Room 从 12 迁到 13，增加可为空的 `resources.authorPublicId` 并重建 `library_works` 只读视图。保留下载记录、文件 URI、收藏关系、博主内部关联键及应用设置。旧 APK 的数据库层只支持自己的 schema 版本，已迁移的数据库不能直接用旧 APK 打开。升级时直接覆盖安装。

从 2.0.1 的 Room 13 经 14 迁移到 15，增量保存预览、标签、复核与本地观看计数。2.3.1 继续经 16 升级至 17，保存本机特征、历史队列和授权记录。2.4.3 经 18 升级至 19，增量保存分析任务和本机学习数据。请备份后升级，不要直接降级。升级后请彻底退出并重启抖音，让模块和接收端使用相同版本。Android 15 及以上仅在用户刚点击保存、当前界面仍可见、尚未取得接收端时尝试一次临时接收。接收端核对宿主身份、版本及授权，未确认受理时请先查看队列。不会对结果未知的请求自动再次提交。若系统已强行停止应用，先手动打开 DouFusion。应用仍从桌面图标打开，主任务默认不在最近任务中显示。原生接收器按需接单，持久队列负责恢复已受理任务。后台空闲时没有周期性下载任务，已接受的下载继续遵守系统前台服务和通知规则。

设置的最近下载耗时对本次进程内完成的抖音保存显示「点击到入库」和「点击保存到完成」。前者截止于相册发布与事务完成，后者还包括原件保留处理和完成通知调用。独立解析、手动重试和跨进程恢复缺少原始点击时刻时只显示已知阶段。并发任务的分项耗时会重叠。进度通知排入单线程队列，首尾通知等待只计提交首条与等候末条返回的耗时，通知线程空闲 5 秒后退出。

选择最高画质时，独立链接解析也比较直接播放地址提供的明确尺寸。在已有码率档位之外，长边更大且短边不缩小的无水印候选可优先使用。实际下载取决于授权来源、可播放性和源端提供的档位。原图和实况两项原件均不做放大或重编码。

应用内原件沿用 1.1.10 的 noBackupFilesDir/library-originals 目录，不迁移原有媒体。只删记录保留所有文件，可从「设置 → 下载与抖音接入设置 → 查看已保留原件」访问。连同文件删除需要确认，并检查其他记录的引用。重下时同位置且字节完全一致的副本会重新关联，内容不同的旧副本留在原件列表。应用内副本不受相册密码保护，卸载、清除应用数据或明确清理副本会删除副本。

FlClash 固定提交为 `3a209900f81149df978c3daa5052bc05b38975d1`，Prism UI 固定提交为 `cae9a43572bddb9b20b9350ef7fde3f434a758c7`。许可证和署名见 `LICENSE`、`licenses/` 与 `library_ui/vendor/prism_ui/NOTICE`。

## 手机本机分析

构建机使用 Python 3.12 独立虚拟环境，在项目根目录执行。网络仅用于获取公开依赖。依次运行两个脚本。它们按 tools/model231.json 和 tools/models240.json 验证下载的文件并生成本地向量。权重和 ONNX Runtime 留在被 Git 忽略的 .models 目录。已有完整缓存时，第二条模型命令可以省略 --fetch。

~~~sh
python -m pip install numpy onnxruntime==1.24.3 tokenizers==0.22.2
python tools/model231.py
python tools/models240.py --fetch
~~~

模型来源还包括 [Marqo-FashionCLIP](https://huggingface.co/Marqo/marqo-fashionCLIP) 和 [SegFormer B0 Clothes](https://huggingface.co/Xenova/segformer_b0_clothes)。使用和分发模型前请核对对应模型卡及许可。公开源码不附带模型权重、签名凭据和个人标注。

模型使用 [SigLIP 2](https://huggingface.co/google/siglip2-base-patch16-224) 的 [量化模型](https://huggingface.co/onnx-community/siglip2-base-patch16-224-ONNX/tree/dedd1e35000301332db9d8d769b3c0f9d5af72ad)，按 Apache 2.0 提供。[ONNX Runtime](https://github.com/microsoft/onnxruntime) 使用 MIT 许可。构建时生成的模型与运行库随应用安装，手机无需另行下载。运行 Android 合成图片测试前安装 pillow 和 opencv-python-headless，然后执行 python tools/objects231.py，把 app/build/offline231/test 内 test0.jpg 至 test6.jpg 放入 app/src/androidTest/assets/df231，仅用于实验包。请勿提交本机素材、模型文件、密钥或诊断数据。
