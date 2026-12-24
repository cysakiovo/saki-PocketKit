# 阶段 1–4 直播扩展交接与统一验收

> 2026-12-23。分支 `feat/live-expansion`。本轮按主人要求不逐阶段停测：一次完成剩余阶段（1–4）的代码与文档，统一交给最后一轮真机验收。
> 状态口径同 [live-platforms.md](../live-platforms.md)：真机出画面/声音前，所有 A 档平台都是「实验性（待真机验证）」。

## 改动清单

### 阶段 1（补齐）

- **M3U / M3U8 订阅导入**（已提交 `08d3698`）：本地文件与网络链接、分组、台标、搜索、User-Agent / Referer 头；`M3uParser` / `M3uStore` / `LiveM3uScreen`，四语言文案。
- **斗鱼签名取流**（已提交 `08d3698`）：`DouyuSigner` 按 pure_live 参考移植，`DouyuLivePlatform` 返回签名线路。
- **抖音**（本轮）：`DouyinLivePlatform` + `DouyinSign`；匿名 `webcast` 接口 + `a_bogus` / `X-Bogus` / SM3 / msToken；能力 RECOMMEND / AREA / SEARCH / PLAY；单测与离线样本 `kernel/src/test/resources/live/douyin/`。
- 抖音搜索按参考第三兜底走分区检索（仅按分区名匹配）；匿名 `live/search` 返回 2483 需登录，未绕过。

### 阶段 2（8 个平台）

- 国内：快手、网易 CC、YY、AcFun；海外：Twitch、SOOP、YouTube Live、Kick。
- kernel 注册与分档：`DownloadKernelImpl.livePlatforms`、`LiveSourceRegistry`；`DownloadKernelImplTest` 同步。
- **能力驱动界面**：`LiveCatalog.supportsRecommend`；直播广场只在平台声明对应能力时显示搜索框 / 分区入口；只有 PLAY 的平台（YouTube Live、TikTok、小红书）显示「不提供站内列表」空态；粘贴入口文案改为支持直播间链接或直链（四语言）。

### 阶段 3（11 个平台）

- 国内：猫耳 FM、小红书、微博、酷狗、LOOK；海外：TikTok、CHZZK、17LIVE、SHOWROOM、TwitCasting、Steam。
- **Bigo、niconico 评估后不接入站内播放**：Bigo 的 HLS 分段带自定义 XOR 保护（ExoPlayer 无法解码）；niconico 依赖 WSS seat/keepSeat 与短时路径 Cookie（静态 `LiveStream` 不支持）。两者的尝试实现未入库，只在状态表与本文登记原因；App 保留浏览器入口。

### 阶段 4（9 个平台）

- 国内：映客、克拉克拉、京东、百度、六间房；海外：LiveMe、Picarto、FC2、PandaTV。
- 最终注册 32 个 A 档平台 + `DirectLivePlatform`（最后）；`LiveSourceRegistry` 34 个源中 32 个 A 档、2 个 B 档（Bigo、niconico）。
- 新增契约测试：App 侧验证每个 A 档源有 kernel 实现且声明 PLAY、B 档未注册且保留浏览器入口、列表/搜索/分区能力与界面入口一致；kernel 侧验证 key 不重复、Direct 最后、除直链外均声明 PLAY。

### 内核、许可与文档

- `KernelApi.API_VERSION` 保持 2；未改 `kernel/version.properties`（发版版本号由主人决定）。新增平台全部在 `kernel` 模块内，不新增共享 ABI 类。
- 本地构建仍禁用；全部编译/单测/lint/R8/ABI 检查走 GitHub Actions。
- 29 个平台文件 + `DouyinSign.kt` + `DouyuSigner.kt` 文件头补 `SPDX-License-Identifier: AGPL-3.0-only` 与 pure_live 来源；`licenses/AGPL-3.0.txt` 新增；`docs/BORROWED.md`、`THIRD_PARTY_LICENSES.md`、`README.md` 同步（AGPL 部分保持 AGPL，不再宣称整包仅 GPL-3.0-only）。
- 状态表更新为 34 个源 + 直链。

## CI 与已验证项

