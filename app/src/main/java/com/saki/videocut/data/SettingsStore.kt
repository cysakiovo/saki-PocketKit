package com.saki.videocut.data

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.saki.videocut.Appearance
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** SESSDATA 存储出了什么问题（「我的」页据此提示用户重填） */
enum class SessdataIssue {
    /** 正常 */
    NONE,

    /** 存了密文但解不开（Keystore 不可用 / 密钥丢失 / 密文损坏）：按未登录处理，提示重填 */
    READ_FAILED,

    /** 写入时加密失败（Keystore 不可用）：没有落盘，提示重填 */
    WRITE_FAILED
}

/** SharedPreferences 的最小抽象：让 SESSDATA 迁移逻辑能在 JVM 单测里跑（不需要真 Context） */
internal interface PrefsLike {
    fun getString(key: String, def: String?): String?
    fun getBoolean(key: String, def: Boolean): Boolean
    fun getLong(key: String, def: Long): Long
    fun contains(key: String): Boolean
    fun edit(): PrefsEditorLike
}

internal interface PrefsEditorLike {
    fun putString(key: String, value: String): PrefsEditorLike
    fun putLong(key: String, value: Long): PrefsEditorLike
    fun putBoolean(key: String, value: Boolean): PrefsEditorLike
    fun remove(key: String): PrefsEditorLike
    fun apply()
    fun commit(): Boolean
}

private class SharedPrefsLike(private val sp: SharedPreferences) : PrefsLike {
    override fun getString(key: String, def: String?): String? = sp.getString(key, def)
    override fun getBoolean(key: String, def: Boolean): Boolean = sp.getBoolean(key, def)
    override fun getLong(key: String, def: Long): Long = sp.getLong(key, def)
    override fun contains(key: String): Boolean = sp.contains(key)
    override fun edit(): PrefsEditorLike = SharedEditorLike(sp.edit())
}

private class SharedEditorLike(private val editor: SharedPreferences.Editor) : PrefsEditorLike {
    override fun putString(key: String, value: String): PrefsEditorLike {
        editor.putString(key, value)
        return this
    }

    override fun putLong(key: String, value: Long): PrefsEditorLike {
        editor.putLong(key, value)
        return this
    }

    override fun putBoolean(key: String, value: Boolean): PrefsEditorLike {
        editor.putBoolean(key, value)
        return this
    }

    override fun remove(key: String): PrefsEditorLike {
        editor.remove(key)
        return this
    }

    override fun apply() = editor.apply()

    override fun commit(): Boolean = editor.commit()
}

/**
 * 外观、登录凭证与弹窗状态。
 *
 * 写入策略（都是为了「更新后个性化不丢」）：
 *  - 外观等设置同时写两份：旧文件 bilicut_settings（老版本就在用，升级过来能直接读到）与新文件 saki_videocut_settings；
 *  - 读取时新文件优先，旧文件兜底；
 *  - 首次运行时扫描 shared_prefs 目录，把其它历史文件里键名为 appearance 的值（按文件修改时间取最新）迁过来；
 *  - 一次性开关（安全声明已读、公告静音日期、隐私说明展开状态）用 commit() 同步落盘；
 *  - 高频写入（拖滑块/选色时的外观）用 apply() 异步落盘，内存里立即生效，不再在主线程上做两次 fsync。
 *
 * SESSDATA 单独走加密存储：
 *  - 落盘的是 AndroidKeyStore AES/GCM 密文（键 sessdata_enc，只写新文件），绝不写明文、迁移后不再双写；
 *  - 首次读到旧明文（两个文件里的 sessdata 键）时加密写入新位置，并清掉两处明文；
 *  - Keystore 不可用或解密失败时不崩：按未登录（空串）处理，并置 [sessdataIssue] 让「我的」页提示重填。
 * 所有内容只保存在本机，不上传，也不参与系统备份（allowBackup=false）。
 */
