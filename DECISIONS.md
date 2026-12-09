# DECISIONS

> 计划书未定义、由执行方按「最保守方案」自行决定的事项记录。每条写：决定 / 原因 / 计划书原文 / 回退方式。
> 计划书：《BiliCut 视频补帧与画质增强 开发计划书》，由作者在仓库外维护，不随仓库分发。

最后更新：2026-12-09

## D-01 入口位置：独立功能项，不并入剪辑页

- 决定：新增独立页面 `Screen.Enhance`（`ui/EnhanceScreen.kt`），入口放在「本地」页每个视频文件的操作里（「补帧/增强」），不并入剪辑页。
- 原因：剪辑页是「导出一次」式的参数面板，补帧/增强是长耗时任务（计划书耗时表：1080p 30→120 可能几十分钟），需要前台服务、微基准、预览 5 秒、取消与断点清理。塞进剪辑页会让现有导出流程承担进度/取消/热降频等额外状态，风险大；计划书本身也写「入口在 FilesScreen 文件操作加『补帧/增强』→ 新界面」。
- 回退：把 `Screen.Enhance` 的调用点从 `AppShell` 改到 `EditorScreen` 顶栏菜单即可。

## D-02 超分模型用 realesr-general-x4v3，不用 realesr-animevideov3

- 决定：超分模型选用 `realesr-general-x4v3`（ncnn 格式）。
- 原因：计划书首选 `realesr-animevideov3`，但其 ncnn 权重在官方仓库 xinntao/Real-ESRGAN-ncnn-vulkan 的 master、tag v0.2.0 / v0.1.3.2、全部 release 资产、git 历史（`git log --all -- models` 无记录）里都不存在，README 也没有下载链接；huggingface.co 在本环境不可达。找到的可用 ncnn 权重来自 IbrahimGhadre/realesrgan-mobile（MIT），文件 `android/ncnn-app/app/src/main/assets/realesr_general_x4v3.ncnn.{param,bin}`。
  - 落地：入库副本 `app/src/main/assets/enhance/realesr-general-x4v3/model.param`（6,339 B，sha256 2611415cdfc93813ca61e3375301139710f02171db991dfd3074a56a960db1d3）、`model.bin`（2,435,272 B，sha256 8fdd6052f8931091164a570ee7b5c5b2d1dcd991112d464eb9ae1a5b52ece553）。
  - 注意：该 param 末段是 `Convolution 0=48 → PixelShuffle 0=4 → Interp upsample_nearest_0 → BinaryOp add_0`，即输出 = PixelShuffle 结果 + 输入最近邻 4x（带残差跳连），与原版 SRVGGNetCompact 纯结构不同，画质须以主机侧验证为准。
- 计划书原文：「RIFE v4 轻量版（任意时间点）；Real-ESRGAN 小模型 realesr-animevideov3 / realesr-general-x4v3」——general-x4v3 在允许列表内。
- 回退：拿到 animevideov3 的 ncnn 权重后，替换 `app/src/main/assets/enhance/realesr-general-x4v3/` 与 `EnhanceNative.UPSCALE_SUBDIR` 常量即可。

## D-03 任意倍率缩放在原生侧自己做

- 决定：模型固定 4x 输出，原生侧再按目标倍率（1.5x / 2x）双线性缩放，不依赖外部 resize 库。
- 原因：Real-ESRGAN-ncnn-vulkan 的 TODO 里「Support further cheap arbitrary resize (e.g., bicubic, bilinear) for the model outputs」至今未实现，原工具只支持固定 4x；不新增第三方依赖。
- 回退：改为先 4x 输出、Java 侧 `Bitmap.createScaledBitmap` 缩放（内存峰值会明显升高，仅在原生侧出问题后用）。

## D-04 补帧模型用 rife-v4.6

- 决定：模型用 `rife-v4.6`（单 flownet，`flownet.param` 16,532 B / `flownet.bin` 10,614,320 B）。
- 原因：只有 rife-v4 系列支持任意时间点 t。证据：`rife-ncnn-vulkan/src/main.cpp` 的 `if (!rife_v4 && (numframe != 0 || timestep != 0.5)) fprintf(stderr, "only rife-v4 model support custom numframe and timestep\n")`；`src/rife.cpp` 里 `rife_v4_timestep.comp` / `rife_v4_timestep_tta.comp` 管线注入 timestep。v4.6 体积最小且是最新的 v4 变体。
- 回退：换成 `rife-v4`（12,831 / 10,340,416 B）只需替换 assets 目录。

## D-05 ncnn 用官方预编译静态库，只留 arm64-v8a

- 决定：直接使用 Tencent/ncnn release `20261020` 的 `ncnn-20261020-android-vulkan.zip`（40,701,701 B，sha256 6e0c5f9b397faf32b923de2ef6210af9bf375851869dceff06a8005331981086）里的 arm64-v8a 预编译库与头文件，不从源码编译 ncnn；ABI 只有 arm64-v8a。
- 原因：计划书要求「原生库只留 arm64-v8a」；自己编 ncnn 需要额外拉 glslang / SPIRV-Tools 等子模块，耗时且易出错。
- 回退：改用 `ncnn-20261020-full-source.zip` 从源码构建，或加 `armeabi-v7a` 预编译目录（体积约翻倍）。

## D-06 耗时估算改为 App 内 10 帧微基准

- 决定：不做静态耗时表，任务开始前在真机上跑 10 帧微基准，用实测单帧耗时算预计时间。
- 原因：计划书耗时表明确标注「未实测的假设值」，且本环境无真机（云端无 /dev/kvm、2 vCPU）。计划书本身也要求「每次任务前跑 10 帧微基准」。
- 回退：若微基准失败，退回按计划书表格的中端机数值做保守估算，并在界面注明「估算仅供参考」。

## D-07 不内置任何开源剪辑软件

- 决定：剪辑内核继续用 media3 Transformer + 自研 UI，不内置第三方剪辑 App。
- 原因：调研 11 个仓库（ClearCut、LibreCuts、losslesscut-android、open-video-editor、graden、capcraft-android、OptiVideoEditor、AudioAndVideoEditor 等），README / LICENSE / issue 扫描「允许二次分发/内置/商用」零条；多数还带 GPL / AGPL / LGPL(FFmpegKit) 许可冲突（调研笔记由作者在仓库外维护）。
- 回退：若将来要做，只移植 ClearCut（MIT）的 `Timeline.kt` + `TimelineDrawing.kt` 两个文件，3~6 人天。

## D-08 真机验证依赖无线调试

- 决定：阶段 0 的真机单帧耗时 / 内存 / 发热实测，通过无线调试（adb 37.0.3）完成；云端不搭模拟器。
- 原因：云端无 /dev/kvm、2 vCPU / 7.3 GiB，Android Emulator 不可行；测试手机（型号与地址略）在内网可达，但未开无线调试（`adb connect <手机地址>:<端口>` → Connection refused）。
- 待办：需要主人在手机上开「开发者选项 → 无线调试 → 使用配对码配对设备」并提供 IP:端口 + 6 位配对码。
- 回退：先按「编译通过 + 主机 CPU 侧算法验证」交付，真机实测后补。
- 2026-12-05 状态：无线调试配对失败（配对码与端口略，报 `protocol fault`；`adb connect` → Connection refused），作者表示 WiFi 不稳定、暂不使用 adb；真机验证挂起，等网络稳定后再配对。

## D-09 不显式链接 libvulkan.so

- 决定：`app/build.gradle.kts` 的 `defaultConfig.externalNativeBuild.cmake` 加 `arguments += "-DENHANCE_LINK_VULKAN=OFF"`，由 ncnn（SIMPLEVK）在运行时 dlopen Vulkan，失败自动回落 CPU。
- 原因：默认 ON 时 `libenhance.so` 的 DT_NEEDED 含 `libvulkan.so`，没有 Vulkan 驱动的机型可能 `System.loadLibrary("enhance")` 直接失败，整个增强功能不可用；Vulkan 路径本身未实测（本机无 GPU），CPU 路径已在主机侧验证通过。
- 实测：OFF 产物 DT_NEEDED 只剩 `libandroid.so / liblog.so / libdl.so / libjnigraphics.so / libm.so / libc.so`，gradle 构建与单测 26 项全绿。
- 回退：删掉该 `arguments` 行即恢复显式链接。

## D-10 applicationId：0.0.6 起改为 com.saki.videocut

