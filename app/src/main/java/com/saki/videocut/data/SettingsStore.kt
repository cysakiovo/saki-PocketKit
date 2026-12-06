package com.saki.videocut.data

import android.content.Context
import com.google.gson.Gson
import com.saki.videocut.Appearance
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 外观、登录凭证与弹窗状态。
 *
 * 写入策略（都是为了「更新后个性化不丢」）：
 *  - 同时写两份：旧文件 bilicut_settings（老版本就在用，升级过来能直接读到）与新文件 saki_videocut_settings；
 *  - 读取时新文件优先，旧文件兜底；
 *  - 首次运行时扫描 shared_prefs 目录，把其它历史文件里键名为 appearance 的值（按文件修改时间取最新）迁过来；
 *  - 全部用 commit() 同步落盘，避免进程在写盘前被杀。
 * 所有内容只保存在本机，不上传。
 */
class SettingsStore(context: Context) {

    private val appContext = context.applicationContext
    private val legacy = appContext.getSharedPreferences(LEGACY_NAME, Context.MODE_PRIVATE)
    private val prefs = appContext.getSharedPreferences(PRIMARY_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()

    init {
        rescueFromOtherPrefs()
    }

    var sessdata: String
        get() = prefs.getString(KEY_SESSDATA, null) ?: legacy.getString(KEY_SESSDATA, "") ?: ""
        set(value) {
            val v = value.trim()
            prefs.edit().putString(KEY_SESSDATA, v).commit()
            legacy.edit().putString(KEY_SESSDATA, v).commit()
        }

    var appearance: Appearance
        get() = readAppearance() ?: Appearance()
        set(value) {
            val json = gson.toJson(value)
            val now = System.currentTimeMillis()
            prefs.edit().putString(KEY_APPEARANCE, json).putLong(KEY_APPEARANCE_AT, now).commit()
            legacy.edit().putString(KEY_APPEARANCE, json).putLong(KEY_APPEARANCE_AT, now).commit()
        }

    /** 安全声明是否已读过（只弹一次） */
    var securityAccepted: Boolean
        get() = prefs.getBoolean(KEY_SECURITY, false) || legacy.getBoolean(KEY_SECURITY, false)
        set(value) {
            prefs.edit().putBoolean(KEY_SECURITY, value).commit()
            legacy.edit().putBoolean(KEY_SECURITY, value).commit()
        }

    /** 公告「今日不再提示」记录的日期（yyyy-MM-dd）；空串表示没勾过 */
    var noticeMutedDate: String
        get() = prefs.getString(KEY_NOTICE_MUTED, null) ?: legacy.getString(KEY_NOTICE_MUTED, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_NOTICE_MUTED, value).commit()
            legacy.edit().putString(KEY_NOTICE_MUTED, value).commit()
        }

    fun shouldShowNoticeToday(): Boolean = noticeMutedDate != todayString()

    fun todayString(): String = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())

    private fun readAppearance(): Appearance? {
        val candidates = listOf(
            prefs.getString(KEY_APPEARANCE, null),
            legacy.getString(KEY_APPEARANCE, null)
        )
        for (raw in candidates) {
            if (raw.isNullOrBlank()) continue
            val parsed = parse(raw)
            if (parsed != null) return parsed
        }
        return null
    }

    private fun parse(raw: String): Appearance? = runCatching {
        gson.fromJson(raw, Appearance::class.java)
    }.getOrNull()

    /** 历史版本换过 prefs 文件名：把其它文件里的 appearance 迁到当前文件 */
    private fun rescueFromOtherPrefs() {
        if (prefs.contains(KEY_APPEARANCE) || legacy.contains(KEY_APPEARANCE)) return
        val dir = File(appContext.applicationInfo.dataDir, "shared_prefs")
        val files = dir.listFiles() ?: return
        val newest = files
            .filter { it.isFile && it.name.endsWith(".xml") }
            .mapNotNull { f ->
                val name = f.name.removeSuffix(".xml")
                if (name == PRIMARY_NAME || name == LEGACY_NAME) return@mapNotNull null
                val sp = runCatching { appContext.getSharedPreferences(name, Context.MODE_PRIVATE) }.getOrNull()
                    ?: return@mapNotNull null
                val raw = sp.getString(KEY_APPEARANCE, null) ?: return@mapNotNull null
                if (parse(raw) == null) return@mapNotNull null
                Triple(f.lastModified(), name, raw)
            }
            .maxByOrNull { it.first } ?: return
        prefs.edit().putString(KEY_APPEARANCE, newest.third)
            .putLong(KEY_APPEARANCE_AT, System.currentTimeMillis()).commit()
    }

    companion object {
        private const val LEGACY_NAME = "bilicut_settings"
        private const val PRIMARY_NAME = "saki_videocut_settings"
        private const val KEY_SESSDATA = "sessdata"
        private const val KEY_APPEARANCE = "appearance"
        private const val KEY_APPEARANCE_AT = "appearance_saved_at"
        private const val KEY_SECURITY = "security_accepted"
        private const val KEY_NOTICE_MUTED = "notice_muted_date"
    }
}
