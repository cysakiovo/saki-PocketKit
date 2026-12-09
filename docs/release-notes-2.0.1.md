<p align="center"><img src="https://raw.githubusercontent.com/cysakiovo/saki-PocketKit/v2.0.1/docs/assets/cover-saki-banner.png" width="420" alt="saki-PocketKit"></p>

# saki-PocketKit v2.0.1

直播广场、播放页与收藏卡片的一次集中升级；同时修好了 B 站主播头像加载不出来的问题。

## 下载

| 文件 | 说明 |
| --- | --- |
| `saki-PocketKit-2.0.1-debug.apk` | 通用调试签名包，arm64-v8a，minSdk 24 / targetSdk 35 |

- 体积：{{SIZE}} 字节
- SHA-256：`{{SHA}}`
- 版本：versionCode 2 / versionName 2.0.1
- 安装标识：`com.saki.pocketkit`

> 2.0.0 与本版共用同一套调试签名，可以直接覆盖安装；从 1.8.x / 1.9.x 升级仍需先卸载（安装标识已从 `com.saki.videocut` 改为 `com.saki.pocketkit`）。

## 直播广场

- **搜索**：广场顶部新增搜索框，可按关键词、分区、平台检索直播间；B 站的分区树可以逐级点进去浏览。
- **直播源**：登记 34 个平台。B 站、斗鱼、虎牙为「可直接播放」档；其余为「仅列表」档——只显示直播列表，点进房间会在系统浏览器打开，切换到这一档时应用不会发出任何列表请求。
- **B 站扫码登录**：二维码在本机生成，用 B 站 App 扫一下即可；不经过第三方服务器。设置 → 账号页可以查看已授权账号并一键移除本机凭证。
- **收藏与历史卡片重做**：左边是封面，左下角是平台色角标；右边是标题（最多两行）、主播头像与主播名、收藏时间。卡片底色取该平台的品牌色 18% 半透明，不遮挡自定义背景。

## 直播播放页

- **竖屏重排**：去掉了压在画面上的清晰度 chip 和播放器进度条；标题、线路、人气/分区/清晰度/状态、收藏/历史/分享，一屏能完整放下，不再需要滑动。
- **横屏**：顶栏右侧和播放控制条各有一个全屏按钮。进入横屏后独占全屏，控件 2.6 秒后自动隐藏，点一下画面可重新唤出；退出播放页会复位屏幕方向，不会卡在横屏。
- **返回按钮**：从整条不透明标题栏改成顶部渐变遮罩，画面不再被裁掉一条。

## 修复

- **B 站主播头像一直转圈**：房间基础信息接口的 `uface` 字段现在返回空值，已改为回落到主播信息接口取头像，实测可正常显示。
- 虎牙分区搜索的列表长度调用写错导致编译失败（本版已修，不影响已发布版本）。

## 开屏与图标

- 应用图标换成 saki 口袋插画（自适应图标 + 圆形图标）。
- 系统开屏不再闪一下粉色图标，与自绘动画共用同一片蓝紫底色。
- 开屏短句按反馈精简：删掉 15 句、新增 7 句，另有一个低概率出现的彩蛋句。
- 动画尾帧停留 0.7 秒，方便看清小字；动画总时长压到 2.66 秒。

## 已知限制

- 本版改动**没有做真机逐项验证**（测试手机无线调试掉线），只完成了构建、94 项 JVM 单测与静态核查。实际观感与交互请以真机为准，有问题欢迎带截图反馈。
- 「仅列表」档的平台需要跳到浏览器观看；抖音、快手、YY、Twitch、YouTube 等需要登录或私有签名的源本版不做。
- 斗鱼在拿不到直播地址时，仍只显示房间信息。

## 验证

- CI：`BUILD SUCCESSFUL`，110 个任务（含 `:app:assembleRelease`），构建日志见 ci-logs 分支。
- 单元测试：`tools/jvm-tests.sh` 共 94 项通过（开屏时间轴 11、短句选择 21、彩蛋 10、批量重命名 25、叠加图 20、EXIF 几何 7）。
- 静态核查：`tools/audit-res.py` 资源引用缺失 0；四语言字符串键一致（1158 / 1153，差 5 个 `translatable="false"` 键）。
- 包体核验：包名、版本号、签名证书指纹、关键类是否进包均已核对。

## English summary

This release focuses on the live section: a search box in the plaza (keyword / area / platform), 34 registered live sources, Bilibili QR sign-in, redesigned favorite and history cards with cover, host avatar and platform-tinted background, and a rebuilt player page where nothing overlays the video in portrait and landscape mode goes true fullscreen with auto-hiding controls. It also fixes the Bilibili host avatar that never loaded. Changes were not verified on a physical device this round; only CI build, 94 JVM unit tests and static checks were run.
