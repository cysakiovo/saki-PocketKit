# C 组装验收补记（本机可判定部分）

> 作者：S7/S9 责任人（本轮）。只写实际跑过的检查与结论；没跑过的一律标「未验证」。
> 记录时间：2026-12-09。分支 feat/v1.8.0，对应提交见文末。

## 做了什么

### 1. 四语言字符串对齐（结构层，本机 python 扫描）

- 扫描范围：`app/src/main/res/values*/strings*.xml` 共 73 个文件；全部可被 XML 解析，无重复 `<string name>`。
- key 差异只剩两处，均已核实属预期：
  - `values-en` 缺 5 键：`app_name`、`mode_file_title`、`mode_live_title`、`mode_photo_title`、`mode_video_title`。这 5 键在 `values/strings_app.xml`、`values/strings_mode.xml` 里都是 `translatable="false"`，值固定为 saki-PocketKit / VideoCut / FileGet / Livehub / PicLab，不需要翻译。
  - `values-ja`、`values-zh-rTW` 各缺 34 键：`app_name` 同上，其余 33 个 `editor_*`（`editor_cancel`、`editor_brand_badge`、`editor_export_mode_encode` …）是 1.7.0 剪辑页重做（e50f843）遗留，`values/strings_player.xml:158` 与 `values-en/strings_player.xml:158` 有、ja 与 zh-rTW 无。
- `app/build.gradle.kts` 与根 `build.gradle.kts` 都没有 `lint { }` 配置块，`MissingTranslation` 保持 AGP 默认 warning 级，不会让 `lintDebug` 失败；是否要在 v1.8.0 收掉那 33 个 editor_* 缺口，取决于要不要给补翻译（属 1.7.0 债，不是本次引入）。

### 2. 合规四一致（BORROWED / THIRD_PARTY_LICENSES / README / 应用内鸣谢）

- `docs/BORROWED.md`（56 行）、`THIRD_PARTY_LICENSES.md`（502 行）、`README.md`（318 行）都登记了 LinkDeck / yt-dlp / Seal / ImageToolbox / Kotlin。
- 应用内鸣谢名单在 `app/src/main/java/com/saki/videocut/ui/ProfileScreen.kt:91` 的 `ThanksItem` 与 `:99` 的 `private val Thanks: List<ThanksItem>`，共 24 条；四语言 `values*/strings_about.xml` 各有 `about_thanks_usage_1..24` + `about_thanks_usage_format`。
- 注意：条目名（LinkDeck / yt-dlp / Seal / ImageToolbox）硬编码在 `ProfileScreen.kt`，不在 strings；以后核查鸣谢要搜 `.kt`，只搜 strings 会漏。
- 迁入文件 SPDX：`app/src` 下有 SPDX 头的 kt 共 24 个，全部是 `Copyright (c) 2026 saki-LinkDeck contributors` + `GPL-3.0-or-later`，且没有任何文件带其它第三方 SPDX；与 BORROWED「一、迁入代码」表对得上。1.8.0 新写的 live / filemode / splash / egg / photo/batch 文件不带第三方头，符合 C §3.5「只对迁入文件保留原头」的口径。

### 3. 新增 UI 无硬编码中文

- 扫描 `ui/`、`mode/`、`filemode/`、`live/`、`photo/`、`splash/`、`egg/` 七个目录全部 kt：字符串字面量里不含中日韩字符（0 处）。彩蛋文案已走 `R.string`（`egg/EggLines.kt`），符合「彩蛋也应走资源」。
- 全仓 `app/src/main/java` 里仍带中文的字面量集中在 1.7.0 老代码：`enhance/EnhancePipelineImpl.kt`（超分/补帧耗时文案、错误文案）、`enhance/EnhanceService.kt:172/191/205`（通知栏标题「视频补帧与画质增强」）、`extract/*Extractor.kt` 的兜底标题（`"AcFun 视频"`、`"央视频视频"`、`"抖音视频 $id"`、`"默认画质"`、`"标清"` 等，约 57 行）。这些会随视频标题/画质名显示给英文和日文用户，属真实的 i18n 缺口，但都是 1.7.0 既有实现、分散在 30 多个抽取器里，本轮不改（改动面大且回归风险高），登记为遗留。

### 4. 版本与产物

