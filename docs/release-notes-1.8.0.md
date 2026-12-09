# saki-PocketKit v1.8.0 · 四模式首发

从单页视频工具，变成四个模式的随身工具集。包名仍是 `com.saki.videocut`，覆盖安装即可，数据与历史都在。

| 模式 | 名字 | 干什么 | 底栏三页 |
| --- | --- | --- | --- |
| 视频 | VideoCut | 解析、下载、剪辑、增强 | 首页 / 本地 / 历史 |
| 文件 | FileGet | 直链提取、队列下载、断点续传 | 提取 / 下载 / 历史 |
| 直播 | Livehub | B 站 / 斗鱼 / 虎牙 / 通用 m3u8·flv | 发现 / 收藏 / 历史 |
| 图片 | PicLab | 裁剪旋转翻转、转格式、批量处理 | 图库 / 修图 / 批量 |

顶栏四个图标切模式，每个模式各自保留页签、列表滚动位置与未提交的表单；重开应用回到上次的模式与页签。

## 下载

| 文件 | 大小 | SHA-256 |
| --- | --- | --- |
| `saki-PocketKit-1.8.0-debug.apk` | {{SIZE}} | `{{SHA}}` |

- 要求 Android 7.0（API 24）及以上，arm64-v8a。
- 这一版提供的是 debug 签名包，可直接安装；后续版本若改用 release 签名，需要先卸载再装。
- 已在用 saki-VideoCut 的直接覆盖安装，不必卸载。安装包资源名前缀仍是 `saki-VideoCut-`，这是老版本更新检查依赖的名字，不影响应用显示名。

## 新增

### 四模式骨架

- 顶栏：左侧标题、右侧「我的」头像、四个模式图标（圆角半透明卡片，透明度可在「我的 → 个性化」调），四段总宽 360dp 以内，标题过长单行省略。
- 每个模式三个底栏页签，页签固定两字；原底栏「工具」页下线，能力回到各模式里；「我的」保留底栏最后一项与顶栏头像两个入口。
- 切模式不重建页面：按「模式 + 页签」保存状态，切回来滚动位置还在，仍然不预建离屏页面。
- 侧栏：宽度 ≥600dp 或横屏时自动启用，可折叠到 56dp，与底栏是替代关系；横屏保留顶栏，四个模式不丢入口。

### 图片模式 PicLab

- 图库用系统 Photo Picker 多选（上限 100 张），缩略图本机解码，滚出屏幕即取消解码。
- 修图：裁剪（含预设比例）、旋转 90/180/270、水平/垂直翻转、按像素调尺寸、转格式（JPEG / PNG / WebP）、清 EXIF（全部清除 / 只清 GPS / 保留并改写字段），90° 旋转正确改写入 EXIF 方向；操作日志可撤销重做。
- 批量：压缩、转格式、改尺寸、加水印、加贴纸、批量重命名、清元数据，一次对多张执行，导出不覆盖原图；宽高比不一致时给「只处理比例一致的 / 全部处理 / 取消」三选项。
- 全程本机处理，不联网。

### 文件模式 FileGet

- 粘贴链接或整段文本，自动提取 http/https 链接，探测文件名、大小、类型与是否支持续传。
- 队列下载，并发 1~5 可调，支持暂停、继续、重试、取消；用 `Range: bytes=` 断点续传，206 续写、206 之外按整包重下。
- 后台下载时顶栏「我的」图标挂下载角标，切到别的模式也看得见。
- 下载历史可查看、重下、清理。只下载你粘贴的直链，不内置任何网盘解析。

### 直播模式 Livehub

- 支持 B 站、斗鱼、虎牙与通用 m3u8 / flv 地址；发现页可搜索、收藏，历史记录最近看过的房间。
- 全屏播放自动隐藏顶栏与底栏，退出后系统栏复位。

### 体验

- 静态开屏：系统开屏与自有开屏同底色同图标，中间不闪白；短句按「凌晨 / 早上 / 中午 / 下午 / 傍晚 / 深夜」六个时段随机，四语言各一套；设置里可关掉直接进首页。
- 彩蛋 13 处，藏在加载、粘贴为空、链接过长、批量完成、空列表、解析失败等位置；连点顶栏标题七次还有一个。
- 无障碍：四个模式图标与侧栏页签补「已选中」语义。

## 修复

