# saki-PocketKit 2.2.0（正式签名版）

版本 2.2.0 / versionCode 10。本版与 2.1.3 的功能修复相同，变化是发布签名身份：

- 对外 APK 改由新的 release 密钥签名（RSA 4096，证书 SHA-256 `2d8cb50f72baf4e4de0092c79f9132c4a430a2b19ec664272cd57d99c303e137`），不再由公开 debug 密钥单独签发；
- 使用 APK Signature Scheme v3 的密钥轮换链（旧 debug 证书 → 新 release 证书），供 Android 9+ 覆盖升级；
- 更新清单继续由离线清单私钥签名，客户端验签后只信任已签名 payload，并在安装前校验 APK 的 SHA-256、大小与签名证书。

## 升级说明（请先读）

- **只从本 Release / 官方 Releases 下载**，并核对本页公布的 `saki-PocketKit-2.2.0.apk` 的 SHA-256 与大小。
- 已在 2.1.3 的用户：Android 9 及以上可直接应用内升级到 2.2.0；系统安装器会验证 v3 轮换链。
- **Android 7/8**：系统不支持 APK v3 密钥轮换。为了这些系统仍能安装和运行，2.2.0 的同一 APK 同时带有旧证书签名的 v2 部分；因此 7/8 上系统验证到的仍是旧证书身份，卸载重装同一 APK 也不会把系统身份改为新证书。2.1.3 起的签名清单校验在各版本上都有效；要获得新证书身份需要 Android 9+。
- 仍在 2.1.2 或更早版本：旧版自身不验签更新清单，请先从本仓库 Releases 页手动安装 **2.1.3**（`saki-PocketKit-2.1.3-debug.apk`，仍是过渡签名），再在本机升级到 2.2.0。2.1.2 及更早版本的旧签名密钥已公开，不应继续使用。
- 首次安装 2.2.0：Android 7.0+、arm64-v8a；需允许安装未知来源应用。

## 与 2.1.3 相同的修复（摘要）

完整列表见 [CHANGELOG.md](../CHANGELOG.md) 的 2.1.3 条目与本仓库 2.1.3 Release 说明，主要包括：

- 更新清单离线签名与客户端验签；APK SHA-256/大小/证书校验；更新下载按签名 `assetName` 按源拼地址，OSS 使用 `.zip` 对象；
- 下载队列移除 worker+Semaphore，改用显式调度器：多次暂停不杀 worker、并发 1–5 正常、排队暂停不执行；
- 保存两段式（可取消 staging + 不可中断原子提交），提交期间取消会撤回成品，不留半截文件/重复文件；清理孤儿临时文件；
- HTTP 与 B 站下载器严格续传（If-Range、Content-Range 偏移/总长/校验器）；视频直链/DASH/FLV 先临时文件再提交；
- 批量下载固定开始时的视频/分P/清晰度；新任务与进行中下载冲突时先确认；封面下载移出主线程；
- HLS AES-128 改 PKCS#7；支持独立音轨并合并；转封装/合并失败明确报错；分片级续传；
- 播放器音频焦点、耳机拔出暂停、前后台生命周期暂停/恢复（点播/直播/编辑器）；
- 增强按长边/短边判断 4K 上限，竖屏 1080×1920 的 1.5x/2x 输出放行；
- 明文白名单生成器支持子域并覆盖直播域名；WebView 收紧混合内容与第三方 Cookie；
- README 精简与数据修正、支持矩阵/FAQ/签名与发布文档；CI 只读权限、Actions artifacts、修复重试结果；单测 600+ 与真机仪器测试。

## 验证

- CI：`testDebugUnitTest`、`lintDebug`、`assembleDebug`、`assembleDebugAndroidTest`、`assembleRelease`、R8 缺类/mapping/kernel ABI 检查全部通过。
- 真机（OPPO K12 / Android 16）：2.2.0 release APK 直接覆盖安装 2.1.3 成功（系统接受 v3 密钥轮换）；`run-as com.saki.pocketkit` 在 release 包失败；2.1.3 应用内 → 2.2.0 的端到端 OTA 未在本次完成（测试中卸载重装 2.1.3 时 OPPO 新装需锁屏密码，用户未在机旁）。2.1.3 的下载/验签/安装 Intent 链路与 2.2.0 的系统轮换安装分别验证。
- Android 7/8 无真机；其 v2 旧证书兼容行为用 `apksigner verify --max-sdk-version 27` 核对，不声称在 7/8 上完成新证书身份切换。
- 境外平台与真实 CDN 的独立音轨/加密分片仍受网络与平台变化影响，详见 [支持矩阵](support-matrix.md)。

## 已知限制

- 2.2.0 不改变 n 参数/PO token、YouTube 等境外平台实验状态与其它已列出的平台限制。
- 更新仍以 GitHub Releases 为主、国内镜像默认首选、OSS 兜底；备份/镜像不可用的表现取决于网络。
- 签名密钥丢失将无法再发布可覆盖升级的版本，请离线备份两套密钥。
