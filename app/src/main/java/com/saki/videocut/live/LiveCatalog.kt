package com.saki.videocut.live

import com.google.gson.JsonObject
import com.saki.videocut.R
import com.saki.videocut.extract.ExtractHttp
import com.saki.videocut.live.source.LiveSource
import com.saki.videocut.live.source.LiveSourceRegistry
import kotlinx.coroutines.CancellationException

/**
 * 直播广场的一张卡片。
 *
 * 只放"展示 + 进房间"需要的最小字段：sourceUrl 一定是能让 [LiveRegistry.load] 认出来的房间页地址，
 * 这样点卡片走的是现有解析链路，不另开一套播放流程。
 */
data class LiveCard(
    val platform: String,
    val roomId: String,
    val title: String,
    val anchor: String,
    val sourceUrl: String,
    val coverUrl: String? = null,
    val avatarUrl: String? = null,
    val area: String? = null,
    val online: Long? = null
)

/*
 * 平台清单本身不在这里维护了：源清单（key / 显示名 / 封面 / 解析器 / 房间页模板）统一由
 * [LiveSourceRegistry] 提供，本文件只负责「按 key 调对应解析器」。
 */

/**
 * 三个平台的直播列表接口（公网只读，全部带参考页 Referer + 桌面 UA）。
 *
 * - 哔哩哔哩：主接口 second/getList 在这台机器上会被风控挡成 {"code":-352}，
 *   所以失败/空列表时回退到 room/get_user_recommend（同域、字段兼容、可分页）。
 * - 斗鱼：gapi/rkc/directory/0_0/N，url 里的 N 就是页码。
 * - 虎牙：cache.php m=LiveList，注意真实字段是 data.datas（不是 data.liveList），做双字段兼容。
 *
 * 所有解析都做了空值兜底：接口字段缺了最多是卡片少一张图，不允许抛数组越界之类的崩溃。
 */
object LiveCatalog {

    private const val BILI_PAGE_SIZE = 30
    private const val DOUYU_AVATAR_BASE = "https://apic.douyucdn.cn/upload/"

    /**
     * 广场可切换的直播源清单（顺序即菜单顺序）。
     *
     * 数据只在 [LiveSourceRegistry] 里维护，这里只做转发：以后加平台不用动本文件。
     */
    val platforms: List<LiveSource> get() = LiveSourceRegistry.all()

    /**
     * 房间号 → 房间页地址（解析链路认的就是这些地址）。
     *
     * 拼装模板来自 [LiveSourceRegistry]，未知 key 与旧行为一致按第一个内置源处理。
     */
    fun sourceUrl(platform: String, roomId: String): String = LiveSourceRegistry.roomUrl(platform, roomId)

    /** 拉取某平台第 page 页（从 1 开始）的直播卡片，失败抛 [LiveException] */
    suspend fun load(platform: String, page: Int): List<LiveCard> {
        val safePage = page.coerceAtLeast(1)
        // B 档平台没有站内列表接口：这里必须显式挡掉，否则会掉进下面的 loadBilibili 分支，
        // 把 B 站的热门房间当成本平台内容显示出来。
        val source = LiveSourceRegistry.require(platform)
        if (!source.playable) throw LiveException(R.string.live_error_unsupported)
        return when (platform) {
            LiveHttp.PLATFORM_DOUYU -> loadDouyu(safePage)
            LiveHttp.PLATFORM_HUYA -> loadHuya(safePage)
            else -> loadBilibili(safePage)
        }
    }

    /* ------------------------------------------------------------ 哔哩哔哩 */

    private suspend fun loadBilibili(page: Int): List<LiveCard> {
        val headers = ExtractHttp.headers(referer = LiveHttp.BILI_REFERER)
        val listUrl = "https://api.live.bilibili.com/xlive/web-interface/v1/second/getList" +
            "?platform=web&parent_area_id=0&area_id=0&sort_type=&page=" + page
        val primary = attempt { parseBiliList(LiveHttp.json(listUrl, headers)) }
        val primaryCards = primary.getOrNull().orEmpty()
        if (primaryCards.isNotEmpty()) return primaryCards

        // 主接口被风控（-352）或返回空：退到推荐位接口，字段是同一批（cover 换成 user_cover）
        val recommendUrl = "https://api.live.bilibili.com/room/v1/room/get_user_recommend" +
            "?page=" + page + "&page_size=" + BILI_PAGE_SIZE
        val fallback = attempt { parseBiliRecommend(LiveHttp.json(recommendUrl, headers)) }
        val fallbackCards = fallback.getOrNull().orEmpty()
        if (fallbackCards.isNotEmpty()) return fallbackCards
        throw (primary.exceptionOrNull() ?: fallback.exceptionOrNull()).asLiveException()
    }

    private fun parseBiliList(root: JsonObject): List<LiveCard> {
        val data = root.fieldObj("data") ?: return emptyList()
        val list = data.fieldArr("list") ?: data.fieldArr("room_list") ?: return emptyList()
        return buildList {
            for (i in 0 until list.size()) {
                val item = list.objAt(i) ?: continue
                biliCard(item)?.let { add(it) }
            }
        }.distinctBy { it.roomId }
    }

    private fun parseBiliRecommend(root: JsonObject): List<LiveCard> {
        val list = root.fieldArr("data") ?: return emptyList()
        return buildList {
            for (i in 0 until list.size()) {
                val item = list.objAt(i) ?: continue
                biliCard(item)?.let { add(it) }
            }
        }.distinctBy { it.roomId }
    }

