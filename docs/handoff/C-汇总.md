# C 阶段（组装与验收）交接

日期：2026-12-09
分支：`feat/v1.8.0`（基于 `main` = e50f843）
版本：versionCode 19 / versionName 1.8.0

## 1. 提交总表（origin/main..HEAD，截至 a30ecdc 共 51 个提交）

| 任务 | 提交 | 内容 |
| --- | --- | --- |
| P0 | a22b670 | 迁移 feature:photo 52 个源文件（crop 34 / gesture 3 / photoeditor 15）+ exifinterface 1.3.7 |
| S0 | 793a63e | 四模式契约 AppMode / ModeTab / ModeSpec / ModeSpecs / ModeEnv / ModeHosts |
| S4/S5/S6 | d7cfe38 | BatchRename、OverlayMath、ExifGeometry + ExifTools.effectiveSize |
| S2/S3 | 87e24c1 | 开屏短句池（7 组 × 4 语言）+ 彩蛋文案与纯逻辑 |
| H2a | b043e71 | 图片模式三 tab：图库（PickMultipleVisualMedia 100 + 缩略图网格）/ 修图 / 批量 |
| H4 | eb82484 | 静态开屏：core-splashscreen 1.0.1 + 同底色首帧 + SplashGate |
| S8/S9 | a25dd6c | 许可改 GPL-3.0、BORROWED.md、改名 VideoCut/FileGet/Livehub/PicLab |
| S1 | 36936b4 | 模式图标 8 个 + 底栏图标 12 个（24dp vector，aapt2 逐文件通过） |
| 版本 | 7e0af2d | versionCode 19 / versionName 1.8.0 |
| H1 | 19bf611 | 四模式框架：顶栏模式组、每模式三 tab 底栏、ModeHosts 分发、侧栏等价 |
| H6 | 3962f92 | 文件模式：提取 / 队列下载（断点续传）/ 历史 + 前台服务 |
| H4 | 0701a0a | 设置页「显示开屏」开关（四语言） |
| S8 | bd1f2c0 | 应用内鸣谢补 5 项（LinkDeck / link-downloader / Seal / ImageToolbox / ExifInterface） |
| CI | 5cb7dc1 | 构建日志回推 ci-logs 分支 |
| H6 | a41f615 | 私有目录下载文件走 FileProvider 打开 |
| C | 50ab11d | 还原漏提交的 network_security_config.xml 并放行直播明文域名 |
| H3 | 0e7fca6 | 批量处理：压缩 / 转格式 / 改尺寸 / 水印 / 贴纸 / 重命名 / 清元数据 |
| H5 | 077f1e0 | 直播模式：B 站 / 斗鱼 / 虎牙 / 通用直链，Media3 全屏播放 + 收藏 + 历史 |
| C | 8135de8 | CHANGELOG / README / user-guide 同步实际能力 |
| C | c5b690f | 记住上次模式与页签、连点标题七次彩蛋、下线工具页 |
| C | 7eafc10 | README 未实测清单；顶栏模式图标选中态 160ms 过渡 |
| 修 | 041463d | 修 CI 报出的三处编译错误（Semaphore.release 参数、scope.cancel 缺 import、个性化页多余大括号） |
| S7 | e54d0dc | 工具 Tab 审计（全部条目处置=删）+ docs/tools-audit.md |
| C-egg | 2ab4a54 | 彩蛋接线 9 个场景 |
| C-egg | d115ab6 | 补帧率设置与解析失败 A/B 两类彩蛋；修个性化页 LazyColumn 收尾大括号位置 |

规模：267 个文件变更，+24814 / -1106（含 52 个迁入源文件 9350 行）。

说明：上表按计划任务号（P0/S0/H1…）列出 12:00 前的主体提交；之后的修 lint、补文档、CI 迭代等收尾提交见 §6.4 与 §6.5。

## 2. 结构验收（代码层，本机可判定的部分）

- 顶栏：标题 weight(1f) + maxLines=1 + Ellipsis → Spacer → 「我的」入口 → 分组竖线 → 四个模式图标卡片（AppShell.kt ModeTopBar / ModeIconGroup）。长按 Toast 显示模式名，contentDescription 用 ModeSpec.contentDescription。
- 底栏：`ModeSpecs.of(mode).tabs` 恰三项，VIDEO=首页/本地/历史，FILE=提取/下载/历史，LIVE=发现/收藏/历史，PHOTO=图库/修图/批量。侧栏（≥600dp 或横屏）同样是当前模式三项 + 我的。
- 模式切换不重建页面栈：when/AnimatedContent 分发，不用 Pager；状态全在 UiState（modeId / tabIdByMode）。
- 杀进程重开回到上次模式与页签：SettingsStore.lastMode / lastModeTab（key `ui.last_mode` / `ui.last_mode_tab`），AppViewModel.init 恢复，setMode / setModeTab 持久化。
- 直播全屏：live/player 内私有 applySystemBars，DisposableEffect.onDispose 复位并清 KEEP_SCREEN_ON。
- 下载角标：ModeEnv.onBadge → AppViewModel.setModeBadge → UiState.modeBadge。
- 模式图标不透明度：Appearance.modeIconAlpha（0.04~0.30），个性化页滑杆。
- 工具页下线：ui/ToolsScreen.kt 已删（c5b690f），docs/tools-audit.md 记录处置。