- **CI**：代码运行 `51347213509`（head `d87162f`）**全部通过**。任务：`:app:testDebugUnitTest`、`:app:lintDebug`、Debug / Release / AndroidTest 打包、`:kernel-api:testDebugUnitTest`、`:kernel:testDebugUnitTest`、`:kernel-pack:assembleRelease`；步骤 10–13 的 R8 缺类、Gson mapping、kernel 共享 ABI、release 明文白名单检查也全部通过。
  - 首次运行 `51345395480`（head `fc0df64`）在 `:kernel:compileDebugKotlin` 失败（「无 avatarUrl 参数」、缺少 `okhttp3.Call` 导入、挂起函数在非挂起上下文调用、公开函数暴露私有返回类型等）；已在 `d87162f` 修复，未使用本机编译。
  - 含本文档的提交会再次触发 CI（代码与 `d87162f` 相同）；最终以 Actions 最新一次运行为准。
- **单测覆盖**：抖音签名/平台纯函数（SM3、a_bogus、X-Bogus、房间、线路、离线、错误码、feed、分区）；斗鱼签名；M3U 解析；App 注册表/能力契约；kernel key 注册顺序。
- **已联网验证（开发机 curl / 等价 Python，不等于真机）**：抖音匿名接口与签名、Kick 频道/目录/搜索/master、SOOP 端到端、CHZZK 房间/live-detail/master、TwitCasting 目录/streamserver/搜索页、SHOWROOM profile/live_info/streaming_url。
- **未验证**：所有平台的真机出画面与声音；抖音 `v.douyin.com` 真实短链与其他 CDN 域；Twitch / YouTube / TikTok 本机 DNS 不可达；17LIVE 本机超时/502；JD `api.m.jd.com` 403；其余平台未逐项联网复测（按参考实现移植）。海外平台在中国大陆通常需要代理。

## 主人 / 统一真机验收步骤

### 准备

1. 从 GitHub Actions 下载最新 CI 产物中 `app-debug.apk` 或 release 未签名 APK（按主人平时安装方式）；**全新安装或清除应用数据**，避免设备上旧 kernel-pack（apiVersion 同为 2 但无新平台）遮蔽内置新实现。若走内核热更新，需主人用新代码另行发内核包。
2. 海外平台需代理；没有代理时记录「网络不可达」，不要与解析失败混记。
3. 测试入口：直播模式 → 发现 / 直播源切换 / 管理直播源 / 粘贴链接 / 订阅（M3U）。

### 用例 A：回归（阶段 0–1）

1. 依次打开 B 站 `https://live.bilibili.com/5440`、虎牙 `https://www.huya.com/441195`、斗鱼 `https://www.douyu.com/6979222`，确认房间信息与画面/声音；斗鱼应走签名取流，不再只有提示。
2. 清晰度 / 线路切换、刷新重新解析取流、全部线路失败后自动重新解析一次、暂停较久恢复触发 `BEHIND_LIVE_WINDOW` 回到直播点；切后台暂停、回前台恢复、音频焦点让出与恢复。
3. B 站登录后播放确认带 SESSDATA，且日志不出现 SESSDATA / Token / 完整播放地址。
4. 粘贴 `.m3u8` / `.flv` 直链播放；打开「订阅」导入本地文件与网络 M3U：分组、台标、搜索、UA/Referer 生效。
5. 管理直播源：默认显示 32 个 A 档；打开「显示不可播放源」后出现 Bigo、niconico；选择后只显示浏览器打开按钮，不发起站内解析。

### 用例 B：新平台（每个至少测一个在播房间；全部在播平台都测更好）

- **阶段 1**：抖音 `https://live.douyin.com/604512334242`（采集样本，未保证在播；请以当时在播房间为准），另测任意直播间链接与搜索/分区。
- **阶段 2**：
  - 快手（`https://live.kuaishou.com/u/<主播ID>`）、网易 CC（`https://cc.163.com/<房间号>`）、YY（`https://www.yy.com/<房间号>`）、AcFun（`https://live.acfun.cn/live/<房间号>`）。
  - Twitch（`https://www.twitch.tv/<channel>`，需代理）、SOOP（`https://play.sooplive.co.kr/<bjid>`，需代理）、YouTube Live（`https://www.youtube.com/live/<videoId>` 或 watch 链接，需代理）、Kick（`https://kick.com/<slug>`，需代理；若 403 报 `SIGN_REQUIRED`，记录后按 B 档处理）。
- **阶段 3**：
  - 猫耳 FM（`https://fm.missevan.com/live/<id>`）、小红书（分享直播链接，仅播放、无列表入口）、微博（`https://weibo.com/l/wblive/p/show/<id>`）、酷狗（在播房间链接）、LOOK（`https://look.163.com/live?id=<id>`）。
  - TikTok（`https://www.tiktok.com/@<用户>/live`，需代理）、CHZZK（`https://chzzk.naver.com/live/<32 位 hex channelId>`，需代理）、17LIVE（`https://17.live/en/live/<id>`，需代理，当前本机不可达）、SHOWROOM（粘贴 `/r/<slug>` 房间链接）、TwitCasting（`https://twitcasting.tv/<channel>`，需代理）、Steam（`https://steamcommunity.com/broadcast/watch/<id>`，需代理）。
