package com.saki.videocut.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.saki.videocut.R
import com.saki.videocut.model.Platform

/** 平台本地化名称的资源 id（model 层不依赖 R，映射放在 UI 层）。 */
@StringRes
fun Platform.nameRes(): Int = when (this) {
    Platform.BILI -> R.string.app_platform_bili
    Platform.DOUYIN -> R.string.app_platform_douyin
    Platform.QINGTAO -> R.string.app_platform_qingtao
    Platform.KUAISHOU -> R.string.app_platform_kuaishou
    Platform.WECHAT_CHANNELS -> R.string.app_platform_channels
    Platform.HAOKAN -> R.string.app_platform_haokan
    Platform.QUANMIN -> R.string.app_platform_quanmin
    Platform.PIPIXIA -> R.string.app_platform_pipixia
    Platform.MIAOPAI -> R.string.app_platform_miaopai
    Platform.ACFUN -> R.string.app_platform_acfun
    Platform.ZHIHU -> R.string.app_platform_zhihu
    Platform.CCTV -> R.string.app_platform_cctv
    Platform.FANQIE -> R.string.app_platform_fanqie
    Platform.HONGGUO -> R.string.app_platform_hongguo
    Platform.XIGUA -> R.string.app_platform_xigua
    Platform.WEIBO -> R.string.app_platform_weibo
    Platform.XHS -> R.string.app_platform_xhs
    Platform.TENCENT -> R.string.app_platform_tencent
    Platform.IQIYI -> R.string.app_platform_iqiyi
    Platform.YOUKU -> R.string.app_platform_youku
    Platform.MGTV -> R.string.app_platform_mgtv
    Platform.SOHU -> R.string.app_platform_sohu
    Platform.YOUTUBE -> R.string.app_platform_youtube
    Platform.TWITTER -> R.string.app_platform_twitter
    Platform.TIKTOK -> R.string.app_platform_tiktok
    Platform.INSTAGRAM -> R.string.app_platform_instagram
    Platform.FACEBOOK -> R.string.app_platform_facebook
    Platform.VIMEO -> R.string.app_platform_vimeo
    Platform.GENERIC -> R.string.app_platform_generic
}

/** 平台本地化显示名；UI 一律用它，不要直接用 Platform.label（那是英文技术名）。 */
@Composable
fun Platform.displayName(): String = stringResource(nameRes())

/** 角标短名：ASCII 平台用固定缩写，其余取本地化名首字。 */
@Composable
fun Platform.shortName(): String = when (this) {
    Platform.BILI -> "B"
    Platform.YOUTUBE -> "YT"
    Platform.TWITTER -> "X"
    Platform.TIKTOK -> "TT"
    Platform.INSTAGRAM -> "IG"
    Platform.FACEBOOK -> "FB"
    Platform.VIMEO -> "V"
    Platform.ACFUN -> "A"
    else -> displayName().take(1).ifBlank { "?" }
}