- 现状（2026-12-05，主人确认换包名）：`app/build.gradle.kts` 的 `applicationId = "com.saki.videocut"`，与 namespace 一致；版本 0.0.6（versionCode 6）。
- 历史：0.0.1~0.0.5 的 applicationId 是 `com.meow.bilicut`（当时为了能覆盖安装、保留历史/下载/外观而沿用旧值）。
- 影响：安卓视作两个 App，0.0.6 必须卸载旧版后重装，旧版历史、已下载文件、外观、SESSDATA 不迁移；应用内更新只对同包名生效，所以 0.0.6 不发到旧更新通道（否则旧版会看到 versionCode 6 却装不上）。
- 回退：把 `applicationId` 改回 `com.meow.bilicut` 并重新构建，旧版即可覆盖安装。

## D-11 平台徽标用真实 App 图标

- 决定：`res/drawable-nodpi/plat_<id>.png` 放各平台真实 App 图标，`ui/PlatformBadge.kt` 用 `painterResource` 绘制；来源清单由作者在仓库外维护，不随仓库分发。
- 原因：主人要求徽标是「对应应用的 App 封面」而不是首字母。
- 风险与回退：图标版权与商标归各平台所有者；公开发布或商用前建议换回文字徽标——把 `PlatformBadge` 改回 `platformShort` + `platformColor` 即可。

## D-12 明文 HTTP 收紧：base 关闭 + 白名单清单（1.3.0 落地）

- 决定：`network_security_config` 的 base-config 改为 `cleartextTrafficPermitted="false"`；只有 `app/cleartext-hosts.txt` 里列出的主机与更新主机（`gradle.properties` 的 `update.host`）单独生成 `domain-config`（`includeSubdomains="false"`，由 `GenerateNetworkSecurityConfig` 任务读取清单生成）。增删明文主机只改 `app/cleartext-hosts.txt`，不动 manifest。
- 清单（7 个主机，未增删）：`vv.video.qq.com`、`data.vod.itc.cn`、`hot.vrs.sohu.com`、`cache.m.iqiyi.com`、`mus.video.iqiyi.com`、`www.youku.com`、`vali-ugc.cp31.ott.cibntv.net`。
- 央视不进清单：`CctvExtractor.kt` 的 `vdn.apps.cntv.cn/api/getHttpVideoInfo.do` 已改 https；实测 https 接口返回的 manifest 流地址全是 https（http 接口返回的才是 http），master / variant / 分片（206、video/mp2t、头字节 0x47）全链路 https 可用。B 站字幕 `aisubtitle.hdslb.com` 由 `SubtitleApi` 统一升级 https。
- SESSDATA 只走 https：`BiliHttp` 的 `SessionCookieInterceptor` 对带 SESSDATA 的非 https 请求直接抛 `IOException`（只打印 host，不打印 cookie 值）。
- 已知限制：`GenericExtractor` 透传的用户 http 直链（主机不可枚举）与 WebView 兜底加载 http 页面在 base=false 后会失败。
- 回退：把 `app/build.gradle.kts` 里 base-config 改回 `cleartextTrafficPermitted="true"`，并去掉 `cleartextHostsFile` 输入。

## D-13 版本号与产物命名

- 决定：`versionName` 用 `0.0.X`（从 `0.0.1` 起，每次改动 X + 1），`versionCode` 同步递增；产物 `dist/saki-VideoCut-<版本>-<debug|release>.apk`。
- 回退：改 `app/build.gradle.kts` 的 `versionName` / `versionCode` 与 `tools/build.sh` 的命名规则。

## D-14 更新文件托管在作者自建服务器（旧更新通道）

- 决定：应用内更新的 APK 与 version.json 放在作者自建服务器，由 nginx 提供（站点目录与端口略）；构建在作者的构建机上做。
- 原因：当前这台快到期，且公网只走 Cloudflare quick tunnel（域名每次重启都变），不能当固定更新主机。
- 状态（2026-12-05 晚）：已发布 0.0.3；主人在阿里云 App 放行 TCP 80 后公网实测可达（version.json 200、APK Range 206、整包 sha256 与本地一致）。8090 未放行也不需要。
- 发版：`bash tools/publish_update_server.sh dist/saki-VideoCut-<版本>-debug.apk "更新说明"`；主机在 `gradle.properties` 的 `update.host`。
- 回退：`systemctl disable --now nginx`；或 `update.host` 改回占位 `update.example.invalid`。

## D-15 继续用 debug 签名，release keystore 已生成并备份

- 决定：0.0.3 仍用 Android Debug 签名（证书 SHA-256 `6c69ad12989264bb20b851ac2283d115f0c70117d934bb5af34111758fc0b651`），这样 0.0.2 → 0.0.3 可覆盖安装，历史/外观/下载文件都不丢。
- release keystore 已生成，存放在作者私有环境（alias `saki`；密钥文件与口令不入库、不随仓库分发），连同 debug.keystore 另有一份离线备份。
- 切换到 release 签名的代价：签名不同无法覆盖安装，必须卸载重装（数据清空），由主人决定何时切；切换时把 `release.storeFile` / `release.storePassword` / `release.keyAlias` / `release.keyPassword` 写进 `local.properties`（或 SAKI_KEYSTORE_* 环境变量），再 `bash tools/build.sh release`。
- 回退：删掉 `local.properties` 里的 release.* 四行即回到 debug 签名。

## D-16 更新包在 OSS 上以 .zip 后缀发布（2026-12-05）
- 决定：应用内更新走阿里云 OSS（https），但 APK 在 OSS 上以 .zip 后缀发布，version.json 的 apkUrl 指向 .zip；App 下载后本地仍存为 cacheDir/update/saki-VideoCut-<versionName>.apk。
- 原因：阿里云 OSS 禁止用默认公网域名分发 .apk / .ipa（实测 400 ApkDownloadForbidden，官方要求 CNAME 自有域名 + 备案）；.zip / .bin 后缀可匿名下载。
- 实测：update/saki-VideoCut-0.0.7-debug.zip 匿名 Range 206、整包 46,301,289 字节 sha256 70902c6354caf185b130641fc7b5da0aad81d4ba102fe3935b7de822b3b2016d；nginx 过渡通道同样发布 0.0.7 供 0.0.5/0.0.6 升级。
- 改在哪：tools/publish_oss.py（环境变量 OSS_APK_SUFFIX，默认 .zip）、gradle.properties（update.host / update.scheme）。
- 风险与回退：属于绕开云厂商限制，对象或 Bucket 可能被封；回退方式是把 update.host 改回作者自建服务器 / http 并用 tools/publish_update_server.sh 发布，或绑定自有域名后改回 .apk。

## D-17 抖音用独立解析器，不与 TikTok 共用（2026-12-06）

- 决定：新增 `extract/DouyinExtractor.kt`（Platform.DOUYIN），注册在 `Registry.kt` SPECIFIC 的 KuaishouExtractor 之后；`TiktokExtractor` 保持只认 tiktok.com。首页平台磁贴第 3 格显示抖音。
- 原因：实测两者不互通——抖音侧端点回 WAF 挑战页 / iteminfo 0 字节 / {"status_code":11110,"status_msg":"encrypt_data_miss"} / Argus 缺签名 403；此前抖音链接落到 GenericExtractor → WebView 兜底，拿不到稳定直链。
- 实测：分享页 SSR 两次请求（先拿 ttwid Cookie）解析 `window._ROUTER_DATA`；7270409610161294651 竖屏 1080p/720p/540p 全 206，7665930064613199114 横屏 durationSec 94，play 与 playwm 同参数 md5 一致（无水印）。
- 风险与回退：依赖分享页 SSR 结构，改版即失效；回退是删掉 `Registry.kt` 里那一行（抖音回落通用 / WebView 解析器）。

## D-18 X（Twitter）一帖多视频按「分P」建模（2026-12-06）
- 决定：把 status.mediaDetails + quoted_tweet.mediaDetails 合并列表里每个带 variants 的视频映射成一个 VideoPage（key = 合并下标），直接复用已有的分P UI（多选批量下载、播放页切换）；单视频推文行为不变。
- 原因：syndication 内核本来就返回全部视频，不需要新接口；复用分P 逻辑零新增 UI 概念。
- 代价与回退：顶层 durationSec 变成各分P之和（想改成第一个视频就把 TwitterExtractor.kt L121 换成 pages.first().durationSec）；key 语义变了，旧缓存里的 key=twid 会回落第一个视频。
- 实测：合成夹具 70 项全过（夹具生成脚本由作者在仓库外维护）；真实 cdn.syndication.twimg.com 未联网复验。