    private fun biliCard(item: JsonObject): LiveCard? {
        val roomId = item.fieldInt("roomid", 0).takeIf { it > 0 }?.toString()
            ?: item.fieldStr("roomid").takeIf { it.isNotBlank() }
            ?: return null
        val anchor = item.fieldStr("uname")
        val title = item.fieldStr("title").ifBlank { anchor }
        val cover = item.fieldStr("cover").ifBlank { item.fieldStr("user_cover") }.ifBlank { null }
        val avatar = item.fieldStr("face").ifBlank { null }
        val area = item.fieldStr("area_name").ifBlank {
            item.fieldStr("area_v2_name").ifBlank { item.fieldStr("areaName") }
        }.ifBlank { null }
        return LiveCard(
            platform = LiveHttp.PLATFORM_BILIBILI,
            roomId = roomId,
            title = title,
            anchor = anchor,
            sourceUrl = sourceUrl(LiveHttp.PLATFORM_BILIBILI, roomId),
            coverUrl = cover,
            avatarUrl = avatar,
            area = area,
            online = item.fieldLong("online")
        )
    }

    /* -------------------------------------------------------------- 斗鱼 */

    private suspend fun loadDouyu(page: Int): List<LiveCard> {
        val headers = ExtractHttp.headers(referer = "https://www.douyu.com/directory/all")
        val url = "https://www.douyu.com/gapi/rkc/directory/0_0/" + page
        val root = attempt { LiveHttp.json(url, headers) }.getOrElse { throw it.asLiveException() }
        return parseDouyu(root)
    }

    private fun parseDouyu(root: JsonObject): List<LiveCard> {
        val data = root.fieldObj("data") ?: return emptyList()
        val list = data.fieldArr("rl") ?: return emptyList()
        return buildList {
            for (i in 0 until list.size()) {
                val item = list.objAt(i) ?: continue
                val roomId = item.fieldInt("rid", 0).takeIf { it > 0 }?.toString()
                    ?: item.fieldStr("rid").takeIf { it.isNotBlank() }
                    ?: continue
                val anchor = item.fieldStr("nn")
                val title = item.fieldStr("rn").ifBlank { anchor }
                val avatarPath = item.fieldStr("av")
                val cover = item.fieldStr("rs16").ifBlank { item.fieldStr("rs1") }.ifBlank { null }
                val area = item.fieldStr("c2name_display").ifBlank { item.fieldStr("c2name") }.ifBlank { null }
                add(
                    LiveCard(
                        platform = LiveHttp.PLATFORM_DOUYU,
                        roomId = roomId,
                        title = title,
                        anchor = anchor,
                        sourceUrl = sourceUrl(LiveHttp.PLATFORM_DOUYU, roomId),
                        coverUrl = cover,
                        avatarUrl = avatarPath.takeIf { it.isNotBlank() }
                            ?.let { DOUYU_AVATAR_BASE + it.removePrefix("/") + "_big.jpg" },
                        area = area,
                        online = item.fieldLong("ol")
                    )
                )
            }
        }.distinctBy { it.roomId }
    }

    /* -------------------------------------------------------------- 虎牙 */

    private suspend fun loadHuya(page: Int): List<LiveCard> {
        val headers = ExtractHttp.headers(referer = LiveHttp.HUYA_REFERER, ua = LiveHttp.HUYA_UA)
        val url = "https://www.huya.com/cache.php?m=LiveList&do=getLiveListByPage&tagAll=0&page=" + page
        val root = attempt { LiveHttp.json(url, headers) }.getOrElse { throw it.asLiveException() }
        return parseHuya(root)
    }

    private fun parseHuya(root: JsonObject): List<LiveCard> {
        val data = root.fieldObj("data") ?: return emptyList()
        val list = data.fieldArr("datas") ?: data.fieldArr("liveList") ?: return emptyList()
        return buildList {
            for (i in 0 until list.size()) {
                val item = list.objAt(i) ?: continue
                val roomId = item.fieldStr("profileRoom").takeIf { it.isNotBlank() }
                    ?: item.fieldInt("profileRoom", 0).takeIf { it > 0 }?.toString()
                    ?: continue
                val anchor = item.fieldStr("nick")
                val roomName = item.fieldStr("roomName")
                val title = roomName.ifBlank { anchor }
                val cover = item.fieldStr("screenshot").ifBlank { null }?.toSecureUrl()
                val online = item.fieldLong("totalCount") ?: item.fieldStr("totalCount").toLongOrNull()
                add(
                    LiveCard(
                        platform = LiveHttp.PLATFORM_HUYA,
                        roomId = roomId,
                        title = title,
                        anchor = anchor,
                        sourceUrl = sourceUrl(LiveHttp.PLATFORM_HUYA, roomId),
                        coverUrl = cover,
                        avatarUrl = item.fieldStr("avatar180").ifBlank { null },
                        area = item.fieldStr("gameFullName").ifBlank { null },
                        online = online
                    )
                )
            }
        }.distinctBy { it.roomId }
    }

    private fun String.toSecureUrl(): String =
        if (startsWith("http://")) "https://" + removePrefix("http://") else this

    /* ------------------------------------------------------------ 小工具 */

    private suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

    private fun Throwable?.asLiveException(): LiveException =
        this as? LiveException ?: LiveException(R.string.live_plaza_error_load, cause = this)
}
