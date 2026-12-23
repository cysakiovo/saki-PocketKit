# 开发与构建

面向要改代码、重新打包或发布更新的开发者。访客向说明见仓库首页 [README.md](../README.md)。

## 环境要求

| 组件 | 版本 | 说明 |
| --- | --- | --- |
| JDK | 17 | `tools/setup_env.sh` 会装 |
| Gradle | 8.9 | 同上；也可直接用仓库自带 wrapper |
| Android SDK | compileSdk 35 / targetSdk 35 / minSdk 24 | 需要 build-tools 35.0.0（发布脚本默认用 `/opt/android-sdk/build-tools/35.0.0/aapt2`） |
| Android Gradle Plugin | 8.6.1 | 根 `build.gradle.kts` |
| Kotlin / Compose 插件 | 2.0.21 / 2.0.21 | 根 `build.gradle.kts` |
| NDK | 26.1.10909125 | `app/build.gradle.kts` 的 `ndkVersion` |
| CMake | 3.22.1 | `externalNativeBuild.cmake.version` |

依赖仓库镜像见 `settings.gradle.kts`（阿里云优先：google / public / gradle-plugin，再回落 `google()` / `mavenCentral()`）。`rootProject.name = "saki-PocketKit"`，模块 `:app`。

主要依赖（`app/build.gradle.kts`）：media3-exoplayer / -hls / -ui / -transformer / -effect / -common 均 1.5.1、okhttp 4.12.0、gson 2.11.0。

## 目录结构

仓库按「应用源码 / 原生层 / 资源 / 工具脚本 / 文档」五块组织；Kotlin 源码按功能分包，不按页面分包。

### 仓库根

| 路径 | 内容 |
| --- | --- |
| `README.md` / `README.en.md` | 首页（简中 / 英文），含项目结构速览 |
| `CHANGELOG.md` | 变更记录 |
| `DECISIONS.md` | 关键取舍记录（编号 D-xx） |
| `CONTRIBUTING.md` / `SECURITY.md` / `PRIVACY.md` | 贡献方式、漏洞上报、隐私说明 |
| `LICENSE` / `THIRD_PARTY_LICENSES.md` / `docs/BORROWED.md` | GPL-3.0（自 1.8.0 起；1.0.1 及更早为 MIT）/ 第三方许可 / 迁入与参考来源 |
| `docs/` | 文档，索引见 [docs/README.md](README.md) |
| `tools/` | 构建、发布、校验、原生主机测试脚本 |
| `.github/` | CI、Dependabot、Issue 模板 |
| `app/` | Android 应用模块（Kotlin + Jetpack Compose） |
| `build.gradle.kts` / `settings.gradle.kts` / `gradle.properties` / `gradlew` / `gradlew.bat` | Gradle 构建入口与 Wrapper |

### Kotlin 源码（`app/src/main/java/com/saki/videocut/`）

根目录三个文件：

| 文件 | 职责 |
| --- | --- |
| `MainActivity.kt` | 入口 Activity：Compose 根、语言切换、系统栏 |
| `AppState.kt` | 全局 UI 状态（`UiState`）、任务模型（`TaskProgress` / `TaskKind`）、页面与底部标签枚举 |
| `AppViewModel.kt` | 业务编排：解析、下载、剪辑、补帧增强、更新、后台任务、诊断 |

各包：