## D-19 搜狐解析必须带 site=2，且仍走 m3u8（2026-12-06）
- 决定：resolve 候选 bid/vid × site=2（最多 10 个），SourceRef.extra={site}，info 接口固定带 site=2；播放地址仍取 m3u8。
- 原因：2026-12 起 api.tv.sohu.com/v4/video/info/{vid}.json 不带 site 一律 10501；site=2 的 url_*_mp4 / download_url 全指向同一个 468026 字节截断小文件，不能用。
- 实测：https://www.sohu.com/a/1110126472_121333745 → bid=762973697 site=2，三档 sizeBytes 3670174/5949288/9850984，m3u8 分段 206；tv.sohu.com 两条回归 OK。
- 回退：删掉 site 候选即退回旧行为（旧行为对新视频已失效）。

## D-20 更新通道改三源：GitHub 仓库为主力，镜像加速，OSS 兜底（2026-12-06）
- 决定：新增 `UpdateSource`（MIRROR 国内镜像 / DIRECT GitHub 直连 / OSS 阿里云 OSS），默认首选 MIRROR（`https://ghfast.top/` + GitHub Release 资产地址），回落链 MIRROR→[MIRROR, OSS, DIRECT]；设置页「我的 → 应用版本」可切换。
- 原因：OSS 试用有读取次数限制，仓库为主力可长期用；国内直连 GitHub Release 实测只有约 14.9 KB/s，ghfast.top 约 1.05 MB/s。
- 实测：ghfast.top / gh-proxy.com / 直连三者带 `Range: bytes=1000000-1000999` 均返回 206 / 1000 B；ghproxy.net 302；hub.gitmirror.com、gh.llkk.cc、github.moeyy.xyz 不可达。
- 文件名：GitHub / 镜像用 `.apk`，OSS 仍用 `.zip`（D-16 的 ApkDownloadForbidden 限制没变），`apkUrl` 按源分别拼。
- 回退：把 `UpdateConfig.chainFor` 的 MIRROR 链改成 [OSS]，或换 `MIRROR_PREFIX`。

## D-21 更新下载支持断点续传（2026-12-06）
- 决定：下载写 `cacheDir/update/saki-VideoCut-<versionName>.apk` 的 `.part`，请求带 `Range`；206 追加、200 截断、416 视为已下完；换源保留 `.part` 继续；完成后 SHA-256 校验，不符删文件报错。
- 原因：46 MB 的包在移动网络上经常中断，重下代价大；三源都实测支持 Range。
- 跨会话：`cleanupOldApks` 启动时保留最近一个 `.part`（其余 apk / 更老的 .part 照旧清掉），所以杀进程后重开仍能续传；远端换版本后旧 .part 会在下次启动被清掉，最多残留 1 个文件。
- 回退：把 `download` 的 Range 头去掉即退回整包下载。

## D-22 nginx 旧更新通道自 1.0.0 起退役（2026-12-06）
- 决定：1.0.0 只发 GitHub Release + 阿里云 OSS，不再发作者自建服务器的 nginx；旧站点保留只读，供 0.0.6 及更早的 App 升级到 0.0.7/0.0.8。
- 原因：0.0.7+ 的 App 已指向 OSS，nginx 通道只剩历史作用；减少一处要维护的公网入口。
- 回退：`tools/publish_update_server.sh dist/saki-VideoCut-<版本>-debug.apk '<说明>'` 仍可用（需 `tools/publish.local.env`）。

## D-23 隐私政策放在仓库 PRIVACY.md，安全声明补非商用与提取限制（2026-12-06）
- 决定：仓库根新增 `PRIVACY.md`（不收集任何个人信息；SESSDATA / 解析历史 / 外观 / 媒体文件只存本机；卸载即删），安全声明里加「隐私协议」跳转链接、非商用声明、敏感内容与可能提取失败的提示。
- 原因：主人要求隐私说明可点开查看，且明确非必要不允许商用。
- 回退：删掉 `PRIVACY.md` 与 `AppDialogs.kt` 里那一行链接即可。


## D-24 原生层用 try/catch 必须先摘掉 ncnn 的 -fno-exceptions（2026-12-06）
- 决定：app/src/main/cpp/CMakeLists.txt 里 get_target_property(_ncnn_iface_opts ncnn INTERFACE_COMPILE_OPTIONS) -> list(REMOVE_ITEM _ncnn_iface_opts "-fno-exceptions") -> set_target_properties(ncnn PROPERTIES INTERFACE_COMPILE_OPTIONS ...)。
- 原因：ncnn 预编译 imported target（third_party/ncnn/arm64-v8a/lib/cmake/ncnn/ncnn.cmake:62）带 INTERFACE_COMPILE_OPTIONS "-fno-rtti;-fno-exceptions"，enhance_core.cpp 用 try/catch 时报 error: cannot use try with exceptions disabled（:374、:430）。target_compile_options(enhance_core PRIVATE -fexceptions) 无效，因为依赖项接口选项排在目标自身选项之后（实测命令行 -fexceptions -fno-rtti -fno-exceptions）。
- 回退：删掉这段 CMake 即退回不能用 try/catch（会重新编译失败）。
- 实测：1.0.0 构建 BUILD SUCCESSFUL，libenhance.so 正常打进 APK。

## D-25 仓库 LICENSE（MIT）与应用内「非必要不允许商用」声明并存（2026-12-06，已决（见 D-29））
- 现状：仓库根 LICENSE 是 MIT（主人在 GitHub 网页创建），而应用内安全声明与 PRIVACY.md 写「非必要不允许商用」。
- 处理：两处都保留，不擅自改 LICENSE；是否统一由主人决定。
- 结论：已决（见 D-29）——仓库 LICENSE 自 1.1.0 起改为 PolyForm Noncommercial License 1.0.0，应用内安全声明与 PRIVACY.md 统一为「仅限非商业用途，商用需获得作者书面授权」。

## D-26 传给 native 的 modelDir 是模型根目录（2026-12-06）
- 决定：Kotlin 侧把模型根目录（<filesDir>/enhance_models）传给 native loadModel，由 native 自己拼 rife-v4.6 / realesrgan 子目录；ModelInstaller.nativeModelDirCandidates 只在子目录模型齐全时才追加 root/<subdir> 作为旧原生兼容项。
- 原因：1.0.0 真机补帧 100% 失败——Kotlin 传 resolveModelDir(root, subdir) 而 native 又拼一层子目录，实际去找 <root>/rife-v4.6/rife-v4.6/flownet.param；错误文案只说「请确认模型文件完整」把排查方向引偏。
- 回退：不要回退（回退即退回必失败状态）；若将来改 native 约定，两侧必须同时改并保留 ModelInstallerLayoutTest。
- 实测：1.0.1 构建 146 单测全绿（含 ModelInstallerLayoutTest 6 例）；未真机验证。

## D-27 补帧 / 增强失败在页内显示并冻结进度（2026-12-06）
- 决定：补帧 / 增强的失败不写全局 message、不弹解析错误弹窗，改为 UiState.enhanceError + enhanceFailedTask，在补帧页内显示失败面板（冻结最后进度、原因、报错原文、建议、QQ 群、复制群号 / 重新开始 / 清除错误）。
- 原因：launchTask 的 catch 会把 task 置 null（进度条瞬间消失）且只写 message，而 SnackbarHost 只挂在 TabScaffold，补帧页看不到，报错跑到主页面。
- 回退：删两个字段与 EnhanceFailurePanel，startEnhance 恢复 notify + launchTask 冒泡。
- 实测：1.0.1 编译与单测通过；未真机验证。

## D-28 检查更新冷却按源区分（2026-12-06）
- 决定：仓库路线（国内镜像 / GitHub 直连）不设冷却；OSS 路线每台设备 24 小时一次（升级后重置），用 SharedPreferences 键 checked_source 记录上次检查用的源。
- 原因：主人要求（OSS 试用有读取次数限制，仓库路线希望随时能查）。
- 回退：checkUpdate 改回无条件 cooldownRemainingMs(ctx)，markChecked 不传 source（残留的 checked_source 无害）。
- 实测：UpdateCooldownSourceTest 6 例 + UpdateCooldownTest 6 例全绿；未真机验证。

