# 直播平台支持状态表

> 最后更新：2026-12-24（2.4.1：内核 1.2.0 巡检修复虎牙分区 / 搜索；虎牙 / 抖音网页登录排版与弹窗调整；仍待统一真机验收）
>
> 口径：**实验性（待真机验证）** = 源码已接入并在 CI 编译/单测通过，但尚未在真机实测出画面和声音；**不可用（跳浏览器）** = 站内不解析，点击平台入口用系统浏览器打开。
> 「已联网验证」只指接口/签名在开发机上用 curl 或等价 Python 逻辑核对过，不等于真机验收；真机验收前任何 A 档平台都不得写成「可用」。
> kernel 注册表：`DownloadKernelImpl.livePlatforms` 只注册 32 个 A 档平台 + `DirectLivePlatform`（最后）；Bigo、niconico 不注册。App 分档见 `LiveSourceRegistry`。

## 一、A 档：站内解析（32 个源 + 直链）

能力缩写：列 = 推荐列表（`RECOMMEND`）、区 = 分区（`AREA`）、搜 = 关键词搜索（`SEARCH`）、播 = 播放（`PLAY`）、登 = 登录态（`LOGIN`）。能力以 kernel 实现声明为准，界面据此显示或隐藏入口。

| 平台（key） | 阶段 | 状态 | 能力 | 验证记录 / 限制与备注 |
|---|---|---|---|---|
| 哔哩哔哩（bilibili） | 0 | 实验性（待真机验证） | 列 区 搜 播 登 | 阶段 0 迁入 kernel；保留 SESSDATA（只发 B 站域名）；真机回归未做 |
| 斗鱼（douyu） | 0→1 | 实验性（待真机验证） | 列 区 搜 播 登 | 阶段 1 接入 `DouyuSigner` 签名取流（参考 `douyu_utils.dart` / `douyu_site.dart`）；CI 单测覆盖签名与平台纯函数；真机未验证 |
| 虎牙（huya） | 0 | 实验性（待真机验证） | 列 区 搜 播 登 | 阶段 0 迁入 kernel；JSON 接口用微信 UA，分区 / 搜索 HTML 改用桌面 UA（原微信 UA 被跳手机版，分区报错 / 搜索为空）；2026-12-24 巡检搜索 / 分区 / 分区房间已恢复；真机回归未做 |
| 直链（direct） | 0 | 待真机验证 | 播 | `.m3u8` / `.flv` 直链透传；注册在最后，避免吞掉平台地址 |
| 抖音（douyin） | 1 | 实验性（待真机验证） | 列 区 搜 播 登 | 匿名 `webcast/room/web/enter` + `a_bogus`（`DouyinSign`，参考 pure_live `douyin_*`）；ttwid 匿名 cookie、http→https 归一化；Python 等价逻辑实测 `status_code=0`；搜索走分区兜底（仅按分区名匹配）；`v.douyin.com` 短链缺真实样例未实测；单测见 `DouyinSignTest` / `DouyinLivePlatformTest` |
| 快手（kuaishou） | 2 | 实验性（待真机验证） | 列 区 搜 播 登 | 参考 pure_live 移植；公开房间页 `__INITIAL_STATE__`；未记录本机联网验证 |
| 网易 CC（neteasecc） | 2 | 实验性（待真机验证） | 列 搜 播 | 参考移植；公开接口；流地址多为 `http://cgi.v.cc.163.com` → `http://alipullhls.cc.netease.com`，已加入明文白名单并实测可跟随重定向拿到 m3u8 |
| YY（yy） | 2 | 实验性（待真机验证） | 列 搜 播 登 | 参考移植；公开 `liveInfoDetail`；部分官方频道被平台拒绝（沿用参考处理）；未记录本机联网验证 |
| AcFun（acfun） | 2 | 实验性（待真机验证） | 列 区 播 | 参考移植；公开接口；未记录本机联网验证 |
| Twitch（twitch） | 2 | 实验性（待真机验证） | 列 区 搜 播 登 | 参考移植 GQL persisted query；本机 DNS 不可达未实测；未移植 Client-Integrity/TLS/Chromium 兜底，触发时抛 `SIGN_REQUIRED` |
| SOOP（soop） | 2 | 实验性（待真机验证） | 列 区 搜 播 登 | 本机真实接口端到端验证：`player_live_api` → `broad_stream_assign` → `aid` → m3u8 HTTP 200 |
| YouTube Live（youtube） | 2 | 实验性（待真机验证） | 列 搜 播 登 | 参考移植 `youtubei` + ANDROID client；新增 `/live` 推荐（只留 Live Now 货架条目）与直播筛选搜索（续页走 `youtubei/search`），只保留 `LIVE_NOW` 条目；Cookie 只发 `youtube.com`；本机未做带登录态实测，仍为实验性 |
| Kick（kick） | 2 | 实验性（待真机验证） | 列 区 搜 播 | 参考历史提交 `8435e9e2` 的 `lib/core/site/kick/*`；本机 curl 验证频道/目录/搜索/master/子变体 200；若设备被 Cloudflare 403 会抛 `SIGN_REQUIRED`，真机失败则按 B 档处理并写明 |
| 猫耳 FM（maoyin） | 3 | 实验性（待真机验证） | 列 区 搜 播 | 参考移植；公开 API；未记录本机联网验证 |
| 小红书（xiaohongshu） | 3 | 实验性（待真机验证） | 播 | 参考移植；SSR 分享页 `__INITIAL_STATE__`；只有 PLAY，不显示列表/搜索/分区；无稳定站内房间模板 |
| 微博（weibo） | 3 | 实验性（待真机验证） | 列 搜 播 | 参考移植；公开接口快照有限；封面 `wx*.sinaimg.cn` 需要 Referer，已按平台首页补齐；未记录本机联网验证 |
| 酷狗（kugou） | 3 | 实验性（待真机验证） | 列 区 搜 播 | 参考移植；公开网页接口；房间模板留空（避免编造路径）；封面 `p3.fx.kgimg.com` 的 https 证书不匹配，已用 http 兜底 + 明文白名单；播放线路为 https |
| LOOK（look） | 3 | 实验性（待真机验证） | 列 区 搜 播 | 参考移植；公开网页端 AES+RSA 表单；未记录本机联网验证 |
| TikTok（tiktok） | 3 | 实验性（待真机验证） | 播 | 参考移植；本机 DNS 不可达未实测；只有 PLAY；私有/仅订阅/付费→`NEED_LOGIN` |
| CHZZK（chzzk） | 3 | 实验性（待真机验证） | 列 搜 播 | 真实 API 验证 channel / live-detail / master 解析；只接受 32 位 hex channelId；地区限制→`REGION_BLOCKED`，成人限制→`NEED_LOGIN` |
| 17LIVE（17live） | 3 | 实验性（待真机验证） | 列 搜 播 | 本机访问 17.live 超时、api-dsa 502，**未联网验证**；按参考完全移植；不可达抛 `NETWORK` |
| LiveMe（liveme） | 4 | 实验性（待真机验证） | 列 搜 播 | 参考移植；公开 `lvapi`；`lm-s-sign` 按参考复现；未记录本机联网验证 |
| SHOWROOM（showroom） | 3 | 实验性（待真机验证） | 列 区 搜 播 | 真实 API 验证 profile / live_info / streaming_url；只取 HLS，跳过 WebRTC；列表/搜索为快照本地分页 |
| TwitCasting（twitcasting） | 3 | 实验性（待真机验证） | 列 区 搜 播 | 真实目录 API / streamserver / 搜索 HTML 已验证；room 只接受频道根链接；带密码房间→`UNSUPPORTED` |
| Steam（steam） | 3 | 实验性（待真机验证） | 列 区 搜 播 | 参考移植；观看页 + `getbroadcastmpd`；未记录本机联网验证 |
| 映客（inke） | 4 | 实验性（待真机验证） | 列 区 搜 播 | 参考移植；公开官网接口；列表为有限精选页；未记录本机联网验证 |
| 克拉克拉（kilakila） | 4 | 实验性（待真机验证） | 列 区 搜 播 | 参考移植；分享链接 AES/MD5 编解码未移植（参考已注明）；未记录本机联网验证 |
| 京东（jd） | 4 | 实验性（待真机验证） | 列 区 搜 播 | 参考移植；本机 `api.m.jd.com` 返回 403，端点行为未验证；HLS 为空按不可播处理 |
| 百度（baidu） | 4 | 实验性（待真机验证） | 列 区 搜 播 | 参考移植；`searchbox` 详情；未记录本机联网验证 |
| 六间房（liujianfang） | 4 | 实验性（待真机验证） | 列 区 搜 播 | 参考移植；SSR 页面变量解析；未记录本机联网验证 |
| Picarto（picarto） | 4 | 实验性（待真机验证） | 列 区 搜 播 | 参考移植；公开 `explore` API；未记录本机联网验证 |
| FC2（fc2） | 4 | 实验性（待真机验证） | 列 区 搜 播 | 参考移植；WebSocket/播放地址接入未验证（离线不可验证）；付费/登录房保持受限 |
| PandaTV（pandatv） | 4 | 实验性（待真机验证） | 列 搜 播 | 参考移植；公开 `api.pandalive.co.kr`；未记录本机联网验证 |

