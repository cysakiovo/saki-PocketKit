# K1 内核联网巡检与 1.2.0（2026-12-24）

## 范围与方法

- 目标：检查 2.4.0 内置内核（1.1.0 / versionCode 2 / apiVersion 4）是否失效，覆盖 20 个专用视频解析器、33 个已注册直播平台（32 个站内 + 直链）和 6 个图文解析器 + 通用图文兜底。
- 方式：在 ECS（成都，国内出口）的临时仓库副本里，用 `:kernel:testDebugUnitTest` 直接运行内核源码，不经过手机；用例只保留在审计副本，不提交到仓库。
- 每项：解析 / 取信息 / 取流（或图文 fetch），再对返回的主媒体地址做 Range `bytes=0-1023` 探测，核对 HTTP 状态、内容类型与文件头（HLS `#EXTM3U`、FLV `FLV`、MP4 `ftyp`、JPEG/PNG/WebP）。直播先取推荐第一张卡，再走房间 / 取流 / 首两条媒体；另抽查搜索、分区与分区房间。
- 安全边界：只访问公开页面 / 接口，全程匿名、不带真实账号凭据；不绕过登录、验证码、付费、会员、DRM 或地区限制。云主机出口与真机网络不同，云 IP 被风控不等于解析器失效。

## 结论

- **没有整体失效**。视频侧 14 个国内平台 + 通用解析器可以解析并取到媒体；6 个境外平台在 ECS 上网络不可达（仍需自备代理，属实验性）；Facebook 返回登录 / 结构限制。
- 直播侧 20 个平台在不同轮次中完成推荐 → 房间 → 取流 → 媒体字节校验；其余受 ECS 网络、平台风控、无在播房间、仅成人 / 登录房或仅播放无样例限制，未取得「解析器失效」的证据。
- 图文侧 5 项（小红书 / B 站 / 抖音 / 微博 / 通用）返回图片并取到字节；知乎被 403 / 安全验证拦截，快手图集被风控要求验证码，均未绕过。
- 发现并修复 3 类真实内核问题 + 1 个更新链路问题：**腾讯视频 `x/page` 直链文件名**、**虎牙分区 / 搜索误用微信 UA**、**LOOK / 芒果 TV 的 `android.util.Base64` 依赖**、**内核检查顺序先判兼容再判更新**。
- 稳定通道原先仍停在 1.0.0（versionCode 1 / API 1），2.4.0 期望 API 4，旧 App 又先判兼容，于是报「与当前应用版本不兼容」。修复检查顺序并将稳定通道更新到 1.2.0（versionCode 3 / API 4）。

## 视频（20 + 通用）

| 解析器 | 结果 | 说明 |
| --- | --- | --- |
| B 站 | 通过 | 默认档 480P + 清晰度列表；主视频 / 音频 Range 均 206。需带 App 侧的 CDN Referer / UA（`BiliHttp.cdnHeaders()`）；内核返回的 `MediaStream.headers` 为空，App 的 `headersOf` 已兜底。 |
| 快手 | 通过（首轮） | 首轮 720P H264 直链 206；末轮同一样例被风控（「快手没有返回视频数据」）。属云 IP 风控，不是解析器失效。 |
| 抖音 | 通过 | 1080p，3 档，直链 206；旧样例已删除，换当前公开视频后正常。 |
| 腾讯视频 | 修复后通过 | 修复前 `x/page` 免费短视频取不到播放地址（见下）；修复后 480P / 576P 直链 206、`ftypmp42`。 |
| 爱奇艺 | 通过 | 5 档，默认 1440P；返回 HLS，状态 200。 |
| 优酷 | 通过 | 4 档，默认 1920P；HLS 206。 |
| 芒果 TV | 通过 | 3 档，720P / 480P；HLS 200。 |
| 搜狐视频 | 通过 | `tv.sohu.com/v/...` 样例 4 档，主地址 200；纯图文文章无视频，属预期。 |
| 微博 | 通过 | 2 档（720P / 480P），`f.video.weibocdn.com` 206；`m.weibo.cn/detail/...` 样例可用。 |
| 好看视频 | 通过 | 720P，`vd2.bdstatic.com` 206。 |
| 央视频 | 通过 | 4 档，HLS 206；当前页面样例可用。 |
| 皮皮虾 | 通过 | 960P，`v6-cdn-tos.ppxvod.com` 206。 |
| AcFun | 通过 | `ac35457073` 样例 11 档，1080P60 HLS 200；首页当前链接多为 `/a/ac` 文章页，不是视频页，`/v/ac` 视频仍可用。 |
| 知乎 | 通过 | zvideo 3 档，1080P / 470P，`vdn3.vzuu.com` 206。 |
| 通用解析器 | 通过 | W3Schools HTML5 视频页，`www.w3schools.com` MP4 206。 |
| YouTube | 未验证 | ECS 网络不可达；海外实验性。 |
| X（Twitter） | 未验证 | ECS 网络不可达。 |
| TikTok | 未验证 | ECS 网络不可达。 |
| Instagram | 未验证 | ECS 网络不可达。 |
| Facebook | 未验证 | 返回「需要登录或页面结构已变化」；未绕过登录。 |
| Vimeo | 未验证 | ECS 网络不可达。 |