| 包 | 职责 | 关键文件 |
| --- | --- | --- |
| `model/` | 数据模型与平台枚举 | `VideoModels.kt`、`Platform.kt` |
| `data/` | 本地持久化与文件落地 | `LocalFileStore.kt`、`MediaStoreSaver.kt`、`HistoryStore.kt`、`HistoryQuery.kt`、`SettingsStore.kt`、`SecretCipher.kt` |
| `bili/` | B 站专用：接口、WBI 签名、解析、下载、字幕 | `BiliApi.kt`、`BiliHttp.kt`、`BiliParser.kt`、`Wbi.kt`、`FileDownloader.kt`、`SubtitleApi.kt` |
| `extract/` | 平台解析：20 个专用解析器 + 通用网页 + WebView 兜底 + 不支持平台提示 | `Registry.kt`、`ExtractorHub.kt`、`Extractor.kt`、`ExtractHttp.kt`、`MediaProbe.kt`、`GenericExtractor.kt`、`WebViewExtractor.kt`、`WebViewSniffer.kt`、`UnsupportedExtractor.kt`、各平台 `*Extractor.kt` |
| `media/` | 下载合并、剪辑导出、截帧、完整性检查 | `HlsDownloader.kt`、`Muxer.kt`、`VideoEditor.kt`、`EditSpec.kt`、`FrameGrabber.kt`、`MediaIntegrity.kt`、`LocalVideoInfo.kt` |
| `enhance/` | 补帧 / 超分管线与前台服务 | `EnhanceService.kt`、`EnhancePipelineImpl.kt`、`EnhanceNative.kt`、`VideoDecoder.kt`、`VideoEncoder.kt`、`ModelInstaller.kt`、`EnhanceConcurrency.kt`、`EnhanceGuard.kt`、`EnhanceWakeLock.kt`、`EnhanceTuning.kt`、`EnhanceTypes.kt`、`EnhanceException.kt`、`SceneDetector.kt`、`PixelConvert.kt`、`ForegroundTypes.kt` |
| `update/` | 应用内更新（三源、签名清单验签、APK 签名证书/轮换校验、SHA-256、断点续传） | `UpdateManager.kt`、`UpdateConfig.kt`、`UpdateModels.kt`、`UpdateManifest.kt` |
| `util/` | 报错归类、诊断导出、语言、缓存 | `ErrorCatalog.kt`、`DiagnosticsShare.kt`、`DiagnosticsCollector.kt`、`LocaleManager.kt`、`CacheCleaner.kt` |
| `ui/` | Compose 页面与组件 | 见下表 |

`ui/` 分工：

| 文件 | 内容 |
| --- | --- |
| `AppShell.kt` | 导航骨架（底部栏 / 可收起侧边栏）、页面切换动画、后台任务悬浮块叠加 |
| `HomeScreen.kt` / `FilesScreen.kt` / `HistoryScreen.kt` / `ProfileScreen.kt` | 首页、本地文件、历史、我的（含关于） |
| `PlayerScreen.kt` / `EditorScreen.kt` / `EnhanceScreen.kt` | 在线播放、剪辑、补帧增强 |
| `video/VideoModeHost.kt` / `filemode/FileModeHost.kt` / `live/LiveModeHost.kt` / `photo/PhotoModeHost.kt` | 四个模式的页面入口（1.8.0 起「工具」页下线，`ToolsScreen.kt` 已删） |
| `SettingsScreen.kt` / `PersonalizeScreen.kt` | 设置、个性化 |
| `ErrorPanel.kt` | 报错面板：结论 → 原因 → 步骤 → 可折叠技术细节 → 复制 / 下载诊断 |
| `TaskFloat.kt` | 后台任务悬浮块：进度环、拖拽、边缘吸附 |
| `AppDialogs.kt` / `SubtitleDialog.kt` | 公告 / 安全声明 / 更新 / SESSDATA 引导弹窗、字幕弹窗 |
| `CommonComponents.kt` / `RemoteImage.kt` / `ScrollHint.kt` / `PersonalizePrewarm.kt` | 通用组件、封面加载、滚动提示、预热 |
| `Theme.kt` / `BackgroundPalette.kt` / `ColorPicker.kt` | 主题与背景层、调色盘 |
| `PlatformBadge.kt` / `PlatformNames.kt` | 平台图标与平台名称 |

### 资源、原生层与测试

