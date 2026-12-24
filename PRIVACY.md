# saki-PocketKit 隐私政策

生效日期：2026-12-06（首次发布）／本次修订：2026-12-24
适用版本：saki-PocketKit 2.4.0 及之后（1.7.0 及更早版本名为 VideoCut，为同一应用）

## 1. 我们是谁

saki-PocketKit（原名 VideoCut）是个人开发者维护的非盈利、源码公开项目，源码在
https://github.com/cysakiovo/saki-PocketKit 。本政策说明这个应用会碰你的哪些数据、怎么碰。

## 2. 我们不收集什么

- 不收集任何个人信息，没有账号体系，不需要注册登录。
- 不收集设备信息、位置、通讯录、相册内容。
- 不做统计、不做埋点、不做广告追踪，没有集成任何第三方统计、崩溃上报或广告 SDK。
- 不上传你的任何数据到我们自己的服务器——事实上我们没有接收用户数据的服务器。

## 3. 只存在你本机上的数据

以下内容全部只保存在你手机的应用私有存储或应用专属目录里，不会上传：

- 你在「我的」页填写的 SESSDATA（B 站登录凭据）、各直播平台的登录 Cookie，以及 YouTube（Google）与 Twitch 的 OAuth 凭据（access token、refresh token、过期时间、scope、账号显示名）。它们分别使用 Android 密钥库（AndroidKeyStore）的 AES/GCM 加密后保存在应用私有存储里，密钥不出本机；应用已关闭系统备份（allowBackup=false），这些凭据不参与任何备份与迁移。
- 解析历史（视频与图文条目）、下载任务、个性化外观设置、字幕与导出记录。图文历史只保存标题、作者、封面首图与链接，不保存全文或图片副本。
- 你下载、剪辑、导出的视频、音频、图片文件。
- 图片模式里的全部编辑都在本机内存与临时目录里完成，编辑结果只在你点保存时写回相册，不经过任何服务器。

## 4. 会发生哪些网络请求

- 视频模式：按你粘贴的链接，向对应平台的官方公开接口发起请求；请求中可能带上你填写的 SESSDATA（仅发往 bilibili.com 官方接口，用于获取更高清晰度）。
- 账号与登录：设置里的「账号」只在本机保存你登录后产生的凭据，不会把密码、短信验证码或完整 Cookie 上传到任何第三方。
  - B 站扫码登录向 passport.bilibili.com 申请二维码并轮询结果；也可手动填写 SESSDATA。
  - B 站、斗鱼、虎牙、抖音、快手、YY 的官方网页登录会在应用内 WebView 打开平台自己的登录页。扫码、验证码与账号密码都由平台官方页面处理，本应用不注入脚本、不读取页面内容，也不保存密码或验证码；登录完成后只读取本平台域名下、白名单内的登录 Cookie（B 站只取 SESSDATA）并加密保存到本机。网页在 WebView 中不可用时可改用粘贴 Cookie。
  - YouTube 使用 Google OAuth 2.0 设备授权流程；Twitch 使用 Twitch OAuth 2.0 设备授权流程。授权在系统浏览器完成，本应用不把登录页嵌入 WebView，也不接触密码。应用会向 Google（oauth2.googleapis.com、www.googleapis.com）请求只读的 YouTube 订阅与频道信息，向 Twitch（id.twitch.tv、api.twitch.tv）请求账号与关注频道信息；拿到的 access/refresh token 与本机保存的账号显示名仅用于在本机显示订阅/关注直播和刷新授权，不上传到开发者服务器。移除登录时会尝试调用平台撤销接口，成功与否都会清除本机凭据。
  - 使用 Google OAuth 获得的 YouTube 数据仅用于在本机显示账号名、订阅频道与订阅直播。不会出售这些数据，不用于广告或个性化广告，不用于训练 AI 模型，不用于信用、贷款或就业等决策，也不会向开发者服务器或无关第三方披露；仅在实现上述功能所需时由你的设备直接与 Google 通信，或按法律要求处理。
