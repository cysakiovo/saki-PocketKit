# H-live-card 直播收藏/历史卡片重做（2026-12-10）

## 做了什么
- 新增 `app/src/main/java/com/saki/videocut/live/LivePlatformPalette.kt`：35 个直播源平台色（键与 `LiveHttp.PLATFORM_*` 一一对应），未知平台用 8 色兜底按 hash 取模，保证同平台每次同色。卡片底 `CARD_ALPHA = 0.18f`（半透明浅色，不挡自定义背景），平台角标 `BADGE_ALPHA = 0.92f`，角标文字按 `luminance() > 0.55` 切深/浅色，浅色平台（虎牙、SHOWROOM）上不至于看不清。
- 新增 `app/src/main/java/com/saki/videocut/live/LiveEntryCard.kt`：左 112x63 封面（`RemoteImage`，带该平台 Referer）+ 左下角平台角标；右侧标题两行 + 18dp 圆形主播头像 + 主播名 + 保存时间；最右删除按钮（busy 时换转圈）。
- `LiveStore.LiveEntry` 新增 `avatarUrl` 字段，`entryOf()` 增加第三个参数；`LiveInfoPanel` 收藏与历史两处把 `info.avatarUrl` 写进去。
- `LiveModeHost` 收藏页与历史页两处 `EntryRow` 换成 `LiveEntryCard`，并删除旧 `EntryRow`（2655 字符）。

## 没做什么
- 封面/头像缓存策略没动，仍走 `LiveImageLoader`（内存 LRU）。旧收藏记录 `avatarUrl` 为 null，卡片会显示灰底占位圆，重新收藏即可补上。
- 没有做卡片入场动画、没有做长按菜单（删除仍走右侧按钮）。

## 需真机验证
- 35 个平台色的实际观感（尤其 B 档平台），浅色平台上角标文字对比度。
- 封面加载失败时卡片高度是否稳定、头像为空时的占位圆大小。
- 未做编译验证（本机不跑 gradle），以 CI 结果为准。

## 与别人文件的关系
- 只碰 live 目录内文件，无跨主人改动。