- `app/build.gradle.kts:89` `versionCode = 19`、`:90` `versionName = "1.8.0"`，与 C §3.6 一致。
- `dist/version.json` 仍是 1.7.0（versionCode 18）——那是 1.8.0 发布时要由 `tools/publish_github.py` 重新生成的产物，不是源码缺陷，发布前别忘。

### 5. 开屏形状与版本切分

- `splash/SplashGate.kt:100` 用单个矢量 `R.drawable.ic_splash_icon`，加一行短句（`SplashPage`），停留 720ms，系统关动画时直接跳过；四个模式图标只出现在顶栏（`ic_mode_*_filled/outline`，8 个矢量），没有 PNG 多倍图。
- 这与 00-overview §2 的 v1.8.0「静态开屏」切分一致；C §3.4 的「开屏四图标」属 v1.9.0 完整开屏动画，本版不适用。

### 6. 本轮改的文件

- `PRIVACY.md`：标题与正文改用 saki-PocketKit（并注明 1.7.0 及更早名为 VideoCut）；把原来「文件模式与直播模式」合并的一句拆开，按代码里实际出现的域名分别写：文件模式只用你粘贴的那条直链的域名；直播模式只有 `api.live.bilibili.com`、`live.bilibili.com`、`www.douyu.com`、`www.huya.com`、`mp.huya.com` 加通用直链自身域名。域名清单来自 `live/*LiveResolver.kt` 与 `live/LiveHttp.kt` 的 grep 结果。
- `app/src/main/res/values*/strings_app.xml`：四语言各删 6 个无引用旧键 `app_tab_files` / `app_tab_history` / `app_tab_me` / `app_nav_title_home` / `app_nav_title_files` / `app_nav_title_history`（共 24 行）。删除前 grep 过 kt、`@string/`、`getIdentifier` 三种引用方式均为 0；`app_nav_title_home` 的值当时还是旧名 VideoCut，留着会在某条路径上显示旧名。保留 `app_tab_home`（`photoeditor/PhotoViewModel.kt:40`）与 `app_nav_title_me`（`ui/AppShell.kt:378/419/711/717`）。
- `README.md:129`：安装方式一的说明句里旧应用名改成 saki-PocketKit（APK 文件名前缀仍是 `saki-VideoCut-`，按 S9 决策不变）。

## 没做什么

- 没有编译验证：本机只有 7G 内存，按 00-overview 规则不在本机跑 gradle，全部结构检查都是源码级 grep/python 扫描；能否编译以 GitHub Actions 的 CI 结果为准。
- 没跑 `lintDebug`，因此 `MissingTranslation` 的实际条数没有实测，只从 AGP 默认等级推断不阻断。
- 没改 1.7.0 遗留的中文文案（`extract/*`、`enhance/*`），理由见上。
- 没动 `docs/handoff/C-汇总.md`（另一位写入者的文件）。注意它引用的旧键 `app_nav_title_home` 在本轮已删除，若后续按 key 检索会查不到。
- 没改 `docs/handoff/S9.md`：其中 §「没改 … strings_app.xml 的 app_nav_title_…」一句描述的是当时状态，现已被本轮删除动作覆盖，需要的话由 S9 作者补一行。
- 没碰 H 系列与 photo 代码。

## 对别人文件的需求

- 字符串主人：那 33 个 `editor_*`（ja / zh-rTW 缺）要不要在 1.8.0 补翻译，需一次决策；补的话请一次改两语言，别只改一边。
- 发布负责人：发 1.8.0 前重生成 `dist/version.json`（现为 1.7.0），并确认 `saki-VideoCut-` 资产名前缀不变。
- 抽取器主人：`extract/*` 与 `enhance/*` 的中文字面量若要收进资源，建议作为独立任务（涉及 30 多个文件 + 四语言新增键），不塞进 C 验收。

## 需真机验证的点

- 本轮改动只有文案与删除死键，理论上不涉及布局；仍需一次真机跑「顶栏四模式 + 顶栏标题 360dp 不换行」，确认删掉 `app_nav_title_home` 后没有任何界面回退到包名或空标题。
- 覆盖安装 1.7.0 → 1.8.0 后，关于页鸣谢 24 条是否仍完整显示（本轮没动，但字符串表动过）。

## 补记二：C §4 最终修饰项的本机判定

