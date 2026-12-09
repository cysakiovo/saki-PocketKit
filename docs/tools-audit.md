# 工具 Tab 审计（S7）

**结论：工具 Tab 计划删除。** 它只有 3 条第三方联盟推广链接，没有任何媒体处理能力；四模式结构（视频 / 文件 / 直播 / 图片）里没有它的位置，「我的」已移到顶栏。

## 1. 依据

- /root/app开发/saki-LinkDeck/docs/tools-inventory.md：§0 第 14 行、§2 第 71-75 行（“结论：字面「工具」Tab 无任何可迁移的处理能力。”）、§5 第 147 行、§7 第 183 行（问题 #12 推广文案合规风险）、§8 第 225 行（建议“砍掉”）、§9 第 247 行（待用户确认的决策点 1）。
- /root/.dsh/mobile-inbox/2026-12-09/00-overview-1-turn9.md §2：顶栏为标题 + 「我的」图标 + 四模式图标，底栏按模式三个页签，原「工具」底栏取消。
- 本仓库快照：a41f615 时的 app/src/main/java/com/saki/videocut/ui/ToolsScreen.kt（282 行），已由 c5b690f 删除（-281 行）并摘掉底栏接线。

## 2. ToolsScreen 全部条目 → 处置

| # | 条目（a41f615 版 ToolsScreen.kt） | 内容 | 处置 | 去向 |
|---|---|---|---|---|
| 1 | 推荐卡片 GINKA API | tools_ginka_tagline / tools_ginka_desc；chips tools_chip_overseas + tools_ginka_chip_models / rate / pool；url https://api.ginka.asia/sign-up?aff=pyus；cover tool_cover_ginka；accent 0xFF4F7BFF → 0xFF9B5CFF | 删 | 不迁入任何模式 |
| 2 | 推荐卡片 瑶瑶领先 | tools_yyssr_tagline / tools_yyssr_desc；chips tools_chip_mainland_only + tools_yyssr_chip_price / devices / usage；url https://lpmc20.yyssr.net/auth/register?code=41b889d221；cover tool_cover_yyssr；accent 0xFF12B886 → 0xFF4FD1C5 | 删 | 不迁入任何模式 |
| 3 | 推荐卡片 柚子兔网络 | tools_yzt_tagline / tools_yzt_desc；chips tools_chip_overseas + tools_yzt_chip_price / nodes / stable；url https://yzt.moe/register?code=L7kXLRTb；cover tool_cover_yzt | 删 | 不迁入任何模式 |
| 4 | ToolsHeader():134 | tools_header_title / tools_header_intro / tools_header_hint | 删 | 无 |
| 5 | ToolsFooter():151 | tools_footer_disclaimer | 删 | 无 |
| 6 | ToolCard 打开按钮 + openToolLink():263 | tools_action_open、tools_toast_open_failed | 删 | 无 |
| 7 | ToolCard 复制按钮 + copyToolLink():273 | tools_action_copy、tools_clip_label、tools_toast_copy_failed、tools_toast_copied | 删 | 无 |
| 8 | 展示组件 ToolCover():224 / ToolChip():245 | 封面图与标签渲染，无业务逻辑 | 删 | 无 |
| 9 | 27 个 tools_* 字符串键 × 4 语言 | values / values-en / values-ja / values-zh-rTW 的 strings_tools.xml 各 27 条 | 已删（6d784d5） | 4 个 strings_tools.xml（各 27 键）已由 6d784d5 删除，删前 kt / @string/ / getIdentifier 三种引用均为 0 |
| 10 | 封面图 tool_cover_ginka.png / tool_cover_yyssr.png / tool_cover_yzt.png | 位于 app/src/main/res/drawable-nodpi/，盘点记为合计 ≈ 213 KB | 已删（6d784d5） | 3 张 PNG（116666 B + 8628 B + 81437 B ≈ 207 KB）已由 6d784d5 删除，删前 R.drawable.tool_cover_* 引用为 0 |

处置汇总：**无一条迁入四模式**；代码与底栏接线已由 c5b690f 删除，4 个 strings_tools.xml 与 3 张封面图已由 6d784d5 清理完毕（同提交还删了四语言 strings_app.xml 里的 app_tab_tools / app_nav_title_tools 两键）——工具 Tab 在代码与资源两层都已归零。四模式的能力与工具 Tab 无关（见 docs/user-guide.md）。

## 3. 本仓库特有、LinkDeck 盘点未覆盖的入口

LinkDeck 那份盘点是对同一份老代码（com.saki.videocut）的快照，以下几点是本仓库现状里盘点没有的：

1. **四语言 strings_tools.xml 曾留在工作树**（27 键 × 4），已由 `6d784d5` 删除。盘点只按 values 统计文案风险。values/strings_tools.xml:33、34、37、40 含“梯子”“刷外网视频”字样（其余三语言 0 处）。建议：与 ToolsScreen 一并删除，避免 APK 里留下这类文案。
2. **底栏接线已变**。盘点记录的是 5 项底栏（HOME / FILES / TOOLS / HISTORY / ME，AppShell.kt:101-106）；1.8.0 已改为顶栏「我的」+ 四模式图标，TOOLS 分支由 c5b690f 摘除，无需再迁移。
3. **推广参数是本仓库卡片的具体取值**（aff=pyus、code=41b889d221、code=L7kXLRTb），盘点未逐条登记；删除后随字符串一起消失，无需保留。
4. **若日后要保留推广位**：盘点 §9 决策点 1 要求新的合规文案与来源说明，而 00-overview §2 没有推广位位置。建议不保留；确需保留时放到「我的 → 关于」末尾并单独决策，不进四模式。

## 4. 验收对照

- 覆盖 ToolsScreen 全部条目：3 张卡片（含 chips、url、封面、配色）+ 页头 / 页脚 / 打开 / 复制 / 提示 + 27 键 × 4 语言 + 3 张封面图。
- 每条有处置结论：全部为「删」，无迁移。
- 有指向依据的路径：见 §1。
- 本任务未改任何代码或资源，只新增本文件。
