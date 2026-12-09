# H-live-search — 直播发现页搜索框 + 分区/标签检索

- 分支：`feat/v1.8.0`（未做任何 git 操作，改动全部留在工作区）
- 范围：`live/search/**`（新建）、`live/LivePlazaScreen.kt`（修改）、`res/values{,-en,-ja,-zh-rTW}/strings_live_search.xml`（新建）
- 未运行 gradle / gradlew（内存 7G 会 OOM），全部为静态改动 + 命令行 curl 实测
- 未改：`LiveModeHost.kt`、`LiveCatalog.kt`、`LiveHttp.kt`、`AndroidManifest.xml`、`ui/**`、`docs/**`（除本文）、`PRIVACY.md`、`BORROWED.md`

## 1. 做了什么

### 1.1 新增 `app/src/main/java/com/saki/videocut/live/search/`

| 文件 | 职责 | 关键公开 API |
| --- | --- | --- |
| `LiveSearchModels.kt` | 数据模型 | `LiveAreaItem(id, name, group, parentId)`、`LiveAreaGroup(name, areas)`、`sealed interface LiveSearchTarget { Keyword(keyword) / Area(item) }`、`LiveSearchPage(cards, hasMore)` |
| `LiveSearchApi.kt` | 三平台检索/分区接口（约 509 行） | `supports(platform)`、`supportsAreas(platform)`、`suspend loadAreas(platform)`、`suspend search(platform, target, page)` |
| `LiveSearchState.kt` | 搜索状态机（防抖、取消、分页防重入） | `LiveSearchState(scope)`：query/area/cards/loading/loadingMore/failed/endReached/errorRes/areaGroups/areaDialogOpen、`syncPlatform`、`onQueryChange`、`submitNow`、`pickArea`、`clear`、`retry`、`retryMore`、`loadMore`、`suspend runFirstPage` |
| `LiveSearchBar.kt` | 搜索输入框（40dp 胶囊，非 OutlinedTextField） | `LiveSearchBar(state, enabled, modifier)` |
| `LiveAreaDialog.kt` | 分区选择弹窗（AlertDialog + FlowRow + AssistChip） | `LiveAreaDialog(state, platformName, onDismiss)` |
| `LiveSearchResults.kt` | 结果网格（复用 LivePlazaCard / PlazaFooter / PlazaLoading / PlazaEmpty / PlazaError） | `LiveSearchResults(state, onOpen, modifier)` |

交互要点：

- 输入框放在「粘贴直链」按钮左侧同一行，`Modifier.weight(1f)` 自适应宽度，右侧依次是「分区」按钮和原有「粘贴直链」按钮；纵屏下只变窄，不会塌成一条缝。
- 有 placeholder（`live_search_placeholder`）；有文字时右侧出现清除按钮（`live_search_clear`）；键盘 `ImeAction.Search` 回车立即检索（跳过防抖）。
- 防抖 320ms（`LiveSearchState.DEBOUNCE_MS`，要求 ≥300ms），每次按键取消上一个 `LaunchedEffect`，旧请求不回写状态（`generation` 计数）。
- 搜到的直播间点卡片直接走原有 `open(card) → LiveRegistry.load → onPlay` 播放链路，和推荐流一致。
- 「加载更多」三重防重入：`loading || loadingMore || failed || endReached` 直接 return，另有 `moreJob?.isActive` 兜底；结果按 `roomId + "@" + platform` 去重合并。
- 空结果 / 网络错误 / 超时各有文案：`live_search_empty` / `live_search_error_generic` / `live_search_error_busy`（平台限流）；失败后有「重试」按钮，不会卡死。
- B 档 31 个 `playable=false` 的源：`supports()` 返回 false，输入框禁用并把 placeholder 换成 `live_search_unsupported`，分区按钮禁用，一个请求都不发。

### 1.2 修改 `live/LivePlazaScreen.kt`

1. 新增 5 个 import（`LiveAreaDialog` / `LiveSearchApi` / `LiveSearchBar` / `LiveSearchResults` / `LiveSearchState`）。
2. 在 `platformHome` 之后创建状态并接线：
   - `val search = remember(scope) { LiveSearchState(scope) }`
   - `val searchTarget = search.target()`
   - `LaunchedEffect(platformKey) { search.syncPlatform(platformKey) }`（换平台清空结果）
   - `LaunchedEffect(platformKey, searchTarget, search.reloadToken) { ... search.runFirstPage(platformKey, searchTarget) }`；`searchTarget == null` 或平台不支持时 `search.clearResults()`。