## D-29 仓库许可改为 PolyForm Noncommercial License 1.0.0（2026-12-06）

> 状态：已被 D-42 取代（2026-12-09 起改用 GPL-3.0-only）。本条保留为历史记录。
- 决定：仓库根 LICENSE 自 1.1.0 起改为 PolyForm Noncommercial License 1.0.0（SPDX：PolyForm-Noncommercial-1.0.0），文件开头一行 `Required Notice: Copyright 2026 cysakiovo (https://github.com/cysakiovo)`，其后为官方原文逐字；README.md、PRIVACY.md、ui/AppDialogs.kt（SECURITY_BODY）、ui/ProfileScreen.kt、THIRD_PARTY_LICENSES.md 与 docs 统一口径为「源码公开，仅限非商业用途，商用需获得作者书面授权」。历史版本：1.0.0、1.0.1 及更早版本仍可按 MIT 使用，许可变更不追溯。平台图标与商标不在本项目授权范围内（见 D-11），收到平台投诉时回退为文字徽标。以上是工程记录，不是法律意见。
- 原因：① 选型——PolyForm Noncommercial 是专为软件写的非商用许可，条款完整（含专利授权与终止条款），比「MIT + 应用内声明」更贴合「个人作品、不允许商用」的诉求；它属于源码公开（source-available）而非 OSI 意义上的开源许可，因此文案一律改用「源码公开」口径。② 审计结论——GPL 审计未发现任何文件照搬 GPL-3.0 项目，唯一与 GPL 仓库的实质共同片段是 `bili/Wbi.kt` 的 `mixinKeyEncTab` 64 项数值表，属 B 站 wbi 协议常量（事实数据），不是独创表达；`extract/TwitterExtractor.kt` 的 `tokenFor` / `jsNumberToString` 与 `extract/YoutubeExtractor.kt` 的 `JsInterp` 移植自 yt-dlp（Unlicense，public domain）；贡献者审计显示全历史只有作者本人与已声明的自动化身份 saki-repo-manager[bot]，另有 1 个与作者同名但邮箱为 QQ 邮箱的身份（Initial commit）待作者确认是否本人；第三方组件许可均为宽松许可，已补齐缺失的许可全文（Apache-2.0、glslang、ncnn、rife-ncnn-vulkan）。审计报告保存在仓库外的工作笔记。
- 回退：还原 LICENSE 为 MIT，并恢复 README.md、PRIVACY.md、ui/AppDialogs.kt、ui/ProfileScreen.kt、THIRD_PARTY_LICENSES.md 与 docs 的原措辞，即 revert 本阶段提交。
## D-30 SESSDATA 最小化发送、加密存储与收紧暴露面（2026-12-06）
- 决定：① SESSDATA 只在解析 B 站（Platform.BILI）时传给解析器，顶层纯函数 `sessionTokenFor(platform, sessdata)`（AppViewModel.kt 末尾）；WebView 嗅探路径不再携带 B 站凭据（extract/WebViewExtractor.kt、extract/WebViewSniffer.kt 去掉 token / cookie 参数）；bili/BiliHttp.kt 的 SessionCookieInterceptor 附加前按 host 白名单判定（纯函数 `isBiliSessionHost` / `stripSessionCookie` / `sessionCookieHeader`），非白名单 host 主动剥离已有 SESSDATA。② SESSDATA 用 AndroidKeyStore AES/GCM（256bit 密钥、128bit 标签、12 字节 IV）加密后存新键 `sessdata_enc`，格式 `v1:<IV hex>:<密文 hex>`（data/SecretCipher.kt、data/SettingsStore.kt）；迁移后删除两个旧 prefs 的明文键且不再双写；Keystore 不可用或解密失败按未登录处理并提示重填。③ AndroidManifest.xml `allowBackup=false`、删除 `usesCleartextTraffic`；res/xml/file_paths.xml 只留 `<cache-path name="update" path="update/" />`。
- 原因：任务书 A1–A3。此前 token 会传给所有平台解析器，并作为 Cookie 发给任意站点；明文 prefs 可被系统备份 / 设备迁移带走；FileProvider 暴露范围过大。
- 回退：`sessionTokenFor` 改回无条件返回 sessdata；SettingsStore 恢复明文双写；`allowBackup` 改回 true 并恢复 file_paths.xml 其它条目（注意：恢复明文会让已迁移用户重新写入明文）。
- 实测：SessdataScopeTest 6 例、BiliSessionHostTest 13 例、SettingsStoreSessdataTest 10 例、SecretCipherCodecTest 10 例全绿；卸载重装 / 覆盖安装 / Keystore 异常路径待作者真机实测。

## D-31 release 开启混淆与资源压缩、安装前签名一致性自检（2026-12-06）
- 决定：app/build.gradle.kts 的 release 开启 `isMinifyEnabled` 与 `isShrinkResources`，签名配置两行不动；新增 app/proguard-rules.pro（EnhanceNative 类名与 external 方法、Gson 数据类 Appearance / HistoryEntry / UpdateInfo、TypeToken、枚举、WebView、BuildConfig、attributes）；update/UpdateManager.kt 的 download() 在 SHA-256 通过后做签名一致性自检（纯函数 `signatureVerdict`），不一致提示「签名不同，需卸载后重装」，任一侧读不到签名（UNKNOWN）时取消安装并提示；PRIVACY.md 如实写明 SHA-256 只防传输损坏，防篡改靠签名一致性。
- 原因：任务书 A4。混淆后 JNI 与 Gson 反射会崩，必须配规则；只校验 SHA-256 无法防更新源被替换。
- 回退：`isMinifyEnabled` / `isShrinkResources` 改回 false，删除 proguard-rules.pro；UpdateManager 去掉签名自检（退回只校验 SHA-256）。
- 实测：UpdateSignatureTest 6 例全绿；debug 构建通过；未配密钥时 assembleRelease 仍产出未签名包，本批次未切签名；混淆后 JNI / Gson / WebView 需真机回归（待作者实测）。

## D-32 补帧前台服务类型、唤醒锁与基准并发守卫（2026-12-06）
- 决定：AndroidManifest.xml 里 EnhanceService 声明 `foregroundServiceType="dataSync|mediaProcessing"` 并补 `FOREGROUND_SERVICE_DATA_SYNC`、`WAKE_LOCK`；`foregroundServiceTypeFor(sdkInt)` 按 SDK 选类型（API ≥ 35 用 MEDIA_PROCESSING，29–34 用 DATA_SYNC，< 29 不带类型）；实现 `onTimeout(startId, fgsType)` 置后台风险标记、发提示通知并停止服务；`EnhancePipelineImpl.run` 持有 `PARTIAL_WAKE_LOCK`（tag `SakiVideoCut:enhance`，保底超时为源时长 + 30 分钟，try/finally 释放）；`runEnhanceBenchmark` 在 `enhanceRunning` 或已有任务时拒绝并写页内错误。
- 原因：Android 12 起前台服务必须声明类型，Android 15 对 dataSync / mediaProcessing 有运行时限；补帧在息屏时可能被系统中断；基准与正式任务并发会争抢模型与内存。
- 回退：manifest 去掉 `foregroundServiceType` 与两个权限，EnhanceService 恢复不带类型的 startForeground，删 `EnhanceWakeLock.kt` / `EnhanceConcurrency.kt` 与 run 里的 acquire/release，runEnhanceBenchmark 去掉守卫。
- 实测：ForegroundTypesTest 5 例、EnhanceConcurrencyTest 5 例、EnhanceWakeLockTest 2 例随阶段构建通过；待作者在 Android 12 / 14 / 15 各一台息屏 10 分钟以上实测补帧是否持续。

