package com.saki.videocut.live.source

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.saki.videocut.R
import com.saki.videocut.live.LiveHttp

/**
 * 直播源的解析器标识。
 *
 * 只是「这个源归哪个解析器管」的标记：真正的解析实现仍然在 LiveCatalog 里的三个 private
 * suspend 函数，本文件不碰任何接口地址与签名，避免改坏已经跑通的解析链路。
 * 新增平台时在这里加一项，再到 LiveCatalog.load 的 when 里补一条分支。
 */
enum class LiveParserId {
    BILIBILI,
    DOUYU,
    HUYA,
}

/**
 * 一个可选的直播源。
 *
 * [key] 同时是 LiveHttp.PLATFORM_* 常量与持久化用的键，**已有源的 key 不许改**，否则用户
 * 存下来的启用状态会失联。
 * [nameRes] / [coverRes] 只放资源 id，文案与图标不写在 Kotlin 里。
 * [roomUrlTemplate] 里的 [ROOM_ID_TOKEN] 会被替换成房间号；解析链路只认这里生成出来的
 * 房间页地址，所以换域名只要改这一条数据。
 */
data class LiveSource(
    val key: String,
    @StringRes val nameRes: Int,
    @DrawableRes val coverRes: Int,
    val parser: LiveParserId,
    val roomUrlTemplate: String,
    /** 首次安装（还没有持久化记录）时是否启用 */
    val enabledByDefault: Boolean = true,
) {
    /** 房间号 → 房间页地址 */
    fun roomUrl(roomId: String): String = roomUrlTemplate.replace(ROOM_ID_TOKEN, roomId)

    companion object {
        /** 房间页模板里的房间号占位符 */
        const val ROOM_ID_TOKEN = "{roomId}"
    }
}

/**
 * 内置直播源清单 —— 整个直播模块里「有哪些源」的唯一出处。
 *
 * ## 新增一个源怎么做
 * 1. LiveHttp 里加一个 `PLATFORM_xxx` 常量（复用已有平台的 key 就不用加）；
 * 2. 本文件 [BUILT_IN] 末尾加一条 [LiveSource]：key、四语言显示名 nameRes、24dp 封面
 *    coverRes、解析器标识 parser、房间页模板 roomUrlTemplate；
 * 3. 四份 strings（values / values-en / values-ja / values-zh-rTW）补显示名；
 * 4. res/drawable 或 res/drawable-nodpi 补封面资源；
 * 5. LiveCatalog.load 里补一条 when 分支，调对应的解析器。
 *
 * 持久化只存「被停用的 key」，新源的 key 不在停用清单里，所以**新源默认启用，不需要数据迁移**。
 * 注意：本清单只是数据，不要在这里写网络请求、也不要在这里接任何平台的私有接口。
 */
object LiveSourceRegistry {

    /** 内置源，顺序即源切换菜单的顺序 */
    private val BUILT_IN: List<LiveSource> = listOf(
        LiveSource(
            key = LiveHttp.PLATFORM_BILIBILI,
            nameRes = R.string.live_platform_bilibili,
            coverRes = R.drawable.plat_bili,
            parser = LiveParserId.BILIBILI,
            roomUrlTemplate = "https://live.bilibili.com/{roomId}",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_DOUYU,
            nameRes = R.string.live_platform_douyu,
            coverRes = R.drawable.ic_plat_douyu,
            parser = LiveParserId.DOUYU,
            roomUrlTemplate = "https://www.douyu.com/{roomId}",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_HUYA,
            nameRes = R.string.live_platform_huya,
            coverRes = R.drawable.ic_plat_huya,
            parser = LiveParserId.HUYA,
            roomUrlTemplate = "https://www.huya.com/{roomId}",
        ),
    )

    /** 全部内置源（含已停用的），直播源管理面板用 */
    fun all(): List<LiveSource> = BUILT_IN

    fun byKey(key: String): LiveSource? = BUILT_IN.firstOrNull { it.key == key }

    /** 找不到就退回第一个内置源 —— 持久化里读到脏 key 也不会让页面崩 */
    fun require(key: String): LiveSource = byKey(key) ?: BUILT_IN.first()

    /** 默认选中的源 */
    fun defaultKey(): String = BUILT_IN.first().key

    /** 房间号 → 房间页地址，未知 key 按第一个内置源处理（与旧行为一致） */
    fun roomUrl(key: String, roomId: String): String = require(key).roomUrl(roomId)

    /** 从全部源里挑出启用的那批（保持原顺序）；一条都不剩时退回全部，保证菜单永不为空 */
    fun filterEnabled(enabledKeys: Set<String>): List<LiveSource> {
        val enabled = BUILT_IN.filter { it.key in enabledKeys }
        return enabled.ifEmpty { BUILT_IN }
    }
}
