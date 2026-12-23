package com.saki.videocut.live.source

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson

/**
 * 直播源启用状态的持久化（参照 LiveStore 的写法：SharedPreferences + Gson）。
 *
 * 只存「被停用的 key 清单」而不是存全部开关状态：以后往 [LiveSourceRegistry] 里加新源时，
 * 新 key 天然不在停用清单里 → 默认启用，不需要做数据迁移。
 *
 * 健壮性约定：没初始化、没存过、JSON 损坏、存了清单里没有的脏 key，一律按「全部启用」兜底，
 * 任何一条路径都不会抛异常，也不会让菜单变成空的。
 */
object LiveSourceStore {

    private const val PREFS_NAME = "live_source_store"
    private const val KEY_DISABLED = "disabled_source_keys"
    private const val KEY_SHOW_UNPLAYABLE = "show_unplayable_sources"
    private const val KEY_SCHEMA = "schema_version"
    private const val SCHEMA_VERSION = 2

    private val gson = Gson()

    @Volatile
    private var prefs: SharedPreferences? = null

    /** 进直播页之前调一次即可，重复调用无副作用 */
    @Synchronized
    fun init(context: Context): LiveSourceStore {
        if (prefs == null) {
            prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            migrateIfNeeded()
        }
        return this
    }

    /**
     * 2.0.4 修了「把停用清单当启用清单用」的错（见 LiveSourceRegistry.filterDisabled），
     * 旧版本会把主人的每次开关操作都反着记。升到 2 时清一次存档，回到三个可播源启用的出厂状态。
     */
    private fun migrateIfNeeded() {
        val p = prefs ?: return
        val schema = runCatching { p.getInt(KEY_SCHEMA, 1) }.getOrDefault(1)
        if (schema >= SCHEMA_VERSION) return
        runCatching {
            p.edit()
                .remove(KEY_DISABLED)
                .remove(KEY_SHOW_UNPLAYABLE)
                .putInt(KEY_SCHEMA, SCHEMA_VERSION)
                .apply()
        }
    }

    /** 已启用的源，顺序与 [LiveSourceRegistry.all] 一致，且保证至少一条 */
    @Synchronized
    fun enabledSources(): List<LiveSource> = LiveSourceRegistry.filterDisabled(disabledKeys())

    /**
     * 是否把「站内不能播放、只能跳浏览器」的源也列进直播源菜单。
     *
     * 默认 false：这些源（tier B，目前 Bigo、niconico 2 个）在菜单里等于噪音，主人 m07220 要求默认隐藏；
     * 想找的时候在「管理直播源」里打开总开关即可，选择会持久化。
     */
    fun showUnplayable(): Boolean = prefs?.getBoolean(KEY_SHOW_UNPLAYABLE, false) ?: false

    fun setShowUnplayable(show: Boolean) {
        prefs?.edit()?.putBoolean(KEY_SHOW_UNPLAYABLE, show)?.apply()
    }

    /**
     * 菜单里实际展示的源 = 已启用 ∩（默认只要 A 档可播放的；打开开关后返回全部）。
     * 兜底：过滤后为空就退回 [enabledSources]，绝不让菜单变成空的。
     */
    @Synchronized
    fun visibleSources(): List<LiveSource> {
        val enabled = enabledSources()
        if (showUnplayable()) return enabled
        return enabled.filter { it.playable }.ifEmpty { enabled }
    }

    fun isEnabled(key: String): Boolean = enabledSources().any { it.key == key }

    /**
     * 启用 / 停用某个源。
     *
     * @return false 表示这次改动没生效：key 不认识，或者会把最后一个启用中的源也停掉。
     */
    @Synchronized
    fun setEnabled(key: String, enabled: Boolean): Boolean {
        if (LiveSourceRegistry.byKey(key) == null) return false
        val disabled = disabledKeys().toMutableSet()
        if (enabled) {
            if (!disabled.remove(key)) return true // 本来就是启用的，没必要回写
        } else {
            // 停掉之后必须至少还剩一条能选的源
            val remaining = LiveSourceRegistry.all().filter { it.key != key && it.key !in disabled }
            if (remaining.isEmpty()) return false
            if (!disabled.add(key)) return true
        }
        return writeDisabled(disabled)
    }

    /** 清掉持久化的停用清单，回到 [LiveSource] 里的 enabledByDefault 默认值 */
    @Synchronized
    fun resetToDefault() {
        runCatching { prefs?.edit()?.remove(KEY_DISABLED)?.apply() }
    }

    // ------------------------------------------------------------------ 读写

    /** 读停用清单；没初始化 / 没存过 / 解析失败都返回 null，由调用方按默认值处理 */
    private fun readDisabled(): Set<String>? {
        val prefs = prefs ?: return null
        val raw = runCatching { prefs.getString(KEY_DISABLED, null) }.getOrNull() ?: return null
        return runCatching {
            gson.fromJson(raw, Array<String>::class.java)?.filterNotNull()?.toSet()
        }.getOrNull()
    }

    /** 停用清单（已过滤掉清单之外的脏 key）；没存过时按 enabledByDefault 推出来 */
    private fun disabledKeys(): Set<String> {
        val stored = readDisabled()
            ?: return LiveSourceRegistry.all().filterNot { it.enabledByDefault }.map { it.key }.toSet()
        return stored.filter { LiveSourceRegistry.byKey(it) != null }.toSet()
    }

    private fun writeDisabled(disabled: Set<String>): Boolean {
        val prefs = prefs ?: return false
        return runCatching {
            prefs.edit().putString(KEY_DISABLED, gson.toJson(disabled.toList())).apply()
        }.isSuccess
    }
}
