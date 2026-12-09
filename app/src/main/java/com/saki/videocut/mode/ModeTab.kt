package com.saki.videocut.mode

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes

/**
 * S0 契约：单个模式内的底栏项。每个模式恰好三项。
 * iconSelected 默认复用 icon，需要「选中变实心」时再单独给图。
 */
data class ModeTab(
    val id: String,
    @StringRes val label: Int,
    @DrawableRes val icon: Int,
    @DrawableRes val iconSelected: Int = icon
)