## 直播（33 个已注册平台）

### 端到端通过（20）

bilibili、douyu、huya、douyin、kuaishou、yy、neteasecc、acfun、soop、kick、maoyin、weibo、kugou、chzzk、twitcasting、inke、kilakila、baidu、liujianfang、liveme。

- 每个平台均完成：推荐列表非空 → 第一张卡房间可解析（`roomLive` / 流列表）→ 媒体 Range 200/206，HLS `#EXTM3U` / FLV `FLV` / MP4 等魔数匹配。播出平台包括 B 站、斗鱼、虎牙、抖音、YY、网易 CC、AcFun、SOOP、Kick、猫耳、酷狗、CHZZK、TwitCasting、映客、克拉克拉、百度、六间房、LiveMe 等。
- **快手**在首轮 8 条流、直链 200；末轮推荐第一张卡恰逢下播（`OFFLINE`）。**微博**首轮媒体超时，后续轮次返回 1 条 FLV / HLS 且 200；**CHZZK**首轮媒体 DNS 失败，后续轮次 2 条 HLS 均 200。三者的解析均成功，媒体差异归为网络 / 下播时序。
- 虎牙修复见下；修复后分区 16 个、分区房间 120 条、搜索 6 条。

### 未完成端到端（13）

| 平台 | 现象 | 归类 |
| --- | --- | --- |
| 小红书 | 仅 PLAY，无列表 / 推荐；没有可用直播样例 | 需真机 / 样例 |
| TikTok | 仅 PLAY，无列表 / 推荐；ECS 网络不可达 | 网络 + 需样例 |
| LOOK | 推荐 0 条（视频 / 语音目录都为空）；`areas` 有 2 个入口但 `areaRooms` 0；伪造样例 `ROOM_MISSING`。修复 Base64 后不再空指针 | 无在播房间 / 无样例 |
| SHOWROOM | 推荐与取流成功（4 条），但 CDN `shard902-cdn.showroom-txlive.com` 对 ECS 返回 403；日本平台可能地区限制 | 环境 / 地区 |
| PandaTV | 推荐 30 条，第一张卡 `chaeincp` 房间为 `NEED_LOGIN`（可能成人 / 受限）；搜索返回 `PLATFORM_CHANGED` | 受限房间 + 搜索待查 |
| 17LIVE | 推荐返回非 JSON（风控），搜索 JSON 解析失败 | 风控 / 环境 |
| 京东 | 推荐接口返回非 JSON（风控） | 风控 / 环境 |
| Picarto | 推荐接口返回非 JSON（风控） | 风控 / 环境 |
| Twitch | ECS 网络不可达 | 网络 |
| YouTube | ECS 网络不可达 | 网络 |
| Steam | ECS 网络不可达 | 网络 |
| FC2 | ECS 网络不可达 | 网络 |
| 直链（direct） | 仅 PLAY，未准备直链样例 | 未测试 |

另外，Bigo / niconico 为 B 档仅浏览器入口，不注册 kernel 实现；不在本次内核巡检范围。

### 搜索 / 分区抽查

- 虎牙：分区、分区房间、搜索修复后均返回数据（见下）。
- 快手搜索接口按主播名匹配：`游戏` 返回 0，但 `王者` 返回主播列表；分区 / 分区房间正常（272 个分区、20 条房间）。不是失效。
- B 站搜索 / 分区房间在末轮被云 IP 风控（非 JSON / 非预期），推荐与取流正常；斗鱼搜索返回 `SEARCH_BUSY`，分区 / 分区房间正常。其余搜索为 0 或受网络 / 风控限制，未逐项深挖，不据此判定失效。

## 图文（6 + 通用）

| 解析器 | 结果 | 说明 |
| --- | --- | --- |
| 小红书 | 通过 | 9 图，`sns-webpic-qc.xhscdn.com` 206，JPEG 魔数。 |
| B 站 | 通过 | opus 6 图，`i0.hdslb.com` 206。 |
| 知乎 | 未验证 | 回答页 403（`zh-zse-ck` 反爬页）；Tardis 302 到 `tardis/error?status=500`；API 返回 `need_login`。未绕过，保持实验性。 |
| 抖音 | 通过 | 图文 note 1 图，`p26-sign.douyinpic.com` 206，WebP。 |
| 快手 | 未验证 | 图集样例的桌面页 `status:2 / photo:null`；GraphQL `result:400002` 并要求验证码（`captcha.zt.kuaishou.com`）；快手视频作品正常。未绕过。 |
| 微博 | 通过 | 9 图，`wx*.sinaimg.cn` 206，JPEG。 |
| 通用图文 | 通过 | 新华网图集 5 图，`www.news.cn` 206，JPEG。 |