## 3. 静态校验证据

- `aapt2 compile --dir app/src/main/res`：通过（res.zip 约 1.40MB，无 stderr）。
- `aapt2 link`（裸链，未合并 AAR）：仅剩开屏主题 8 条 not found（style/Theme.SplashScreen 与三条 attr 由 core-splashscreen AAR 提供，属预期误报），无任何 string/drawable/color 缺失。
- 资源引用检查（/tmp/check_all.js）：MISSING IMPORTS 65 条全为误报（R 生成类、扩展属性/函数）；MISSING RES 3 条误报（android.R 图标、@style 正则截断）；DUP KEYS 0。
- 四语言 key 集合：values 944 / values-en 939 / values-ja 910 / values-zh-rTW 910；已知缺口为 1.7.0 遗留 34 条（editor_zoom_in/out、editor_selection_duration 等）与 translatable=false 的 4 个 mode_*_title，lint 无 MissingTranslation 配置，只是 warning。
- Kotlin 里不硬编码中文：新增目录（mode/egg/splash/live/filemode/photo-gallery/photo-batch）中文字面量 0 处，注释除外。
- 二进制清单：`tools/verify_binaries.sh` → 清单校验通过（12 项）VERIFY OK。
- 字体许可：`app/src/main/res/font` 不存在，无字体许可问题。

## 4. CI 反馈通道

- ci.yml 已加 `permissions: contents: write`，构建日志 `tee build.log`，失败摘要写 Step Summary，结束时把 `build.log` 与 `logs/<short>.log` 强推 `ci-logs` 分支。
- 读日志：`git fetch -f origin ci-logs:refs/remotes/origin/ci-logs && git show origin/ci-logs:logs/<short>.log`。
- 注意：concurrency `cancel-in-progress: true`，连推两次会让前一轮日志被截断，尽量等上一轮跑完再推。

## 5. 未完成 / 遗留

1. 真机项全部未实测（见 README「未实测项目（1.8.0）」5 条）：图片模式手势与裁剪对位、批量 EXIF 转正与水印位置、虎牙 FLV、文件模式 .part 续传与 MediaStore.Downloads 落盘、开屏观感。
2. 斗鱼只显示房间信息（getH5PlayV1 需风控签名 did/tt/auth/enc_data，实测 -9/502）。
3. 虎牙 HLS 实测 403，默认走 FLV；FLV 走 Media3 内置 FlvExtractor，未真机验证。
4. H2b 图层引擎（文字/贴纸/涂鸦/马赛克/调色）与 H4 完整动画（2.4s 时间轴）、可收起侧边栏 → v1.9.0。
5. QQ 群验证名仍为 saki-VideoCut（按计划保留，待用户确认是否改）。
6. modeId 持久化已做，但未做「杀进程后恢复滚动位置」；列表状态靠 rememberSaveable。

## 6. CI 迭代与改名收口（主体提交之后的补充）

### 6.1 应用改名（13b5449）

- `app/src/main/res/values/strings.xml` 的 `app_name` = `saki-PocketKit`（`translatable="false"`，只在默认 values 定义）；beta 测试包 `app/src/beta/res/values/strings.xml` = `saki-PocketKit 测试`（`app/build.gradle.kts:136` 有 `create("beta")` flavor，`applicationIdSuffix=".beta"`）。
- 四个模式标题保持不变（`app/src/main/res/values/strings_mode.xml:4-7`，均 `translatable="false"`）：VideoCut / FileGet / Livehub / PicLab。
- 依据：`/root/.dsh/mobile-inbox/2026-12-09/00-overview-1-turn9.md:44`、`:49`、`:80` —— App 名用 saki-PocketKit，模式顶栏标题去 `saki-` 前缀。
- 安装包与更新源资源名仍沿用 `saki-VideoCut-` 前缀（构建脚本未改名）；QQ 群验证名 `saki-VideoCut` 属群规则，保留待用户确认。

### 6.2 单测修复（3bff843）