- 文件模式：只向你粘贴的那条直链所在的域名发起请求（含断点续传的范围请求），域名由你自己决定，应用不内置任何网盘或解析服务的域名。
- 直播模式分两档。**可直接播放**（bilibili / 斗鱼 / 虎牙）：发现页（直播广场）向 bilibili.com（api.live.bilibili.com）、douyu.com（www.douyu.com）、huya.com（www.huya.com）的公开直播列表接口拉取当前在播房间；取流与房间信息涉及 bilibili.com（api.live.bilibili.com、live.bilibili.com）、douyu.com（www.douyu.com、apic.douyucdn.cn、hls3a.douyucdn.cn）、huya.com（www.huya.com、mp.huya.com）。
- **仅列表**（其余平台）：只请求该平台自己的公开列表页或公开接口，拿到房间标题与封面后交给你点开；点开时由你自己的浏览器访问该平台网站，应用不取流、不注入脚本、不携带任何凭证。当前登记的平台域名包括 17.live、bigo.tv、chzzk.naver.com、cc.163.com、fanxing.kugou.com、fm.missevan.com、kick.com、live.acfun.cn、live.baidu.com、live.douyin.com、live.fc2.com、live.jd.com、live.kuaishou.com、live.nicovideo.jp、look.163.com、picarto.tv、play.sooplive.co.kr、search.bilibili.com、steamcommunity.com、twitcasting.tv、v.6.cn、weibo.com、www.inke.cn、www.kilakila.com、www.liveme.com、www.pandalive.co.kr、www.showroom-live.com、www.tiktok.com、www.twitch.tv、www.xiaohongshu.com、www.youtube.com、www.yy.com。**切换到这一档时应用不会发出任何列表请求**，除非你点「在浏览器打开」。
- 直播广场里的房间封面与主播头像由平台列表接口返回地址后直接下载，实际图片域名由平台决定（常见为平台自有 CDN）。你粘贴的通用 m3u8 / flv 链接只向它自身的域名发请求。应用不向我们自己的服务器上报链接，不记录、不统计你看了什么。
- 检查更新：向更新服务器读取 version.json 与安装包，只下载不上传；更新源可选国内镜像、GitHub 直连或阿里云 OSS。2.1.3 起，version.json 带离线私钥签名，应用内置公钥验签，且只信任已签名 payload 中的版本、文件名与 SHA-256；镜像或更新源被替换时，缺签、签名不符或 payload 被改都会被拒绝。下载后仍核对 APK 的 SHA-256 与大小，并在安装前校验签名证书与 Android 9+ 的 v3 密钥轮换（Android 7/8 更换证书时需卸载重装）。2.1.2 及更早版本没有清单签名，不应作为可信更新身份。
- 图片模式不发任何网络请求（除非你主动检查更新）。
- 图文提取：只根据你粘贴的链接访问对应平台的公开页面 / 接口与图片 CDN（例如小红书、微博、抖音、快手、B 站、知乎，或通用文章页），不使用 Cookie / OAuth / 登录态，不经过开发者服务器；图片只在你点「保存」时下载并写入系统相册，复制文案只写入系统剪贴板。
- 解析境外平台需要你自己准备网络环境，应用本身不提供代理。

## 5. 权限说明

- 网络：解析、图文图片加载 / 保存、下载、直播取流与更新。
- 读写媒体文件：下载、导出、保存到相册，以及图片模式读取你选中的图片并保存编辑结果。
- 前台服务：补帧、画质增强与批量导出处理期间保持任务运行。
- 通知：可选，用于显示处理进度。

## 6. 第三方开源组件

应用在本地运行以下开源库，它们不向任何服务器上报数据：
AndroidX Media3、OkHttp、Gson、kotlinx.coroutines、Jetpack Compose、androidx.exifinterface、ncnn、rife-ncnn-vulkan、Real-ESRGAN 等。
许可证全文见仓库 THIRD_PARTY_LICENSES.md，图片模块的来源与改动说明见 docs/BORROWED.md。

## 7. 数据删除

卸载应用或清除应用数据，本机保存的全部内容即彻底删除。应用不提供云端备份，也不保留任何副本。SESSDATA、Cookie、OAuth token 以加密形式存储，不参与系统备份与设备迁移；卸载或清除数据后，加密所用的密钥随应用一并销毁，已保存的凭据无法再被还原。要撤销已授给本应用的 Google/Twitch 授权，可在应用内移除登录（会尽力调用撤销接口），或到 Google 账号的第三方应用访问权限 / Twitch 已授权的应用页面手动撤销。

## 8. 使用提醒

解析依赖各平台公开接口，可能因平台改版、风控或网络原因失败；涉及版权、敏感或受保护内容请勿提取。
本应用及源码以 GNU General Public License v3.0（GPL-3.0）发布：可自由使用、修改与分发，也可用于商业用途；分发修改后的版本须以同样条款开放源代码，且不含任何担保。镜像站、修改版与二次打包版本由分发者自行负责，与本项目无关。

## 9. 政策变更

本政策随版本更新，重大变更会在更新说明里提示；历史版本可在仓库提交记录里查看。

## 10. 联系方式

QQ 群 1139161107（进群验证请完整填写应用名称：saki-PocketKit，注意区分大小写）。
也可以在仓库提 Issue：https://github.com/cysakiovo/saki-PocketKit/issues
