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
                // 老记录没有 platform / url 字段，Gson 会留成 null，这里补齐
                val platform = runCatching { entry.platform }.getOrNull()?.takeIf { it.isNotBlank() } ?: "bili"
                val url = runCatching { entry.url }.getOrNull().orEmpty()
                entry.copy(platform = platform, url = url)
            }
            ?.sortedByDescending { it.timestamp } ?: emptyList()
    }.getOrDefault(emptyList())

    fun save(list: List<HistoryEntry>) {
        val trimmed = list.sortedByDescending { it.timestamp }.take(MAX)
        prefs.edit().putString(KEY, gson.toJson(trimmed)).apply()
    }

    companion object {
        private const val KEY = "entries"
        const val MAX = 200
    }
}