| 测试 | 根因 | 修法 |
| --- | --- | --- |
| `EggLinesTest.stringsEgg_allLanguagesContainEveryKey` | 四语言 `strings_egg.xml` 新增 `egg_hidden_seven_taps`，key 数 12→13 | 断言改为 `base.size >= SCENE_COUNT` |
| `BiliLiveResolverTest.roomIdFromUrl_takesFirstNumberInPath` | `LiveHttp.pathId` 取第一个数字段，`/h5/5440` 返回 `5` | `BiliLiveResolver.roomIdFromUrl` 自实现：取路径里最后一个纯数字段，再兜底从后往前抽数字 |
| `BatchEngineTest.reserve_caseInsensitiveAgainstDisk` | `extensionOf` 会 `lowercase()`，`Photo.JPG` 冲突产出 `Photo_1.jpg` | `uniqueVariant` 就地取原始扩展名，不再过 `extensionOf` |
| `BatchEngineTest.renamedName_usesDateAndIndex` | 模板写成 `{date}_{n}{ext}`，而 `{ext}` 不含点 | 模板改 `{date}_{n}.{ext}` |
| `BatchEngineTest.aspectPlan_toleranceBoundary` | `ImgSize.aspect = w/h`，`1000x980` 的比是 1.0204，相对差 0.0204 > 0.02 | 输入改 `ImgSize(1020,1000)`（同）/ `ImgSize(1030,1000)`（不同） |

### 6.3 APK 回推（ddabfd5）

- `ci.yml` 第 14 个 step：构建结束后把 `app/build/outputs/apk/debug/app-debug.apk` 强推 `ci-artifacts` 分支（`app-debug.apk` + `apk/<short>-debug.apk`）。
- 取包：`git fetch -f origin ci-artifacts:refs/remotes/origin/ci-artifacts && git show origin/ci-artifacts:app-debug.apk > dist/saki-VideoCut-1.8.0-debug.apk`。
- 本机不能跑 gradle（内存 7G），CI 是唯一编译/测试通道；`concurrency.cancel-in-progress: true`，连推会截断上一轮日志，攒够改动一次推。

### 6.4 收尾提交（99617bc 之后）

| 提交 | 内容 |
| --- | --- |
| `99617bc` | 修 4 处验收缺口：滚动位置恢复、横屏保留顶栏、顶栏下载角标、首次进模式也持久化；相册目录去源项目名 |
| `4ace1c0` | 工具页审计同步资源清理结果 |
| `137e6f2` | 删四语言 6 个无引用的旧导航键 |
| `4d2aacc` | 补齐 ja / zh-rTW 缺失的 29 个 `editor_*` 文案 |
| `5f0abcc` | CHANGELOG 1.8.0 重写、许可口径精确化、关于页许可声明、CI 可选签名 |
| `82214c8` | 三处仅 SDK29 可用的 MediaStore 写入补 `@RequiresApi(Q)`；ci 回推 lint / R8 报告 |
| `671832f` | 修 5 处 lint error：两处 NewApi 补版本保护、produceState 显式赋值、remember 不再返回 Unit、四语言 `vm_msg_low_battery` 裸 `%` 转义 |
| `17e2a7f` | 清理 13 个无引用字符串键（四语言同步）；CHANGELOG 与验收补记同步 |
| `2f0ba31` | 压制 produceState lint 误报（`@Suppress`） |
| `a30ecdc` | 模式卡片与侧栏补 `selected` 语义（无障碍）；README 未实测清单补「系统适配」一条 |
| `0efadd2` | 本文件（C-汇总）更新过期计数、补 §6.4 收尾提交清单与 §6.5 CI 终态证据 |

### 6.5 CI 终态（关键证据）

- `17e2a7f` 的 `ci-verify` run：`BUILD SUCCESSFUL in 5m 26s`，`GRADLE_EXIT=0`；`testDebugUnitTest` / `lintDebug` / `assembleDebug` / `assembleRelease` / R8（`missing_rules.txt`）/ `lintVitalRelease` 全过。`reports/lint-debug.txt` 统计 = **0 errors, 65 warnings**。
- `a30ecdc` 复用同一流水线复验（强推 `ci-verify` 触发；同 ref 连推会被 `concurrency` 取消，故验证不用主干 ref）。
- 二进制清单：`bash tools/verify_binaries.sh` → **VERIFY OK，12 项校验通过**（enhance 的 4 个模型文件、ncnn 的 8 个 `.a`、`gradle-wrapper.jar`）。
- 构建产物：`ci-artifacts` 分支回推 `app-debug.apk` 与 `apk/<short>-debug.apk`，本机可取包核对 badging。
