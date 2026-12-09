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