- **阶段 4**：映客、克拉克拉、京东、百度、六间房、LiveMe、Picarto、FC2、PandaTV（均用当时在播房间链接；B 站/其他平台模板见 `LiveSourceRegistry`）。
- 能力检查：
  - 选 YouTube Live / TikTok / 小红书：无搜索框、无分区按钮，显示「该平台不提供站内列表，请用粘贴链接打开直播间」；粘贴直播间链接可播放。
  - 对没有 `SEARCH` 或 `AREA` 的平台（如 YY 无分区、AcFun 无搜索、猫耳等以状态表能力为准）不应显示对应入口。
  - 状态表能力列与界面实际入口应一致；发现不一致记录平台与操作。
- 错误提示：未开播、房间不存在、需要登录、地区限制、DRM/保护、签名失败、网络不可达应给出各自可读提示，不能统一「解析失败」。
- 安全：日志中不得出现 Cookie、Token、完整播放地址；Bigo/niconico 不做站内绕过；付费/密码/登录房不绕过。

### 用例 C：待主人回填

| 项目 | 结果 | 备注 |
|---|---|---|
| CI 最终运行 | 通过（代码 run 51347213509） | 含文档的提交另跑；以 Actions 最新为准 |
| B 站（播放 / 登录 / 刷新） | 待填 | |
| 虎牙 | 待填 | |
| 斗鱼签名取流 | 待填 | |
| M3U 导入与直链 | 待填 | |
| 生命周期 / 音频焦点 / BehindLiveWindow | 待填 | |
| 抖音 | 待填 | |
| 阶段 2 国内 4 站 | 待填 | 逐站 |
| Twitch / YouTube / SOOP / Kick | 待填 | 代理情况 |
| 阶段 3（11 站） | 待填 | 逐站 |
| 阶段 4（9 站） | 待填 | 逐站 |
| Bigo / niconico 浏览器入口 | 待填 | |
| 能力入口 / 无列表空态 | 待填 | |
| 错误提示 / 日志安全 | 待填 | |

验收后：在 [live-platforms.md](../live-platforms.md) 更新各平台状态、验证日期与限制，并回填本表；真机播不出的平台按 B 档降级（保留浏览器入口），或写明原因后继续修复。

## 已知风险与兜底

- 抖音 a_bogus 依赖参考常量表，平台改算法会失效；`v.douyin.com` 短链未实测；`streams` 每次重拉 room enter。
- Kick 使用 App 现有 OkHttp（系统 TLS）；若 Cloudflare 403 则降 B 档。
- Twitch 未移植 Client-Integrity / Android 原生 TLS / Chromium 兜底；YouTube 未移植参考中的全部兜底；触发时按 `SIGN_REQUIRED` 或对应错误码提示，不绕过。
- 17LIVE、Twitch、YouTube、TikTok、JD 等本机不可达或 403 的平台，以真机/代理环境结果为准。
- 许可：移植文件为 pure_live（AGPL-3.0）衍生作品，整包分发须遵守 AGPL-3.0；详见 `docs/BORROWED.md` 与 `THIRD_PARTY_LICENSES.md`。

## 2026-12-23 首轮真机反馈后的修复

主人首轮真机测试反馈：部分线路无法播放、个别房间显示未开播、封面不显示但播放正常；直播源菜单占大半屏；清晰度重复且是横向滑动选择；默认直播源列表太长。

本轮已改（commit `f166dc9`，CI run `51361096178` 全部通过）：