## 二、B 档：仅入口 + 浏览器打开（2 个）

以下平台不注册进 kernel `livePlatforms`，没有站内解析实现；`LiveSourceRegistry` 保留首页 / 房间入口，点击后由系统浏览器打开。打开「管理直播源 → 显示不可播放源」后才在切换菜单出现。

| 平台（key） | 阶段 | 状态 | 原因 |
|---|---|---|---|
| Bigo（bigo） | 3 评估 | 不可用（跳浏览器） | 目录 / 搜索 / 房间元数据（AES web token）可用等价 Python 逻辑核对，但 `hls_src` 清单带 `#EXT-X-BIGO-WEB-PROTECTION:SEED=…`，分段需自定义 XOR，ExoPlayer 无法解码；不声明 `PLAY`。实现文件未入库，结论保留于此 |
| niconico（niconico） | 3 评估 | 不可用（跳浏览器） | 播放依赖 WSS `seat` / `keepSeat` 会话与按路径限定的短时 Cookie，当前静态 `LiveStream` 契约无法承载；只做房间元数据无播放价值；不声明 `PLAY`。本机访问也不通。实现文件未入库，结论保留于此 |

## 三、能力与入口规则

- 切换菜单默认只列 12 个「可发现」平台：B 站、斗鱼、虎牙、抖音、快手、YY、网易 CC、Twitch、SOOP、YouTube、Kick、CHZZK（要求站内可播且同时具备 `RECOMMEND` + `SEARCH`）。AcFun（无搜索）、TikTok / 小红书（只有 PLAY）以及其它平台**源码保留**，只是不默认显示；在「管理直播源」里启用或打开「显示全部平台」即可选到。B 档（Bigo、niconico）仍默认隐藏，由「显示不可播放源」开关控制。
- 只有 PLAY 能力的平台（TikTok、小红书）不显示搜索框、分区按钮或推荐列表：选到它时显示「该平台不提供站内列表，请用粘贴链接打开直播间」，用顶部「粘贴链接」粘贴房间链接播放。YouTube 已补齐推荐 / 搜索，不再属于这一类。
- 搜索 / 分区入口只在 kernel 实现声明了对应能力时显示；不支持的平台不会出现空入口或「加载失败」。
- 账号页可为 B 站、斗鱼、虎牙、抖音、快手、YY、SOOP、Twitch、YouTube 添加登录态：B 站支持原生扫码、官方网页登录（密码/验证码）与 SESSDATA；国内其它五家支持官方网页登录（页面内扫码/验证码/密码）或粘贴 Cookie；YouTube 支持 Google OAuth（配置后显示）或粘贴 Cookie；Twitch 支持 Twitch OAuth（配置后显示）或粘贴 Cookie；SOOP 仍只支持粘贴 Cookie。网页登录与 OAuth 的细节、配置和边界见 [live-login.md](live-login.md)。
- 海外平台在中国大陆通常需要代理；本机 DNS 不可达或被地区限制时，界面应按网络/地区错误提示，而不是「解析失败」。
- 所有 A 档平台在被真机实测前保持「实验性（待真机验证）」；真机确认播不出的平台降为 B 档（保留浏览器入口并写明原因）。

