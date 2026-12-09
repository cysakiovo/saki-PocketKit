# H · B 站扫码登录（bili-login）

- 分支：feat/v1.8.0（工作区已改动，**未做任何 git 操作**：没 add / commit / push / checkout / stash，等主代理提交）
- 时间：2026-12-09
- 任务原话：「对于账号的登录，看看能不能给b站添个扫码登录，不能就算了，能就直接加」
- 结论：**能做，已实现**。passport 两个端点本机 curl 实测通；二维码本地渲染 + zxing 回读解码验证可扫；Kotlin 侧未编译（硬约束禁 gradle）。

## 一、做了什么

### 新增 app/src/main/java/com/saki/videocut/live/login/

1. `QrBitmap.kt`（51 行）
   - `internal object QrBitmap`，`fun encode(text: String, sizePx: Int = 640): Bitmap`
   - zxing core 的 `QRCodeWriter().encode(...)` 出 BitMatrix，hints：`CHARACTER_SET=UTF-8` / `ERROR_CORRECTION=ErrorCorrectionLevel.M` / `MARGIN=1`
   - 逐像素 `matrix.get(x, y)` 填 `Color.BLACK/WHITE` 进 `Bitmap.createBitmap(w, h, ARGB_8888)`（`setPixels`）
   - 不用 zxing-android-embedded，不申请相机权限（只画不扫）

2. `BiliQrLogin.kt`（189 行）
   - 常量：`QR_TTL_MS = 180_000L`（B 站官方 180 秒）、`POLL_INTERVAL_MS = 2_000L`、`GENERATE_URL` / `POLL_URL`（passport.bilibili.com/x/passport-login/web/qrcode/{generate,poll}）、`BILI_REFERER = "https://www.bilibili.com/"`
   - 状态码常量：`CODE_SUCCESS=0` / `CODE_WAITING=86101` / `CODE_SCANNED=86090` / `CODE_EXPIRED=86038`
   - `sealed interface GenerateResult { Ok(url, qrcodeKey) | Failed(debug) }`
   - `sealed interface PollResult { Success(sessdata) | Waiting | Scanned | Expired | Failed(debug) }`
   - `suspend fun generate()` / `suspend fun poll(qrcodeKey: String)`：`withContext(Dispatchers.IO)`，`catch (CancellationException) { throw e }` 前置，避免把取消吞成失败
   - `internal fun parsePoll(body, setCookies)`：外层 `code != 0` 直接 Failed（实测外层恒 0，防御性判断）；状态只看 `data.code`；成功时先 `sessdataFromUrl(data.url)`，再退 `sessdataFromCookies(Set-Cookie)`，都没有则 Failed("success but no SESSDATA")
   - `internal fun sessdataFromUrl(url)`：切 `?` 后按 `&` 取参，只认 `SESSDATA=`，`URLDecoder.decode` 解一次 → **存裸值**（与 BiliHttp.kt:86 的 `"SESSDATA=$it"` 拼接约定一致）
   - `internal fun sessdataFromCookies(list)`：取首条 `SESSDATA=...`（`substringBefore(';')`）的裸值
   - 网络：`ExtractHttp.headers(referer = BILI_REFERER)`（UA=`ExtractHttp.BROWSER_UA` + Accept `*/*` + Accept-Language + Referer），请求走 `ExtractHttp.client.newCall(...).enqueue` + `suspendCancellableCoroutine`，`invokeOnCancellation { call.cancel() }`；**不新建 OkHttpClient**（沿用 LiveHttp.kt 的约定）

3. `BiliQrLoginDialog.kt`（251 行）
   - `@Composable fun BiliQrLoginDialog(onDismiss: () -> Unit, onLoggedIn: (String) -> Unit)`
   - `private sealed interface QrPhase { Loading | Ready(qrcodeKey, bitmap, expireAtMs) | Expired | Failed }`
   - `LaunchedEffect(attempt)` 申请二维码；`QrBitmap.encode` 在 `Dispatchers.Default` 上跑
   - `LaunchedEffect(readyState)` 每 2 秒 poll：Waiting/Scanned → 改状态文案；Expired → Expired；Failed → Failed；Success → `onLoggedIn(sessdata)`；另有本地 `expireAtMs` 兜底（网络卡住也不会无限轮询）
   - `LaunchedEffect(phase)` 每秒刷新 `nowMs`，剩余秒数 `((expireAtMs - nowMs) / 1000)`
   - UI：`Dialog(usePlatformDefaultWidth = false)` + 全屏 Box + 圆角 Surface（≤360dp）；标题 → **自己扫自己的提示** → 232dp 二维码区（Loading 转圈 / Ready 图 / Expired 文案 / Failed 文案）→ 状态行（含「剩余 %1$d 秒」）→ 过期「刷新二维码」、失败「重试」（都走 `attempt += 1`）→ 取消
   - **不泄漏**：所有轮询都在 `LaunchedEffect` 里，弹窗移除即取消；在途 HTTP 由 `invokeOnCancellation { call.cancel() }` 断掉

