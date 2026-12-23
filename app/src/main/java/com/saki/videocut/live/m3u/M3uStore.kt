package com.saki.videocut.live.m3u

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/**
 * M3U 订阅本地存储（独立 SharedPreferences + Gson JSON）。
 *
 * 和直播收藏/历史一样单独存，不污染 LiveStore；保存完整频道列表，启动时无需重新拉订阅源。
 */
object M3uStore {

    private const val PREFS_NAME = "live_m3u_store"
    private const val KEY_PLAYLISTS = "playlists_json"

    private val gson = Gson()
    private val listType = object : TypeToken<List<M3uPlaylist>>() {}.type
    private var prefs: SharedPreferences? = null

    @Synchronized
    fun init(context: Context) {
        if (prefs == null) {
            prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }
    }

    @Synchronized
    fun playlists(): List<M3uPlaylist> {
        val raw = prefs?.getString(KEY_PLAYLISTS, null) ?: return emptyList()
        return runCatching { gson.fromJson<List<M3uPlaylist>>(raw, listType) }.getOrNull().orEmpty()
    }

    @Synchronized
    fun save(playlist: M3uPlaylist) {
        val current = playlists().toMutableList()
        current.removeAll { it.id == playlist.id || (playlist.source.isNotBlank() && it.source == playlist.source) }
        current.add(0, playlist)
        write(current)
    }

    @Synchronized
    fun remove(id: String) {
        val current = playlists().toMutableList()
        if (current.removeAll { it.id == id }) write(current)
    }

    private fun write(list: List<M3uPlaylist>) {
        runCatching { prefs?.edit()?.putString(KEY_PLAYLISTS, gson.toJson(list))?.apply() }
    }
}