| 路径 | 内容 |
| --- | --- |
| `app/src/main/AndroidManifest.xml` | 权限、前台服务、`androidx.core.content.FileProvider`（路径配置 `res/xml/file_paths.xml`） |
| `app/src/main/res/values*/` | 文案按模块拆分：`strings.xml`、`strings_app/about/backend/batch/egg/errors/filemode/home/live/misc/mode/photo/player/settings/splash/splash_ui/task/vm.xml`；`values-en`、`values-ja`、`values-zh-rTW` 分别是英文、日文、繁体中文；另有 `colors.xml`、`themes.xml` |
| `app/src/main/res/drawable-nodpi/plat_*.png` | 各平台真实 App 图标（徽标） |
| `app/src/main/res/drawable-nodpi/ic_splash_wordmark_0..2.png` | 2.1.1 开屏新字标三段（saki- / Pocket / Kit），取自站点生成 SVG 的分组渲染；母版与重生成参数见 `docs/brand/README.md` |
| `app/src/main/res/drawable/ic_launcher_*.xml` + `mipmap-*` | 启动图标：前景/单色层为矢量（口袋 + 三色工具条），背景为炭黑渐变，`mipmap-*dpi` 为旧系统 PNG，`mipmap-anydpi-v26` 自适应图标；旧蓝紫插画图标已退役 |
| `app/src/main/assets/enhance/` | 随包模型（rife-v4.6 约 11 MB、realesr-general-x4v3 约 2.4 MB） |
| `app/src/main/cpp/` | 原生推理层：`enhance_jni.cpp`（JNI 桥）、`enhance_core.*`、`realesrgan.*`、`enhance_host_test.cpp` / `enhance_golden_test.cpp`（主机测试）、`testdata/`、`CMakeLists.txt`、`gen_shader_header.cmake`、`third_party/ncnn/`（预编译静态库） |
| `app/src/test/` | JVM 单测（`extract` / `media` / `bili` / `data` / `util` / `filemode/download` / `update`）与离线样本 `resources/<平台>/` |
| `app/src/androidTest/` | 真机仪器测试（启动冒烟与下载冲突弹窗），产物由 CI 构建后经 ADB 在 OPPO K12 执行 |

### tools/ 与 .github/

| 路径 | 内容 |
| --- | --- |
| `tools/setup_env.sh` | 安装 JDK 17 + Gradle 8.9 + Android SDK 35 |
| `tools/build.sh` | 构建 APK 到 `dist/`（debug / release） |
| `tools/typecheck.sh` | 纯 JVM 快速类型检查（不碰 gradle build 目录） |
| `tools/update_manifest.py` | 生成并离线签名 schema 2 更新清单（`version.json`），三个发布脚本共用 |
| `tools/publish_github.py` / `tools/publish_oss.py` | 调用统一签名工具生成 version.json 并发布 GitHub Release / 阿里云 OSS |
| `tools/publish_update_server.sh` / `tools/gh_app_token.py` / `tools/build_env.sh` | 发布入口、GitHub App 取 token、环境变量 |
| `tools/ci_artifacts.py` | 只读获取 Actions 运行列表 / 日志 / artifact（不再回推 ci-logs / ci-artifacts 分支） |
| `tools/install-to-phone.sh` | adb 安装到手机 |
| `tools/check_r8_mapping.py` / `tools/verify_binaries.sh` | 映射检查、入库二进制 SHA-256 校验（清单 `docs/binaries.sha256`） |
| `tools/native-host/` | 原生层主机测试：`build_ncnn.sh`、`check_isa.sh`、`gen_golden.sh`、`ppm2png.py`、`run_host_test.sh` |
| `.github/workflows/ci.yml` / `release.yml` / `native-host.yml` | 分支 CI（只读权限、上传 artifacts）、tag 签名发布、原生主机测试 |
| `.github/dependabot.yml` / `.github/ISSUE_TEMPLATE/` | 依赖更新、Issue 模板 |

## 构建

```bash
bash tools/setup_env.sh     # 首次
bash tools/build.sh          # 本地调试产物 dist/saki-PocketKit-<版本>-debug.apk
bash tools/build.sh release  # 需 keystore，见「应用内更新与签名」
```

> 正式对外发布只接受 GitHub Actions `Release APK` workflow 在 `v*` tag 上产出的签名 release 包；docs 里本地构建命令仅用于开发验证。本手机环境禁止本地 Gradle 构建，统一推送由 CI 编译。

- `tools/build.sh [debug|release] [额外 gradle 参数...]` 会先 `source tools/build_env.sh`，产物复制到 `dist/`（文件名带版本号）。
- release 缺签名配置时打印提示并 `exit 2`。
- 产物 `dist/saki-PocketKit-<版本>-debug.apk` 为 debug 签名，可直接装到手机（需允许「安装未知来源应用」）。

## 测试

```bash
# JVM 单测 + lint + 构建（CI 同款；本手机环境禁止本地 Gradle）
./gradlew --no-daemon :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease
```