### 修改 ui/AccountScreen.kt（217 → 252 行）

- :73 新增 `var showQrLogin by remember { mutableStateOf(false) }`
- :132–140 「添加账号」卡片（`account_add_section`）**顶部**加全宽 `Button`（`account_qr_open`）+ 一行 `account_qr_open_desc` + `HorizontalDivider`
- 原有 SESSDATA `OutlinedTextField`（`:150` 起：`state.sessdata` / `PasswordVisualTransformation` / 可见性图标 / `credentialIssue` 提示）**原样保留**，扫码只是新增入口
- :215–226 `if (showQrLogin) BiliQrLoginDialog(...)`：`onLoggedIn` 里 `vm.setSessdata(sessdata)`（裸值，不联网）→ `credentialIssue = settingsStore.sessdataStatus()` 刷新 → 关弹窗 → `Toast(R.string.account_qr_success)`
- 未碰 AppViewModel.kt / AppState.kt（用的都是现成 `vm.setSessdata` 与 `state.sessdata`）

### 修改 app/build.gradle.kts

- :218 仅加一行：`implementation("com.google.zxing:core:3.5.3")`

### 新增四个语言 strings_account_login.xml（各 15 键，键集完全一致）

`app/src/main/res/values{,-en,-ja,-zh-rTW}/strings_account_login.xml`，键：
`account_qr_open` / `account_qr_open_desc` / `account_qr_title` / `account_qr_self_hint` / `account_qr_loading` / `account_qr_waiting` / `account_qr_scanned` / `account_qr_expires_in` / `account_qr_expired` / `account_qr_refresh` / `account_qr_failed` / `account_qr_retry` / `account_qr_cancel` / `account_qr_success` / `account_qr_image_cd`

简体关键文案：
- `account_qr_open` = B站扫码登录
- `account_qr_self_hint` = 同一台手机没法扫自己屏幕上的二维码：截图后用哔哩哔哩 App 的「扫一扫 → 相册」选择这张截图即可。
- `account_qr_expires_in` = 二维码剩余 %1$d 秒
- `account_qr_success` = 已登录

## 二、接口实测（2026-12-09 本机 curl，均 HTTP/2 200）

请求头统一为 `ExtractHttp.headers()` 那套：`User-Agent: Mozilla/5.0 ... Chrome/126`、`Accept: */*`、`Accept-Language: zh-CN,zh;q=0.9,en;q=0.8`、`Referer: https://www.bilibili.com/`（不需要 Origin）。

### 1) 申请二维码 —— 实测通过
`GET https://passport.bilibili.com/x/passport-login/web/qrcode/generate`

```json
{"code":0,"message":"OK","ttl":1,"data":{"url":"https://account.bilibili.com/h5/account-h5/auth/scan-web?navhide=1&callback=close&qrcode_key=<32hex>&from=","qrcode_key":"<32hex>"}}
```

- 取 `data.url`（拿去画二维码）+ `data.qrcode_key`（拿去轮询）
- **注意**：顶层 `ttl` 是 `1`，不是二维码有效期，代码里有效期用固定 180 秒常量，别用这个字段

### 2) 轮询 —— 未扫码 / 已失效 两个分支实测通过
`GET https://passport.bilibili.com/x/passport-login/web/qrcode/poll?qrcode_key=<key>`

- 未扫码：`{"code":0,"message":"OK","ttl":1,"data":{"url":"","refresh_token":"","timestamp":0,"code":86101,"message":"未扫码"}}`
- 已失效/无效 key：`{"code":0,"message":"OK","ttl":1,"data":{"url":"","refresh_token":"","timestamp":0,"code":86038,"message":"二维码已失效"}}`
- 结论：外层 `code` 恒为 0，**状态只看 `data.code`**；成功态（`data.code=0`）需要真扫码才能拿到，故 `data.url` 带 SESSDATA 与 `Set-Cookie` 两条提取路径**均未实测**（按官方结构实现，解析容错两条都试）

### 3) 登录态校验（可选）
`GET https://api.bilibili.com/x/web-interface/nav` 带 `Cookie: SESSDATA=...` 看 `isLogin` —— **没有接进 App**，只作为排查用的旁证接口，本次未用它写任何逻辑。

## 三、二维码可扫性验证（不依赖 Android 运行时）

`/tmp/qrtest/QrTest.java`，JDK 21 + `zxing core 3.5.3` + `javac`（**没用 gradle**）：
- 复刻 `QrBitmap.encode` 完全相同的 hints 与 640×640，用真实 generate 接口拿到的 url（长度 131）出图写 PNG
- 用 zxing javase 回读：640 / 464 / 348 / 232 四档全部 `decode(...).equals(原 url) == true`
- JPEG 分支没测通：javax.imageio 把 `TYPE_INT_ARGB` 写 jpg 直接 `IIOException: Can't read input file!`（测试脚本自身限制；Android 系统截图是 PNG，不影响）

## 四、依赖与许可（需主代理登记 BORROWED.md）

