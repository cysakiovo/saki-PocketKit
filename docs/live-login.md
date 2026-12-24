# 直播账号登录（官方网页登录 / OAuth）

> 最后更新：2026-12-24（2.4.1：修复登录页排版与弹窗；真机与真实账号验收尚未完成）
>
> 本文说明 2.4.0 新增、2.4.1 修复排版与弹窗的登录入口、支持的平台、实现边界与配置方法。所有新入口在真机逐平台验收前都按**实验性**对待。
> 平台登录接口、风控和页面结构会随平台改版变化；遇到失败时保底始终是「粘贴 Cookie」。

## 1. 能做什么、不能做什么

**能做：**

- B 站：保留原生扫码 + 手动 SESSDATA；新增官方网页登录（密码 / 短信验证码，以官方页面为准）。
- 斗鱼、虎牙、抖音、快手、YY：在应用内打开平台**官方登录页**，页面里提供的扫码、短信验证码、账号密码由官方页面完成；登录后只保存本平台登录 Cookie。
- YouTube：Google OAuth 2.0 设备授权流程；登录后获取订阅频道并显示其中正在直播的频道（实验性）。
- Twitch：Twitch OAuth 2.0 设备授权流程；登录后优先显示关注频道正在直播的列表，并让现有推荐 / 搜索请求带上登录态（实验性）。
- 登录失败或网页被平台拦截时，保留「粘贴 Cookie」兜底；未配置 OAuth 时对应按钮隐藏。

**明确不做：**

- 不逆向平台的短信 / 密码登录接口，不把账号密码或验证码收进本应用；这些只在官方页面里输入。
- 不绕过登录、年龄验证、会员 / 付费、DRM、地区限制或平台风控；OAuth 只代表用户本人已有的访问权限。
- 不用 Google OAuth 替代 YouTube 站内 Cookie，也不把 Google / Twitch token 塞进站内 Cookie 或媒体请求。
- 不为没有 Google 登录的平台伪造「Google 登录」。Twitch、SOOP 等是各自账号体系；SOOP 仍用粘贴 Cookie。

## 2. 平台与登录入口

| 平台 | 网页登录入口 | 页面可能提供的方式 | 保存内容 / 登录标志 | 原生扫码 / OAuth |
|---|---|---|---|---|
| B 站 | `https://passport.bilibili.com/login` | 密码、短信验证码、扫码 | 仅 `SESSDATA` | 保留原生扫码；Google 不适用 |
| 斗鱼 | `https://passport.douyu.com/h5/loginActivity` | 手机号 + 密码、短信快捷登录 | `acf_auth` / `dy_auth` 等白名单 Cookie | 无 |
| 虎牙 | `https://www.huya.com/`（点页面「登录」） | 扫码、密码、短信（以页面为准） | `udb_biztoken` / `yyuid` 等 | 无 |
| 抖音 | `https://live.douyin.com/`（点页面「登录」） | 验证码、密码（以页面为准） | `sessionid` / `sessionid_ss` 等 | 无 |
| 快手 | `https://passport.kuaishou.com/pc/account/login/?sid=kuaishou.live.web&callback=https%3A%2F%2Flive.kuaishou.com%2F` | 验证码、密码（以页面为准） | `kuaishou.live.web_st` / `userId` 等 | 无 |
| YY | `https://aq.yy.com/` | 账号密码（以页面为准） | `udb_biztoken` / `yyuid` 等 | 无 |
| YouTube | Google OAuth 设备流（系统浏览器） | Google 账号授权 | OAuth access / refresh token | Google OAuth |
| Twitch | Twitch OAuth 设备流（系统浏览器） | Twitch 账号授权 | OAuth access / refresh token + 公开 Client-Id | Twitch OAuth |
| SOOP | 无 | — | 粘贴 Cookie（`AuthTicket` 等） | 无 |

说明：

- 表格里的页面地址与 Cookie 名在 2026-12-24 对照参考实现与公开入口页核对；**没有用真实账号逐个完成登录**。平台改版后以实际页面/捕获结果为准。
- 虎牙、抖音、快手使用电脑版页面（桌面 UA）：WebView 使用自身视口 + 宽视口 / 概览模式，可双指缩放，不再把 1280dp 大画布整体缩放（大纹理在部分页面上会白屏 / 触摸错位）。页面提示点「登录」时，需要用户自己点，脚本点击会被平台忽略（本应用也不注入脚本）。
- 只允许平台根域名（含子域）的 https 顶层导航；QQ / 微信等第三方登录跳转不在白名单内，不会被打开。需要这些方式时请用平台 App 或浏览器登录后粘贴 Cookie。
- 登录按钮若用 `window.open` / `target=_blank` 打开登录页：不弹第二个窗口，白名单内的 HTTPS 地址交回主 WebView（Cookie 同一份），域外地址拦截并提示。
- 抖音、快手、YY 等对 WebView 的拦截风险较高；网页无法使用时按「改用粘贴 Cookie」处理。

### 2.1 网页登录的安全边界

