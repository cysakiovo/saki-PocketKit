package com.saki.videocut.live

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/**
 * 直播模块自己的收藏 / 历史存储。
 *
 * 刻意不塞进 ui/HistoryScreen 那套「视频播放历史」：两者数据结构、清理语义、上报条目都不一样，
 * 混在一起会让视频历史页出现直播条目。这里用独立 SharedPreferences + Gson JSON。
 */
object LiveStore {

    private const val PREFS_NAME = "live_mode_store"
    private const val KEY_FAVORITE = "favorites_json"
    private const val KEY_HISTORY = "history_json"

    /** 历史条数上限，超出后从尾部丢弃最老的 */
    const val HISTORY_LIMIT = 200

    /**
     * 一条收藏 / 历史记录。
     * url 是原始直播间地址（去重键），quality 记录上次播放的清晰度，仅作展示。
     */
    data class LiveEntry(
        val url: String = "",
        val platform: String = "",
        val roomId: String = "",
        val title: String = "",
        val anchor: String = "",
        val coverUrl: String? = null,
        /** 主播头像；B 站等平台要单独查一次才有，拿不到就留空走占位底色 */
        val avatarUrl: String? = null,
        val quality: String? = null,
        val savedAt: Long = 0L
    )

    private val gson = Gson()
    private val listType = object : TypeToken<List<LiveEntry>>() {}.type
    private var prefs: SharedPreferences? = null

    /** 在 Composition 里用 remember { LiveStore.init(context.applicationContext) } 调一次即可 */
    @Synchronized
    fun init(context: Context) {
        if (prefs == null) {
            prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }
    }

    @Synchronized
    fun favorites(): List<LiveEntry> = read(KEY_FAVORITE).sortedByDescending { it.savedAt }

    @Synchronized
    fun isFavorite(url: String): Boolean = read(KEY_FAVORITE).any { it.url == url }

    /** @return true 表示这次是「加入收藏」，false 表示「取消收藏」 */
    @Synchronized
    fun toggleFavorite(entry: LiveEntry): Boolean {
        val list = read(KEY_FAVORITE).toMutableList()
        val existed = list.any { it.url == entry.url }
        if (existed) {
            list.removeAll { it.url == entry.url }
        } else {
            list.add(entry.copy(savedAt = System.currentTimeMillis()))
        }
        write(KEY_FAVORITE, list)
        return !existed
    }

    @Synchronized
    fun removeFavorite(url: String) {
        val list = read(KEY_FAVORITE).toMutableList()
        list.removeAll { it.url == url }
        write(KEY_FAVORITE, list)
    }

    /** 历史按时间倒序返回 */
    @Synchronized
    fun history(): List<LiveEntry> = read(KEY_HISTORY).sortedByDescending { it.savedAt }

    /** 写一条历史：同 URL 去重后插到最前，超过上限截断 */
    @Synchronized
    fun recordHistory(entry: LiveEntry) {
        val list = read(KEY_HISTORY).toMutableList()
        list.removeAll { it.url == entry.url }
        list.add(0, entry.copy(savedAt = System.currentTimeMillis()))
        val capped = if (list.size > HISTORY_LIMIT) list.subList(0, HISTORY_LIMIT).toList() else list
        write(KEY_HISTORY, capped)
    }

    @Synchronized
    fun removeHistory(url: String) {
        val list = read(KEY_HISTORY).toMutableList()
        list.removeAll { it.url == url }
        write(KEY_HISTORY, list)
    }

    @Synchronized
    fun clearHistory() = write(KEY_HISTORY, emptyList())

    /** 房间信息 → 存储条目，UI 层不用自己拼字段 */
    fun entryOf(
        room: LiveRoom,
        quality: String? = null,
        avatarUrl: String? = null
    ): LiveEntry = LiveEntry(
        url = room.sourceUrl,
        platform = room.platform,
        roomId = room.roomId,
        title = room.title,
        anchor = room.anchor,
        coverUrl = room.coverUrl,
        avatarUrl = avatarUrl,
        quality = quality
    )

    private fun read(key: String): List<LiveEntry> {
        val raw = prefs?.getString(key, null) ?: return emptyList()
        val parsed = runCatching { gson.fromJson<List<LiveEntry>>(raw, listType) }.getOrNull()
        return parsed?.filterNotNull() ?: emptyList()
    }

    private fun write(key: String, list: List<LiveEntry>) {
        runCatching { prefs?.edit()?.putString(key, gson.toJson(list))?.apply() }
    }
}
