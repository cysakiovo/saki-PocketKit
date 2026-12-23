package com.saki.videocut.live.source

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.saki.videocut.R
import com.saki.videocut.live.LiveHttp

/**
 * 直播源的解析器标识。
 *
 * 只是旧版遗留的标记；真正的解析实现全部在 kernel 的 LivePlatform 里，
 * 本文件不碰任何接口地址与签名。新增平台时只需加 kernel 平台实现与注册，
 * 并在 [LiveSourceRegistry] 补显示名 / 图标 / 房间页模板。
 */
enum class LiveParserId {
    BILIBILI,
    DOUYU,
    HUYA,

    /** 没有站内解析器：只提供平台入口与浏览器跳转（B 档） */
    NONE,
}

/**
 * 直播源能力分档。
 *
 * - [A]：能在站内解析出真实播放地址，广场可拉房间列表、点开即播；
 * - [B]：没有免登录的公开播放地址（需登录 / 私有签名 / 接口未开放），
 *   广场只展示平台入口卡，播放动作改成「用浏览器打开」。
 *
 * 分档只决定「能不能站内播」，不决定「能不能在清单里出现」——B 档同样需要上线，
 * 用户至少能从这里一键跳到平台官网。
 */
enum class LiveTier {
    A,
    B,
}

/**
 * 一个可选的直播源。
 *
 * [key] 同时是 LiveHttp.PLATFORM_* 常量、kernel LivePlatform.key 与持久化用的键，
 * **已有源的 key 不许改**，否则用户存下来的启用状态会失联。
 * [nameRes] / [coverRes] 只放资源 id，文案与图标不写在 Kotlin 里；[coverRes] 指向
 * drawable-nodpi/plat_<key>.png（各平台官方图标的本地副本）。
 * [roomUrlTemplate] 里的 [ROOM_ID_TOKEN] 会被替换成房间号；解析链路只认这里生成出来的
 * 房间页地址，所以换域名只要改这一条数据。[roomUrlTemplate] 留空表示该平台没有可写的
 * 房间页地址（不要凭空编），此时只有 [homeUrl] 可用。
 */
data class LiveSource(
    val key: String,
    @StringRes val nameRes: Int,
    @DrawableRes val coverRes: Int,
    val parser: LiveParserId = LiveParserId.NONE,
    val roomUrlTemplate: String,
    /** 首次安装（还没有持久化记录）时是否启用 */
    val enabledByDefault: Boolean = true,
    /** 能力分档，见 [LiveTier] */
    val tier: LiveTier = LiveTier.A,
    /** 平台首页，B 档「用浏览器打开」用的就是它；A 档留空即可 */
    val homeUrl: String = "",
) {
    /** 房间号 → 房间页地址；模板为空时退回平台首页 */
    fun roomUrl(roomId: String): String =
        if (roomUrlTemplate.isEmpty()) homeUrl else roomUrlTemplate.replace(ROOM_ID_TOKEN, roomId)

    /** 是否能在站内直接播放：只由分档决定，解析实现来自 kernel 的 LivePlatform */
    val playable: Boolean get() = tier == LiveTier.A

    companion object {
        /** 房间页模板里的房间号占位符 */
        const val ROOM_ID_TOKEN = "{roomId}"
    }
}

/**
 * 内置直播源清单 —— 整个直播模块里「有哪些源」的唯一出处。
 *
 * 清单对齐开源的 Pure Live（github.com/liuchuancong/pure_live）的 34 个直播站点：
 * 国内 18 站 + 海外 16 站，顺序也是它的房间顺序，方便两边对照。
 * 其中 32 个 A 档平台由 kernel 的 LivePlatform 站内解析；Bigo、niconico 为 B 档，只提供
 * 平台入口与浏览器跳转（BigO 的 HLS 分段有自定义保护、niconico 播放依赖 WSS 会话）。
 *
 * ## 新增一个源怎么做
 * 1. `LiveHttp` 里加一个 `PLATFORM_xxx` 常量（复用已有平台的 key 就不用加）；
 * 2. kernel 里加一个 `LivePlatform` 实现并注册到 `DownloadKernelImpl.livePlatforms`；
 * 3. 本文件 [BUILT_IN] 末尾加一条 [LiveSource]：key、四语言显示名 nameRes、图标
 *    coverRes、房间页模板 roomUrlTemplate、分档 tier、首页 homeUrl；
 * 4. 四份 strings（values / values-en / values-ja / values-zh-rTW）补显示名；
 * 5. res/drawable-nodpi 补 `plat_<key>.png`（官方图标，别自绘）。
 *
 * 持久化只存「被停用的 key」，新源的 key 不在停用清单里，所以**新源默认启用，不需要数据迁移**。
 * 注意：本清单只是数据，不要在这里写网络请求、也不要在这里接任何平台的私有接口。
 */