- 单测覆盖：下载调度/保存事务/续传策略/临时清理（`filemode/download`、`bili`）、更新清单验签/证书轮换（`update`）、HLS 解析/AES/续传与播放器生命周期（`media`）、增强上限（`enhance`）等；`UpdateManifestTest` 含 Python ↔ Java 跨语言验签向量。
- 仪器测试（`app/src/androidTest`）：`MainActivityLaunchTest`（冷启动冒烟）、`TaskConflictDialogTest`（下载冲突弹窗）。CI 在 `ci.yml` 里构建 `app-debug-androidTest.apk` 并随 artifact 上传；在已连接真机上安装 debug APK 与 test APK 后执行 `adb shell am instrument -w com.saki.pocketkit.test/androidx.test.runner.AndroidJUnitRunner`，不依赖本地 Gradle。详细命令见仓库提交/与本机 CI 取证记录。
- 真机手测清单（系统适配/需真实网络的路径）见 [release-process.md](release-process.md) 的发布前检查。

辅助：`bash tools/typecheck.sh [输出目录]` 只编译 `model/` + `extract/` + `bili/` + `media/HlsDownloader.kt`（这些不碰 Android API），不动 gradle build 目录，多个代理可同时跑。脚本按脚本所在位置推导仓库根目录，依赖缓存目录与 Gradle 安装目录可用 `KTLIBS` / `GRADLE_HOME` / `ANDROID_JAR` 环境变量覆盖（未设置时用作者构建机上的默认值），换机器需自行调整。

## 原生层（NDK / CMake）

- 入口：`app/src/main/cpp/CMakeLists.txt`，由 `app/build.gradle.kts` 的 `externalNativeBuild` 驱动，CMake 版本 3.22.1。
- `app/src/main/cpp/` 内容：`CMakeLists.txt`、`enhance_core.cpp` / `.h`、`enhance_jni.cpp`、`enhance_log.h`、`gen_shader_header.cmake`、`libcxx_hash_memory_shim.cpp`、`realesrgan.cpp` / `.h`、`third_party/{ncnn,rife-ncnn-vulkan}`、`THIRD_PARTY_LICENSES.md`。
- ncnn 依赖：`ncnn_DIR` 默认指向 `third_party/ncnn/${ANDROID_ABI}/lib/cmake/ncnn`，仓库里带的是 `arm64-v8a` 预编译包；主机侧构建可用 `-Dncnn_DIR=<host pkg>/lib/cmake/ncnn` 覆盖。
- 编译参数（`app/build.gradle.kts:84-102`）：
  - `cppFlags += "-O2"`——debug 默认 `-O0` 时推理慢到不可用，所以 debug 包也强制 `-O2`；
  - `arguments += "-DENHANCE_ENABLE_VULKAN=OFF"`——Vulkan 真机路径尚未验证，完全跳过 GPU 初始化，避免 native 崩溃绕过 CPU 回退；
  - `arguments += "-DENHANCE_LINK_VULKAN=OFF"`——不把 `libvulkan.so` 写进 `DT_NEEDED`。
- CMake 选项：`ENHANCE_ENABLE_VULKAN`（默认 OFF）、`ENHANCE_LINK_VULKAN`（默认 ON，被 gradle 覆盖为 OFF）。**当前发布构建因此完全走 CPU 推理**；源码层面保留 Vulkan 路径（`EnhanceNative.BACKEND_VULKAN`），补帧/增强页的「后端」一行会显示 `CPU` 或 `Vulkan`。
- SPIR-V：`gen_shader_header.cmake` 把 `.comp` 转成十六进制数组头文件，真正的 SPIR-V 编译在运行时由 ncnn `compile_spirv_module` 完成，构建期不需要 `glslangValidator`。
- ABI：`abiFilters += listOf("arm64-v8a")`，只打包 arm64。
- 排查原生崩溃时先看 `adb logcat -s EnhanceNative`（tag 见 `enhance_log.h`）；库加载失败会抛「原生推理库加载失败：…」。

## 补帧与画质增强