- 彩蛋密度（C §4「彩蛋密度」）: 入口只有 egg/EasterEggs.kt 的 eggText(context, scene) 与 withReason(egg, reason)，文案在 egg/EggLines.kt + egg/EggScene.kt（每语言 12 条）。挂点共 8 处，全部挂在**空态或失败态**，且同屏单槽互斥，不会叠字：filemode/FileModeHost.kt:533（VIDEO_NOT_FOUND）、photo/batch/BatchScreen.kt:300（COMPRESS_PROGRESS / BATCH_RUNNING）、live/LiveModeHost.kt:81（LIVE_MODE_ENTER 一次性提示，收藏 tab 让位给空态梗）、live/LiveModeHost.kt:470 与 :707（FAVORITES_EMPTY 挂在既有空态说明下方）、ui/AppDialogs.kt:295（PARSE_FAIL_A / PARSE_FAIL_B 按 ErrorKind 分流：BAD_RESPONSE / IO_ERROR → A，NO_VIDEO_INFO / NO_PLAYABLE_URL → B）、ui/HistoryScreen.kt:212（VIDEO_LIST_EMPTY，仅 history 为空时）、ui/EnhanceScreen.kt:356（FRAME_RATE_SETTING）、ui/HomeScreen.kt:187（PASTE_EMPTY / LOADING / LINK_TOO_LONG 单槽互斥）。结论: 密度合理，不改。
- 文案统一（C §4）: 本轮既有提交已清完四语言死键与无引用导航键；引用交叉核查（全量 kt 的 @string/ 与 R.string. 对 19 个 values 文件）定义 1035 / 引用 1003 / **缺失 0**，删键没打断任何引用。
- CHANGELOG 结构（C §3.6 版本一致性）: 原有两个重复小节（## Unreleased 与 ## 1.8.0（2026-12-09））已合并为单一 1.8.0，把「QQ 群验证名待用户确认」「更新资源名仍用 saki-VideoCut- 前缀」并入改名小节，补「开屏动画」条目，末尾加「**留到 v1.9.0**」小节（图层引擎、开屏完整动画、可收起侧边栏）。现 186 行。
- APK 体积增量（C §4「100KB 级」）: 本机无法判定。ci-artifacts 分支只有 debug 包（apk/ddabfd5-debug.apk 与 apk/app-debug.apk，各 46.33 MB），debug 带调试符号且 minify 关闭，与 1.7.0 release 不可比。需发布负责人用 release 包与 1.7.0 release 包对比。
- 动画时长（C §4「选中态 ≤200ms」）: 图标配色 animateColorAsState 160ms、指示器 spring(DampingRatioNoBouncy) 满足；ui/AppShell.kt:175-183 模式切换的 320/240ms 是转场动画（H1 所有，非选中态），不改，仅记录。

## 补记三：纯 JVM 单测复跑与文案/合规修补（本轮）

