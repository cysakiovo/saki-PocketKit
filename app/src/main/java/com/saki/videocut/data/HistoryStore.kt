package com.saki.videocut.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.saki.videocut.HistoryEntry

/** 解析历史：SharedPreferences 里存一份 JSON 数组，按时间倒序，最多保留 MAX 条。 */
class HistoryStore(context: Context) {

    private val prefs = context.getSharedPreferences("bilicut_history", Context.MODE_PRIVATE)
    private val gson = Gson()
    private val listType = object : TypeToken<List<HistoryEntry>>() {}.type

    fun load(): List<HistoryEntry> = runCatching {
        val raw = prefs.getString(KEY, "[]") ?: "[]"
        gson.fromJson<List<HistoryEntry>>(raw, listType)
            ?.map { entry ->
                // 老记录没有 platform / url / sizeBytes 字段，Gson 会留成 null / 0，这里补齐
                val platform = runCatching { entry.platform }.getOrNull()?.takeIf { it.isNotBlank() } ?: "bili"
                val url = runCatching { entry.url }.getOrNull().orEmpty()
                entry.copy(platform = platform, url = url, sizeBytes = entry.sizeBytes.coerceAtLeast(0L))
            }
            ?.sortedByDescending { it.timestamp } ?: emptyList()
    }.getOrDefault(emptyList())

    fun save(list: List<HistoryEntry>) {
        val trimmed = list.sortedByDescending { it.timestamp }.take(MAX)
        prefs.edit().putString(KEY, gson.toJson(trimmed)).apply()
    }

    /** 上次选的排序方式；没存过 / 值不认识时返回 null（调用方用默认的时间降序） */
    fun loadSort(): HistoryQuery? {
        val raw = prefs.getString(KEY_SORT_KEY, null) ?: return null
        val sortKey = HistorySortKey.entries.firstOrNull { it.name == raw } ?: return null
        val ascending = runCatching { prefs.getBoolean(KEY_SORT_ASC, false) }.getOrDefault(false)
        return HistoryQuery(sortKey = sortKey, ascending = ascending)
    }

    fun saveSort(key: HistorySortKey, ascending: Boolean) {
        prefs.edit().putString(KEY_SORT_KEY, key.name).putBoolean(KEY_SORT_ASC, ascending).apply()
    }

    companion object {
        private const val KEY = "entries"
        private const val KEY_SORT_KEY = "sortKey"
        private const val KEY_SORT_ASC = "sortAsc"
        const val MAX = 200
    }
}