- 入口：本地文件列表里的「补帧/增强」，独立页面（`ui/EnhanceScreen.kt`），后台服务 `enhance/EnhanceService.kt`。
- 补帧：RIFE v4.6，任意 t 插帧（t≈0 输出帧 a、t≈1 输出帧 b，w/h 必须为偶数），镜头切换自动复制帧，目标帧率须高于源帧率且在 24–120 之间（自定义默认 60）。
- 超分：Real-ESRGAN `realesr-general-x4v3`，模型内部固定 4x 再缩放到目标倍率，倍率 1.5x / 2.0x，可关闭；超分时可开「去噪」（相邻帧融合）。
- 管线：MediaCodec 解码 → 纯 Kotlin YUV/RGB 转换 → ncnn 推理 → MediaCodec H.264 编码，音轨原样拷贝；旋转 90/270 时输出宽高交换。
- 输出上限：长边 ≤ 3840、短边 ≤ 2160（`EnhancePipelineImpl.fitsOutputFrameLimit`）；横屏 3840×2160 与竖屏 2160×3840 都放行，超长边或超短边拒绝并提示。
- 内存预算：`enhance/EnhanceGuard.kt` 是纯 Kotlin 守卫（无 Android 依赖，可 JVM 单测），默认预算 `ENHANCE_DEFAULT_BUDGET_BYTES = 384 MB`，按像素估算原生与 Kotlin 侧占用，超预算直接抛中文异常拒绝执行。阈值是按代码推的上界，真机 OOM 只能真机验证。
- 发热保护：`THERMAL_STATUS_SEVERE` 时每帧降速，`CRITICAL` 时每 5 秒复查，最多等 60 秒。
- 模型：随包放在 `app/src/main/assets/enhance/`，首次使用拷到应用私有目录（合计约 13 MB）。
- 任务开始前跑 10 帧微基准估算耗时；可勾「只处理前 5 秒」预览效果。
- 结果另存为新文件；输出与输入同路径时直接拒绝，不会覆盖原视频。

## 备注

- 本地文件播放用 `DefaultDataSource.Factory(context, http)`，不要用 `DefaultHttpDataSource`（不支持 file://）。
- 解析器里的 `Regex` 改完要跑一次 class-init 冒烟，编译通过不代表正则合法。
- 高清晰度（1080P 及以上）、字幕与部分接口需要登录态：在「我的」页填入浏览器里的 `SESSDATA` Cookie；无登录态最高 480P，且字幕轨列表为空（`bili/SubtitleApi.kt`：带上有效 SESSDATA 才会给出 `subtitle_url`）。
- 播放地址按四层兜底依次尝试（`bili/BiliApi.kt` 的 `fetchPlay`）：
  1. `/x/player/wbi/playurl` + wbi 签名（`bili/Wbi.kt`）+ 浏览器 UA；
  2. `/x/player/playurl` + 浏览器 UA；
  3. `/x%2Fplayer%2Fplayurl`（编码路径）+ okhttp UA；
  4. durl 兜底 `fnval=1&platform=html5&high_quality=1`。
  实测门槛是 UA 不是签名：okhttp UA 走普通 playurl 一律 412。
- 剪辑内核仍用 media3 Transformer；调研过 11 个开源安卓剪辑项目，均无「作者授权内置」表述且多数带 GPL/AGPL 或许可自相矛盾，故未内置，调研笔记由作者在仓库外维护。
- 未完整下载的 mp4/m4v/mov/m4a 在本地页显示红色提示（`media/MediaIntegrity.kt` 逐个读顶层 box）。
- 个性化设置、SESSDATA 双份写入新旧两份 SharedPreferences 并全部 `commit()`，升级不丢。

## 应用内更新与签名

### 更新机制