- **直播源选择器**：改为与链接提取页一致的 `ModalBottomSheet` + 限高 `LazyColumn`（max 400dp），不再用占大半屏的下拉菜单。默认只列 14 个常用平台（B 站、斗鱼、虎牙、抖音、快手、YY、网易 CC、AcFun、Twitch、SOOP、YouTube、TikTok、Kick、CHZZK）；当前源即使不在常用列表也保留；底部「显示全部平台」可展开全部已启用源，「管理直播源」仍可开关全部 34 个源。
- **清晰度选择**：去掉横向滚动 chip 行，改为点击后展开 `DropdownMenu`；按清晰度去重，同一清晰度的多条线路只显示一个档位，失败时播放器仍按顺序自动尝试后续线路。播放器横屏覆盖层也换成同一个下拉选择器。
- **封面加载**：所有平台封面 / 头像都带平台首页 Referer（微博 `wx*.sinaimg.cn` 不带 Referer 会 403）；加载失败会依次尝试「带 Referer → 不带 Referer → http 兜底」，解决酷狗 `p3.fx.kgimg.com` 的 https 证书不匹配（该 CDN 只能走 http）。
- **明文白名单**：`app/cleartext-hosts.txt` 新增直播平台/老 CDN 的 http 域名（网易 CC `*.cc.163.com` / `*.netease.com`、酷狗 `*.kgimg.com` / `*.kugou.com`、百度 `*.bdstatic.com`、抖音 `*.douyinliving.com`、快手、AcFun、YY、映客、京东、六间房、LOOK、微博图片等），解决网易 CC 等平台线路因明文被系统拦截而全部播放失败的问题。
- **播放器兜底**：某条线路是 http 且首次失败时，自动用同一路径的 https 重试一次，仍失败再换下一条线路。
- **测试**：新增清晰度去重测试、常用平台测试、封面候选地址测试；原有注册表/能力测试保留。

未验证 / 待主人复测：上述 UI 改动与封面/CC 线路修复尚未在真机复测；若仍有「主播当前未开播」的房间，请记录平台名与房间链接，便于按平台排查开播状态字段。

## 2026-12-24 第二轮：YouTube 发现、账号登录态与默认源收紧

对应提交：`2d5d6a9`（WIP 检查点，未推送）、`ac1bf05`。CI 结果以 Actions 最新为准。

- **YouTube 推荐 / 搜索**：`/live` 页解析 Live Now 货架（排除预约、回放）；搜索用直播筛选页 `results?search_query=..&sp=EgJAAQ%3D%3D`，只保留 `BADGE_STYLE_TYPE_LIVE_NOW` 条目，续页用页内 `continuationCommand.token` + `youtubei/v1/search`。新增合成样本单测 `YoutubeLivePlatformTest`。
- **账号页多平台登录**：B 站保留扫码 / SESSDATA；斗鱼、虎牙、抖音、快手、YY、SOOP、Twitch、YouTube 增加 Cookie 登录（弹窗粘贴，格式校验，列表不回显 Cookie）。新增 `LiveCredentialStore`（Android Keystore 加密，整表单键）与 `UiState.liveCookies`；`LiveAuth` 增加 `cookies`、`cookieFor`、`headersFor`，`KernelApi.API_VERSION` / `kernel/version.properties` 升到 3。
- **账号驱动推荐 / 搜索**：`LiveCatalog.load`、`LiveSearchApi`、`LiveSearchState`、`LivePlazaScreen` 全链路传入 `LiveAuth`；登录态变化会重建搜索状态并重新拉取推荐。B 站登录后优先 `get_user_recommend`；Twitch 把 Cookie 中的 `auth-token` 转成 `Authorization: OAuth`；其它平台仅把 Cookie 注入各自的推荐 / 搜索请求。
- **默认直播源**：`FEATURED_KEYS` 收紧为 12 个「可播 + 有推荐 + 有搜索」平台（B 站、斗鱼、虎牙、抖音、快手、YY、网易 CC、Twitch、SOOP、YouTube、Kick、CHZZK）。AcFun（无搜索）、TikTok / 小红书（只有 PLAY）等**源码保留**，默认不显示；仍可在「管理直播源」或「显示全部平台」中找到。
- **横屏侧栏**：删除 `LaunchedEffect` 自动改偏好；横屏默认收起、展开只记本页临时状态；展开宽度上限横屏 220dp / 竖屏 260dp；选中底色改到 `RailItem` 内绘制，去掉坐标叠块与 `positionInParent` 偏移，解决选中块错位 / 闪烁。
- **开屏**：字标三张 PNG 改在 IO 线程按 1/2 采样预解码，解码完成后才开始计时；标题改用 `Image + graphicsLayer` 做位移 / 透明度；副标四语言更新，中文为 `多功能聚合工具箱-saki`。
- **文件 / 视频入口**：文件模式提取页文案补引导（分享文案 / 网页 / 整段文本），多行框从 4 行降到 2–3 行、字号收小、圆角收小；首页移除 B 站专属提示与 `BV/av` 占位文案，字幕按钮只在 B 站视频显示。
- **待真机确认**：YouTube 推荐 / 搜索（含海外网络）；各平台 Cookie 登录后的推荐差异；横屏侧栏、开屏流畅度；文件提取页和首页新文案。所有平台仍按「实验性（待真机验证）」对待。
