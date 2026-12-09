# saki-PocketKit v1.8.0

> 从单页视频工具，变成四个模式的随身工具集：VideoCut（视频）、FileGet（文件）、Livehub（直播）、PicLab（图片）。

首次发布即带完整四模式：顶栏切模式、每个模式三个页签、模式之间互不打断。包名仍是 `com.saki.videocut`，可直接覆盖安装，数据与历史都在。

## 新增

### 四模式骨架

- 顶栏四个模式图标（圆角半透明卡片，透明度可在「我的 → 个性化」调）+ 每个模式三个底栏页签：视频 首页/本地/历史，文件 提取/下载/历史，直播 发现/收藏/历史，图片 图库/修图/批量。
- 切模式不重启、不丢状态：每个模式的页签、各列表滚动位置、粘贴框与批量参数都会记住；重开应用回到上次的模式与页签。
- 原底栏「工具」页下线，能力回到各模式里；「我的」保留顶栏头像入口与底栏最后一项两个入口。

### 图片模式 PicLab

- 图库用系统 Photo Picker 多选（上限 100 张），缩略图本机解码，滚出屏幕即取消解码。
- 修图：裁剪（含预设比例）、旋转 90/180/270、水平/垂直翻转、按像素调尺寸、转格式（JPEG / PNG / WebP）、清 EXIF（全部清除 / 只清 GPS / 保留并改写字段），操作日志可撤销重做。
- 批量：压缩、转格式、改尺寸、加水印、加贴纸、批量重命名、清元数据，一次对多图执行，导出不覆盖原图；宽高比不一致时给「只处理比例一致的 / 全部处理 / 取消」三选项。
- 图片全程本机处理，不发任何网络请求。

### 文件模式 FileGet

- 粘贴链接或整段文本，自动提取 http/https 链接，探测文件名、大小、类型与是否可续传。
- 队列下载，并发 1~5 可调，支持暂停、继续、重试、取消与断点续传；后台下载时顶栏「我的」挂下载角标，切到别的模式也看得见。
- 下载历史可查看、重下、清理。只下载你粘贴的直链，不内置任何网盘解析。

### 直播模式 Livehub

- 支持 B 站、斗鱼、虎牙与通用 m3u8 / flv 地址；发现页可搜索、收藏，历史记录最近看过的房间。
- 全屏播放时自动隐藏顶栏与底栏，退出后系统栏复位。

### 体验

- 静态开屏：首帧与主题同色不闪白，短句按时段随机（四语言），可在设置里关掉直接进首页。
- 13 处彩蛋藏在加载、空列表、解析失败、批量完成等位置；连点顶栏标题七次还有一个。
- 侧栏：大屏或横屏可用，可折叠，默认仍走底栏。

## 破坏性变更

- 底栏「工具」页没了，找不到属于预期：原推荐工具卡片与封面资源已删除，视频、本地的能力都在各自模式里。
- 「我的」不再是底栏第 5 项，改为底栏最后一项 + 顶栏头像入口，两处是同一页。

## 改名与许可

- 显示名由 saki-VideoCut 改为 saki-PocketKit；包名、更新源地址与安装包资源名前缀（`saki-VideoCut-`）都不变，老版本的更新检查不受影响。
- QQ 群进群验证答案同步改为新名 `saki-PocketKit`（大小写敏感）。
- 导出的视频 / 图片 / 音频 / 下载件统一落在 `Pictures` / `Movies` / `Music` / `Downloads` 下的 `saki-PocketKit` 目录。
- 自本版本起，自有源码改为 GNU GPL v3.0（SPDX：GPL-3.0-only）发布；1.0.1 及更早按 MIT 发布的版本不追溯。
- 第三方组件许可与借鉴来源见 [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md)、[docs/BORROWED.md](docs/BORROWED.md)，应用内「我的 → 关于 → 鸣谢名单」同步。

## 修复

- B 站房间号改为取 URL 里最后一个数字段，短号与带后缀的链接不再解析错。
- 批量重命名保留原扩展名大小写；裁剪预设比例在边界尺寸下不再误判。
- 切模式后列表滚动位置丢失、横屏顶栏被一起隐藏、后台下载数跨模式不可见、首次进入模式不落盘：均已修复。
- 无障碍：顶栏模式图标与侧栏页签补「已选中」语义。

## 安装

- 要求 Android 7.0（API 24）及以上。
- 下载 `saki-PocketKit-1.8.0.apk` 直接安装；已在用 saki-VideoCut 的直接覆盖安装即可，不必卸载。
- 安装包资源名仍是 `saki-VideoCut-` 前缀，这是为了老版本的更新检查能找到包，不影响应用名。

## 已知限制

- 直播：虎牙默认走 FLV（Media3 内置 FlvExtractor），未真机验证，黑屏或无声时改用 HLS 线路；斗鱼受平台风控签名限制，当前只能查看房间信息，拿不到播放地址；B 站直播线路的长期稳定性未做压测。
- 图片：EXIF 方向不一致的照片先转正再套水印位置、重名文件被系统追加 `(1)` 这两条未实测。
- 文件：杀进程后从 `.part` 继续、MediaStore 落盘位置在不同厂商 ROM 上的表现未实测。
- 系统适配：Android 7 / 12 / 14 三档开屏首帧、横屏直播退出后的系统栏复位、后台下载前台服务通知、进程被杀后的恢复，未逐档真机验证。

完整未实测清单见 README「未实测项目（1.8.0）」，逐项结论见 [docs/handoff/C-汇总.md](docs/handoff/C-汇总.md) 与 [docs/handoff/C-验收补记.md](docs/handoff/C-验收补记.md)。

## 留到 v1.9.0

- 图层引擎（文字 / 贴纸 / 涂鸦 / 马赛克 / 调色 / 图层）。
- 开屏完整动画（2.4 秒时间轴）与可收起侧边栏。

---

**English summary**: saki-PocketKit v1.8.0 turns the single-purpose video tool into four modes — VideoCut (videos), FileGet (direct-link downloads), Livehub (live streams), PicLab (photos). Switching modes keeps every tab, scroll position and in-progress form; the app reopens where you left it. Photo mode adds crop / rotate / flip / resize / convert / EXIF cleaning plus a seven-op batch pipeline, all on-device. File mode adds a resumable download queue with 1–5 concurrency. Live mode covers Bilibili, Douyu, Huya and generic m3u8/flv. The display name is now saki-PocketKit (package, update URLs and APK asset prefix unchanged), the source is licensed GPL-3.0-only from this release, and exported media goes to a `saki-PocketKit` folder. Requires Android 7.0+.