- 三源（`update/UpdateConfig.kt` 的 `UpdateSource`）：`MIRROR`「国内镜像」（`https://ghfast.top/` 前缀）、`DIRECT`「GitHub 直连」、`OSS`「阿里云 OSS 兜底」；未识别的源 id 回落 `MIRROR`。默认从镜像起步，验签或网络失败按链换源；`OSS` 有 24 小时冷却，仓库路线不冷却。
- 清单是签名 schema 2 `version.json`（格式见 [update-manifest.md](update-manifest.md)）：外层 `schema`/`keyId`/`payload`/`sig`，`sig` 为离线 ECDSA P-256 / SHA-256 对 `payload` 原始 UTF-8 字节的签名。客户端只信任验签后的 `payload`（`versionCode`、`versionName`、`assetName`、`sha256`、`size`、`changelog`、`force`）；顶层 `apkUrl` 等旧字段仅为 ≤2.1.2 客户端保留。
- 下载地址不用清单里的任意 URL，而按**实际源**用 `base + payload.assetName` 重拼；OSS 源把 `.apk` 映射为 `.zip`（阿里云默认域名禁止分发 `.apk`）。`assetName` 只允许 `saki-PocketKit-*.apk` 安全文件名。
- 下载落到 `cacheDir/update/<assetName>` 的 `.part`，断点续传（206 追加、200 重写、416 按长度判定/重来），全部完成后校验 SHA-256 与已签名 `size`；跨源续传哈希不符时从头重下一次。`download` 入口再次拒绝 `versionCode <= 当前版本`，首页/设置页用已验签版本展示「已是最新」。
- 安装前校验 APK 的**当前签名者**（API 28+ `apkContentsSigners`，低版本 `signatures`）与 v3 lineage：
  - 2.1.3 过渡期允许 `{旧 debug 证书, 新 release 证书}`（见 `UpdateManager.ALLOWED_SIGNER_SHA256`）；当前签名者相同直接通过；
  - 当前签名者不同时，仅 Android 9+（API 28）、单签名者、候选为新的 release 证书且其 `signingCertificateHistory` 含安装者当前证书时通过；否则返回 `NEEDS_REINSTALL`，提示卸载重装；
  - 允许集合在 2.2.0 仍保留 legacy+new：Android 7/8 的 v2 兼容签名必须用旧证书；Android 9+ 安装新证书后，旧证书候选会因“签名者不同且候选不是新证书”被拒绝，不能通过删除 legacy 来加强 9+ 安全。平台限制见 [release-process.md](release-process.md)。证书指纹：旧 debug `b26ca3d5…e295`，新 release `2d8cb50f…e137`。
- 旧 `update.host` 自建通道已退役，当前构建不再通过 `BuildConfig.UPDATE_HOST` 形成主更新链路；三源仍以 GitHub Releases 为主、OSS 为兜底。
- 明文白名单由 `app/build.gradle.kts` 的 `GenerateNetworkSecurityConfig` 统一读 `app/cleartext-hosts.txt`（`*.domain` 表示含子域），不再保留手写 `res/xml/network_security_config.xml`；基础配置默认禁明文，只放行解析器与直播所需域名。

### 测试与发布

- 单测：`UpdateManifestTest`（验签、篡改、字段/assetName 校验、跨语言测试向量）、`UpdateSourceTest`（各源 URL、OSS `.zip`、回落链）、`UpdateSignatureTest`（API 27/28、lineage、多签名者、轮换拒绝）、`UpdateTest`（解析、版本门槛）。CI 运行 `testDebugUnitTest`。
- 发布前：在可信机器导出仓库外的密钥环境变量，运行 `tools/update_manifest.py self-test` 与 `verify`；不要将清单私钥放进仓库或 CI。
- APK 签名不在 CI 进行：tag 触发 `.github/workflows/release.yml` 只构建 unsigned release APK，下载后用可信机器上的 `tools/sign_release_apk.py` 加离线密钥签名并验证证书/非 debuggable；完整步骤见 [release-process.md](release-process.md)。
- 发布脚本：
  - `GITHUB_TOKEN=... UPDATE_MANIFEST_SIGNING_KEY=/outside/key.pem python3 tools/publish_github.py <signed-apk> [说明]`；
  - `OSS_AK_ID=... OSS_AK_SECRET=... OSS_BUCKET=... OSS_ENDPOINT=... UPDATE_MANIFEST_SIGNING_KEY=... python3 tools/publish_oss.py <signed-apk> [说明]`；
  - `tools/publish_update_server.sh` 仅历史自建服务器用，同样调用统一签名工具。
- 两个脚本生成的清单顶层 `apkUrl` 不同（OSS `.zip`），`payload` 字段相同并各自签名；都只接受离线清单私钥，不内置口令。
- 版本号：`app/build.gradle.kts` 的 `versionName` / `versionCode` 同步递增；当前正式版 `2.2.0` / `10`（2.1.3 为签名迁移过渡版）。

## 第三方许可