3. 「粘贴直链」Row 改为：`LiveSearchBar(weight 1f)` + 「分区」TextButton（`search.openAreaDialog()`，playable 时主色） + 原粘贴直链按钮。
4. `if (pasteOpen)` 之前插入 `if (search.areaDialogOpen) { LiveAreaDialog(state = search, platformName = stringResource(platform.nameRes), onDismiss = { search.closeAreaDialog() }) }`。
5. 内容区 `when` 的最前面插入 `search.active -> LiveSearchResults(state = search, onOpen = { open(it) })`，其余分支顺序不变。
6. 可见性 `private → internal`：`LivePlazaCard`、`PlazaFooter`、`PlazaLoading`、`PlazaEmpty`、`PlazaError`（供 search 子包复用，逻辑零改动）。`fetchPage` 等其余私有函数未动。

### 1.3 新增四语言字符串

`app/src/main/res/values/strings_live_search.xml`、`values-en`、`values-ja`、`values-zh-rTW` 各 12 键，键集完全一致（md5 `1277e591bfa3912e5564e7a054edc1bd`）：

`live_search_placeholder`、`live_search_unsupported`、`live_search_clear`、`live_search_area`、`live_search_area_title`（带 %1$s）、`live_search_area_loading`、`live_search_area_error`、`live_search_area_empty`、`live_search_loading`、`live_search_empty`、`live_search_error_generic`、`live_search_error_busy`

复用已有键：`live_plaza_retry`（重试）、`live_plaza_cancel`（取消）。

## 2. 接口实测（本机 curl，2026-12-09，UA 见图注）

### 2.1 实测通过（有 200 + 返回样例）

| 端点 | 结果 | 关键字段 / 示例 |
| --- | --- | --- |
| `GET https://api.live.bilibili.com/room/v1/Area/getList?parent_id=0`（Referer `https://live.bilibili.com/`） | **200**，`code:0` | `data[12] 组`，每项 `{id,name,list}`；`data[0] = {id:2,name:"网游",list:[{id:"86",parent_id:"2",name:"英雄联盟"},…]}`，网游下 117 个二级分区 |
| `GET https://api.bilibili.com/x/web-interface/search/type?search_type=live_room&keyword=K&page=1`（**不带 Referer**，移动端 UA） | **200**，`code:0` | `data.pagesize=40, numPages=17, result[40]`；`result[0] = {roomid:6526173, uname:"流夜一动不动", title:"煮播玩的都是超标英雄…", cover:"//i0.hdslb.com/…jpg", online:39803, area:12, cate_name:"<em class=\"keyword\">王者</em>荣耀"}` |
| `GET https://www.douyu.com/gapi/rkc/directory/1_1/1`（Referer `https://www.douyu.com/directory/all`） | **200**，`code:0` | `data.pgcnt=19`（总页数）、`data.rl[120]`；item 含 `rid,rn,nn,av,cid1,cid2,c2name,c2name_display,ol,rs16,rs1` |
| `GET https://www.douyu.com/directory/all` | **200**（gzip，约 42KB HTML） | 内嵌 JSON `"leftNav":{"cateList":[{"cn1":"网游竞技","id":18,"list":[{"cid1":"1","cid2":1,"cn2":"英雄联盟",…}]},…]}` —— 斗鱼分区树唯一可用来源 |
| `GET https://www.huya.com/cache.php?m=LiveList&do=getLiveListByPage&tagAll=0&page=1&gameId=1` | **200**，`status:200` | `data.pageSize=120, totalPage=4（gameId=1 时）, datas[]` 含 `roomName,screenshot,totalCount,gameHostName`；不带 gameId 时 totalPage=73 全量 |
| `GET https://www.huya.com/`（抓分区 gid） | **200**（约 111KB） | 正则 `https://www.huya.com/g/(\d+)"[^>]*>([^<]{1,20})</a>` 抓到 16 个分区：LOL(1)、CS2(862)、无畏契约(5937)、三角洲行动(9449)、天天吃鸡(2793)、主机游戏(100032)、我的世界(1732)、失控进化-Rust(70953)、户外(2165)、星秀(1663)、体育(2356)、一起看(2135)、王者荣耀(2336)、和平精英(3203)、棋牌休闲(100301)、第五人格(3115) |
| `GET https://www.huya.com/search?keyword=<kw>` | **200**（约 92KB SSR HTML） | `class="game-live-item"` 12 块/页；每块内：房间 `href="https://www.huya.com/201905"`、标题 `class="title" title="完蛋！我被国服妹妹包围了！"`、主播 `class="nick" title="虎牙官方游戏派单一厅-玩味冠"`、封面 `<img src="https://anchorpost.msstatic.com/…"`、分区 `href="https://www.huya.com/g/4079" title="互动组队"`、人气 `class="js-num">17.7万` |