object LiveSourceRegistry {

    /** 内置源，顺序即源切换菜单的顺序 */
    private val BUILT_IN: List<LiveSource> = listOf(
        /* ------------------------------------------------ A 档：站内可播 */
        LiveSource(
            key = LiveHttp.PLATFORM_BILIBILI,
            nameRes = R.string.live_platform_bilibili,
            coverRes = R.drawable.plat_bilibili,
            parser = LiveParserId.BILIBILI,
            roomUrlTemplate = "https://live.bilibili.com/{roomId}",
            tier = LiveTier.A,
            homeUrl = "https://live.bilibili.com",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_DOUYU,
            nameRes = R.string.live_platform_douyu,
            coverRes = R.drawable.plat_douyu,
            parser = LiveParserId.DOUYU,
            roomUrlTemplate = "https://www.douyu.com/{roomId}",
            tier = LiveTier.A,
            homeUrl = "https://www.douyu.com",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_HUYA,
            nameRes = R.string.live_platform_huya,
            coverRes = R.drawable.plat_huya,
            parser = LiveParserId.HUYA,
            roomUrlTemplate = "https://www.huya.com/{roomId}",
            tier = LiveTier.A,
            homeUrl = "https://www.huya.com",
        ),

        /* -------------------------------- 国内其余 15 站（A 档：站内可播） */
        LiveSource(
            key = LiveHttp.PLATFORM_DOUYIN,
            nameRes = R.string.live_platform_douyin,
            coverRes = R.drawable.plat_douyin,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "https://live.douyin.com/{roomId}",
            tier = LiveTier.A,
            homeUrl = "https://live.douyin.com",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_KUAISHOU,
            nameRes = R.string.live_platform_kuaishou,
            coverRes = R.drawable.plat_kuaishou,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "https://live.kuaishou.com/u/{roomId}",
            tier = LiveTier.A,
            homeUrl = "https://live.kuaishou.com",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_YY,
            nameRes = R.string.live_platform_yy,
            coverRes = R.drawable.plat_yy,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "https://www.yy.com/{roomId}",
            tier = LiveTier.A,
            homeUrl = "https://www.yy.com",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_NETEASECC,
            nameRes = R.string.live_platform_neteasecc,
            coverRes = R.drawable.plat_neteasecc,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "https://cc.163.com/{roomId}",
            tier = LiveTier.A,
            homeUrl = "https://cc.163.com",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_ACFUN,
            nameRes = R.string.live_platform_acfun,
            coverRes = R.drawable.plat_acfun,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "https://live.acfun.cn/live/{roomId}",
            tier = LiveTier.A,
            homeUrl = "https://live.acfun.cn",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_MAOYIN,
            nameRes = R.string.live_platform_maoyin,
            coverRes = R.drawable.plat_maoyin,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "https://fm.missevan.com/live/{roomId}",
            tier = LiveTier.A,
            homeUrl = "https://fm.missevan.com",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_INKE,
            nameRes = R.string.live_platform_inke,
            coverRes = R.drawable.plat_inke,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "https://www.inke.cn/liveroom/index.html?uid={roomId}",
            tier = LiveTier.A,
            homeUrl = "https://www.inke.cn",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_KILAKILA,
            nameRes = R.string.live_platform_kilakila,
            coverRes = R.drawable.plat_kilakila,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "",
            tier = LiveTier.A,
            homeUrl = "https://www.kilakila.com",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_XIAOHONGSHU,
            nameRes = R.string.live_platform_xiaohongshu,
            coverRes = R.drawable.plat_xiaohongshu,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "",
            tier = LiveTier.A,
            homeUrl = "https://www.xiaohongshu.com",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_WEIBO,
            nameRes = R.string.live_platform_weibo,
            coverRes = R.drawable.plat_weibo,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "https://weibo.com/l/wblive/p/show/{roomId}",
            tier = LiveTier.A,
            homeUrl = "https://weibo.com/live",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_JD,
            nameRes = R.string.live_platform_jd,
            coverRes = R.drawable.plat_jd,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "",
            tier = LiveTier.A,
            homeUrl = "https://live.jd.com",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_KUGOU,
            nameRes = R.string.live_platform_kugou,
            coverRes = R.drawable.plat_kugou,
            parser = LiveParserId.NONE,
            // 繁星（酷狗直播）房间页是 /{房间号} 之外的形态且未验证，只给首页，不编路径
            roomUrlTemplate = "",
            tier = LiveTier.A,
            homeUrl = "https://fanxing.kugou.com",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_BAIDU,
            nameRes = R.string.live_platform_baidu,
            coverRes = R.drawable.plat_baidu,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "",
            tier = LiveTier.A,
            homeUrl = "https://live.baidu.com",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_LIUJIANFANG,
            nameRes = R.string.live_platform_liujianfang,
            coverRes = R.drawable.plat_liujianfang,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "https://v.6.cn/{roomId}",
            tier = LiveTier.A,
            homeUrl = "https://v.6.cn",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_LOOK,
            nameRes = R.string.live_platform_look,
            coverRes = R.drawable.plat_look,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "https://look.163.com/live?id={roomId}",
            tier = LiveTier.A,
            homeUrl = "https://look.163.com",
        ),

        /* -------------------- 海外 16 站（14 个 A 档；Bigo / niconico 为 B 档，仅入口 + 跳转） */
        LiveSource(
            key = LiveHttp.PLATFORM_TWITCH,
            nameRes = R.string.live_platform_twitch,
            coverRes = R.drawable.plat_twitch,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "https://www.twitch.tv/{roomId}",
            tier = LiveTier.A,
            homeUrl = "https://www.twitch.tv",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_SOOP,
            nameRes = R.string.live_platform_soop,
            coverRes = R.drawable.plat_soop,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "https://play.sooplive.co.kr/{roomId}",
            tier = LiveTier.A,
            homeUrl = "https://play.sooplive.co.kr",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_YOUTUBE,
            nameRes = R.string.live_platform_youtube,
            coverRes = R.drawable.plat_youtube,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "https://www.youtube.com/live/{roomId}",
            tier = LiveTier.A,
            homeUrl = "https://www.youtube.com",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_TIKTOK,
            nameRes = R.string.live_platform_tiktok,
            coverRes = R.drawable.plat_tiktok,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "https://www.tiktok.com/@{roomId}/live",
            tier = LiveTier.A,
            homeUrl = "https://www.tiktok.com",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_KICK,
            nameRes = R.string.live_platform_kick,
            coverRes = R.drawable.plat_kick,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "https://kick.com/{roomId}",
            tier = LiveTier.A,
            homeUrl = "https://kick.com",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_CHZZK,
            nameRes = R.string.live_platform_chzzk,
            coverRes = R.drawable.plat_chzzk,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "https://chzzk.naver.com/live/{roomId}",
            tier = LiveTier.A,
            homeUrl = "https://chzzk.naver.com",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_BIGO,
            nameRes = R.string.live_platform_bigo,
            coverRes = R.drawable.plat_bigo,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "https://www.bigo.tv/{roomId}",
            enabledByDefault = false,
            tier = LiveTier.B,
            homeUrl = "https://www.bigo.tv",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_LIVE17,
            nameRes = R.string.live_platform_17live,
            coverRes = R.drawable.plat_17live,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "https://17.live/en/live/{roomId}",
            tier = LiveTier.A,
            homeUrl = "https://17.live",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_LIVEME,
            nameRes = R.string.live_platform_liveme,
            coverRes = R.drawable.plat_liveme,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "",
            tier = LiveTier.A,
            homeUrl = "https://www.liveme.com",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_SHOWROOM,
            nameRes = R.string.live_platform_showroom,
            coverRes = R.drawable.plat_showroom,
            parser = LiveParserId.NONE,
            // showroom-live.com/{id} 实测 404，只给首页
            roomUrlTemplate = "",
            tier = LiveTier.A,
            homeUrl = "https://www.showroom-live.com",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_NICONICO,
            nameRes = R.string.live_platform_niconico,
            coverRes = R.drawable.plat_niconico,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "https://live.nicovideo.jp/watch/{roomId}",
            enabledByDefault = false,
            tier = LiveTier.B,
            homeUrl = "https://live.nicovideo.jp",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_PICARTO,
            nameRes = R.string.live_platform_picarto,
            coverRes = R.drawable.plat_picarto,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "https://picarto.tv/{roomId}",
            tier = LiveTier.A,
            homeUrl = "https://picarto.tv",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_TWITCASTING,
            nameRes = R.string.live_platform_twitcasting,
            coverRes = R.drawable.plat_twitcasting,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "https://twitcasting.tv/{roomId}",
            tier = LiveTier.A,
            homeUrl = "https://twitcasting.tv",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_FC2,
            nameRes = R.string.live_platform_fc2,
            coverRes = R.drawable.plat_fc2,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "https://live.fc2.com/{roomId}/",
            tier = LiveTier.A,
            homeUrl = "https://live.fc2.com",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_STEAM,
            nameRes = R.string.live_platform_steam,
            coverRes = R.drawable.plat_steam,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "https://steamcommunity.com/broadcast/watch/{roomId}",
            tier = LiveTier.A,
            homeUrl = "https://steamcommunity.com",
        ),
        LiveSource(
            key = LiveHttp.PLATFORM_PANDATV,
            nameRes = R.string.live_platform_pandatv,
            coverRes = R.drawable.plat_pandatv,
            parser = LiveParserId.NONE,
            roomUrlTemplate = "https://www.pandalive.co.kr/live/play/{roomId}",
            tier = LiveTier.A,
            homeUrl = "https://www.pandalive.co.kr",
        ),
    )