## D-33 模型加载容错、Vulkan 探测与模型版本标记（2026-12-06）
- 决定：原生 `loadModel` 改为 `loadModelLocked` 并加外层包装，持互斥锁并 try/catch `std::bad_alloc` / `std::exception`，失败时释放已建模型、backend 归 NONE、返回 false；新增 `vulkanCompiled()`（按 `ENHANCE_ENABLE_VULKAN`），未编译 Vulkan 时跳过 `useVulkan=true` 的尝试，候选顺序抽成纯函数 `loadModelAttempts(modelDirs, vulkanCompiled)`；`ModelInstaller` 标记文件写入模型版本串（`MODEL_VERSION` + 各模型文件大小），`isComplete(root, version)` 比对，不一致即重装；未采用 AAssetManager 直读 assets（上游 RIFE / RealESRGAN 走文件路径，改动大，仅省约 13 MB）。
- 原因：模型文件缺失或损坏时原生层可能抛异常拖垮整个应用；未编译 Vulkan 仍去尝试只会白等并给出误导性报错；模型更新后旧标记会误判为已安装。
- 回退：去掉 try/catch 包装与 `vulkanCompiled` 分支（EnhancePipelineImpl 恢复固定 [Vulkan, CPU] 顺序），`isComplete(root, version)` 退回只校验布局的 `isComplete(root)`。
- 实测：`enhance_host_test.cpp` 22 项检查在本机 g++ 通过（目录不存在 / 文件全缺 / 空文件 / kind 越界均不崩溃）；EnhanceNativeLoadAttemptsTest 6 例、ModelInstallerVersionTest 10 例；异常实际抛出路径待真机验证。

## D-34 内部路径脱敏与入库二进制清单（1.1.0）

- 决定：把 DECISIONS.md、docs/developer-guide.md、解析器源码注释与 tools/ 脚本里的作者机器绝对路径、私有目录、测试手机型号与无线调试配对信息改成通用描述（保留决策与回退）；新增 `docs/binaries.sha256` 清单与 `tools/verify_binaries.sh` 校验入库二进制（ncnn 预编译静态库、glslang 静态库、rife-v4.6 与 realesr-general-x4v3 权重、Gradle wrapper）。
- 原因：仓库对外公开，绝对路径与配对信息属于作者私有环境细节，留在文档里既无助于复现也增加暴露面；入库二进制此前只有许可说明，没有来源 / 版本 / 校验值记录，无法核对是否被替换。
- 回退：把对应行改回具体路径即可；`bash tools/verify_binaries.sh --update` 按当前入库文件重写清单。`tools/typecheck.sh` 的仓库根目录改为按脚本位置推导，`KTLIBS` / `GRADLE_HOME` / `ANDROID_JAR` 可用环境变量覆盖；`tools/build_env.sh` 的 `GRADLE_USER_HOME` 默认取 `$HOME/.gradle`；`tools/publish_update_server.sh` 的默认私钥路径改为 `$HOME/.ssh/`。
- 实测：gitleaks 8.30.1 扫 `git log --all`（4 commits）与 `--all --reflog`（7 commits）均 no leaks found，历史里没有真实密钥，未改写历史；`bash tools/verify_binaries.sh` 通过（12 项）。无真机项。

## D-35 CI、解析器离线夹具与仓库治理文件（2026-12-06）

- 决定：新增 `.github/workflows/ci.yml`（push / PR 触发，JDK 17，NDK 26.1.10909125 + CMake 3.22.1，跑 `testDebugUnitTest lintDebug assembleDebug`，缓存 Gradle，镜像不可用时用 init 脚本临时改官方源而不改仓库镜像配置）；为抖音 / 快手 / 腾讯 / 爱奇艺 / 优酷 / 芒果 / 搜狐 / 微博各补 1 套脱敏离线夹具（`app/src/test/resources/<平台>/`，域名统一 example.invalid）与「夹具 → 解析结果」单测，Twitter 另入库 6 个夹具 10 例，为此把部分解析器的内部计算抽成 `internal` 纯函数（Douyin / Tencent / Iqiyi / Youku / Mgtv / Sohu / Weibo，Kuaishou 未改生产代码）；新增 `SECURITY.md`、`.github/ISSUE_TEMPLATE/`（平台解析失败模板提醒不要贴 SESSDATA）、`CHANGELOG.md`（README 更新日志只留最近一版）、`.github/dependabot.yml`（gradle + github-actions，每月，只提 PR）。
- 原因：任务书 C4。仓库此前没有 CI，回归只能靠本地手跑；国内平台解析器没有离线测试，改动无法验证；缺少安全报告入口与变更历史。
- 回退：删除 `.github/`、`SECURITY.md`、`CHANGELOG.md` 与 `app/src/test/resources/` 下新增夹具及对应测试，README 恢复完整更新日志；解析器抽出的 `internal` 函数可保留（不改行为）。
- 实测：8 个平台 + Twitter 共 48 例在离线同模块编译下通过（kotlin-compiler-embeddable 2.0.21），并随阶段构建在 Gradle 下复跑；CI 首次运行、lintDebug 与真实网络解析待作者实测；gradle-wrapper 的腾讯镜像在 CI 上的可达性待观察（不改仓库镜像配置）。
## D-36 补帧 CPU 推理线程自动规划、绑大核与超分 fp16 实验开关（2026-12-06）

- 决定：① 线程数不再固定 4：`setThreads(n>0)` 为手动值，`n<=0` 为自动；自动按 ncnn `get_physical_big_cpu_count()` 规划（取不到或 <=0 回落 4，夹在 [1,8]，且不超过逻辑核数），native `planThreads` 与 Kotlin `enhance/EnhanceTuning.kt` 的 `planThreads` 规则一致；补帧页「高级」提供「自动 / 1..N」选项并持久化到 `enhance_threads`，`EnhanceNative.setThreadsSafe` 由此真正被调用。② 异构 CPU（big>0 && little>0）时，在已持锁的 `loadModelLocked` 内、创建模型之前调用一次 `set_cpu_powersave(2)` 偏向大核，已处于该状态则跳过。③ fp16 默认关闭，仅作为补帧页「高级」里的实验开关（`enhance_fp16`）：只作用于超分（`RealESRGAN` 构造新增 `bool fp16`，CPU 路径下 `use_fp16_packed` / `use_fp16_storage` / `use_fp16_arithmetic` 跟随），RIFE 保持 fp32；开启时先加载一份 fp32 参考模型，用同一份 32x32 合成输入比较 fp16 与 fp32 输出，平均绝对误差 ≤ 2.0 且最大绝对误差 ≤ 16.0（灰阶）才启用，超阈值自动回退 fp32、持久化关闭并在补帧页提示。④ 新增 `docs/enhance-benchmarks.md` 的 10 帧微基准表格模板（2 台以上真机待作者填写）。
- 原因：任务书 C3。固定 4 线程在 8 核大核机型上浪费算力、在 4 核机型上超订；`setThreadsSafe` 此前没有任何调用点；ncnn CPU fp16 有实测收益但会改变输出，所以必须默认关闭并带误差校验与自动回退。
- 限制：RIFE 不开 fp16 —— vendored `third_party/rife-ncnn-vulkan/warp.cpp` 的 CPU forward 无条件按 float32 读 blob，没有 elemsize 分支，打开 `use_fp16_storage` 会静默乱码或崩溃，修它要同时改 warp 与 `process_v4_cpu` 的全部裸 float 运算，超出「最小改动」且主机侧没有 ncnn CPU 库可验证。fp16 开启时每次 `loadModel` 额外加载一份 fp32 参考模型，超分加载时间与内存峰值翻倍。`set_cpu_powersave(2)` 是进程级设置。手动线程数不夹 [1,8]（只有自动规划夹）。
- 回退：把 `planThreads` 固定返回 4、去掉 `applyBigCorePowersaveLocked` 与 `fp16` 构造参数、删除 `EnhanceTuning.kt` 与补帧页「高级」区块，即 revert 本阶段提交；默认路径（fp16 关、线程自动）不改变像素输出。
- 实测：主机测试 `enhance_host_test.cpp` 22 + 44 = 66 项 check 全过；`EnhanceTuningTest` 17 例经 kotlin-compiler-embeddable 2.0.21 实跑通过，并随阶段构建在 Gradle 下复跑；2 台以上真机的 10 帧微基准、`set_cpu_powersave(2)` 的实际收益、fp16 的真实误差与 `cpu_support_arm_asimdhp()` 返回值待作者实测。
## D-37 色彩元数据与量程、HDR 拒绝、面积平均缩小与编码 stride 校验（2026-12-06）

**决定**