- 补帧 / 超分相关组件的许可全文见 `THIRD_PARTY_LICENSES.md`（ncnn BSD 3-Clause、rife-ncnn-vulkan MIT、Practical-RIFE MIT、Real-ESRGAN BSD 3-Clause、realesrgan-mobile MIT）；原生层另有一份 `app/src/main/cpp/THIRD_PARTY_LICENSES.md`。
- 应用内「我的 → 关于 → 鸣谢名单」列出了全部参考过的仓库与作者，README 的鸣谢表与之逐项一致。

## 入库二进制（来源 / 版本 / SHA-256）

仓库随包分发的第三方二进制只有下表这些。完整清单在 `docs/binaries.sha256`（`sha256sum -c` 兼容格式），用 `bash tools/verify_binaries.sh` 校验：清单与实际文件不一致、清单里有仓库中不存在的文件、或有入库二进制没登记，都会报错并返回非 0。更新二进制后跑 `bash tools/verify_binaries.sh --update` 重写清单，并同步本表。

| 文件 | 来源 | 版本 / 大小 | SHA-256 |
|---|---|---|---|
| `app/src/main/cpp/third_party/ncnn/arm64-v8a/lib/libncnn.a` | Tencent/ncnn 官方预编译包 `ncnn-20261020-android-vulkan.zip`（https://github.com/Tencent/ncnn ） | ncnn 20261020，arm64-v8a，11,520,676 B | `d977b8f470af8aa5ff76272b844866f854b5f113b72bd60b9d94ec10d27d97ac` |
| `app/src/main/cpp/third_party/ncnn/arm64-v8a/lib/libglslang.a` | 同上预编译包内附带（KhronosGroup/glslang，包内未标版本号） | 随 ncnn 20261020，6,551,502 B | `598e81ddcef0f9b444bfe838a8801a4a0fb938d74ae059d40a1d455593cf70c3` |
| `app/src/main/cpp/third_party/ncnn/arm64-v8a/lib/libglslang-default-resource-limits.a` | 同上 | 随 ncnn 20261020，52,654 B | `d597d16083a1a964f1bff262787c11305ae5c0f9c95800df2f00c173a9a07b9a` |
| `app/src/main/cpp/third_party/ncnn/arm64-v8a/lib/libGenericCodeGen.a`、`libMachineIndependent.a`、`libOSDependent.a`、`libSPIRV.a` | 同上；四个文件内容相同，都是 1,348 B 的占位桩（只含 `stub.cpp.o`，不含实现代码） | 随 ncnn 20261020 | `59f2285f50ed58f6b32c705f49c72dfcf83ea7b75ce8e454f45a06abe360d251` |
| `app/src/main/assets/enhance/rife-v4.6/flownet.bin` | Practical-RIFE 权重（https://github.com/hzwer/Practical-RIFE ） | rife-v4.6，10,614,320 B | `f334ed2260149ce0188a6dcf049844e8b0cdd912e01cbcfb63553157d2508958` |
| `app/src/main/assets/enhance/rife-v4.6/flownet.param` | 同上 | rife-v4.6，16,532 B | `724569596bcd1e7b9fa50455c604777ebed99746d2ef40aa86e31b5725f1053c` |
| `app/src/main/assets/enhance/realesr-general-x4v3/model.bin` | realesrgan-mobile 的 ncnn 权重（算法出自 Real-ESRGAN，见 DECISIONS.md D-02） | realesr-general-x4v3，2,435,272 B | `8fdd6052f8931091164a570ee7b5c5b2d1dcd991112d464eb9ae1a5b52ece553` |
| `app/src/main/assets/enhance/realesr-general-x4v3/model.param` | 同上 | realesr-general-x4v3，6,339 B | `2611415cdfc93813ca61e3375301139710f02171db991dfd3074a56a960db1d3` |
| `gradle/wrapper/gradle-wrapper.jar` | Gradle 官方 wrapper（版本见 `gradle/wrapper/gradle-wrapper.properties`） | Gradle 8.9，43,504 B | `498495120a03b9a6ab5d155f5de3c8f0d986a449153702fb80fc80e134484f17` |