class SettingsStore internal constructor(
    private val prefs: PrefsLike,
    private val legacy: PrefsLike,
    private val cipher: SecretCipher,
    private val appContext: Context? = null
) {

    constructor(context: Context) : this(
        SharedPrefsLike(context.applicationContext.getSharedPreferences(PRIMARY_NAME, Context.MODE_PRIVATE)),
        SharedPrefsLike(context.applicationContext.getSharedPreferences(LEGACY_NAME, Context.MODE_PRIVATE)),
        KeystoreSecretCipher(),
        context.applicationContext
    )

    private val gson = Gson()

    init {
        migrateSessdata()
        appContext?.let { rescueFromOtherPrefs(it) }
    }

    /** 进程内共享的凭据存储状态：ViewModel 与「我的」页各持一个实例，状态必须一致 */
    val sessdataIssue: SessdataIssue
        get() = lastIssue

    var sessdata: String
        get() = readSessdata()
        set(value) {
            writeSessdata(value.trim())
        }

    /** 读一次本机存储并返回状态（「我的」页用它判断要不要提示重填） */
    fun sessdataStatus(): SessdataIssue {
        readSessdata()
        return sessdataIssue
    }

    private fun readSessdata(): String {
        val sealed = prefs.getString(KEY_SESSDATA_ENC, null)
        if (sealed != null && sealed.isNotEmpty()) {
            val plain = cipher.decrypt(sealed)
            if (plain == null) {
                // Keystore 不可用 / 密钥丢失 / 密文损坏：按未登录处理，不抛不崩
                markIssue(SessdataIssue.READ_FAILED)
                return ""
            }
            markIssue(SessdataIssue.NONE)
            return plain
        }
        val plain = legacyPlaintext()
        if (plain == null || plain.isEmpty()) {
            markIssue(SessdataIssue.NONE)
            return ""
        }
        // 构造时没迁完（极少见）：这里补一次
        return if (migratePlaintext(plain)) {
            markIssue(SessdataIssue.NONE)
            plain
        } else {
            markIssue(SessdataIssue.WRITE_FAILED)
            ""
        }
    }

    private fun writeSessdata(v: String) {
        if (v.isEmpty()) {
            // 空值：密文与两处旧明文一起清掉，不留任何残留
            prefs.edit().remove(KEY_SESSDATA_ENC).remove(KEY_SESSDATA).apply()
            legacy.edit().remove(KEY_SESSDATA).apply()
            markIssue(SessdataIssue.NONE)
            return
        }
        val sealed = cipher.encrypt(v)
        if (sealed == null) {
            // Keystore 不可用：宁可不存，也绝不回退成明文
            markIssue(SessdataIssue.WRITE_FAILED)
            return
        }
        prefs.edit().putString(KEY_SESSDATA_ENC, sealed).remove(KEY_SESSDATA).apply()
        legacy.edit().remove(KEY_SESSDATA).apply()
        markIssue(SessdataIssue.NONE)
    }

    /** 构造时跑一次：旧明文加密写进新位置，并清掉两个文件里的明文 */
    private fun migrateSessdata() {
        val sealed = prefs.getString(KEY_SESSDATA_ENC, null)
        val plain = legacyPlaintext()
        if (plain == null || plain.isEmpty()) {
            // 没有可迁的明文：空串残留也顺手清掉
            if (plain != null || prefs.contains(KEY_SESSDATA)) clearPlaintext()
            return
        }
        if (sealed != null && sealed.isNotEmpty()) {
            // 已经有密文：两处旧明文一律清掉，之后不再双写
            clearPlaintext()
            return
        }
        if (!migratePlaintext(plain)) markIssue(SessdataIssue.WRITE_FAILED)
    }

    /** 加密写入新位置 + 清掉两处明文；加密失败返回 false（明文原样保留，不把用户凭据弄丢） */
    private fun migratePlaintext(plain: String): Boolean {
        val sealed = cipher.encrypt(plain) ?: return false
        prefs.edit().putString(KEY_SESSDATA_ENC, sealed).commit()
        clearPlaintext()
        return true
    }

    private fun clearPlaintext() {
        prefs.edit().remove(KEY_SESSDATA).commit()
        legacy.edit().remove(KEY_SESSDATA).commit()
    }

    /** 两个旧位置里的明文（优先新文件，其次旧文件）；都没有返回 null */
    private fun legacyPlaintext(): String? =
        prefs.getString(KEY_SESSDATA, null) ?: legacy.getString(KEY_SESSDATA, null)

    private fun markIssue(issue: SessdataIssue) {
        lastIssue = issue
    }

    var appearance: Appearance
        get() = readAppearance() ?: Appearance()
        set(value) {
            val json = gson.toJson(value)
            val now = System.currentTimeMillis()
            prefs.edit().putString(KEY_APPEARANCE, json).putLong(KEY_APPEARANCE_AT, now).apply()
            legacy.edit().putString(KEY_APPEARANCE, json).putLong(KEY_APPEARANCE_AT, now).apply()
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

    /** 「我的」页 SESSDATA 隐私说明是否展开；默认展开，用户主动收起后记住 */
    var credentialPrivacyExpanded: Boolean
        get() = prefs.getBoolean(KEY_CREDENTIAL_PRIVACY, legacy.getBoolean(KEY_CREDENTIAL_PRIVACY, true))
        set(value) {
            prefs.edit().putBoolean(KEY_CREDENTIAL_PRIVACY, value).commit()
            legacy.edit().putBoolean(KEY_CREDENTIAL_PRIVACY, value).commit()
        }

    /** C3：补帧 / 增强的 CPU 推理线程选择；0 = 自动（按物理大核数规划），1..N = 手动指定 */
    var enhanceThreads: Int
        get() {
            val raw = prefs.getLong(KEY_ENHANCE_THREADS, 0L)
            val value = if (raw > 0L) raw else legacy.getLong(KEY_ENHANCE_THREADS, 0L)
            return value.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        }
        set(value) {
            val v = value.coerceAtLeast(0).toLong()
            prefs.edit().putLong(KEY_ENHANCE_THREADS, v).commit()
            legacy.edit().putLong(KEY_ENHANCE_THREADS, v).commit()
        }

    /** C3：超分 CPU fp16 实验开关；默认关闭（默认输出必须与改动前逐像素一致） */
    var enhanceFp16: Boolean
        get() = prefs.getBoolean(KEY_ENHANCE_FP16, false) || legacy.getBoolean(KEY_ENHANCE_FP16, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ENHANCE_FP16, value).commit()
            legacy.edit().putBoolean(KEY_ENHANCE_FP16, value).commit()
        }

    /** 界面语言（BCP-47 标签）；空串 = 跟随系统。见 util/LocaleManager */
    var language: String
        get() = prefs.getString(KEY_LANGUAGE, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_LANGUAGE, value).commit()
        }

    /** 启动时是否静默检查更新；默认开 */
    var autoCheckUpdate: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CHECK_UPDATE, true)
        set(value) {
            prefs.edit().putBoolean(KEY_AUTO_CHECK_UPDATE, value).commit()
        }

    /** 启动时是否弹每日公告；默认开。关掉后不再自动弹，仍可在设置页手动查看 */
    var noticeEnabled: Boolean
        get() = prefs.getBoolean(KEY_NOTICE_ENABLED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_NOTICE_ENABLED, value).commit()
        }

    /** 长任务（下载 / 补帧等）是否允许缩成后台悬浮窗；默认开 */
    var taskFloatEnabled: Boolean
        get() = prefs.getBoolean(KEY_TASK_FLOAT_ENABLED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_TASK_FLOAT_ENABLED, value).commit()
        }

    /** 后台悬浮窗松手后是否自动吸附到最近的屏幕边缘；默认开 */
    var taskFloatSnap: Boolean
        get() = prefs.getBoolean(KEY_TASK_FLOAT_SNAP, true)
        set(value) {
            prefs.edit().putBoolean(KEY_TASK_FLOAT_SNAP, value).commit()
        }

    /** H4：是否显示开屏页；默认开。旧版本没有这个键，读默认值即可，不会 crash */
    var showSplash: Boolean
        get() = prefs.getBoolean(KEY_SHOW_SPLASH, true)
        set(value) {
            prefs.edit().putBoolean(KEY_SHOW_SPLASH, value).commit()
        }

    /** C：上次停留的模式 id（对应 AppMode.id）；空串表示没有记录，按默认视频模式处理 */
    var lastMode: String
        get() = prefs.getString(KEY_LAST_MODE, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_LAST_MODE, value).commit()
        }

    /** C：上次停留的底栏项 id（对应 ModeTab.id）；空串表示没有记录，按该模式第一项处理 */
    var lastModeTab: String
        get() = prefs.getString(KEY_LAST_MODE_TAB, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_LAST_MODE_TAB, value).commit()
        }

    fun shouldShowNoticeToday(): Boolean = noticeEnabled && noticeMutedDate != todayString()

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
    private fun rescueFromOtherPrefs(context: Context) {
        if (prefs.contains(KEY_APPEARANCE) || legacy.contains(KEY_APPEARANCE)) return
        val dir = File(context.applicationInfo.dataDir, "shared_prefs")
        val files = dir.listFiles() ?: return
        val newest = files
            .filter { it.isFile && it.name.endsWith(".xml") }
            .mapNotNull { f ->
                val name = f.name.removeSuffix(".xml")
                if (name == PRIMARY_NAME || name == LEGACY_NAME) return@mapNotNull null
                val sp = runCatching { context.getSharedPreferences(name, Context.MODE_PRIVATE) }.getOrNull()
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
        /** 旧明文键：两个文件里都可能有，迁移后一律清掉 */
        private const val KEY_SESSDATA = "sessdata"
        /** 加密后的 SESSDATA：只写新文件 */
        private const val KEY_SESSDATA_ENC = "sessdata_enc"
        private const val KEY_APPEARANCE = "appearance"
        private const val KEY_APPEARANCE_AT = "appearance_saved_at"
        private const val KEY_SECURITY = "security_accepted"
        private const val KEY_NOTICE_MUTED = "notice_muted_date"
        private const val KEY_CREDENTIAL_PRIVACY = "credential_privacy_expanded"
        private const val KEY_ENHANCE_THREADS = "enhance_threads"
        private const val KEY_ENHANCE_FP16 = "enhance_fp16"
        private const val KEY_LANGUAGE = "app_language"
        private const val KEY_AUTO_CHECK_UPDATE = "auto_check_update"
        private const val KEY_NOTICE_ENABLED = "notice_enabled"
        private const val KEY_TASK_FLOAT_ENABLED = "task_float_enabled"
        private const val KEY_TASK_FLOAT_SNAP = "task_float_snap"
        /** H4：显示开屏页开关；缺省按 true 读，旧存档不需要迁移 */
        private const val KEY_SHOW_SPLASH = "show_splash"

        // C：上次停留的模式与底栏项，杀进程重开要回到原处
        private const val KEY_LAST_MODE = "ui.last_mode"
        private const val KEY_LAST_MODE_TAB = "ui.last_mode_tab"

        /**
         * H4：冷启动最早阶段（super.onCreate 之前、开屏还压着的时候）读「显示开屏」开关。
         * 刻意不走完整构造，避免在阻塞开屏的路径上初始化 Keystore 与 SESSDATA 迁移。
         * 读失败按默认值 true 处理。
         */
        @JvmStatic
        fun readShowSplash(context: Context): Boolean = runCatching {
            context.applicationContext
                .getSharedPreferences(PRIMARY_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_SHOW_SPLASH, true)
        }.getOrDefault(true)

        @Volatile
        private var lastIssue: SessdataIssue = SessdataIssue.NONE
    }
}