- 开屏卡死：首个包里系统开屏的放行条件写成了「等自有开屏首帧回调」，而系统开屏正是靠拦住第一帧压住画面的，两者互相等待。现在放行只看 300ms 时间上限，任何机型都不会再卡住。
- B 站房间号改为取 URL 里最后一个数字段，短号与带后缀的链接不再解析错。
- 批量重命名保留原扩展名大小写；裁剪预设比例在边界尺寸下不再误判。
- 切模式后列表滚动位置丢失、横屏顶栏被一起隐藏、后台下载数跨模式不可见、首次进入某模式不落盘，均已修复。
- 图片导出的照片不再落到系统相册的 `Pictures/LinkDeck`，改为 `Pictures/saki-PocketKit`。

## 破坏性变更

- 底栏「工具」页移除，原推荐工具卡片与封面资源已删除；视频与本地能力都在各自模式里。
- 「我的」不再是底栏第 5 项，改为底栏最后一项 + 顶栏头像入口，两处是同一页。

## 改名与许可

- 显示名由 saki-VideoCut 改为 saki-PocketKit；包名、更新源地址、安装包资源名前缀都不变，老版本更新检查不受影响。
- QQ 群进群验证答案同步改为 `saki-PocketKit`（大小写敏感）。
- 导出的视频 / 图片 / 音频 / 下载件统一落在 `Movies`、`Pictures`、`Music`、`Downloads` 下的 `saki-PocketKit` 目录；旧目录里的文件不受影响，需要的话手动搬。
- 自本版起自有源码按 GNU GPL v3.0（SPDX：`GPL-3.0-only`）发布；1.0.1 及更早按 MIT 发布的版本不追溯。
- 第三方组件与借鉴来源见 [THIRD_PARTY_LICENSES.md](https://github.com/cysakiovo/saki-PocketKit/blob/main/THIRD_PARTY_LICENSES.md)、[docs/BORROWED.md](https://github.com/cysakiovo/saki-PocketKit/blob/main/docs/BORROWED.md)，应用内「我的 → 关于 → 鸣谢名单」同步。

## 已知限制

- 直播：虎牙默认走 FLV（Media3 内置 FlvExtractor），未真机验证，黑屏或无声时改用 HLS 线路；斗鱼受平台风控签名限制，当前只能查看房间信息，拿不到播放地址；B 站直播线路的长期稳定性未做压测。
- 图片：EXIF 方向不一致的照片先转正再套水印位置、重名文件被系统追加 `(1)`，这两条未实测。
- 文件：杀进程后从 `.part` 继续、MediaStore 落盘位置在不同厂商 ROM 上的表现未实测。
- 系统适配：Android 7 / 12 / 14 三档的开屏首帧、横屏直播退出后的系统栏复位、后台下载前台服务通知、进程被杀后的恢复，未逐档真机验证。

完整未实测清单见 README「未实测项目（1.8.0）」，逐项结论见 [docs/handoff/C-汇总.md](https://github.com/cysakiovo/saki-PocketKit/blob/main/docs/handoff/C-汇总.md)。

## 留到 v1.9.0

- 图层引擎（文字 / 贴纸 / 涂鸦 / 马赛克 / 调色 / 图层）。
- 开屏完整动画（2.4 秒时间轴）。
- 可收起侧边栏的独立开关。

## 验证

CI（GitHub Actions）跑 `assembleDebug`、`assembleRelease`、单元测试与 lint：构建通过、lint 0 errors。四个新模块（SplashLinePicker / EggLines / BatchRename / OverlayMath）共 76 个 JVM 用例全绿。真机未验证项如实列在上面「已知限制」。

---

**English**: saki-PocketKit v1.8.0 turns the single-purpose video tool into four modes — VideoCut (videos), FileGet (direct-link downloads), Livehub (live streams), PicLab (photos). Switching modes keeps every tab, scroll position and in-progress form; the app reopens where you left it. Photo mode adds crop / rotate / flip / resize / convert / EXIF cleaning plus a seven-op batch pipeline, all on-device. File mode adds a resumable download queue with 1–5 concurrency. Live mode covers Bilibili, Douyu, Huya and generic m3u8/flv. The display name is now saki-PocketKit (package, update URLs and APK asset prefix unchanged), the source is licensed GPL-3.0-only from this release, and exported media goes to a "saki-PocketKit" folder. Requires Android 7.0+. The attached APK is debug-signed.
