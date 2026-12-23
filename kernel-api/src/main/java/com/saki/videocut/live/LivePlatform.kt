package com.saki.videocut.live

/**
 * 平台无关的直播解析契约。
 *
 * 每个平台一个实现类，注册在 `DownloadKernelImpl.livePlatforms`；App 的直播界面只通过
 * `LiveRegistry` 调这里的方法，不再按平台写 when 分支。
 * 实现里禁止引用 Android 资源，失败统一抛带 [LiveErrorCode] 的 [LiveException]。
 */
interface LivePlatform {
    /** 与 `LiveHttp.PLATFORM_*` / 持久化 key 一致；已有平台不许改 key。 */
    val key: String

    /** 该平台实际具备的能力；UI 按它决定是否显示列表 / 分区 / 搜索入口。 */
    val capabilities: Set<LiveCapability>

    /** 只看域名 / 后缀，不发网络请求。 */
    fun matches(url: String): Boolean

    suspend fun recommend(page: Int, auth: LiveAuth = LiveAuth.NONE): LivePage = LivePage(emptyList(), false)

    suspend fun areas(auth: LiveAuth = LiveAuth.NONE): List<LiveAreaGroup> = emptyList()

    suspend fun search(keyword: String, page: Int, auth: LiveAuth = LiveAuth.NONE): LivePage =
        LivePage(emptyList(), false)

    /** 分区内房间列表（保留现有分区检索能力；关键词检索走 [search]）。 */
    suspend fun areaRooms(area: LiveAreaItem, page: Int, auth: LiveAuth = LiveAuth.NONE): LivePage =
        LivePage(emptyList(), false)

    suspend fun room(url: String, auth: LiveAuth = LiveAuth.NONE): LiveRoom

    suspend fun qualities(room: LiveRoom, auth: LiveAuth = LiveAuth.NONE): List<LiveQuality> = emptyList()

    /**
     * 取某个清晰度的线路；[LiveQuality.ALL] 表示一次取回全部清晰度 / 线路。
     * 阶段 0 的 UI 仍使用扁平线路列表，因此三个已有平台都支持 ALL。
     */
    suspend fun streams(room: LiveRoom, quality: LiveQuality, auth: LiveAuth = LiveAuth.NONE): List<LiveStream>

    /**
     * 便利入口：房间 + 全部线路。平台若想在一次网络请求里同时拿到房间与线路，
     * 可以覆盖本方法；否则默认实现会调用 [room] 与 [streams]。
     */
    suspend fun loadSession(url: String, auth: LiveAuth = LiveAuth.NONE): LiveSession {
        val liveRoom = room(url, auth)
        val list = streams(liveRoom, LiveQuality.ALL, auth)
        return LiveSession(liveRoom, list, if (list.isEmpty()) LiveErrorCode.EMPTY else null)
    }
}