    /**
     * 切换菜单默认只展示「常用且可发现」的平台：
     * 站内能播 + 同时有推荐列表与关键词搜索。只有播放能力（TikTok / 小红书）、
     * 没有搜索（AcFun）或只能跳浏览器（B 档）的源默认收起，仍可在「管理直播源」里启用，
     * 或打开「显示全部平台」后选择。
     */
    private val FEATURED_KEYS: Set<String> = setOf(
        LiveHttp.PLATFORM_BILIBILI,
        LiveHttp.PLATFORM_DOUYU,
        LiveHttp.PLATFORM_HUYA,
        LiveHttp.PLATFORM_DOUYIN,
        LiveHttp.PLATFORM_KUAISHOU,
        LiveHttp.PLATFORM_YY,
        LiveHttp.PLATFORM_NETEASECC,
        LiveHttp.PLATFORM_TWITCH,
        LiveHttp.PLATFORM_SOOP,
        LiveHttp.PLATFORM_YOUTUBE,
        LiveHttp.PLATFORM_KICK,
        LiveHttp.PLATFORM_CHZZK
    )

    /** 是否是切换菜单默认展示的常用平台。源码仍保留，只是不默认展示。 */
    fun isFeatured(key: String): Boolean = key in FEATURED_KEYS

    /** 全部内置源（含已停用的），直播源管理面板用 */
    fun all(): List<LiveSource> = BUILT_IN

