package com.saki.videocut.util

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/**
 * 应用内语言切换（不依赖 AppCompat）。
 * 持久化键 app_language：空串 = 跟随系统；其它为白名单里的 BCP-47 标签。
 */
object LocaleManager {
    const val PREFS_NAME = "saki_videocut_settings"
    const val KEY_LANGUAGE = "app_language"

    /** 空串 = 跟随系统 */
    const val SYSTEM = ""

    /** 可选语言标签（第一个必须是「跟随系统」） */
    val SUPPORTED: List<String> = listOf(SYSTEM, "zh-CN", "en", "ja")

    fun storedTag(context: Context): String = runCatching {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LANGUAGE, SYSTEM) ?: SYSTEM
    }.getOrDefault(SYSTEM)

    fun save(context: Context, tag: String) {
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_LANGUAGE, normalize(tag)).commit()
        }
    }

    /** 只认白名单里的标签，其它一律当「跟随系统」 */
    fun normalize(tag: String?): String = if (tag != null && tag in SUPPORTED) tag else SYSTEM

    /** 标签 → Locale；「跟随系统」返回 null */
    fun localeOf(tag: String?): Locale? = when (normalize(tag)) {
        "zh-CN" -> Locale.SIMPLIFIED_CHINESE
        "en" -> Locale.ENGLISH
        "ja" -> Locale.JAPANESE
        else -> null
    }

    fun wrapConfiguration(base: Configuration, locale: Locale): Configuration =
        Configuration(base).apply { setLocale(locale) }

    /** MainActivity.attachBaseContext 用：按已保存的语言包一层 Context */
    fun wrap(base: Context): Context {
        val locale = localeOf(storedTag(base)) ?: return base
        Locale.setDefault(locale)
        return base.createConfigurationContext(wrapConfiguration(base.resources.configuration, locale))
    }
}
