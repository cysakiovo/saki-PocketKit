# task-4 handoff（S8 许可改 GPL-3.0 + S9 改名与文档）

- 任务号：task-4（S8 + S9）
- 子代理：docs
- 日期：2026-12-09
- 分支：feat/v1.8.0（工作区直接改，未提交，提交由 lead 统一做）
- 计划原文：/root/.dsh/mobile-inbox/2026-12-09/A-simple-tasks-1-turn9.md（S8/S9）、00-overview-1-turn9-1.md §4 许可核实

## 一、改动文件清单

### S8 许可

| 文件 | 改动 |
|---|---|
| LICENSE | 整份换成 GNU GPL-3.0 官方全文（674 行，取自本机 /usr/share/common-licenses/GPL-3，与 https://www.gnu.org/licenses/gpl-3.0.txt 同一文本，md5 d32239bcb673463ab874e80d47fae504），其后追加中文「VideoCut 项目版权与适用声明」段（版权人、自 1.8.0 起适用、修改版须同条款开源、第三方另按原许可、1.0.1 及更早 MIT 不追溯、无担保）。原 PolyForm 头注已删除 |
| THIRD_PARTY_LICENSES.md | 标题与首部许可句改 GPL-3.0-only；新增「## GPL-3.0 组件（代码迁入）」段（saki-LinkDeck commit fb20167）；总表与 Apache-2.0 说明段新增 androidx.exifinterface 1.3.7；「仅参考、未随包分发」表新增 link-downloader / Seal / ImageToolbox 三行与不可复用项说明 |
| docs/BORROWED.md | 新建。表头字段：来源 URL / commit / SPDX / 复制的内容 / 本仓库路径 / 改动说明；迁入 52 个文件逐个列名；另列只参考未复制、不可复用、校验命令 |
| PRIVACY.md | 整体重写为 VideoCut 口径：不收集、只存本机、四模式网络请求分述（图片模式零网络）、组件清单加 exifinterface、§8 改 GPL-3.0 表述 |
| SECURITY.md | 仅改标题为「# VideoCut 安全声明与漏洞报告」，其余未动 |
| app/src/main/res/values/strings_misc.xml（4 语言：values / -en / -ja / -zh-rTW） | dialog_security_body 第 1 条与第 5 条改写为 GPL-3.0 口径（其余 6 条未动）；新增 key about_license_note（注释标「S8：关于页开源许可说明（GPL-3.0）」） |
| README.md | 头部、徽章、隐私与声明、鸣谢、许可证、更新日志整段改 GPL-3.0 口径；鸣谢新增 LinkDeck / link-downloader / Seal / ImageToolbox / ExifInterface 五行与不可复用说明 |
| README.en.md | 最小化改标题、开头简介、License badge、App name bullet、Nature 条、License 五条（该文件无人认领，为消除许可残留扩范围） |

### S9 改名与文档

| 文件 | 改动 |
|---|---|
| app/src/main/res/values/strings.xml | app_name：saki-VideoCut → VideoCut（translatable="false" 保持不变） |
| app/src/main/res/values{,-en,-ja,-zh-rTW}/strings_app.xml | app_nav_title_home：saki-VideoCut → VideoCut（只改该 key） |
| README.md | 新增「## 四个模式」总览表（模式 / 显示名 / 三个页签 / 做什么）；TOC 重排；亮点速览、截图展示、支持平台、使用教程四节标题加「（视频模式）」；项目结构补 mode / photo / photoeditor；更新日志换 1.8.0 |
| README.en.md | 开头改四模式一句 + GPL 许可句 |
| docs/user-guide.md | 按四模式重写：总览表 + 每个模式「能做什么 / 怎么用 / 当前版本边界」+ 常见问题；图片模式边界照 v1.8.0 能力表 |
| CHANGELOG.md | 头部厂商名改 VideoCut；顶部新增 1.8.0 条目（许可变更 / 改名 / 新增四模式骨架与 PicLab / 文档） |
| DECISIONS.md（仓库根，非 docs/DECISIONS.md） | 新增 D-42…D-47：许可改 GPL-3.0 不追溯、显示名与包名解耦、minSdk 24、文件直播只落骨架、图片模式边界与操作日志策略、构建产物文件名暂不改；头部「最后更新」改 2026-12-09 |
| docs/README.md | 文档索引的 user-guide 行改四模式描述；记录与校验表新增 BORROWED.md 一行 |