- 独立 `LiveWebLoginActivity`（`exported=false`、`excludeFromRecents=true`），只由账号页启动。
- WebView：仅 https；SSL 错误直接取消，不提供「继续访问」；禁止混合内容；关闭文件/内容访问、表单保存与自动弹窗；不申请相机、麦克风、定位；不注册 JS Bridge，不注入脚本，不读取 DOM。新窗口不创建可见页面：临时 WebView 只接第一次导航，白名单地址交主 WebView 打开，其它地址丢弃。
- 默认 `FLAG_SECURE`（禁止截图和最近任务预览）；同机扫二维码时可点「允许截图扫码」，离开登录页或切到后台后自动恢复禁止。
- 打开登录页前和退出时清空 WebView 的 Cookie、LocalStorage、表单数据与缓存；旧账号 Cookie 不会自动带回。
- 只有用户点「已完成登录」才读取并保存，且需检测到登录标志 Cookie；只保存各平台白名单内的登录 / 续期 Cookie，过滤广告 / 统计 Cookie。
- B 站只取 `SESSDATA` 并沿用 `SettingsStore` 加密链路；其它平台走 `LiveCredentialStore`。Cookie 不回显、不写日志。
- 保存前校验：单行、可见 ASCII、无 CR/LF/控制字符、长度不超上限。页面加载失败、被拦截、未检测到 Cookie、保存失败都有独立提示；顶部可随时重新加载，失败时也提供「重新加载」。HTTP 4xx/5xx 显示状态码，SSL 错误仍直接取消。
- 诊断日志只写平台、事件、主机名和错误码，不写完整 URL、Cookie、页面内容或输入；页面 JS 报错只记录来源主机与长度。

## 3. OAuth 流程

### 3.1 YouTube（Google）

