package com.saki.videocut.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.saki.videocut.R
import com.saki.videocut.model.Platform

/**
 * 平台固定配色，未收录的平台统一用灰色。
 */
fun platformColor(id: String): Color = when (id) {
    "bili" -> Color(0xFFFB7299)
    "kuaishou" -> Color(0xFFFF5000)
    "douyin" -> Color(0xFF161823)
    "tencent" -> Color(0xFF0A80EC)
    "iqiyi" -> Color(0xFF00BE06)
    "youku" -> Color(0xFF1E6FFF)
    "mgtv" -> Color(0xFFFF7A00)
    "sohu" -> Color(0xFFD92B2B)
    "weibo" -> Color(0xFFE6162D)
    "xhs" -> Color(0xFFFF2442)
    "youtube" -> Color(0xFFFF0000)
    "twitter" -> Color(0xFF1D9BF0)
    "tiktok" -> Color(0xFF010101)
    "instagram" -> Color(0xFFE1306C)
    "facebook" -> Color(0xFF1877F2)
    "vimeo" -> Color(0xFF1AB7EA)
    "cctv" -> Color(0xFFC8161D)
    "pipixia" -> Color(0xFFFF5C5C)
    "acfun" -> Color(0xFFFD4C5D)
    "zhihu" -> Color(0xFF0066FF)
    "haokan" -> Color(0xFF3A8BFF)
    "generic" -> Color(0xFF8A8F99)
    else -> Color(0xFF6B7280)
}

/**
 * 平台缩写（1~2 个字符），用于小徽标。
 */
fun platformShort(p: Platform): String = when (p.id) {
    "bili" -> "B"
    "kuaishou" -> "快"
    "douyin" -> "抖"
    "tencent" -> "腾"
    "iqiyi" -> "爱"
    "youku" -> "优"
    "mgtv" -> "芒"
    "sohu" -> "搜"
    "weibo" -> "微"
    "xhs" -> "红"
    "youtube" -> "YT"
    "twitter" -> "X"
    "tiktok" -> "TT"
    "instagram" -> "IG"
    "facebook" -> "FB"
    "vimeo" -> "V"
    "cctv" -> "央"
    "pipixia" -> "皮"
    "acfun" -> "A"
    "zhihu" -> "知"
    "haokan" -> "好"
    "generic" -> "网"
    else -> p.label.take(1).ifBlank { "?" }
}

/**
 * 平台图标资源（res/drawable-nodpi/plat_<id>.png）。
 * 未收录 id（如暂无真实图标的 fanqie）统一回落到通用图标 plat_generic。
 */
fun platformIconRes(id: String): Int = when (id) {
    "bili" -> R.drawable.plat_bili
    "douyin" -> R.drawable.plat_douyin
    "qingtao" -> R.drawable.plat_qingtao
    "kuaishou" -> R.drawable.plat_kuaishou
    "channels" -> R.drawable.plat_channels
    "haokan" -> R.drawable.plat_haokan
    "quanmin" -> R.drawable.plat_quanmin
    "pipixia" -> R.drawable.plat_pipixia
    "miaopai" -> R.drawable.plat_miaopai
    "acfun" -> R.drawable.plat_acfun
    "zhihu" -> R.drawable.plat_zhihu
    "cctv" -> R.drawable.plat_cctv
    "hongguo" -> R.drawable.plat_hongguo
    "xigua" -> R.drawable.plat_xigua
    "weibo" -> R.drawable.plat_weibo
    "xhs" -> R.drawable.plat_xhs
    "tencent" -> R.drawable.plat_tencent
    "iqiyi" -> R.drawable.plat_iqiyi
    "youku" -> R.drawable.plat_youku
    "mgtv" -> R.drawable.plat_mgtv
    "sohu" -> R.drawable.plat_sohu
    "youtube" -> R.drawable.plat_youtube
    "twitter" -> R.drawable.plat_twitter
    "tiktok" -> R.drawable.plat_tiktok
    "instagram" -> R.drawable.plat_instagram
    "facebook" -> R.drawable.plat_facebook
    "vimeo" -> R.drawable.plat_vimeo
    else -> R.drawable.plat_generic
}

/**
 * 平台小徽标：各平台真实 App 图标，圆角裁切。
 */
@Composable
fun PlatformBadge(platform: Platform, size: Dp = 20.dp, modifier: Modifier = Modifier) {
    Image(
        painter = painterResource(platformIconRes(platform.id)),
        contentDescription = platform.label,
        contentScale = ContentScale.Crop,
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.28f))
    )
}