### 2.2 实测失败 / 不可用（原因如实记录）

| 端点 | 实际表现 | 处理方式 |
| --- | --- | --- |
| B站 `xlive/web-interface/v1/second/getList?platform=web&parent_area_id=2&area_id=86&page=1` | **200 但 `{"code":-352,"message":"-352"}`** —— 本机机房 IP 风控。换 app-interface 域、加 `buvid3` cookie、补 Origin 均无效 | 代码照实现（项目 `LiveCatalog` 现用同族接口，真机住宅 IP 大概率正常），`code != 0` 或异常时**自动退化**为「用该分区名走关键词搜索」，并给可重试文案 |
| B站 `api.bilibili.com/x/web-interface/search/type` **带 `Referer: https://search.bilibili.com/`** | **412** 风控 | 该端点一律不带 Referer，移动端 UA |
| B站 `xlive/web-interface/v2/index/getAreaList`、`v1/index/getAreaList`、`v1/search/getSearchList` | **404** `404 page not found` | 分区树改用 `room/v1/Area/getList`；关键词改用 `api.bilibili.com search/type` |
| 斗鱼 `japi/search/api/searchShow?kw=英雄联盟&page=1&pageSize=20` | **200 但 `{"data":{},"error":9,"msg":"搜索过于频繁，请稍后再试"}`** —— 本机 IP 被限流，带 cookie / 换 UA / 多次重试均失败，**成功返回体未验证** | 代码按 `searchShow` 实现（解析 `data.roomList`/`data.list`，字段空安全兜底），`error != 0` 抛 `live_search_error_busy`「平台限制了请求频率，请稍后再试」 |
| 斗鱼 `japi/weblist/api/getC2List?shortName=game&offset=0&limit=20` | **200 但 `{"error":0,"data":{"total":0,"list":[]}}`** 恒空 | 分区树改从 `/directory/all` HTML 里抠 `cateList` |
| 斗鱼 `gapi/rknc/directory/mixListV1/{cid1}_{cid2}/1` | 1_1 → 40 条混杂；1_270 → 0 条；3_2 → 0 条 | 放弃，统一用 `gapi/rkc/directory` + 客户端按 `cid2` 再筛 |
| 虎牙 `search.huya.com/api/search`、`fw.huya.com/search/livesearch`、`cache.php?m=Search&do=…` | 分别是 200 文本 "not supported function"、404、空串 / 返回首页 HTML | 放弃 JSON 搜索，改抓 `https://www.huya.com/search?keyword=` 的 SSR HTML |
| 虎牙 `cache.php&tagName=英雄联盟` / `&tagId=1` | 参数被忽略，返回仍是 totalPage=73 全量 | 分区一律用 `gameId=<数字>` |
| 虎牙搜索结果 `&page=2` | **返回与 page=1 相同的内容**（首房间都是 660000），分页参数无效 | `huyaKeyword` 的 `hasMore` 恒 `false`，只取第 1 页（12 个房间），页脚显示「没有更多了」 |

### 2.3 各平台实际策略（代码现状）

- **B站**：分区树 `room/v1/Area/getList`（12 顶层 + 每顶层二级分组，`LiveAreaGroup` 的 `group` 字段承载顶层名）；关键词 `api.bilibili.com search/type`；分区房间 `second/getList`，失败自动退化为按分区名关键词搜索。标签搜索在 B站等价于二级分区名（`cate_name` 也带分区名），搜索框输关键词即可命中。
- **斗鱼**：分区树从 `/directory/all` HTML 的 `cateList` 解析（`cn1` 组名 + `cid1/cid2/cn2`）；分区房间 `gapi/rkc/directory/{cid1}_{cid2}/{page}`，返回后按 `cid2` 客户端再筛一遍（筛空则退回未筛结果）；关键词 `japi/search/api/searchShow`。
- **虎牙**：分区 = 首页抓的 16 个 `gameId` 扁平列表；分区房间 `cache.php + gameId + page`；关键词抓 SSR HTML。

