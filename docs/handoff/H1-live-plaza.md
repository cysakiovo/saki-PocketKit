# H1 · 直播模式「发现」页 → 直播广场

- 分支：feat/v1.8.0，基线 HEAD=b4683fe
- 日期：2026-12-09（本文件在补「粘贴直链」次要入口后重写）
- 范围：只动 app/src/main/java/com/saki/videocut/live/** 与新建 4 份 strings_live_plaza.xml
- 未执行：gradle 构建（本机内存约束）、git add/commit/push

## 做了什么

1. **live/LiveCatalog.kt（230 行）** —— 广场数据层
   - :15 `LiveCard`（platform/roomId/title/anchor/sourceUrl/coverUrl/avatarUrl/area/online）
   - :28 `LivePlatform` 枚举（BILIBILI/DOUYU/HUYA，`fromKey`、复用既有 `live_platform_*` 文案）
   - :54 `sourceUrl`：bilibili → https://live.bilibili.com/{roomid}；douyu → https://www.douyu.com/{rid}；huya → https://www.huya.com/{profileRoom}
   - :61 `load(platform, page)`；:72 起 B 站（主接口 `xlive/web-interface/v1/second/getList` → 回退 `room/v1/room/get_user_recommend` → 回退 `index/getList` 的 `data.room_list`）；:136 斗鱼 `gapi/rkc/directory/0_0/{page}`；:177 虎牙 `cache.php?m=LiveList&do=getLiveListByPage`
   - 字段兜底：fieldStr/fieldInt/fieldLong 全部 runCatching（LiveHttp.kt:117-146），脏字段不抛；单条解析失败 `mapNotNull` 跳过
2. **live/LiveImageLoader.kt（128 行）** —— 远程图片（仓库没有 Coil，自建）
   - :32 `object LiveImageLoader`；:34/:35 内存 LruCache 20MB（按 `byteCount` 计价）、单图上限 8MB
   - :41 `load(url, targetPx, lowMemory, referer)`：键 = url|targetPx|色彩格式；未命中才 `fetch`；:84 `computeSampleSize` 按 targetPx 降采样；封面 RGB_565、头像 ARGB_8888
   - :101 `RemoteImage`：`produceState<ImageBitmap?>(null, url, targetPx)`，未就绪/失败画占位色
3. **live/LivePlazaScreen.kt（530 行）** —— 广场 UI
   - :66 `LivePlazaScreen(onPlay)`；:80 state（含 `pasteOpen`）；:82 `retry()`、:105 `loadMore()`、:130 `openSource(key, sourceUrl)`（卡片与直链共用：`LiveRegistry.load` → `onPlay(session, autoStartIndex())`，失败 Toast）、:153 `open(card) = openSource(...)`
   - :288 `SourceSelector`：卡片区右上角「当前直播源：哔哩哔哩 ⌄」+ DropdownMenu 三平台
   - :185-203 **次要入口「粘贴直链」**：卡片区上方右对齐的窄行 TextButton（不占主版面），点开 :205 `PasteLinkDialog`；直链同样走 `openSource`
   - :340 `LivePlazaCard`（16:9 封面 + 人气角标 + 26dp 圆形头像 + 主播名 + 标题）；:387 起 footer（自动续页/加载更多/没有更多/失败重试）；:441/:458/:469 三态；:524 `fetchPage`
4. **live/LivePlazaPasteDialog.kt（99 行，新增）** —— 通用 m3u8 / flv 直链弹窗
   - :35 `PasteLinkDialog(onDismiss, onStart)`；:42 `readClipboard()`（`ClipboardManager` + `coerceToText`，空则 Toast 提示）；:61 `AlertDialog`
   - :66 `OutlinedTextField`：label 复用 `R.string.live_input_hint`，placeholder 用新键 `live_plaza_paste_hint`；「读取剪贴板」用新键；开始按钮复用 `R.string.live_action_parse`（与旧发现页同一文案），开始前 trim + 非空才可点；取消用新键 `live_plaza_cancel`
5. **live/LiveModeHost.kt（423 行）** —— 接线
   - :100-107 发现页 `else -> LivePlazaScreen(onPlay = { session, index -> playing = session; playingIndex = index })`
   - 旧「粘贴链接解析」整段（原 LiveDiscoverTab / RoomCard / HotRoomRow / InfoLine / HOT_ROOMS）删除
   - 收藏页 / 历史页分支原样未动（仍走 `loadSessionOrError(entry.url)`，:150/:215）；:412 该 helper 保留（被上面两处复用，勿删）
6. **四份文案**：values / values-en / values-ja / values-zh-rTW 的 `strings_live_plaza.xml`，各 **20 个** `live_plaza_*` key，四份 key 集合完全一致；未改动任何既有 strings_*.xml。

点卡片链路：`LiveRegistry.load(card.sourceUrl)` → `onPlay(session, session.autoStartIndex())` → 既有 `LivePlayerScreen`，播放器零改动。
直链链路：弹窗 onStart → 同一个 `openSource(url, url)` → 同一套 `LiveRegistry.load`（GenericDirectResolver 处理 m3u8/flv）→ 同一播放器与同一超时/失败提示。

## 没做什么

- 未改 `live/player/LivePlayerScreen.kt`：全屏播放、退出后系统栏复位沿用原实现；逻辑上无回退，但需真机回归一次
- 未改 ui/AppShell.kt、photo/**、gradle 文件、AndroidManifest、PRIVACY.md、docs/BORROWED.md、既有 strings_*.xml
- 未做：登录态账号、付费画质、弹幕、搜索/分类筛选、图片磁盘缓存、平台选择的持久化（rememberSaveable，进程重启回默认 B 站）
- 未做：广场卡片的收藏按钮（收藏页行为不变，保持「点开后在播放页/既有入口收藏」的现状）

## 网络域名清单（供 PRIVACY.md / BORROWED.md 登记）

接口：
- `api.live.bilibili.com`（Referer: https://live.bilibili.com/）
- `www.douyu.com`（Referer: https://www.douyu.com/directory/all）
- `www.huya.com`（UA 用微信内置浏览器 UA = 既有 `LiveHttp.HUYA_UA`；Referer: https://www.huya.com/）

图片（OkHttp GET + UA=Chrome/126 Windows + `Accept: image/*`，不带平台 Cookie、不带 Referer；三家 CDN 实测直取 200）：
- B 站头像/封面：`i0.hdslb.com`、`i1.hdslb.com`、`i2.hdslb.com`（按 `hdslb.com` 记）
- 斗鱼头像：`apic.douyucdn.cn`，必须拼 `/upload/{av}_big.jpg`（裸 av / .jpg 均 404，`_big/_middle/_small` 可用）
- 斗鱼封面：`rpic.douyucdn.cn`（`rs16`，缺省 `rs1`）
- 虎牙头像：`huyaimg.msstatic.com`（`avatar180`）
- 虎牙封面：`live-cover.msstatic.com`（`screenshot`，接口给 http，代码 `toSecureUrl()` 转 https）

播放流域名沿用既有 resolver，本次未新增。

## 线程与并发现状

- **不在主线程解码**：`LiveImageLoader.load` 整体 `withContext(Dispatchers.IO)`（LiveImageLoader.kt:46），网络 + `BitmapFactory` + 缓存读写都在 IO；`RemoteImage` 只在主线程读 `produceState` 的值。
- **没有应用级并发上限**：无 Semaphore/队列，唯一闸门是共享 `ExtractHttp.client` 的 OkHttp 默认 Dispatcher（全局 64、单 host 5）。B 站图片分散在 i0/i1/i2 三个 host，理论上限约 15 路。
- **实际在飞 ≈ 同屏可见卡片**：两列网格首屏约 8~10 张封面 + 等量头像，LazyVerticalGrid 只组合可见项，通常 <10 路并发。
- **已知代价**：`withContext` 内是同步 `execute()`，取消不会中断已发出的请求——快速滚动时离屏卡片请求仍跑完并写进 LruCache（浪费少量流量，受上述闸门约束）；离屏后 `produceState` 停止，不写回 UI。
- **重复解码防护**：缓存键含 url + targetPx + 色彩格式，同图同档只解码一次。

## 需真机验证（本次均**未验证**，不要当成已验证）

1. 首次构建能否通过：本机无 kotlinc、无 Android SDK，未做任何真实编译
2. 三平台首屏、翻页、切换平台后的重新拉取
3. 图片实际显示、滚动流畅度、内存峰值（20MB 上限是设计值，未实测）
4. 点卡片 → 播放 → 全屏 → 退出，系统栏复位与改造前一致
5. 「粘贴直链」弹窗：读取剪贴板（Android 10+ 需窗口有焦点）、空剪贴板提示、开始后能播 m3u8/flv
6. 弱网/接口失败时「加载失败，重试」「打不开这个直播间」不崩
7. 收藏 / 历史点开仍能播（既有行为回归）

## 已知限制

- **B 站风控**：题面给的 `second/getList` 在本机出口 IP 实测恒返回 `{"code":-352}`（加 Referer/Origin/真 Cookie 均无效）。代码已两级回退；都失败则显示加载失败，不崩。换网络是否恢复未知。
- **虎牙字段**：实际响应是 `data.datas`（题面写 `data.liveList`），代码双兼容；`roomName` 可能空（用 `nick`）；`totalCount` 是字符串，页面级 `data.totalCount` 恒 0（人气只在元素里）。
- **斗鱼封面**：`rs16` 实测返回 JPEG（路径以 .avif 结尾）；若将来真返回 AVIF，minSdk 24 的 BitmapFactory 可能解不了 → 该卡封面留占位色，不影响使用。
- **自动续页**：footer 的 `LaunchedEffect(total) { onLoadMore() }` 依赖列表已撑满一屏；极矮屏/空列表不自动翻页，显示可点的「加载更多」。
- **平台选择**：rememberSaveable，配置变更不丢，进程重启回默认 B 站。
- **无磁盘缓存**：冷启动重新拉取列表与图片。

## 文案清单（20 key × 4 语言，key 四份一致）

| key | zh | en | ja | zh-rTW |
|---|---|---|---|---|
| live_plaza_title | 直播广场 | Live Plaza | ライブ広場 | 直播廣場 |
| live_plaza_subtitle | 挑一个直播间，点开直接看 | Pick a room and start watching right away | 見たい配信を選んで、そのまま再生 | 挑一個直播間，點開直接看 |
| live_plaza_source_label | 当前直播源：%1$s | Source: %1$s | 現在の配信元：%1$s | 目前直播源：%1$s |
| live_plaza_source_menu | 切换直播源 | Switch live source | 配信元を切り替え | 切換直播源 |
| live_plaza_loading | 正在加载直播… | Loading live rooms… | ライブを読み込み中… | 正在載入直播… |
| live_plaza_error_load | 加载失败，重试 | Failed to load. Tap to retry | 読み込みに失敗しました。再試行 | 載入失敗，重試 |
| live_plaza_retry | 重试 | Retry | 再試行 | 重試 |
| live_plaza_empty | 这个平台暂时没有可看的直播 | No live rooms on this platform right now | この配信元には今見られる配信がありません | 這個平台暫時沒有可看的直播 |
| live_plaza_more | 加载更多 | Load more | さらに読み込む | 載入更多 |
| live_plaza_no_more | 没有更多了 | No more rooms | これ以上ありません | 沒有更多了 |
| live_plaza_opening | 正在打开直播间… | Opening the room… | 配信を開いています… | 正在開啟直播間… |
| live_plaza_open_failed | 打不开这个直播间，换一个试试 | Cannot open this room, try another one | この配信を開けませんでした。別の部屋を試してください | 打不開這個直播間，換一個試試 |
| live_plaza_cover_desc | %1$s 的直播封面 | Live cover of %1$s | %1$s の配信カバー | %1$s 的直播封面 |
| live_plaza_unknown_anchor | 未知主播 | Unknown streamer | 不明な配信者 | 未知主播 |
| live_plaza_paste_link | 粘贴直链 | Paste link | リンクを貼り付け | 貼上直連 |
| live_plaza_paste_title | 粘贴直播直链 | Paste a live link | ライブの直リンクを貼り付け | 貼上直播直連 |
| live_plaza_paste_hint | m3u8 / flv 直链地址 | m3u8 or flv direct URL | m3u8 / flv の直リンク | m3u8 / flv 直連位址 |
| live_plaza_paste_clipboard | 读取剪贴板 | Read clipboard | クリップボードから読み取る | 讀取剪貼簿 |
| live_plaza_paste_clipboard_empty | 剪贴板里没有链接 | No link in the clipboard | クリップボードにリンクがありません | 剪貼簿裡沒有連結 |
| live_plaza_cancel | 取消 | Cancel | キャンセル | 取消 |

复用（未新建）：`live_platform_bilibili/douyu/huya`（源名称）、`live_input_hint`（直链输入框 label）、`live_action_parse`（「开始」按钮）。

## 静态校验（能确认的部分）

- 五个 kt 文件（Catalog/ImageLoader/PlazaScreen/PasteDialog/ModeHost）用词法扫描（剥离字符串与注释后）统计 `{}` `()` `[]`，差值全为 0
- `live/**` 全部 `R.string.*` 引用 vs `res/values*/strings*.xml` 定义交叉校验：missing = 0；`live_plaza_*` 20 个 key 全部有引用
- 四份 `strings_live_plaza.xml` 各 20 个 `<string>`，key 集合两两 diff 为空
- 删除符号残留检查：旧 `LiveDiscoverTab / RoomCard / HotRoomRow / HOT_ROOMS / InfoLine` 均 0 处
- 新增 import（`TextButton` 等）逐个确认有使用点