- 许可：各组件许可见 `THIRD_PARTY_LICENSES.md` 与 `app/src/main/cpp/THIRD_PARTY_LICENSES.md`；glslang 许可全文在 `app/src/main/cpp/third_party/glslang-LICENSE.txt`。
- 不在本清单内：`res/drawable-nodpi/plat_*.png`（平台图标，图片资源，来源清单由作者在仓库外维护）、`app/src/main/cpp/third_party/rife-ncnn-vulkan/`（源码副本，不是二进制）。
- 本批次不改变「第三方二进制随仓库分发」的方式，只补来源 / 版本 / 校验值记录与校验脚本。

## 平台图标与商标

- 平台徽标用的是各平台 App 的真实图标（`res/drawable-nodpi/plat_<id>.png`，来源清单由作者在仓库外维护），仅用于在界面里标识「这个链接来自哪个平台」。
- 图标版权与商标归各平台所有者所有，本项目不主张任何权利；如需公开发布或商用，请自行评估并替换成文字徽标。

## 版本记录

### 0.0.8（2026-12-06）

- 新增抖音独立解析器 `extract/DouyinExtractor.kt`（与 TikTok 不互通，见 DECISIONS D-17），已注册到 `Registry.kt`。
- 本地文件页：未完整下载的 mp4/m4v/mov/m4a 显示红色感叹号与提示（`media/MediaIntegrity.kt` 逐个读顶层 box，12 个单测）。
- 播放页详情卡片改纯色底，不透明度可在「我的 → 个性化」里调（`Appearance.playerInfoAlpha`，默认 0.92）。
- 底部导航指示器滑动动画；首页 ↔ 个性化横向滑入滑出；全 App 可滚动页面右侧滑动提示条（`ui/ScrollHint.kt`）。
- 检查更新冷却按源区分：仓库路线（镜像 / 直连）不设冷却；OSS 每 24 小时一次（记上次实际用到的源，升级后重置）。
- 历史卡片新增「复制链接」「在线预览」；首页「最近解析」点击后回首页并滚到视频详情。
- 公告「今日不再提示」挪到「我知道了」旁；关于页改为 Bug 反馈群与个人开发者说明。
- 置灰清晰度点击弹 SESSDATA 引导（隔行文字教程 + 隐私说明 + 交流群）。
- 补帧/增强与剪辑导出不会覆盖原视频（输出与输入同路径时直接拒绝）。
- 更新通道：0.0.8 已发布到阿里云 OSS（https，`update/saki-VideoCut-0.0.8-debug.zip` + `update/version.json`）。

### 0.0.9（2026-12-06）

- 央视：支持新版 VIDA 页面与专辑分页，2009 年老片封面兜底（9 条真实 URL 实测）。
- YouTube：实现 signatureCipher 解混淆（纯 Kotlin 迷你 JS 解释器解 base.js）；n 参数与 PO token 未实现；本机访问不到 YouTube，只过了离线夹具。
- 皮皮虾：选中档显示真实体积（Range + HEAD 探测）。
- 搜狐：支持 www.sohu.com 文章/视频页，接口固定带 site=2，仍走 m3u8。
- X（Twitter）：一帖多视频按分P建模，可多选批量下载；在线预览与本地播放都能切换分P。
- 解析失败按报错类型弹礼貌的报错弹窗并指引去 QQ 群反馈；进群门槛改为完整填写应用名称 saki-VideoCut（区分大小写）。
- 顶栏/底栏/侧栏去掉分隔线改为轻微变色；平台卡片改回扁平气泡并加展开过渡；首页顶部空隙修复；首页↔个性化改共享轴转场；侧栏与编辑器面板按屏幕尺寸自适应。
- 粘贴框标题不再罗列平台，改为小提示「解析境外视频需自行准备梯子」。
- 鸣谢名单新增 android/snippets（AOSP，Apache-2.0）。

### 1.7.0（已发布）

- 应用版本页：版本号、更新源选择、错误提示集中到「我的 → 应用版本」。
- 更新改三源（GitHub 镜像 / 直连 / 阿里云 OSS 兜底）并支持断点续传（DECISIONS D-20、D-21）；nginx 旧通道退役（D-22）。
- 隐私协议落在仓库 `PRIVACY.md`，安全声明补许可说明与提取限制（D-23；许可口径自 1.8.0 起改为 GPL-3.0，见 D-42）。
- 鸣谢名单上方新增源码仓库地址与复制入口。
- 个性化页预加载。