- 平台 key：`youtube`；scope：`https://www.googleapis.com/auth/youtube.readonly`。
- Google OAuth 2.0 **TVs and Limited Input devices** 设备授权流程（[官方文档](https://developers.google.com/identity/protocols/oauth2/limited-input-device)）：申请设备码 → 系统浏览器打开 `verification_url` → 输入 user code → 轮询 token。
- 端点：`oauth2.googleapis.com/device/code`、`oauth2.googleapis.com/token`、`oauth2.googleapis.com/revoke`。
- 登录后：
  1. 用 `Authorization: Bearer` 调 YouTube Data API v3 `subscriptions.list`（`mine=true`，最多 2 页 / 100 个订阅，5 分钟缓存）；
  2. 用公开频道 `/live` 页检查前 20 个订阅频道是否正在直播（4 个并发，5 分钟缓存，不额外消耗 Data API 配额）；
  3. 把确认正在直播的频道置顶合并到 YouTube 推荐第一页，后面仍是原 `/live` 匿名 / Cookie 推荐，按 videoId 去重。
- 失败 / token 失效 / 配额耗尽 / 无权限：退回原 `/live` 推荐，并在推荐页顶部显示一条非阻断提示（`RATE_LIMITED` 文案）。
- **边界**：Google OAuth token 不能变成 YouTube 站内 Cookie，也不用于 youtubei 的 `/live` 个性化；它只驱动 Data API 订阅列表和公开频道检测。年龄限制、会员专属、私有直播仍按 `NEED_LOGIN` 提示，不尝试绕过。Google API 默认配额（10,000 units/day/项目）由所有用户共享，订阅列表按账号缓存；配额不足时降级。
- 未配置 OAuth 时，YouTube 行只显示「粘贴 Cookie」。

### 3.2 Twitch

- 平台 key：`twitch`；scope：`user:read:follows`。
- Twitch OAuth 2.0 Device Code Grant（Public 客户端，不需要 Client Secret；[官方文档](https://dev.twitch.tv/docs/authentication/getting-tokens-oauth/)）：`id.twitch.tv/oauth2/device` → 用户在 `twitch.tv/activate` 输入代码 → 轮询 `id.twitch.tv/oauth2/token`。
- 登录后：
  1. 现有 GraphQL 推荐 / 搜索 / 房间请求携带 `Authorization: OAuth <access token>`（替代旧的 `auth-token` Cookie，二者不混用）；
  2. 用 Helix `/helix/users` 取当前用户，再调 `/helix/streams/followed?first=20` 取关注频道正在直播的列表，置顶合并到推荐第一页，去重；失败时退回 GQL 推荐并提示 `RATE_LIMITED`。
- Twitch 的 refresh token **一次性使用且 30 天不活动过期**：每次刷新必须先落盘新 refresh token，再发布新 access token；刷新失败（网络）保留凭据稍后重试，`invalid_grant` / 拒绝授权才要求重新登录。
- **边界**：token 只发 `gql.twitch.tv` / `api.twitch.tv`；不进入 usher 或媒体地址。Helix Client-Id 由 App 注入（公开值），kernel 不把公开 Web GQL 的 Client-ID 冒充 Helix App 凭据。仍不移植 Twitch Client-Integrity / TLS 兜底，触发时 `SIGN_REQUIRED`。

### 3.3 token 保存与刷新

- OAuth 凭据（access token、refresh token、过期时间、scope、显示名、是否需重连）与 Cookie 分开加密保存（`LiveCredentialStore` 的 `oauth_enc`），Android Keystore AES/GCM；不参与系统备份。
- `LiveOAuthManager` 负责登录、刷新与撤销；access token 通过单独的 StateFlow 交给 `LiveModeHost` 构造 `LiveAuth`，**不进入 `UiState` / 保存状态 / 日志**；`UiState` 只有显示名和是否需重连。
- 刷新：启动后加载凭据，每分钟检查一次，距过期不足 5 分钟或已过期时串行刷新；刷新成功先加密落盘再发布。网络失败保留 refresh token，下一轮再试；`invalid_grant` / 拒绝授权清空 token 并显示「授权已失效，请重新登录」。
- 移除登录：清除本地 Cookie / OAuth 凭据 / B 站 SESSDATA，并尽力调用平台撤销端点；撤销失败也会完成本地清除（可在 Google / Twitch 账号设置里手动撤销）。
- 凭据的 `toString()` 全部脱敏；`LiveAuth` 的 sessdata / cookie / token / clientIds 值不写日志。

## 4. 配置 OAuth（维护者）

不配置时应用仍可完整构建，OAuth 按钮隐藏；国内网页登录与粘贴 Cookie 不受影响。**不要把 client secret 提交进仓库**。

### 4.1 本地（未跟踪的 `local.properties`）

```properties
# app/build.gradle.kts 读取，不进仓库
googleOAuthClientId=...
googleOAuthClientSecret=...
twitchOAuthClientId=...
```

### 4.2 GitHub Actions（仅 Release 工作流）

在仓库 Secrets 中配置（未配置则为空，按钮隐藏）：

- `GOOGLE_OAUTH_CLIENT_ID`
- `GOOGLE_OAUTH_CLIENT_SECRET`
- `TWITCH_OAUTH_CLIENT_ID`

`.github/workflows/release.yml` 已把这三个 Secrets 注入构建环境；`ci.yml` 不注入（避免不可信 PR 读取），CI 构建中 OAuth 入口为隐藏状态。

> 这些值（包括 Google 设备流的 client secret）会打进 APK，无法作为机密保存，按公开客户端处理；不要在这里填其它私钥或用户凭据。

### 4.3 Google Cloud

1. 创建 / 选择项目，启用 **YouTube Data API v3**。
2. 配置 OAuth 同意屏幕（应用名、支持邮箱、隐私政策链接、授权域等）。
3. 在「客户端」中创建 **TVs and Limited Input devices** 类型客户端，取得 Client ID 与 Client Secret，填入上面的配置。
4. scope 只请求 `https://www.googleapis.com/auth/youtube.readonly`。公开应用使用该 scope 可能需要完成 Google 应用验证；未验证时只有测试用户可授权。配额不足或未验证导致的失败会降级为公开推荐。
5. 隐私政策需要说明 Google 用户数据的 Limited Use 用途；本项目见 [PRIVACY.md](../PRIVACY.md)。

### 4.4 Twitch

1. 在 [Twitch 开发者控制台](https://dev.twitch.tv/console/apps) 创建应用，Client Type 选 **Public**（设备流不需要 Secret）。
2. 取得 Client ID，填入 `twitchOAuthClientId` / `TWITCH_OAUTH_CLIENT_ID`。设备流不使用重定向地址；控制台如强制填写，可填任意保留的 localhost 占位地址并保持与代码一致（代码不使用 redirect_uri）。
3. 不需要用户密码；scope 为 `user:read:follows`。

## 5. 验证状态

- 已做：CI 编译 / 单测（纯解析、Cookie 白名单、域名白名单、token 脱敏、OAuth 响应分支、Twitch 关注解析与合并）；代码静态检查。
- 2026-12-24（2.4.1 准备）静态检查与 CI 编译通过；虎牙 / 抖音 / 快手登录页的排版、弹窗与刷新、各子页返回层级仍需真机复测。
- 未做：真实账号在真机上逐个完成网页登录 / Google OAuth / Twitch OAuth；各平台 Cookie 是否足以让 kernel 的推荐 / 搜索真正返回个性化结果；Google 应用验证与配额；Twitch Helix 在真实 token 下的返回。
- 真机验收建议：
  1. 国内五家：分别用网页登录（优先短信 / 密码，不依赖扫码），确认顶部显示已登录、重启后仍保留、移除后恢复未登录；再确认对应平台推荐 / 搜索请求带上了 Cookie。
  2. B 站：网页登录拿到 SESSDATA 后，直播清晰度 / 字幕等既有登录能力仍正常。
  3. YouTube：配置测试用 Google 客户端，登录后确认订阅直播出现、订阅为空 / 配额不足时降级且不崩；移除后提示撤销。
  4. Twitch：配置 Public 客户端，登录后确认关注直播置顶；刷新 token 后仍可用；退出后不再请求 Helix。
  5. 安全回归：登录页默认不能截图；临时允许后离开页面恢复禁止；关闭后 WebView Cookie 被清空；日志和存储中没有明文凭据。
