# saki-PocketKit v1.9.0 待办清单（草案）

> 口径来源：`00-overview-1-turn9.md` §0 版本切分与 §2 设计、v1.8.0 / v1.8.1 发布页「留到 v1.9.0」、
> `docs/handoff/` 各任务遗留项、`docs/handoff/C-终检.md` 验收缺口。时间段与优先级未定，本文件只做条目池。

## A. 计划内主线（v1.8 明确划给 1.9）

1. **H2b 图层引擎（图片模式）**
   - 文字、贴纸、涂鸦、马赛克、调色、图层（顺序 / 显隐 / 透明度 / 混合）
   - 12MP 大图全链路（C-终检 F3 原为「不适用」，1.9 转为正式验收项）
   - 工程保存与恢复：中途杀进程后能回到原编辑状态
   - 关联：`app/src/main/java/com/saki/videocut/photoeditor/`（冻结 vendor 区，改动需登记 BORROWED.md）
2. **H4 完整开屏动画**
   - 2.4s 时间轴：四图标弹出 / 汇聚 / 笔写标题 / 小字淡入
   - 系统开屏退场衔接：`setOnExitAnimationListener` 做淡出，消除 104dp 自有图标与 240dp 系统图标的尺寸跳变（`docs/handoff/H4.md:118`）
   - 当前只有静态版：`splash/SplashGate.kt` 的 `SplashTiming.DURATION_MS = 720L`
3. **可收起侧边栏的完整交互**
   - 现为半成品：`ui/AppShell.kt` 里 `expandedWidth = (availableWidth * 0.30f).coerceIn(150.dp, 260.dp)`，折叠态 56dp，横屏自动 `toggleRail`
   - 待补：滑动手势收放、折叠态图标上的文字提示、状态记忆（跨重启）
4. **批量重命名模板语法扩展**
   - 现支持 `{name}` / `{n}` / `{n:3}` / `{date}` / `{ext}`（`photo/core/BatchRename.kt`，正则 `\{([A-Za-z]+)(?::(\d{1,2}))?}`）
   - 可加：`{start}`、`{index}`、`{time}`、自定义日期格式、序号补零位数放宽

## B. v1.8.x 遗留（功能缺口与真机未验收）

5. **直播三平台真实可播性压测**
   - 虎牙 FLV 未真机验证（`README.md:184` 自述）；斗鱼目前拿不到播放地址，只显示房间信息
   - 要决定：给斗鱼补房间页解析，或在 UI 上明确「该平台仅展示房间信息」
   - B 站线路（含备用线路）未压测
6. **批量重命名次生风险（crash-batch 只列未改）**
   - `BatchRunner.planNames` 公开入口无 `runCatching`
   - `previewBitmap` 在 `onDispose` 回收与下一帧绘制之间存在窗口
   - 失败报告用 `name + "|" + reason` 拼接再 `split('|', limit = 2)`，文件名含 `|` 会错位
   - `rememberSaveable` 存 100 个 URI 的 `ArrayList<String>`，Bundle 体积可观
   - Rename 走 `copyBytes` 不重编码，MIME 按新扩展名推断，模板改扩展名会让相册不显示
   - `requestStart` 对每张图真解码算尺寸，100 张静默很久无进度
7. **图库选中语义**（`docs/handoff/H2a.md` 第 3–4 条）
   - 现在是「点缩略图即跳修图，网格即已选」，只能清空不能去掉单张
   - 若要「设备全部照片 + 多选 + 长按移除」，需加 MediaStore 查询与 `READ_MEDIA_IMAGES` / `READ_EXTERNAL_STORAGE` 权限处理
8. **photoeditor 硬编码中文抽取**
   - `photoeditor/ui/PhotoEditor.kt` 约 25 处、`photoeditor/ui/PhotoPanels.kt` 约 30 处；四语言用户目前会在修图页看到中文
   - 冻结 vendor 区，需单开任务并同步 `docs/BORROWED.md`

## C. 打磨与技术债