## 3. 没做什么 / 明确未实现

1. **B站分区房间端点未在本机验证成功**（-352 风控），只有退化路径（按分区名关键词搜索）是实测可用的。真机上能否直连 `second/getList` 未知。
2. **斗鱼关键词搜索的成功返回体未验证**（本机 error 9 限流）。解析分支按常见字段 `data.roomList[].{rid,rn,nn,av,rs16,ol,cid2name}` 与 `data.list[]` 双路兜底，但**字段名没有实测确认**，真机上若解析不到会比对一次真实 JSON 再补。
3. **虎牙搜索只有第 1 页**（SSR 页不认 page 参数），最多 12 个结果；没有「加载更多」。
4. **没有做搜索历史 / 热搜词 / 联想补全**（需求未要求）。
5. **没有给推荐流加搜索**：搜索框只作用于搜索结果，清空输入即回到原推荐流，两套状态互不污染。
6. **没有改 `LiveCatalog.load`**，推荐流逻辑零改动。
7. 没有新增任何 `R.drawable` 依赖（只用 `material-icons-extended` 里已存在的 `Icons.Outlined.Search` / `Icons.Rounded.Close`）。

## 4. 需真机验证的点

1. **B站分区浏览**：真机点「分区」→ 选「网游 / 英雄联盟」，看是否正常出房间（本机被 -352 拦，只能看到退化后的关键词搜索结果）。
2. **斗鱼关键词搜索**：真机输「英雄联盟」回车，看是否还能触发 error 9；若成功，核对卡片标题/主播/人气/封面是否正常（`hot` 字段是中文「12.3万」这样的串，已用 `parseCnNumber` 处理）。
3. **虎牙关键词搜索**：真机搜中文词，确认 12 条结果能解析出标题/主播/封面/人气（HTML 结构可能随站点改版变化）。
4. **键盘行为**：软键盘弹出时搜索框是否被顶起、回车是否触发检索并收起键盘、清除按钮点击区域是否够大（`IconButton` 视觉 26dp，实际触控区被 Compose 撑到 48dp，可能与 40dp 行高轻微错位）。
5. **深色模式**：搜索框底色用 `surfaceVariant.copy(alpha=0.55f)`，需确认在深色主题下对比度可读。
6. **横屏 / 小屏**：`modifier.weight(1f)` 在极窄宽度（如 320dp）下 placeholder 是否被省略号截断得可接受。
7. **分页**：斗鱼搜到结果后下拉「加载更多」，确认不重复、不卡在 loading。
8. **切换平台**：在 B站搜出结果后切到斗鱼，确认结果被清空且不残留旧卡片。

## 5. 静态自检记录

- 括号平衡：6 个新文件 + `LivePlazaScreen.kt` 逐行朴素深度扫描，最终深度均为 0、全程无负深度。（`LiveSearchApi.kt` 字符计数 `[`=26 / `]`=25 的差额由 3 处字符字面量 `'['`×2、`']'`×1 解释。）
- `R.string` 引用：新代码 + `LivePlazaScreen.kt` 共用到 38 个 key，`values/strings*.xml` 中全部存在，无缺失。
- `R.drawable`：这些文件未使用，缺失 0。
- 四语言键集：新增 12 键在 values / values-en / values-ja / values-zh-rTW 完全一致，且均被代码引用（无声明未用）。
- 禁用模式：无 `!!`、无字符串模板插值残留、无 TODO。
- 已知仓库既有异常（**非本次引入**）：`values/` 比 `values-en/ja/zh-rTW` 多 5 个键 `app_name, mode_file_title, mode_live_title, mode_photo_title, mode_video_title`，与直播搜索无关，未处理。

## 6. 回滚方式

删除 `live/search/` 目录、4 个 `strings_live_search.xml`、本文；`LivePlazaScreen.kt` 里还原 5 处接线（import、状态块、Row、areaDialog、when 首分支）与 5 处 `internal → private`。
