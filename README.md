# DouFusion Personal Edition 2.0.1

[下载签名 APK](https://github.com/caoyiming992-crypto/DouFusion/releases/latest) · [构建与兼容](BUILD-媒体库.md) · [English](README.en.md)

DouFusion 是 Android 本地媒体库。支持按博主、作品类型和收藏夹浏览视频、图片、混合图集与实况照片。独立应用采用 Flutter 和 Prism UI，下载、文件校验、Room 数据库及可选的 LSPosed 接入由原生 Android 模块提供。

仅保存本人拥有或获准保存的内容。应用内保留的原件副本独立于系统相册，移入私密相册不会同时加密应用内的副本。只删记录会保留原件，卸载或清除数据会移除应用私有副本。

## 2.0.1 更新

- **保存与恢复**。下载时同步检查媒体结构，减少重复读盘。实况保留静态原图和动态原件，封装文件单独生成。相册写入、原件保留、入库与中断恢复分别记录，失败后重试能复用身份和内容都匹配的文件。
- **评论区**。优先处理 40.6.0 的图片长按、全屏切换、菜单复用和多图选择。再次确认当前评论和图片，避免错存上一条。
- **后台接收**。用户点保存后优先走原生接入。授权有效但系统没有接通后台时，符合前台条件的操作会尝试一次临时接收。不会为了接单常驻 Flutter 界面。强行停止后请手动打开应用。
- **资源管理**。可按下载时间、发布时间、文件大小正反向排列，并记住布局。收藏夹与标签在各自分组里拖动排序。只移除记录会保留应用内已有原件，重下出现不同版本时旧副本仍可从设置查看。
- **诊断**。点开最近一次下载耗时，查看从保存到完成的用时以及请求、相册创建、写入、校验和通知等分段。

完整更新说明和安装包校验值见 [v2.0.1](https://github.com/caoyiming992-crypto/DouFusion/releases/tag/v2.0.1)。

## 运行条件

Android 安装包，应用包名 `org.doufusion.personal`，versionCode `24`。最低安装系统为 Android 14（API 34）。支持列表按版本和版本码精确配对。41.6.0 为试验适配，尚未在该宿主验证分享、长按和评论入口。

| 项目 | 固定适配目标 |
| --- | --- |
| 抖音包名 | `com.ss.android.ugc.aweme` |
| 抖音 versionName | `40.6.0` / `41.6.0` |
| 抖音 versionCode | `400601` / `410601` |
| 宿主架构 | ARM64 |
| 目标真机 | 小米 14 Ultra、HyperOS 4、Android 17 |
| 本轮验证环境 | Android 17 模拟器。本轮未连接小米真机。 |

## 安装和启用

1. 安装 `DouFusion-Personal-Edition-2.0.1-ARM64.apk` 并打开。可以用原签名覆盖旧版。首页「解析链接」可进入独立链接解析。
2. 进入**设置 → 下载与抖音接入设置 → 授权当前安装的抖音**。先核对当前是可信来源的指定版本，再确认弹窗中的版本和签名摘要。这是跨应用接入的一次性设置。
3. 在 LSPosed 管理器中启用 **DouFusion Personal Edition**，只勾选正式版 **抖音**（`com.ss.android.ugc.aweme`）。强制停止抖音后重新打开。
4. 选用自己拥有或获准保存的作品。分享面板中点 **DouFusion 保存**，视频长按菜单中点 **DouFusion 无水印保存**。只有明确点击模块的保存入口才会提交下载。授权完成后可直接从桌面打开抖音。升级本模块后请强制停止并重新启动抖音一次，让宿主加载新代码。后续用户点击保存会按需启动下载应用的后台组件。
5. 长按评论图片，或打开评论图片查看器后选择 **DouFusion 保存**。若当前为多图评论且能确认图片列表，但无法判断当前页，请在弹出的列表中选定要保存的图片。评论已切换或来源不可确认时请重新打开该条评论。
6. 在首页「下载队列」查看进度、失败详情或重试任务。通知开关控制各条任务的进度和完成提示，系统仍会显示前台服务运行状态。只有用户提交过的任务才会进入下载与恢复流程。
7. 在「资源」长按作品进入多选，可加入收藏夹、分享、删除。仅删除记录和同时删除文件是不同操作。请先确认文件和备份状态。
8. 点击已保存作品查看本地详情和预览。资源页可按媒体类型、博主或日期筛选。混合图集中的静态和实况资源仍按原顺序保存。若相册文件被移动，可重新关联，或使用此前保留的应用内原件。

## 兼容诊断与实况照片

- 点按队列中的失败任务可以查看完整错误。设置中也可以查看最近一次保存的失败详情。

- 设置中的「最近一项下载耗时」显示宿主媒体解析、接入查询及提交、等待调度、请求及收包、校验、写入、实况封装、数据库和通知等阶段。只保留最近一项的本地结果。

- 诊断页显示实际抖音版本和最近模块响应。注册到回调表示加载到候选入口，面板出现、真实媒体下载、系统相册播放和性能仍需分别确认。
- 如果设备上的抖音不是表中版本，应用会禁止接入，此时可继续使用独立链接解析。
- 图集保留顺序，任务没有固定张数上限。局部失败时可从下载队列重试，地址可验证一致的暂存文件会自动复用。未完成的图集保持失败状态。实况始终保留来源提供的静态原件和动态原件。满足封装条件且设置已启用时，额外生成 JPEG Motion Photo。小米相册的系统级实况播放有待真机验收。
- 照片和实况优先选择宿主明确标注的无水印地址。旧版保存的带印图片可从原作品重新保存。缺少可用原图或无水印动态源时，应用会显示失败原因。
- 普通视频只有在系统可读并匹配解码器时才记为完成。失败记录可重试。媒体地址过期时，从原作品再次点击模块保存可刷新来源。
- 可在 LSPosed 取消抖音作用域后重启抖音，也可在 DouFusion 关闭接入。记录和文件仍由独立应用管理。
- 原位覆盖更新需使用本次相同的签名证书。源码 ZIP 包含构建材料，签名私钥不随源码分发。

## 源码与许可证

| 上游 | 固定提交 | 使用与署名 |
| --- | --- | --- |
| [Dou+，ldykxmm](https://github.com/ldykxmm/dou-plus/tree/f1eda1c3725ab2db46809133ad7777786df088ce) | `f1eda1c3725ab2db46809133ad7777786df088ce` | 上游 README 标注 MIT。移植保存入口布局和下载专用路径规则，保留上游声明与署名。 |
| [DYDownloader，halcyra](https://github.com/halcyra/DYDownloader/tree/f11ad5331c3dec6bb9c36a31bb554c4f82c34342) | `f11ad5331c3dec6bb9c36a31bb554c4f82c34342`（v0.0.7） | GPL-3.0。复用 UI、解析器、下载器、Room、预览和 Motion Photo 写入。 |
| [FreedomPlus，hsien926、原基座及贡献者](https://github.com/hsien926/FreedomPlus/tree/480a8ab47cde4ead701643b7347cb468825edbce) | `480a8ab47cde4ead701643b7347cb468825edbce` | GPL-3.0。参考 40.6.0 启动、媒体字段、评论图片浏览器及真机回归经验。 |
| [DouAi，yudigaga](https://github.com/yudigaga/DouAi/tree/e8ca581b364bd30aaf851e074464d1c511a18590) | `e8ca581b364bd30aaf851e074464d1c511a18590` | 仅交叉核对该宿主的类名和方法签名，未引入其程序代码。 |

整合项目依 GPL-3.0 提供。源码 ZIP 和 APK 均保留上游许可证说明。Xposed API 为编译期依赖，运行时由框架提供。

界面使用 [FlClash](https://github.com/chen08209/FlClash/tree/3a209900f81149df978c3daa5052bc05b38975d1) 和 [Prism UI](library_ui/vendor/prism_ui/NOTICE)。详见 [许可证和署名](licenses/)。

## 从源码构建

使用 JDK 21、Flutter stable 3.50.1、Android SDK 36 和 NDK 28.2.13676358。请先阅读 [构建说明](BUILD-媒体库.md)。Linux 和 macOS 可在仓库根目录运行以下命令。

```sh
(cd library_ui && flutter pub get && flutter analyze --no-pub && flutter test --no-pub && flutter build aar --no-debug --no-profile --target-platform android-arm64,android-x64 --no-pub)
./gradlew -Parm64Only=true :app:testReleaseUnitTest :app:lintRelease :app:assembleRelease
```

[GitHub Actions](.github/workflows/android.yml) 执行测试并生成未签名安装包。原签名 APK 通过 Releases 单独发布。升级请直接覆盖安装。自行签名的构建无法覆盖不同证书的安装包。