- 编码器在创建 MediaFormat 时显式写入 `KEY_COLOR_STANDARD` / `KEY_COLOR_RANGE` / `KEY_COLOR_TRANSFER`，取值由 `VideoColor.metadataFor(matrix)` 按 `PixelConvert.matrixFor` 的矩阵给出：BT.601 → `COLOR_STANDARD_BT601_NTSC`(4)、BT.709 → `COLOR_STANDARD_BT709`(1)，量程恒为 `COLOR_RANGE_LIMITED`(2)，传输恒为 `COLOR_TRANSFER_SDR_VIDEO`(3)。
- 解码端按 `KEY_COLOR_RANGE` 决定量程：`VideoColor.isFullRange(colorRange)` 为真时 `PixelConvert.yuv420ToRgb` 走全幅分支，否则走限幅分支（与改动前逐位一致）。
- 读取视频信息与构造解码器时调用 `VideoColor.inspect(mime, colorStandard, colorTransfer, profile)`：命中 ST2084 / HLG 传输、BT.2020 标准或 10-bit profile 就抛 `EnhanceException`，提示原文「检测到 HDR / 10-bit 视频，当前版本只支持 SDR 8-bit，请先转成 SDR」，不做色调映射；字段缺失一律放行。
- 超分缩小的下采样改为面积平均：原生侧新增 `enhance::resizeArea`（任一轴放大时退回 `resizeBilinear`），`upscale()` 用它取代 `resizeBilinear`；Kotlin 侧 `PixelConvert.scaleRgb` 在 `dstW <= srcW && dstH <= srcH` 时走 `boxDownscale`，否则走原实现（改名 `bilinearScale`）。
- `PixelConvert.rgbToNv12` 增加前置校验：`dstStride` 必须不小于宽度且为偶数，否则抛 `EnhanceException`（色度按 2 字节一对写入，奇数 stride 会越界）。

**原因**

- 1.5x 这类非整数比例下，4x 输出再用双线性缩小只取到 2 个采样点，斜纹与棋盘格会混叠闪烁；面积平均对每个输出像素按覆盖面积加权，2.0x 恰好等价于 2×2 均值。
- 编码器不写色彩标记时，部分播放器的色彩矩阵与量程按默认值猜，导致补帧后的视频偏色；解码端不区分量程会让全幅素材被当成限幅而发灰。
- HDR / 10-bit 素材直接进 SDR 8-bit 管线会得到错误画面，事先拒绝比事后报错更好。
- 奇数 stride 只在测试里出现（生产路径由 `VideoEncoder` 拒绝奇数宽高），但越界属于真实缺陷，一并挡掉。

**回退**

- 把 `upscale()` 里的 `resizeArea` 改回 `resizeBilinear`、`PixelConvert.scaleRgb` 的缩小分支改回 `bilinearScale`、去掉 `VideoEncoder` 里 `VideoColor` 的 `setInteger` 三处、去掉 `VideoDecoder` 里的 `inspect` 与 `rgbToNv12` 的 stride 校验即可还原到改动前。

**实测**

- 单测：`PixelConvertScaleTest` 24 例、`VideoColorTest` 25 例、`RgbYuvRoundTripTest` 13 例（纯色 / 灰阶往返误差 ≤4，带填充与奇数尺寸布局）。
- 主机侧 `enhance_host_test.cpp` 追加 7 条 `resizeArea` 检查（2.0x 逐字节等于 2×2 均值、非整数比例混叠误差低于双线性、放大分支与双线性逐字节一致、同尺寸恒等），本机 g++ 运行通过。
- HDR / 10-bit 拒绝、真实视频的色彩往返与补帧后的播放偏色，待作者用 HDR 手机视频与真机实测。

## D-38 本批次版本号定为 1.1.0（2026-12-06）

- 决定：本批次（任务书原写 1.0.2）最终发布版本号为 1.1.0，versionCode 仍为 12；README 更新日志、CHANGELOG.md、许可证小节、THIRD_PARTY_LICENSES.md 与 DECISIONS.md 里「自 1.0.2 起」的表述统一改为「自 1.1.0 起」。
- 原因：作者指定下一个版本号用 1.1.0。本批次含许可变更、凭证加密、原生推理调优与 CI 等较大改动，且 1.0.2 从未对外发布，改名不影响任何已发布版本。
- 回退：把 app/build.gradle.kts 的 versionName 改回 1.0.2，并把上述文档里的 1.1.0 改回 1.0.2。
- 实测：`./gradlew --no-daemon testDebugUnitTest assembleDebug assembleRelease` BUILD SUCCESSFUL（EXIT=0）；JVM 单测 36 个 suite / 346 个用例 / 0 失败 / 0 错误 / 0 跳过；debug 包 dist/saki-VideoCut-1.1.0-debug.apk 46,608,709 字节，sha256 74c07f61127adbcf0414ce5e4c50f386de9e9604feb9c57b7f6be6672ba80e12；release 产物 app/build/outputs/apk/release/app-release-unsigned.apk 27,537,710 字节（已开混淆与资源压缩，未签名）。真机未验证，待作者实测。

## D-39 1.1.0 CI 修复：Media3 Java opt-in、Downloads 兼容与 Base64 下移（2026-12-06）

- 决定：Media3 1.5.1 的 `@UnstableApi` 是 Java 侧 `androidx.annotation.RequiresOptIn(level=ERROR)` 标记，不是 Kotlin 原生 `kotlin.RequiresOptIn`；在 `media/VideoEditor.kt`、`ui/EditorScreen.kt`、`ui/PlayerScreen.kt` 文件头统一使用 `@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])`。`MediaStoreSaver` 在 `Build.VERSION.SDK_INT < Build.VERSION_CODES.Q` 时显式 return `saveLegacy(context, src, mime)`，仅 API 29+ 使用 `MediaStore.Downloads.EXTERNAL_CONTENT_URI`；`MainActivity` 在 API 24–28 用 `ActivityResultContracts.RequestPermission()` 请求 `WRITE_EXTERNAL_STORAGE`，`saveLegacy()` 未获授权返回 null，保留 `MediaScannerConnection.scanFile(...)`。`MgtvExtractor.tk2()` 改用 `android.util.Base64.encodeToString(..., Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)`。不关闭 lint、不全局 suppress、不屏蔽 NewApi、不降 targetSdk / 升 minSdk、不新增依赖。
- 原因：原始 CI 基线为 108 条 `UnsafeOptInUsageError` + 4 条 `NewApi`；本轮中间态误用 Kotlin `@file:OptIn(...)` 时实测 111 条 `UnsafeOptInUsageError`（含 3 条文件注解行自身），`@OptIn` 对 Java 标记无效。`MediaStore.Downloads` 自 API 29 才可用，`java.util.Base64` 在 Android 需 API 26；`androidx.annotation.OptIn` 的 `markerClass` 直接接收 Java 注解类，可文件级生效且保持 URL-safe / 无 padding / 无换行的编码语义，不改变功能行为。
- 回退：删除三处文件注解、`MediaStoreSaver` 的 SDK 分支与权限校验、`MainActivity` 的权限请求，并把 `MgtvExtractor` 的 `android.util.Base64` 改回 `java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(...)` 即可回到修复前（会恢复原 lint 错误）。
- 实测：`./gradlew --no-daemon lintDebug` EXIT=0（本地报告 Error=0、Warning=17、Information=9，Warning 均为原有非阻塞项）；`testDebugUnitTest` EXIT=0（36 suite / 346 用例 / 0 失败 / 0 错误 / 0 跳过，编译期 2 条非阻塞 warning 未处理）；`assembleDebug` EXIT=0（`app/build/outputs/apk/debug/app-debug.apk` 46,743,877 字节）。`minSdk=24`、`targetSdk=35`、`versionCode=12`、`versionName=1.1.0` 未变。GitHub Actions 新 run、真机 MGTv 解析与 API 24–28 保存路径未验证，待作者实测。

## D-40 主机侧 ncnn 与 enhance 强制纯 SSE2 指令集基线（ymm/zmm 兜底校验）

日期：2026-12-07

### 现象
CI「Native Host Test」在 GitHub runner（ubuntu-24.04 / gcc 15.2 / cmake 4.5.1）上每次 push 都失败：enhance_golden_test 进程 SIGSEGV，gdb 显示崩在 ncnn::gemm_transB_packed_tile（winograd conv3x3s1）的 vmovaps %ymm12,(%rax)，si_addr=0x0。同一份代码本地（Intel Xeon / gcc 11.4）逐字节一致通过，ASan、UBSan、valgrind 全 0 报告。