- 单元测试不再只靠 CI：用 gradle 8.9 自带的 kotlin-compiler-embeddable-1.9.23.jar 直接编译 6 个主源文件 + 4 个测试类 + 自建 R 桩，产物在 /tmp/ktv18，编译 0 error 0 warning。结果：SplashLinePickerTest 21、EggLinesTest 10、BatchRenameTest 25、OverlayMathTest 20，共 76 用例全通过（java -cp ... org.junit.runner.JUnitCore，cwd = 仓库根，因为测试按相对路径读 values/*.xml）。
- 负对照（证明不是空跑）：把 cwd 换成 /tmp 重跑 SplashLinePickerTest 立刻 4 条失败，原文 `java.lang.AssertionError: resource not found: values/strings_splash.xml, tried [/tmp/values/strings_splash.xml, /tmp/src/main/res/values/strings_splash.xml, /tmp/app/src/main/res/values/strings_splash.xml, /tmp/../app/src/main/res/values/strings_splash.xml]`，结果 `Tests run: 21, Failures: 4` —— 说明那 4 个用例确实在读仓库里的真实 XML 校验句数与去重。
- 纯 JVM 编译没有踩 Android 依赖：4 个测试类只 import org.junit.Assert.*、java.io.File、kotlin.random.Random；OverlayMathTest 依赖的 PresetLayer 来自 photo/model/OverlayPreset.kt 的纯 data class；SplashLinePickerTest 完全不引用 R。启动器需要把 kotlin-stdlib / trove4j / annotations / kotlin-reflect / kotlin-script-runtime / kotlin-daemon-embeddable 放进 `java -cp`（只给单 jar 会 NoClassDefFoundError: kotlin/jvm/internal/Intrinsics；缺 trove4j 会 NoClassDefFoundError: gnu/trove/THashMap），而编译器 `-cp` 参数里只放 stdlib+junit+hamcrest。
- R 桩核对顺带查出一个易误判点：`splash_line_default` 与 `splash_logo_content_description` 不在 values/strings_splash.xml，而在 strings_splash_ui.xml:9-10（四语言齐全）；values/strings_splash.xml 里 `<string name=` 计数为 0，只有 7 个 `<string-array>`（general 池 24 句）。egg 的 12 个键在 strings_egg.xml 四语言 12/12 齐全，缺失 0。
- 文案修补：values-ja 与 values-zh-rTW 的 strings_player.xml 各补 29 个 1.7.0 遗留的 editor_* 键（4d2aacc），补后四语言 real gaps 归零，仅剩 app_name 与 4 个 mode_*_title（均 translatable="false"，属预期）。
- 合规表述：四语言 `dialog_security_body` 首句「仅供学习交流与技术研究使用」改为「按 GPL-3.0 授权发布……（含商业用途）」（31f2424），与 DECISIONS.md D-42 的 GPL-3.0-only 一致；源码里已无该句式。
- 文档与新四模式结构脱节处已修（4f3fd05）：CONTRIBUTING.md 标题与翻译流程（原以已删的 strings_tools.xml 为例）、SECURITY.md 标题与进群验证名、docs/developer-guide.md 的 ToolsScreen 行 / strings 清单 / 版本号 / 「1.0.0（在途）」、docs/tools-audit.md 第 1 条状态。
- 仍需他人决策：① 21 处 SPDX 头写 GPL-3.0-or-later，与 D-42 的 GPL-3.0-only 口径不一（只影响文档表述，不建议改文件头）；② 鸣谢四处（应用内 Thanks / README 表 / THIRD_PARTY_LICENSES / BORROWED）条数口径需统一；③ 应用内是否需随包提供 GPL 全文（当前 assets/ 只有 enhance/）。

## 补记四：关于页许可声明接线、许可口径精确化、CI 可选签名（本机可判定）

### 1. 关于页现在真的会渲染许可说明
- 现状：`about_license_note` 此前在四语言 `values*/strings_misc.xml` 各有一条，但 `app/src` 内 0 处引用，关于页从不展示。
- 改动：`app/src/main/java/com/saki/videocut/ui/ProfileScreen.kt` 的 about `SectionCard`（`R.string.about_section_title`，:466 起）里，在两个 `OutlinedButton`（`about_notice_button` / `about_security_button`）之后、`about_feedback_title` 之前插入 6 行：`Text(text = stringResource(R.string.about_license_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)` + `Spacer(12.dp)`。
- 前提逐项核实：`MaterialTheme` 已在 :38 import；`colorScheme` 该文件内另有 4 处使用；四个语言目录的键均存在（各 1 条）。
- 未验证：没有跑 Compose 预览，也没有真机截图；排版是否与上下 Block 间距协调属视觉项。

### 2. README 许可口径改精确（SPDX 逐字可查）
- 自有源码的 3 处中文口语 + 3 处英文口语改成 `GPL-3.0-only`：`README.md:7`、`:219`、`:300`、`:301`（1.8.0 变更条目），`README.en.md:7`、`:217`、`:301`。（`README.md:316` / `README.en.md:326` 讲的是「GPL-3.0 本身就允许商用」，指许可证本身，保留原样。）
- 第三方条目里 `yutto`、`bilimiao2`、`link-downloader` 仍写 `GPL-3.0`：上游仓库没有标 `-only` / `-or-later`，照录。为此在两份 README 的鸣谢表下方各加一句说明（`README.md:284`、`README.en.md:282`）。
- 依据：`DECISIONS.md:314-319`（D-42）定为 `GPL-3.0-only`；`grep -c 'SPDX-License-Identifier: GPL-3.0-or-later'` 现为 15，全部在 `app/src/main/java/com/saki/videocut/photoeditor/`（迁入自 saki-LinkDeck，保留上游头）。

### 3. CI 新增可选的 release 签名，产物回推同时收 release
- `.github/workflows/ci.yml` 现 15 个 step：新增第 14 步「签名 release APK（未配置 secret 时跳过）」（id `sign`），读 4 个 secret：`RELEASE_KEYSTORE_BASE64` / `RELEASE_KEYSTORE_PASSWORD` / `RELEASE_KEY_ALIAS` / `RELEASE_KEY_PASSWORD`；没有 `RELEASE_KEYSTORE_BASE64` 或没有 unsigned 包时 `exit 0` 直接跳过，因此**不配 secret 的现在这个仓库行为不变**。
- 有 secret 时：`base64 -d` 到 `$RUNNER_TEMP/release.jks` → 取 build-tools 最高版本 → `zipalign -f -p 4` → `apksigner sign --min-sdk-version 24 --out app/build/outputs/apk/release/app-release.apk` → `apksigner verify --print-certs` 前 4 行进日志。
- 第 15 步（原「推 debug APK」）改为 debug/release 都推：根目录 `app-debug.apk` / `app-release.apk`，另有 `apk/<short>-debug.apk` / `apk/<short>-release.apk`；两者都没有时跳过。
- 已做本机校验：`python3 -c yaml.safe_load` 通过；yaml 中两个新 step 的 `run` 脚本抽出后用 `bash -n` 语法通过。**未做**：没有真跑过一次带 secret 的 workflow（仓库当前没配 secret），所以 apksigner 参数在 runner 上的实际行为属未验证。
- 因此 C §7「可安装 app-release.apk」的结论仍是：**要真出签名包，得先把 4 个 secret 配上再触发一次 CI**；否则 `ci-artifacts` 分支只有 `app-debug.apk`。

## 补记五：C §5 结构条目的 5 处修复（提交 99617bc）

这些是 final-check / c5-struct 两份只读核查指出的「不满足」项，本机可直接改，已改完推送。改动全部只碰代码与四语言 xml，不涉及他人文件所有权。

### 1. 切模式后滚动位置丢失（原判定：不满足）
- 原因：`ui/HomeScreen.kt:100`、`FilesScreen.kt:78`、`HistoryScreen.kt:84` 的 `rememberLazyListState()` 是页面局部 remember，而 `mode/ModeHosts.kt:15-22` 按模式换分支，旧分支 dispose 后状态就没了。
- 改法：`ui/AppShell.kt` 的 `TabScaffold`（:622 起）加 `val saveableStateHolder = rememberSaveableStateHolder()`（import 在 :73），把宿主内容包进 `saveableStateHolder.SaveableStateProvider(spec.mode.id + ":" + tab.id) { ModeHosts.Content(env) }`（:654）。`rememberLazyListState` 内部是 rememberSaveable，provider 让它在分支消失时存快照、切回来还原。
- 没做：子页栈（`AppState.kt:178 val screen: Screen = Screen.Home` 仍是单字段）。C §5 只要求「切模式不重建」，页内子页返回靠各页自己处理，未新增返回栈。

### 2. 横屏四模式不可达（原判定：不满足，侧栏等价）
- 原因：`ui/AppShell.kt:222 showTopBar = !landscape`，横屏时顶栏与底栏一起消失，只剩侧栏，而 `SideRail` 里只有当前模式的三个页签和「我的」，四个模式的入口只在顶栏 `ModeIconGroup`。
- 改法：改成 `showTopBar = true`（:225），横屏保留顶栏；侧栏仍自动收起（:152-154 的 LaunchedEffect 未动）。现在横屏形态是「顶栏（四模式入口）+ 收起态侧栏 + 内容」。

### 3. 顶栏没有下载角标（原判定：不满足）
- 原因：角标只在底栏当前选中项渲染（`ui/AppShell.kt:551-557`），数据源 `modeBadge` 由 `filemode/FileModeHost.kt:88` 上报，切模式时 `AppViewModel.setMode` 会把它清零，所以文件模式在后台下载时切到别的模式就看不见了。
- 改法：`AppState.kt:208` 新增 `val fileDownloads: Int = 0`；`AppViewModel.kt` 新增 `fun setFileDownloads(count: Int)`（值不变不写状态）；`ui/AppShell.kt:146-149` 在壳层订阅 `DownloadQueue.tasks` 算 `count { it.isActive }` 并上报（不放文件模式宿主里，宿主切走就 dispose 了，后台任务仍在跑）；顶栏「我的」图标外套 `BadgedBox`，`fileDownloads > 0` 时挂 `Badge`。
- 无障碍：图标 contentDescription 在下载中改为新增的 `app_download_in_progress`（四语言各一条，`strings_app.xml` 第 5 行），否则 TalkBack 只读得到「我的」。

### 4. 首次进入的模式不落盘 tab（原判定：满足但有边界）
- 原因：`AppViewModel.persistMode` 里 `tabId ?: return`，首次切到某模式时 `tabIdByMode` 还没这个键，于是 `ui.last_mode` 不更新，杀进程重开回不到这个模式。
- 改法：`setMode` 先算 `val tabId = state.value.tabIdByMode[target.id] ?: ModeSpecs.of(target).tabs.first().id`，upd 里同时写 `tabIdByMode` 与 `tab`，末尾 `persistMode(target.id, tabId)`；`persistMode` 首行兜底改成 `tabId ?: ModeSpecs.of(AppMode.fromId(modeId)).tabs.firstOrNull()?.id ?: return`。

### 5. 导出照片落在 Pictures/LinkDeck（合规：源项目名进了用户可见路径）
- `photoeditor/save/MediaSaver.kt:26` 的 `GALLERY_SUBDIR` 由 `"LinkDeck"` 改为 `"saki-PocketKit"`。C §5 要求交付物不出现源项目名称，系统相册目录名用户直接可见，属于会被人一眼看到的残留。

### 本机判定不了、留给真机的部分
- 上面 5 处都只能做静态核对（编译与真机在 CI / 手机）。特别是 `SaveableStateProvider` 的滚动恢复、`BadgedBox` 角标读数、横屏顶栏 360dp 下的排布，必须真机确认。



## 补记六：CI 反馈的两件事（提交 99617bc 之后）

### 1. ProduceStateDoesNotAssignValue 复报（lint 误报，已压制）
- 99617bc 的 CI 在 `lintDebug` 仍失败，只剩 1 error 78 warnings，位置还是 `app/src/main/java/com/saki/videocut/photo/gallery/GalleryScreen.kt:286`。
- 671832f 已把 `value = if (...) A else B` 拆成 `val next = ...; value = next`，赋值确实在 producer lambda 内（现在是 :292-294），lint 的 `ProduceStateDetector` 对「先算局部变量再赋给 value」这一形态识别不到，属于检测器误报，不是代码问题。
- 处置：在 `rememberThumbnail` 上加 `@Suppress("ProduceStateDoesNotAssignValue")`，并在函数内留注释说明为什么压制。没有改 `produceState` 的用法——换成 `remember + LaunchedEffect` 语义等价，但会丢掉「格子滚出屏幕就取消解码」这个既有收益。
- 顺带确认：99617bc 的 CI 里 NewApi（两处）、RememberReturnType、StringFormatInvalid 都不再出现，本轮只剩这一条。

### 2. 清理 13 个四语言全零引用的文案键
- 在 `app/src`（kt + xml + java）逐键用词边界正则复核，13 个键除自身定义行外引用数均为 0，故四语言同步删除，共 20 个文件 52 行。
- 删除清单：`history_sort_time` / `history_sort_duration` / `history_sort_size`（已被 `vm_history_sort_*` 取代，`data/HistoryQuery.kt:10-12` 用的是新键）、`filemode_toast_delete_failed`、`filemode_toast_concurrency`（并发提示已换成 `filemode_download_concurrency`）、`dialog_copy_group`、`enhance_copied`、`enhance_copy_qq`、`enhance_feedback_qq`、`enhance_feedback_join_hint`、`enhance_error_detail`、`settings_update_error`、`dialog_error_detail`。
- 保护项未动：`app_name`（`translatable="false"`，`AndroidManifest.xml:21` 引用）、`photo_batch_hint`、`mode_icon_hint`、`editor_start_time`、`editor_end_time`、`editor_timeline`、`editor_concat_selected`、`home_sessdata_hint`、`live_action_clear_history`、`live_label_quality`、`live_player_loading`。
- 校验：删后 values 1016 条、三个翻译目录各 1011 条，差集仍是原来那 5 个 `translatable="false"` 键，没有新增 MissingTranslation；20 个文件 XML 均可解析；`git diff --numstat` 全是 `0 N`，无整文件重写。

## 补记七：无障碍 selected 语义与 README 未实测清单补第 6 条

### 1. 模式卡片 / 侧栏项补 selected 语义（`ui/AppShell.kt`）
- 起因：c5-struct 判定「TalkBack 能读到 `contentDescription`，但模式卡片与 `RailItem` 没有 `selected` 语义」——选中与否只靠图标颜色和背后那层底色，读屏用户听不出来当前在哪个模式。
- 改动 3 处：新增 `import androidx.compose.ui.semantics.selected` 与 `import androidx.compose.ui.semantics.semantics`；`ModeIconGroup` 每一格的 `Box` 在 `.background(iconBg)` 之后加 `.semantics { this.selected = selected }`；`RailItem` 的 `Row` 在 `.clip(RoundedCornerShape(12.dp))` 之后加同样一行。写 `this.selected` 是因为局部量/参数也叫 `selected`，不这么写会被当成自赋值。
- 没做：没加 `role = Role.Button`（`combinedClickable` / `clickable` 已经让节点可点击，读屏会说「双击即可激活」，再加 role 属于锦上添花）；**没在真机开 TalkBack 听播报**，属未验证。

### 2. README 未实测清单补第 6 条「系统适配」
- C §6 要求真机验证 6 点，README 原来只有 5 条（图片、批量、直播、文件、开屏），漏了系统层这一组。
- `README.md` 未实测清单第 5 条后新增「**系统适配**」：Android 7 / 12 / 14 三档的静态开屏首帧、横屏进入直播全屏后的系统栏复位、文件后台下载的前台服务通知、进程被杀后回到上次模式与页签，均未逐档真机验证。
- `README.en.md` 同步新增「**System integration**」，内容对应。
- 措辞一律写「未逐档真机验证」，没有写「已验证」。

### 3. 「子页栈保留」的边界（本就保住 rememberSaveable，普通 remember 会重置）
- 切模式时旧分支被 dispose，`SaveableStateHolder` 只能保存走 `rememberSaveable` 的状态。抽查确认主要状态都用了它：`filemode/FileModeHost.kt:136`（粘贴框内容）、`filemode/FileModeHost.kt:322`（展开的任务项 id）、`live/LiveModeHost.kt:149`（直播间输入）、`photo/batch/BatchScreen.kt:90-102`（操作类型、画质、格式、长边、水印文字/位置/透明度、贴纸、重命名模板、已选图片列表、完成统计），外加三个列表各自的 `rememberLazyListState()`。
- 只有普通 `remember` 的临时 UI（弹窗开关、正在播放的全屏播放器）切模式会重置——这个是预期：全屏播放器不该跨模式残留。
- 没有给模式内导航单独做返回栈：`AppState.kt:178` 仍是单个 `val screen: Screen = Screen.Home`，没有每模式的页面栈。在本轮实现里没有会跨模式丢失的子页导航，所以 C §5 第 3 条的「子页栈」一节按这个口径记录：**保住 rememberSaveable 的状态，不保证普通 remember 的临时 UI，也没做每模式页面栈**。

## 补记八：C §7 交付物现状（可安装 APK）与两条待决策

### 1. 可安装 APK 的取得路径：已就位，只缺 keystore
- CI 已经跑 `./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease`（`.github/workflows/ci.yml:68`、`:91`）；release 未配签名时只跑 R8 产出 unsigned（`:94` 有注释说明）。
- 签名 step 在 `.github/workflows/ci.yml:160-192`：读 `secrets.RELEASE_KEYSTORE_BASE64` / `RELEASE_KEYSTORE_PASSWORD` / `RELEASE_KEY_ALIAS` / `RELEASE_KEY_PASSWORD`，用 build-tools 的 zipalign + apksigner 产出 `app-release.apk` 并 `apksigner verify --print-certs`。
- 产物回推 `ci-artifacts` 分支（`:195-223`）：`app-debug.apk`、`app-release.apk`（仅配了 secret 才有）、`apk/<short>-debug.apk` / `apk/<short>-release.apk`。
- 现状（13:08 核对）：仓库没配这 4 个 secret，`ci-artifacts` 里只有 `app-debug.apk` + `apk/<short>-debug.apk`，最新一份是 a30ecdc 的（48347274 B ≈ 46.1 MB），没有 release。要拿到可安装的签名 release：配好 secret 再推一次即可；本机禁止全量 gradle，不走本地签名这条路。
- 读日志的坑：`feat/v1.8.0` 上连推两次，上一轮会被 `concurrency.cancel-in-progress` 取消，被取消的 run 回推的日志会**停在构建中段**（例如 145 行、末尾是 `lintVitalRelease`，没有 `BUILD` 与 `GRADLE_EXIT` 行）。这种截断日志不能当失败看，判成败只认 `BUILD SUCCESSFUL` + `GRADLE_EXIT=0`；要稳定复验就推一个不动主干的临时分支（origin/ci-verify 即此法）。
- APK 体积增量（C §4 要求 100KB 级）仍无法判定：`ci-artifacts` 只有合并后的单个 debug 包，没有 1.7.0 同配置基线包可对照。

### 2. 两条待用户决策
- **侧栏去留**（C §5 第 5 条「可延后但发布前必须确认是否要带」）：当前保留，默认 `navStyle = 0` 走底栏；横屏顶栏已在 99617bc 改成常显，任何宽度下四模式都有入口。若要删，需改 `ui/AppShell.kt` 的 `useRail` / `showTopBar` / `showBottomBar` 三处分支 + `ui/PersonalizeScreen.kt:324-330` 一项设置 + 横屏自动收起，回归面比保留更大。
- **QQ 群验证名**：README FAQ 仍写 saki-VideoCut，未改；改名 saki-PocketKit 后是否需要同步更新群名/验证问题，等主人确认。

## 补记九：清掉最后 3 个被保护键的判定结果

`docs/handoff/C-终检.md` §4 与 c5-func 的报告里有一类键当时列为「需人工确认」：文案在、代码里零引用，但不确定是功能未接还是实现时换了写法。1.8.0 的批量功能已全部实装，逐键确认后结论如下。

| 键 | 判定 | 依据 |
| --- | --- | --- |
| `photo_batch_hint` | 删除 | 四语言文案是「批量水印与批量压缩正在开发中，v1.9.0 上线」，但 1.8.0 的 `photo/batch/BatchOp.kt:16-23` 七项操作（含水印与压缩）已全部可用，`BatchScreen` 也没有复用这句；文案既不被引用、内容也已过期 |
| `live_player_loading` | 删除 | 全仓 `R.string.live_player_loading` 零引用；`live/player/LivePlayerScreen.kt` 的加载态用 `isBuffering` 出转圈，错误态用 `R.string.live_player_error`（:131、:150），没有文字加载提示 |
| `live_label_quality` | 删除 | 全仓零引用；清晰度入口是 `QualitySwitcher`，标签走 `R.string.live_quality_auto`（:276）和流自带的 `stream.quality`（`live/LiveModeHost.kt:384`），没有「清晰度」这个独立标签 |

改动范围：3 个键 × 4 语言 = 12 行删除，涉及 8 个文件（`values*/strings_live.xml` 各 2 行、`values*/strings_photo.xml` 各 1 行）。删后用 `android.etree` 解析 73 个 `strings*.xml` 全部通过；四语言唯一键数 1020 / 1015 / 1015 / 1015，差集仍是 5 个 `translatable="false"` 的键（`app_name` 与 4 个 `mode_*_title`），没有新增 MissingTranslation 风险。

没做的：没有为了「用上」这三句而去改 UI（例如给播放器加文字加载提示、给清晰度切换器加静态标签）。零引用的死文案留在资源里只会让后续翻译与文案核对多一层噪声，要做也是 v1.9.0 的界面打磨项。
CI 验证：提交 b716af6 的 run 完整跑完 —— `BUILD SUCCESSFUL in 7m 4s`、`GRADLE_EXIT=0`、`110 actionable tasks: 86 executed, 24 from cache`，含 `:app:assembleRelease`。ci-artifacts 里的 `apk/b716af6-debug.apk` 为 48345606 B，比删键前的 0ea6264 包（48347274 B）少 1668 B，差量就是这 12 行字符串与配套资源索引的体积；四语言删键没有触发 MissingTranslation 或其它 lint 错误。