9. **应用内更新资产前缀收敛**：`update/UpdateConfig.kt:48`、`update/UpdateManager.kt:46` 仍是 `saki-VideoCut-`（老版本更新检查依赖），1.9 可做「双前缀兼容 → 下一版切换」
10. **导出目录改名后的旧文件提示**：`data/MediaStoreSaver.kt:66/:99` 已改 `saki-PocketKit`，旧 `VideoCut` / `LinkDeck` 目录下的文件不迁移（可在设置加一条说明或迁移引导）
11. **直播广场图片加载器**：现为自建 OkHttp + LruCache + 降采样（无 Coil 依赖），可评估换 Coil（需接受新依赖并登记许可）
12. **单测缺口**：直播广场（`live/LiveCatalog.kt` 三平台分页解析）与 `live/LiveImageLoader.kt` 无单测；1.8.1 新增文件全部只过静态核查
13. **lint 清理**：1.8.1 时 0 error / 65 warnings，可逐步清掉；注意 `ProduceStateDoesNotAssignValue` 在本仓库有误报史（`live/LiveImageLoader.kt` 已改用 `LaunchedEffect` 规避）
14. **动画与无障碍回归**：模式切换 320ms 转场、160ms 配色渐变需保持 ≤200ms 规范（C §4）；模式卡片与 `RailItem` 目前缺 `selected` 语义

## D. 文档与发布

15. CHANGELOG / README / README.en / PRIVACY（新增联网域名）/ BORROWED / 应用内鸣谢四处一致
16. 版本号 1.9.0、versionCode 21；CI 通过后发 Release，资产名沿用 `saki-VideoCut-1.9.0-debug.apk` 或按第 9 条双前缀方案
17. `docs/DECISIONS.md` 记录本版取舍（尤其第 5、7 条是否做）

## 明确不在 1.9 范围（除非另行决定）

- 网盘 / 需登录的视频源解析（v1 边界，见 00-overview §3）
- 直播弹幕、登录、录制、多画面（v1 边界）
- 图标 / 开屏图换新（封面仅用于 README 与发布页）

---

## E. 用户 m04638 追加需求（2026-12-09，1.9 必做）

18. **斗鱼播放地址解析**：替换现在「拿不到地址只显示房间信息」的降级分支，走房间页 → 播放器初始化参数 → 取真实流地址。
19. **图库真多选**：设备全部照片网格（MediaStore 查询，按 bucket 分组）+ 多选 + 长按移除单张。需要 READ_MEDIA_IMAGES（33+）与 READ_EXTERNAL_STORAGE（32-）权限，含拒绝后的降级引导。
20. **网盘解析（含需登录的源）**：百度网盘 / 阿里云盘 / 夸克 / 115 等，分享链接 → 登录态 → 直链。原 1.x 边界「不做网盘解析」就此推翻，PRIVACY.md 需同步列出新增域名。
21. **统一账号管理**：设置里集中管理已有登录凭证（网盘 + 直播），支持单个与一键移除登录；布局用独立页面或可展开分组，理由是「不然太占空间了」。
22. **直播四件套**：弹幕（接收显示 + 发送）、登录（B 站 / 斗鱼 / 虎牙）、录制（本地 flv/mp4 或分段 ts）、多画面（2–4 路同屏）。

### 23. 开屏动画完整版（H4）

现状（2026-12-09 更新）：**已实现**，提交 `2144ebc`。`SplashTimeline` 总长 2.8s 七相位：系统交接 0–300 → 四工具扇形依次淡入 440–1080 → 口袋浮现 1040–1300 → 四工具落袋 1300–1860 → Saki 六笔书写 1900–2500 → 整页淡出 2450–2680；短句常驻袋下，460ms 淡入。11 项时间轴单测全绿（`SplashTimelineTest`）。`setKeepOnScreenCondition` **仍只按时间放行**，C-splash-hang 的死锁约束一行未碰。
剩余（需真机）：整体节奏观感、落袋落点与袋口对齐、字标重心、深色模式对比度、小屏（<1080p）下口袋与工具的间距、点亮「显示开屏」开关后的二次进入。

### 与 1.8 计划边界冲突之处（需在 DECISIONS.md 记录）

- 原「文件模式 v1 不做网盘解析」→ 由第 20 项推翻。
- 原「直播 v1 不做弹幕/登录/录制/多画面」→ 由第 22 项推翻。
- 原「图片 v1 不做图层」仍保持不变（H2b 在 A 组第 1 项，属计划内主线）。