- `com.google.zxing:core:3.5.3`，**Apache-2.0**（core 的 POM 不带 licenses，父 POM `zxing-parent:3.5.3` 里声明 "The Apache Software License, Version 2.0"）
- jar 体积约 607 KB（607,650 字节）；只引入 core，无 zxing-android-embedded，无新增权限

## 五、自检结果

- **R.string 引用**：全项目 1165 处引用，缺失 0
- **R.drawable 引用**：脚本报缺 2 处，均为 `android.R.drawable.stat_sys_download` / `stat_sys_upload`（系统内置资源，正则误报），与本次改动无关
- **四语言键集**：values 1143 / values-en 1138 / values-ja 1138 / values-zh-rTW 1138；差 5 键是 **既有差异**（`app_name`、`mode_video_title`、`mode_file_title`、`mode_live_title`、`mode_photo_title`，全部 `translatable="false"`），不在本次范围，未动
- **本次新增**：`strings_account_login.xml` 四语言各 15 键，键集完全一致；`account_qr_*` 15 键全部有引用，无死键
- **括号平衡**（剥注释与字符串后脚本扫）：QrBitmap.kt / BiliQrLogin.kt / BiliQrLoginDialog.kt / AccountScreen.kt 全部通过
- **签名核对**：`ExtractHttp.headers(referer, ua, cookie, extra)`、`getJson(url, headers)`、`client`、`parseObject` 均与实现处调用一致

## 六、没做的事 / 明确未实现

1. **没有编译过**。硬约束禁 gradle（7G 内存会 OOM），本机也没有 kotlinc / kotlin-compiler-embeddable（`~/.gradle/caches` 只有 compose 插件 jar）；`free -m` 时 available 仅 1.6G，也没敢硬试。Kotlin/Compose 语法只做了人工逐行复查，**编译器级别的错误（缺 import、类型不匹配、Compose 编译器限制）需主代理在能编译的环境确认**。
2. 没做「扫码」能力：不加相机权限、不接 zxing-android-embedded，用户走系统截图 + App 相册扫码（弹窗里已写明）。
3. 没接 `api.bilibili.com/x/web-interface/nav` 做登录态校验：现有 UI 只要 `state.sessdata` 非空就当已登录，加网络校验会改变既有行为，超出本次范围。
4. 没动 AppViewModel.kt / AppState.kt / SettingsStore，也没碰 ui/AppShell.kt、splash/**、photo/**、docs/（除本 handoff）、PRIVACY.md、BORROWED.md、AndroidManifest.xml。

## 七、需真机验证的点

1. **成功态**：真手机截图 → 哔哩哔哩 App「扫一扫 → 相册」→ 确认登录后，`poll` 应返回 `data.code=0`，此时 SESSDATA 从 `data.url` 或 `Set-Cookie` 取到（两条路径都要看日志确认哪条命中），落库后「已授权账号」显示已登录、主页视频/直播接口能正常拿数据。
2. SESSDATA 是否**被 URL 编码**（`%2C` 等）：代码里 `URLDecoder.decode` 解一次，若实测发现服务端给的就是裸值，多解一次也无害；但若出现 `,` 变空格之类的异常要回看这里。
3. 已扫码未确认（`data.code=86090`）文案切换是否及时（2 秒一轮）、有无闪烁。
4. 180 秒过期是否准时出现在倒计时归零时；过期点「刷新二维码」是否能拿到新码并重新计时。
5. 断网/超时分支：`Failed` 文案 + 「重试」按钮是否符合预期；飞行模式下点重试不崩。
6. 弹窗关闭（取消 / 点外部 / 返回键 / 切换页面）后是否**彻底停轮询**：可用抓包或日志确认关闭后没有新的 poll 请求。
7. 二维码在深色主题下的白底可读性（Image 外面套了白色背景 + 圆角裁剪），以及 232dp 在窄屏（如 360dp 宽）上是否被压缩变形（`ContentScale` 需确认保持方形）。
8. 相机截图流程：系统截图里二维码是否落进截图区域（全屏截图必然包含；部分机型长截图/裁剪除外）。

## 八、改动文件清单

```
新增  app/src/main/java/com/saki/videocut/live/login/QrBitmap.kt            51 行
新增  app/src/main/java/com/saki/videocut/live/login/BiliQrLogin.kt         189 行
新增  app/src/main/java/com/saki/videocut/live/login/BiliQrLoginDialog.kt   251 行
新增  app/src/main/res/values/strings_account_login.xml                     15 键
新增  app/src/main/res/values-en/strings_account_login.xml                  15 键
新增  app/src/main/res/values-ja/strings_account_login.xml                  15 键
新增  app/src/main/res/values-zh-rTW/strings_account_login.xml              15 键
修改  app/src/main/java/com/saki/videocut/ui/AccountScreen.kt         217 → 252 行
修改  app/build.gradle.kts                                             +1 行依赖
新增  docs/handoff/H-bili-qr-login.md                                  本文件
```
