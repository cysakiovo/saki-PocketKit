# saki-PocketKit v1.8.1 · 底栏对齐、设置入口与直播广场

<p align="center"><img src="https://raw.githubusercontent.com/cysakiovo/saki-PocketKit/v1.8.1/docs/assets/cover-saki.png" width="420" alt="saki-PocketKit"></p>

1.8.0 之后的一次集中修正与改版：底栏高亮重新对齐图标，设置入口进每个模式的底栏，直播发现页从「粘贴链接解析」换成卡片广场，顺手修掉了批量重命名的闪退。包名仍是 `com.saki.videocut`，覆盖安装即可。

| 模式 | 名字 | 这版的变化 |
| --- | --- | --- |
| 视频 | VideoCut | 底栏第 4 项「设置」，高亮按图标中心对齐 |
| 文件 | FileGet | 同上；下载进度角标改挂顶栏的文件模式图标 |
| 直播 | Livehub | 发现页改为直播广场：封面卡片墙 + 右上角直播源切换 |
| 图片 | PicLab | 批量重命名闪退修复 |

## 下载

| 文件 | 大小 | SHA-256 |
| --- | --- | --- |
| `saki-VideoCut-1.8.1-debug.apk` | {{SIZE}} | `{{SHA}}` |

- 要求 Android 7.0（API 24）及以上，arm64-v8a。
- debug 签名包，可直接覆盖 1.8.0；资产名沿用 `saki-VideoCut-` 前缀，这是应用内更新检查依赖的名字，不影响应用显示名。

## 新增与改版

### 导航与底栏

- 底栏高亮回到图标中心：高亮胶囊改为跟随图标实测中心定位，与选中项图标严格对齐（1.8.0 里量的是整格中心，会偏下）。
- 每个模式底栏固定 4 项：本模式三个页签 + 末尾「设置」。四个模式进入的是同一个设置页，设置页新增「更多」分组（个性化 / 关于与鸣谢）。
- 侧栏（宽度 ≥600dp 或横屏）末尾的「我的」同步换成「设置」，图标改为齿轮。
- 顶栏去掉「我的」头像，改为「标题 + 竖线 + 四个模式图标」，标题过长仍单行省略；文件模式有后台下载时，角标挂在顶栏的文件模式图标上。
- 修复横屏顶栏被隐藏、四个模式够不着的问题（横屏保留顶栏，侧栏仍可折叠）。

### 直播广场

- 发现页从链接输入框换成卡片广场：封面、主播名、主播头像，按平台分组的推荐房间列表，点卡片直接进房间。
- 直播源切换放在卡片区右上角，以「当前直播源：哔哩哔哩」这种标识呈现，可切哔哩哔哩 / 斗鱼 / 虎牙；切换后列表与分页一起重置。
- 保留「粘贴 m3u8 / flv 直链」的次要入口（卡片区右上角文字按钮 → 对话框）。
- 保留加载更多分页、失败重试、空态与「没有更多了」；收藏与历史与 1.8.0 一致，未改数据格式。
- 封面与头像图片由平台列表接口返回，应用不内置图床；无 Coil 依赖，使用自带的内存 LRU + 降采样加载器。
- 全屏播放与退出时的系统栏复位逻辑未改。

### 批量重命名

- 闪退修复：示例新文件名不再在每次重组时于主线程跨进程查询相册（那是主因），改为进后台线程算好再显示；预览不阻塞列表。
- 批量任务的协程补上异常兜底：失败会落到「处理失败」提示，而不是把异常抛到主线程直接杀进程。

## 文档

- `PRIVACY.md`：直播模式补上直播广场实际访问的公开列表接口域名，并说明封面/头像图片域名由平台决定。
- `docs/BORROWED.md`：PureLive 一行补充说明「只参考交互行为（封面卡片墙 + 卡片区右上角直播源切换 + 点卡片进房间），未复制代码、素材、图标、配色或品牌」。
- `CHANGELOG.md`：新增 1.8.1 段。
- `docs/handoff/H3-rename-crash.md`、`docs/handoff/H1-live-plaza.md`：两处改动的排查与改动清单。
- `README.md` / `README.en.md` 顶部换成新版封面图（`docs/assets/cover-saki.png`）。

## 已知限制

- 底栏对齐、直播广场、批量重命名三处改动都**没有真机逐项复测**，先出包给到手上验证；若批量重命名仍崩，请附 `adb logcat -d | grep -n "FATAL EXCEPTION" -A 40` 的第一行异常类名。
- 直播广场依赖平台公开列表接口，接口变动或风控会表现为「加载失败」，点重试即可；虎牙 FLV 播放仍未真机压测。
- 应用图标与开屏图未改动，本版只换了 README 与发布页的封面图。

## 留到 v1.9.0

图层引擎（H2b）、完整开屏动画（H4 动态版）、可收起侧边栏的完整交互、批量重命名的模板语法扩展。

## 验证

- CI：`assembleDebug` 与 `assembleRelease` 均通过，同一提交的 APK 由 Actions 产出后回推 `ci-artifacts` 分支。
- 静态核对：四个模式底栏与侧栏的设置项都指向 `AppViewModel.openSettings()`；新增文案键在 zh / zh-rTW / en / ja 四套 strings 中齐全；被改动的 8 个 Kotlin 文件里的 176 个 `R.string` 引用在 `values` 全部存在。

## English summary

Version 1.8.1 polishes the four-mode shell released in 1.8.0: the bottom-bar highlight is re-anchored to the icon centre, every mode's bottom bar gains a fourth "Settings" item (the side rail's entry becomes Settings too), the top bar drops the profile avatar and carries the download badge on the file-mode icon, landscape keeps the top bar, and the live tab's Discover page becomes a card plaza (cover, anchor name and avatar, with the live-source switcher at the top-right of the card area) while keeping favourites, history, pagination and a paste-direct-link fallback. Batch rename no longer crashes: the sample file name is computed off the main thread and batch coroutines now surface failures instead of killing the process. Package id stays `com.saki.videocut`, install over 1.8.0.
