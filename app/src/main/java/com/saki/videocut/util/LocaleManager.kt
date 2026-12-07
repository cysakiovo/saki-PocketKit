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
    val SUPPORTED: List<String> = listOf(SYSTEM, "zh-CN", "zh-TW", "en", "ja")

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
    fun normalize(tag: String?): String {
        val raw = tag?.trim()?.replace('_', '-') ?: return SYSTEM
        if (raw.isEmpty()) return SYSTEM
        if (raw in SUPPORTED) return raw
        val lower = raw.lowercase(Locale.ROOT)
        return when {
            // 繁体：台湾 / 香港 / 澳门 / 任何 Hant 变体，绝不能落到简体
            lower == "zh-tw" || lower == "zh-hk" || lower == "zh-mo" ||
                lower.startsWith("zh-hant") -> "zh-TW"
            // 简体：大陆 / 新加坡 / 任何 Hans 变体
            lower == "zh" || lower == "zh-cn" || lower == "zh-sg" ||
                lower.startsWith("zh-hans") -> "zh-CN"
            lower == "en" || lower.startsWith("en-") -> "en"
            lower == "ja" || lower.startsWith("ja-") -> "ja"
            else -> SYSTEM
        }
    }

    /** 标签 → Locale；「跟随系统」返回 null */
    fun localeOf(tag: String?): Locale? = when (normalize(tag)) {
        "zh-CN" -> Locale.SIMPLIFIED_CHINESE
        "zh-TW" -> Locale.TRADITIONAL_CHINESE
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