## 修复明细

### 腾讯视频 `x/page` 直链文件名

- getinfo 的 `fl.fi[].id=2`，`vi.fn` 末尾却是 `.f622.mp4`；旧逻辑按 `f{id}` 拼出 `.f2.mp4`，getkey 虽返回 key，但直链 403（响应 `<!htm...`）。`x/cover` 的免费剧集仍多为 `.f2.mp4`，所以旧逻辑此前可用。
- 修复：getkey 响应中带 `filename`；以它为准（校验长度 ≤160、仅字母数字 `._-`、无路径穿越、`.mp4` 结尾），否则回退到原推导名。`fc>0` 分段视频保持原 `chunkKeyId` 逻辑。
- 证据：`q3281bnojyz` 修复后 480P `q=864`，CDN 206；`n319394li30` 576P 206。`TencentExtractorTest` 新增 2 个用例（共 8 个）。

### 虎牙分区 / 搜索 UA

- 原 `areas` / `search` 用 `LiveHttp.HUYA_UA`（iPhone 微信 UA）请求 `www.huya.com`，站点返回手机版：首页分区链接变 `//m.huya.com/g/...`，搜索页 HTML 只有 2.5KB、无 SSR 卡片。分区因此抛 `SEARCH_GENERIC`，搜索返回 0。
- 修复：新增 `webHeaders()`（桌面 `ExtractHttp.BROWSER_UA`）只用于 HTML 页面；推荐 / 房间 / 分区房间等 JSON 接口继续用微信 UA。`areas` / `search` 的解析拆成 `parseAreas` / `parseSearch` 便于离线测试。
- 证据：修复后搜索 6 条、分区 16 个、分区房间 120 条；新增 2 个离线用例（共 6 个）。HTML 样本包含 `https://www.huya.com/g/1" ... >LOL</a>` 与 `class="game-live-item"` 的 SSR 卡片。

### LOOK / 芒果 TV Base64

- 两处使用 `android.util.Base64`。Android 真机可运行，但 JVM 单测 / 巡检默认返回 null，LOOK 推荐直接 `NullPointerException: encodeToString(...) must not be null`，导致无法验证。
- 修复：改用 okio `ByteString.of(...).base64()`（Look）/ `base64Url()`（芒果 `tk2`），不引入新依赖；LOOK 巡检不再崩溃（目录为空是另一件事）。

### 更新检查顺序

- `KernelRules.check()` 先 `isNewer`，仅对更新的包调用 `compatError`；`AppViewModel` 的两处检查（手动 / 自动 / 失败重试）统一使用它。旧版本 / 旧 API 清单返回 `UpToDate`，不再报「不兼容」。
- `KernelManifestTest` 新增 3 个用例：旧 API 旧包、更新但不兼容、更新且兼容。

## 稳定通道与版本

- 巡检前 `download-kernel-stable`：`kernel.json` 为 `versionName 1.0.0 / versionCode 1 / apiVersion 1`，资产 `saki-kernel-1.apk`；App 2.4.0 期望 API 4。
- 本次内核版本：`kernel/version.properties` → `versionCode=3 / versionName=1.2.0 / apiVersion=4 / minAppVersionCode=6`；App 2.4.1 内置同版本。
- 发布：tag `kernel-v1.2.0` → Kernel APK workflow → ECS 离线签名 + 证书 pin 核对 → `tools/publish_kernel.py --channel stable` 替换 `kernel.json` 与 `saki-kernel-3.apk`（保持 prerelease）。发布后复核 `kernel.json` 字段与签名 APK 大小 / SHA-256；具体值见最终发布记录。
- 2.4.0 用户：稳定通道已是 API 4 / 更新的 versionCode，旧 App 的「先判兼容」也能通过，可手动收到 1.2.0；2.4.1 用户内置已是 1.2.0，检查会显示已是最新。

## 未完成 / 风险

- 真机验收仍未做：虎牙 / 抖音 / 快手网页登录、弹窗、刷新；设置 / 个性化 / 账号 / 「我的」返回层级；真实账号下的推荐 / 搜索个性化。
- 巡检基于 ECS 国内出口；境外平台和部分国内平台的风控表现不代表用户家宽 / 手机网络。快手图集、知乎图文等未验证项继续按实验性对待。
- 视频只验证默认清晰度与第二条线路；未逐个清晰度验证。直播仅验证首两条线路；播放器层（ExoPlayer）的行为不在本次范围。
- 没有为平台风控、验证码或登录墙做绕过；失败时保留「粘贴 Cookie」兜底。