## 四、真机验收状态

统一真机验收尚未执行（本轮先完成代码与 CI，验收步骤见 [handoff/L1-live-expansion.md](handoff/L1-live-expansion.md)）。验收后在此表更新状态与验证日期，并同步 `handoff/L1-live-expansion.md` 的结果表；未测或网络不可达的项保持原状态。

2026-12-24 内核 1.2.0 联网巡检（ECS 国内出口、匿名只读，不是真机验收）：20 个直播平台完成推荐 → 房间 → 取流 → 首条媒体 Range 字节校验；虎牙分区 / 搜索此前因 HTML 用微信 UA 被跳手机版而失效，已改用桌面 UA 并复测（搜索 6 条、分区 16 个、分区房间 120 条）。其余平台的未验证原因（境外网络不可达、风控 / 验证码、无在播房间、仅成人 / 登录房、仅播放无样例）和逐项结果见 [handoff/K1-kernel-audit.md](handoff/K1-kernel-audit.md)；在真机出画面 / 声音前，所有平台仍按「实验性（待真机验证）」。

## 五、平台状态登记规则

- 任何平台在真机实测「出画面与声音」前，不得标为可用；只能写「实验性（待真机验证）」或「不可用（跳浏览器）」。
- 「已联网验证」（curl / Python 等价逻辑）与「CI 单测通过」都不能替代真机验证；未验证项必须在备注写明。
- 未开播、房间不存在、需要登录、地区限制、DRM、需要签名、网络不可达分别用独立错误码提示，不用一个「解析失败」覆盖。
- 新增平台交付时同步更新本表：阶段、能力、状态、验证记录、测试入口或测试房间链接。
- 参考实现 `liuchuancong/pure_live` 为 AGPL-3.0；移植文件保留 `SPDX-License-Identifier: AGPL-3.0-only` 与来源 commit，登记见 [BORROWED.md](BORROWED.md)、[THIRD_PARTY_LICENSES.md](../THIRD_PARTY_LICENSES.md) 与 [licenses/AGPL-3.0.txt](../licenses/AGPL-3.0.txt)。

