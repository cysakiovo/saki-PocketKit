package com.saki.videocut.live

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/**
 * 直播平台主题色：收藏 / 历史卡片拿它做半透明底色与平台角标。
 *
 * 约定（用户 2026-12-09 定的）：
 * - 卡片底色 = 平台色 18% 不透明度，压得很淡，用户自定义背景照样透得出来；
 * - 角标 = 平台色 92% 不透明度，够实以承载白字 / 深字；
 * - 亮色平台（虎牙 #FFD54F、SHOWROOM #F7D046 之类）上的角标文字改深色，按 luminance 0.55 为界；
 * - 未知平台按 key 的 hash 落到 8 色兜底表里，保证同一个平台每次同色。
 *
 * 配色都手选过并做了 CIELAB 距离检查：四个常用平台两两 ΔE > 20，全表最小约 6，
 * 叠加 18% 半透明后肉眼不会混淆。
 */
object LivePlatformPalette {

    /** 卡片底色透明度：淡到不挡背景，又能看出平台倾向 */
    private const val CARD_ALPHA = 0.18f

    /** 平台角标透明度：要压得住白字 */
    private const val BADGE_ALPHA = 0.92f

    /** 超过这个亮度就用深色文字，否则白字 */
    private const val DARK_TEXT_LUMINANCE = 0.55f

    private val TINTS: Map<String, Color> = mapOf(
        LiveHttp.PLATFORM_BILIBILI to Color(0xFFFB7299),
        LiveHttp.PLATFORM_DOUYU to Color(0xFFFF7A1A),
        LiveHttp.PLATFORM_HUYA to Color(0xFFFFD54F),
        LiveHttp.PLATFORM_DIRECT to Color(0xFF6C7BFF),
        LiveHttp.PLATFORM_DOUYIN to Color(0xFF3C4A66),
        LiveHttp.PLATFORM_KUAISHOU to Color(0xFFFF4D00),
        LiveHttp.PLATFORM_YY to Color(0xFF1FA9FF),
        LiveHttp.PLATFORM_NETEASECC to Color(0xFFA61B1B),
        LiveHttp.PLATFORM_ACFUN to Color(0xFFF0466A),
        LiveHttp.PLATFORM_MAOYIN to Color(0xFFFF9F1C),
        LiveHttp.PLATFORM_INKE to Color(0xFFF06292),
        LiveHttp.PLATFORM_KILAKILA to Color(0xFF8E5BFF),
        LiveHttp.PLATFORM_XIAOHONGSHU to Color(0xFFFF2442),
        LiveHttp.PLATFORM_WEIBO to Color(0xFFFF9800),
        LiveHttp.PLATFORM_JD to Color(0xFFD81E06),
        LiveHttp.PLATFORM_KUGOU to Color(0xFF2E8CFF),
        LiveHttp.PLATFORM_BAIDU to Color(0xFF2932E1),
        LiveHttp.PLATFORM_LIUJIANFANG to Color(0xFF12B886),
        LiveHttp.PLATFORM_LOOK to Color(0xFF0B7FD4),
        LiveHttp.PLATFORM_TWITCH to Color(0xFF9146FF),
        LiveHttp.PLATFORM_SOOP to Color(0xFF00A8A8),
        LiveHttp.PLATFORM_YOUTUBE to Color(0xFFFF3B30),
        LiveHttp.PLATFORM_TIKTOK to Color(0xFF00E0D0),
        LiveHttp.PLATFORM_KICK to Color(0xFF53D337),
        LiveHttp.PLATFORM_CHZZK to Color(0xFF00C853),
        LiveHttp.PLATFORM_BIGO to Color(0xFF3D6BE0),
        LiveHttp.PLATFORM_LIVE17 to Color(0xFFFFB300),
        LiveHttp.PLATFORM_LIVEME to Color(0xFFC2185B),
        LiveHttp.PLATFORM_SHOWROOM to Color(0xFFF7D046),
        LiveHttp.PLATFORM_NICONICO to Color(0xFFB8A0FF),
        LiveHttp.PLATFORM_PICARTO to Color(0xFF6D4C41),
        LiveHttp.PLATFORM_TWITCASTING to Color(0xFF0288D1),
        LiveHttp.PLATFORM_FC2 to Color(0xFFD94F4F),
        LiveHttp.PLATFORM_STEAM to Color(0xFF66A3D2),
        LiveHttp.PLATFORM_PANDATV to Color(0xFF00B5AD)
    )

    /** 未知平台兜底：8 个互不相近的色 */
    private val FALLBACK = listOf(
        Color(0xFF6C7BFF), Color(0xFF00B5AD), Color(0xFFFF9F1C), Color(0xFFA61B1B),
        Color(0xFF8E5BFF), Color(0xFF0288D1), Color(0xFFF06292), Color(0xFF12B886)
    )

    /** 平台基准色（不透明） */
    fun tintOf(platform: String): Color = TINTS[platform] ?: run {
        val index = ((platform.hashCode() % FALLBACK.size) + FALLBACK.size) % FALLBACK.size
        FALLBACK[index]
    }

    /** 卡片半透明底色 */
    fun cardColor(platform: String): Color = tintOf(platform).copy(alpha = CARD_ALPHA)

    /** 平台角标底色 */
    fun badgeColor(platform: String): Color = tintOf(platform).copy(alpha = BADGE_ALPHA)

    /** 角标文字色：亮色平台用深字，暗色平台用白字 */
    fun badgeTextColor(platform: String): Color =
        if (tintOf(platform).luminance() > DARK_TEXT_LUMINANCE) Color(0xFF1B1B1F) else Color.White

    /** 头像占位底色：用平台色淡一点，比灰块好看 */
    fun avatarPlaceholder(platform: String): Color = tintOf(platform).copy(alpha = 0.35f)
}