未改动：applicationId（com.saki.videocut）、仓库 URL、更新源、versionCode/versionName（仍 18 / 1.7.0）、任何 Kotlin 源码、strings_mode.xml / strings_splash.xml / strings_egg.xml、冻结目录 photo/crop/**、photo/gesture/**、photoeditor/**、.github/。

## 二、验收证据

1. 许可残留（应无输出）：
   ```
   grep -ri "polyform\|noncommercial\|非商业\|非商用" --include='*.md' --include='*.xml' --include='*.kt' . | grep -v '/build/'
   ```
   结果：无命中（LICENSE 已换、README/README.en/PRIVACY/SECURITY/THIRD_PARTY_LICENSES/DECISIONS/developer-guide 的口径已改，应用内 dialog_security_body 四语言已改）。
2. LICENSE 首行：`GNU GENERAL PUBLIC LICENSE`，共 693 行（674 行官方全文 + 版权声明段）。
3. 四处鸣谢一致性：
   - docs/BORROWED.md：LinkDeck GPL-3.0、link-downloader GPL-3.0、Seal GPL-3.0-only、ImageToolbox Apache-2.0、yutto/bilimiao2 GPL-3.0、bilibili-API-collect CC-BY-NC 仅文档、PanDL/PureLive 不可复用。
   - THIRD_PARTY_LICENSES.md：同上（新段 + 仅参考表）。
   - README 鸣谢表：同上。
   - 应用内：新增 key about_license_note 指向 THIRD_PARTY_LICENSES.md 与 docs/BORROWED.md。
4. 显示名：`grep -rn "saki-VideoCut" app/src/main/res/values*/strings*.xml` 仅剩群规则与安装包名相关条目（见遗留风险 2）。
5. README.md 中 saki-VideoCut 仅 4 处：安装包文件名（137 行）、QQ 群验证名（170 行）、构建产物名（220 行）、更新日志历史说明。

## 三、遗留风险与未完成

1. **应用内鸣谢名单无法与文档一致（需 lead 处理）**：鸣谢名单是 Kotlin 硬编码——`app/src/main/java/com/saki/videocut/ui/ProfileScreen.kt:99` 的 `Thanks` 列表共 19 项，用途文案在 `app/src/main/res/values/strings_about.xml` 的 `about_thanks_usage_1..19`。新增的 saki-LinkDeck / link-downloader / Seal / ImageToolbox / androidx.exifinterface 未进入应用内列表（Kotlin 不在本任务写入范围）。补法：ProfileScreen.kt 追加 5 条 ThanksItem，strings_about.xml 四语言补 about_thanks_usage_20..24。README 与 THIRD_PARTY_LICENSES 已改用「与应用内鸣谢名单大体一致」措辞以免表述失真。
2. **QQ 群验证名仍是 saki-VideoCut**：SECURITY.md、README（170 行）、README.en（154 行）、PRIVACY.md、strings_misc.xml/strings_errors.xml 里的「进群验证需完整填写应用名称 saki-VideoCut」属群规则，按计划原文保留、标「待用户确认」。若确认改成 VideoCut，需同步 5 个文件 4 种语言。
3. **安装包与构建产物文件名仍为 saki-VideoCut-<版本>-<变体>.apk**（tools/build.sh:38 与 CI）：故意不改，见 D-47；README 已在安装步骤与构建说明里注明。
4. **文件模式与直播模式仍是占位页**：`filemode/FileModeHost.kt`、`live/LiveModeHost.kt` 目前直接渲染 ModePlaceholder；docs/user-guide.md 已按「v1.8.0 只落骨架」如实写。后续实现真实界面后需同步 user-guide 第二节与第三节。
5. **图片模式「批量」页签**：`photo/PhotoModeHost.kt` 的 BATCH 分支目前也走 ModePlaceholder（注释写 H3 接入 BatchScreen）。文档按计划写了批量能力；若 H3 未在本版合入，需要在 CHANGELOG 1.8.0 与 user-guide 里降级说明——请 lead 在合并前对照实现确认。
6. **versionName 未改**：app/build.gradle.kts 仍为 1.7.0 / versionCode 18，文档统一按 v1.8.0 描述，发布前需由 lead 改版本号，否则产物名与 CHANGELOG 对不上。
7. **未编译**：本任务全程没有运行 gradle 或任何编译命令，也没有跑真机；以上改动只做过文本与 grep 级校验，是否可编译通过需由 CI 判定。
8. **README.en.md 归属**：原不在任何人写入范围，为消除许可残留由本任务做了最小化修改；如需回滚只动这 4 处即可。
9. **docs/DECISIONS.md 不存在**：决策条目追加到了仓库根 DECISIONS.md（D-42…D-47），与现有 D-xx 编号连续。