## 六、账号登录态与推荐/搜索（2026-12-24，2.4.0 更新）

- **国内官方网页登录**：B 站、斗鱼、虎牙、抖音、快手、YY 可在账号页打开平台官方登录页（应用内 WebView，独立不导出 Activity）。扫码 / 验证码 / 账号密码由官方页面处理；应用不注入 JS、不读 DOM、不保存密码或验证码，只提取平台域名下白名单内的登录 Cookie（B 站只取 SESSDATA），加密保存到本机。页面被平台拦截时保留「粘贴 Cookie」兜底；第三方登录（QQ/微信等）不在白名单内。
- **B 站**：保留现有原生扫码与手动 SESSDATA；官方网页登录作为密码 / 短信验证码入口。登录后推荐优先取 `get_user_recommend`；直播取流继续带 SESSDATA，只发 B 站域名。
- **其它平台 Cookie**：账号页粘贴浏览器 Cookie，整表用 Android Keystore 加密后只存本机；平台实现通过 `LiveAuth.cookieFor(platform)` 读取，并通过 `headersFor` 只注入自己的推荐 / 搜索请求。Cookie 不回显、不写日志、不进入媒体地址请求头。已接 Cookie：斗鱼、虎牙、抖音、快手、YY、SOOP、Twitch、YouTube。
- **YouTube Google OAuth**：配置后显示「Google 登录」，使用 Google 设备授权流程（scope `youtube.readonly`）；登录后调 Data API 取订阅（最多 2 页/100 个），用公开频道 `/live` 页检测其中正在直播的前 20 个频道，置顶合并进推荐第一页；失败/配额不足退回原 `/live` 并显示非阻断提示。Google token 不进站内 Cookie、不用于 youtubei，也不能解锁年龄/会员/DRM。
- **Twitch OAuth**：配置后显示「Twitch 登录」，使用 Twitch 设备授权流程（scope `user:read:follows`）；token 注入 GraphQL 的 `Authorization: OAuth`，并通过 Helix `/streams/followed` 取关注直播置顶合并进推荐第一页（需 App 注入公开 Helix Client-Id）；失败退回 GQL 推荐并提示。token 不进 usher / 媒体头；刷新 token 一次性使用，刷新后先落盘再发布。
- **Token 管理**：OAuth 凭据与 Cookie 分开加密保存（Keystore）；access token 只经单独 StateFlow 交给 `LiveModeHost`，不进入 `UiState`、保存状态或日志；`LiveAuth.toString()` 脱敏。启动后按过期时间串行刷新；移除登录时尽力撤销授权并清除本地凭据。
- **API 4**：`LiveAuth` 增加 `tokens` / `clientIds`；`LivePage` 增加可选 `noteCode`；`LiveErrorCode` 增加 `RATE_LIMITED`；`KernelApi.API_VERSION=4`。2.4.0 内置 kernel 1.1.0（apiVersion 4）；2.4.1 起内置 kernel 1.2.0（versionCode 3 / apiVersion 4），稳定通道同步更新。旧 API 3 内核被拒绝并回退内置内核。
- **个性化边界**：能否真正返回账号相关结果取决于各平台后端；网页登录只保证请求带上 Cookie，OAuth 只保证 token 发到明确声明的 API。Google 配额由所有用户共享；YouTube 的 Google 登录效果是「订阅直播」，不替换 `/live` 的 Cookie 个性化，也不承诺与网页端完全一致。