    fun byKey(key: String): LiveSource? = BUILT_IN.firstOrNull { it.key == key }

    /** 找不到就退回第一个内置源 —— 持久化里读到脏 key 也不会让页面崩 */
    fun require(key: String): LiveSource = byKey(key) ?: BUILT_IN.first()

    /** 默认选中的源：优先第一个能在站内播放的，避免默认落在只能跳浏览器的平台上 */
    fun defaultKey(): String = (BUILT_IN.firstOrNull { it.playable } ?: BUILT_IN.first()).key

    /** 房间号 → 房间页地址，未知 key 按第一个内置源处理（与旧行为一致） */
    fun roomUrl(key: String, roomId: String): String = require(key).roomUrl(roomId)

    /** 是否能在站内直接播放（B 档只能跳浏览器） */
    fun isPlayable(key: String): Boolean = require(key).playable

    /**
     * 从全部源里挑出「没被停用」的那批（保持原顺序）；一条都不剩时退回全部，保证菜单永不为空。
     *
     * 注意与 [filterEnabled] 的区别：[filterEnabled] 的参数是启用集合，本函数的参数是停用集合。
     * [LiveSourceStore] 只持久化停用清单，所以那边必须调本函数 —— 2026-12-11 之前的版本把停用
     * 清单错传给 [filterEnabled]，导致开关行为整个反了（关掉反而变启用、默认源变成 B 档平台）。
     */
    fun filterDisabled(disabledKeys: Set<String>): List<LiveSource> {
        val enabled = BUILT_IN.filter { it.key !in disabledKeys }
        return enabled.ifEmpty { BUILT_IN }
    }

    /** 从全部源里挑出启用的那批（保持原顺序）；一条都不剩时退回全部，保证菜单永不为空 */
    fun filterEnabled(enabledKeys: Set<String>): List<LiveSource> {
        val enabled = BUILT_IN.filter { it.key in enabledKeys }
        return enabled.ifEmpty { BUILT_IN }
    }
}