### 根因
ncnn 的内存对齐是**每个编译单元按宏**决定的：src/allocator.h:26-30 的 NCNN_MALLOC_ALIGN（64 / 32 / 16）与 src/mat.h:14/127 的 #if __AVX__ / #if __AVX512F__。只要不同 TU 的 __AVX__ 不一致，就会出现「AVX 代码往 16 字节对齐的缓冲区写 vmovaps ymm」→ SIGSEGV。
取证（run 47737088757）：NCNN_AVX*=OFF、flags.make 里没有 -mavx / -march、环境无 CXXFLAGS，但缓存库与 FORCE=1 全新重编的库 ymm 数都是 92649（排除缓存污染）；加 CXXFLAGS="-mno-avx -mno-avx2 -mno-fma -mno-f16c -mno-avx512f" 重编后 ymm=0，主机测试 + 黄金帧全绿（mean_abs 0.0000 / max_abs 1 / diff 2 字节）。「谁注入的 AVX」未能在日志里定位到具体来源（gcc 15.2 默认行为或源文件级选项均无留痕）。

### 决策
主机侧（仅 CI 的 x86 主机测试，不影响 ARM/NEON 真机路径）一律钉死纯 SSE2 基线：
- tools/native-host/build_ncnn.sh：NCNN_OPTS 追加 -DCMAKE_CXX_FLAGS="-march=x86-64 -mtune=generic -mno-avx -mno-avx2 -mno-fma -mno-f16c -mno-avx512f"；安装后用 tools/native-host/check_isa.sh 的 isa_check 校验 lib/*.a 的 ymm/zmm 必须为 0，不通过就不写 stamp（下次重编）。
- tools/native-host/run_host_test.sh：enhance 侧 configure 加同样的 -DCMAKE_CXX_FLAGS；构建后同样 isa_check 校验 *.a / enhance_host_test / enhance_golden_test，不通过直接失败。
- .github/workflows/native-host.yml：ncnn 缓存 key 追加 -isa-baseline（旧的非纯 SSE2 库不再命中）。

### 怎么回退
删掉 build_ncnn.sh / run_host_test.sh 里新增的 ISA_BASELINE_FLAGS 与两处 isa_check 调用、tools/native-host/check_isa.sh 与缓存 key 后缀即可；ncnn 自身配置（NCNN_SSE2=ON、其余 AVX*=OFF）未改。

### 实测依据
本地：isa_check 全部库 ymm/zmm=0；run_host_test.sh 全量 PASS: 0 项失败 / HOST TEST OK，golden fnv1a64=0x05c86acaa7934a8b、mean_abs=0.0000、max_abs=0、diff_bytes=0/49152。
runner（NOAVX 变体）：ymm=0，HOST TEST OK，golden fnv1a64=0x91488650b89f136b、mean_abs=0.0000 (tol 1.00)、max_abs=1 (tol 8)、diff_bytes=2/49152。

## D-41 剪辑界面用自有品牌标识，不复用任何第三方剪辑应用的名称与图形（2026-12-08）

- 决定：剪辑页重构参考了主流剪辑应用的交互习惯（时间轴对象化、两级工具栏、参数条），但界面上的品牌元素全部用本应用自有资源：
  - 新建 `ui/EditorBrand.kt`：`BrandMark`（Canvas 自绘圆角底 + 双猫耳 + 圆脸 + 两眼）、`EditorBrandBadge`（顶栏/面板里的「saki 剪辑台」胶囊）、`EditorBrandWatermark`（预览区右下角常驻「saki VideoCut」角标，全屏时在左下角）。
  - 配色只用主题里的 `LocalHintColor` / `onAccentColor`，字体用应用自带字体，图标用 Material 图标库。
  - 不引入、不绘制任何第三方剪辑应用的名称、Logo、图标、配色方案、字体或界面截图资源；代码注释与字符串资源里也不出现第三方应用名。
- 原因：用户明确要求「模仿了剪映的 UI，记得做特殊标识避免法律安全问题」。交互布局属于通用操作范式，自有品牌标识 + 自绘图形可以避免与第三方应用外观混淆。
- 回退：删除 `EditorBrand.kt`，并去掉 `EditorPreview.kt` 里的 `EditorBrandWatermark` 调用、`EditorExportSheet.kt` 里的 `EditorBrandBadge` 调用；字符串 `editor_brand_badge` / `editor_brand_watermark` 可留可删。
- 实测依据：全仓搜索「剪映 / CapCut / jianying」共 46 处命中，全部在抖音解析相关文件（`extract/DouyinExtractor.kt`、`AppViewModel.kt`、README/CHANGELOG/ISSUE 模板），限定 `ui/`、`res/`、`docs/` 三个目录命中 0 处。

## D-42 许可改为 GPL-3.0-only，自 1.8.0 起生效，不追溯（2026-12-09）

- 决定：自有源码从 PolyForm Noncommercial 1.0.0 改为 GNU GPL-3.0（SPDX：GPL-3.0-only），LICENSE 换为官方全文；README、README.en、SECURITY、PRIVACY、THIRD_PARTY_LICENSES、docs/BORROWED.md、应用内安全声明与关于页文案同步改口径。
- 原因：图片模式迁入 saki-LinkDeck（GPL-3.0）的 52 个源文件，GPL-3.0 的传染性要求整包以同条款发布；继续用「非商业」既与迁入代码的许可冲突，也无法给出准确的商用说明。改后口径统一为：可自由使用/修改/分发/商用，分发修改版须同条款开源，无担保。
- 不追溯：1.0.1 及更早版本发布时按 MIT 授权，历史发行物不受影响。
- 例外（2026-12-09 核实源码头后补记）：迁入代码不并入本项目许可。`photo/crop/` 与 `photo/gesture/` 共 37 个文件源自 ImageToolbox（Apache-2.0），保留其 Apache-2.0 头原文，属 Apache-2.0 与 GPL-3.0 兼容的整模块带入；`photoeditor/` 15 个文件源自 saki-LinkDeck（GPL-3.0-or-later），保留其 or-later 头原文（GPL-3.0-or-later 允许按 GPL-3.0 接收，故与本项目 only 口径不冲突）。自有源码统一 GPL-3.0-only，文件头写法为 `SPDX-License-Identifier: GPL-3.0-only` + `Copyright (c) 2026 cysakiovo`；此前 6 个自写 photo 文件与 3 个测试误用了 saki-LinkDeck 的 or-later 头，已在本轮更正。
- 回退：LICENSE 换回 PolyForm 全文并恢复各文档的非商业表述，同时必须移除 photo/photoeditor 下迁入的 GPL 代码（否则许可冲突）。

## D-43 显示名去 saki- 前缀改 VideoCut，applicationId 保持 com.saki.videocut（2026-12-09）

- 决定：`app_name` 与 `app_nav_title_home` 改为 VideoCut（四语言同步），应用内四个模式显示名为 VideoCut / FileGet / Livehub / PicLab；`applicationId`、仓库 URL、更新源、versionCode/versionName 一律不动。
- 原因：显示名是品牌层，包名是升级与更新的唯一凭据。改包名会导致覆盖安装失败、更新检查与签名自检失效、用户数据丢失，代价远大于收益。
- 回退：把 `app_name` / `app_nav_title_home` 改回 saki-VideoCut 即可，其它文件不受影响。

## D-44 minSdk 保持 24，不为四模式抬高或降低（2026-12-09）

- 决定：继续 minSdk 24（Android 7.0），只打包 arm64-v8a。
- 原因：四模式共用一个包，图片模式的解码与内存预算按 API 24 的 Bitmap 行为验证过；降到 21 只多覆盖极少存量设备，却要为每条解码路径额外兜底；抬到 26 会丢掉现有可升级用户。低版本没有系统 Photo Picker 时由 ActivityResultContracts 回落到系统文档选择器，不需要额外的版本分支。
- 回退：改 `app/build.gradle.kts` 的 minSdk 后在真机回归四条模式入口与图片解码/导出。

## D-45 文件与直播模式 v1.8.0 只落骨架，界面留占位页（2026-12-09）

- 决定：FileGet 与 Livehub 在 1.8.0 只提供模式入口、三个底栏页签与 `ModePlaceholder` 占位页；不接半成品真实界面。下载内核（`filemode/download`）可以先落库，但不挂到 UI。
- 原因：四模式骨架的价值是让模式契约、顶栏切换、页签状态隔离先稳定下来；把未验证的提取/播放界面挂上去，出问题会连带拖垮整个外壳（同一 Activity、同一 ViewModel）。
- 回退：后续任务实现 `FileModeHost` / `LiveModeHost` 的真实内容时，直接替换 `ModePlaceholder` 调用，签名不变。

## D-46 图片模式 v1.8.0 边界：只做无损几何与格式/EXIF，不做图层与调色（2026-12-09）

- 决定：能裁剪、旋转 90/180/270、水平/垂直翻转、按像素调尺寸、转格式（JPEG/PNG/WebP）、清 EXIF、批量；不能文字、贴纸、涂鸦、马赛克、调色/滤镜、图层。撤销/重做用「源位图 + 操作日志重放」，不做全量位图快照。
- 原因：几何操作与格式转换可以做到参数化重放，内存占用可预测（图片模式是 Bitmap 大户，低端机容易 OOM）；调色与非破坏图层需要另一套渲染与缓存模型，v1.8.0 塞进来会拖长周期并放大崩溃面。
- 回退：能力清单与 user-guide「四、图片模式」、CHANGELOG 1.8.0 条目同步；新增能力时先补操作类型再改文档，避免文档先行。

## D-47 构建产物文件名暂不改名，仍用 saki-VideoCut-<版本>-<变体>.apk（2026-12-09）

- 决定：1.8.0 只改显示名，`tools/build.sh` 与 CI 产物文件名保持 `saki-VideoCut-<版本>-debug.apk` / `release.apk`。
- 原因：产物名被 tools/build.sh、CI 工作流、更新检查的下载 URL 与用户侧的升级脚本同时引用；改文件名要与更新源同步切换，容易造成老版本拉不到新包。显示名与包名不变，用户可见差异仅在桌面图标文字。
- 回退：`tools/build.sh:38` 的 `DEST` 与 CI 里对应的产物名一起改，并同步 README 安装说明与更新检查 URL。

## D-48 开屏动画总时长取 2.8s，淡出必须收在 2680ms 之前（2026-12-09）

- 决定：`SplashTimeline.TOTAL_MS = 2800`、`FINISH_AT_MS = 2680`、`FADE_START_MS = 2450`、`FADE_MS = 230`。方案初稿写的 2.4s，按用户创意（四彩色工具 + 口袋 + 落袋 + 书写 + 短句）重排相位后延长到 2.8s。
- 原因：书写相位单独要 600ms（六笔按 `PathMeasure` 分段推进，短了看不出「写」的过程），四件依次落袋再要 560ms；压回 2.4s 只能砍淡入或砍书写，观感会变成「闪一下」。淡出必须整体收在 `FINISH_AT_MS` 之前——2680ms 触发 onFinish 摘掉开屏，若淡出还没走完，摘掉那一刻会看到半透明帧跳变。
- 回退：只改 `SplashTimeline` 里这四个常量；`SplashTimelineTest` 的相位区间断言随之更新，`SplashGate` 与 `MainActivity` 不需要动。

## D-49 发布必须先传 version.json 并显式 make_latest=true（2026-12-09）

- 决定：任何 Release（含预览版）上传产物时，必须同时上传 `version.json`，并在上传完成后 `PATCH /releases/{id}` 带 `{"prerelease": false, "make_latest": "true"}`。`tools/publish_github.py` 已内置这两步。
- 原因：应用检查更新只读 `releases/latest/download/version.json`，且 `releases/latest` 只指向「最新的非草稿、非预发布」release，GitHub 的 latest 指针也不会因为把 prerelease 改成 false 自动前移。1.8.1 检测不到 1.9.0-preview 就是这两条叠加：预览版既没传 version.json，又设了 prerelease=true 且没设 make_latest。对比 v1.7.0/v1.6.0 两个 Release 都有 version.json 资产，1.8.x 起改用手写发布脚本后漏掉了。
- 回退：`tools/publish_github.py` 里删掉 `make_latest` 的 PATCH 块；但删掉后旧版本就无法通过 `releases/latest` 拿到更新，除非改成从指定 tag 读取 version.json（`UpdateConfig` 要一起改）。
- 实测依据：2026-12-09 补传 version.json（453 B）+ 改 prerelease=false + make_latest=true 后，`releases/latest/download/version.json` 直连与 ghfast.top 镜像均 200 且内容正确，`releases/latest/download/saki-VideoCut-1.9.0-preview-debug.apk` 的 Range 请求返回 206。

## D-50 调试签名固定为仓库内的 ci/debug.keystore（2026-12-09）

- 决定：`app/build.gradle.kts` 的 `signingConfigs` 里给 `debug` 显式指向 `ci/debug.keystore`（storePassword/keyPassword 均为 `android`，alias `androiddebugkey`），该文件随仓库提交；`beta` 由 `initWith(debug)` 继承同一把密钥。
- 原因：AGP 在找不到 `~/.android/debug.keystore` 时会**自动生成一把随机调试密钥**。GitHub Actions 的 runner 每次都是全新环境，于是每次 CI 构建出的 APK 签名都不同：1.8.0 = `0df23dc7…`、1.8.1 = `a96e5bd7…`、1.9.0-preview(6781ead) = `9c2e538c…`、同版本另一次构建 = `20fa0213…`。后果是用户装上的旧版无法覆盖安装新版，应用内更新检查也会停在「签名不同，需卸载后重装」。
- 回退：删掉 `signingConfigs` 里 `getByName("debug")` 那一段即可回到 AGP 默认行为；但一旦回到默认，跨 runner 的签名又不一致，无法覆盖升级。
- 安全说明：这是标准的 Android 调试测试密钥（CN=Android Debug），只能用于 debug/beta 产物，不能用于正式发布；发布仍走 `secrets.RELEASE_KEYSTORE_BASE64`（见 ci.yml 里的可选签名 step）。
- 实测依据：`keytool -list` 显示该 keystore 证书 SHA-256 为 `B2:6C:A3:D5:81:7C:45:15:89:1E:AA:ED:E8:9B:62:2C:B1:CD:8E:3F:45:55:B4:46:23:20:B7:A6:0A:94:E2:95`；该提交后的 CI 产物需用 `apksigner verify --print-certs` 核对与此一致（本机未跑通 gradle，待 CI 验证）。

## D-51 2.0.0 起安装标识改为 com.saki.pocketkit，versionCode 从 1 重新计（2026-12-09）

- 决定：`app/build.gradle.kts` 的 `applicationId` 改为 `com.saki.pocketkit`，`versionCode = 1`、`versionName = "2.0.0"`；Kotlin `namespace` 与源码目录保持 `com.saki.videocut`。
- 原因：品牌已统一为 saki-PocketKit，包名仍叫 videocut 会一直对不上；而 `namespace` 只影响生成的 R 类与源码包声明，改它要搬 250 个文件并逐个改 package，收益为零，故只改安装标识这一处。
- 代价与取舍：换包名等于换应用——旧版数据不迁移、不能覆盖升级。选择此刻执行是因为调试签名固定（D-50）已经要求所有已装用户卸载重装一次，两次强制重装合并成一次。
- 版本号故意从 1 重新计：如果新包沿用 22，旧包（versionCode 21）会认为有更新，下载到不同包名的 APK 后安装必然失败，陷入「提示更新 → 安装失败」循环；重置为 1 后旧包直接判定无更新，静默停在旧版。
- 回退：把 `applicationId` 改回 `com.saki.videocut`、`versionCode` 回到 22 即可；但已装 2.0.0 的用户会变成另一个应用，同样要卸载。

## D-52 发布封面使用横版主视觉并按比例派生多份（2026-12-09）

- 决定：`docs/assets/` 下同时保留 `cover-saki-banner.png`（16:9，1672×941，主视觉）、`cover-2x1.png`（1280×640，GitHub 社交预览）、`cover-3x1.png`（1500×500，仓库头图）、`cover-1x1.png`（1080×1080）、`cover-4x3.png`（1200×900）、`cover-square-saki.png`（原方形插画）；README 顶部改用横版（width 720），旧 `cover-saki.png` 保留给历史发布页链接。
- 原因：GitHub 发布页正文宽度约 800px、社交预览固定 2:1、仓库头图 3:1，同一张图直接塞进不同位置会被裁掉标题或字标；比例不匹配时用「背景放大模糊 + 前景等比内嵌」填充，避免纯色补边出现接缝。
- 回退：删掉派生图、README 顶部换回 `cover-saki.png` 即可，主视觉原图仍在 `docs/assets/cover-saki-banner.png`。
