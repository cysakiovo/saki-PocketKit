package com.saki.videocut.ui

import com.saki.videocut.Screen

/**
 * 子页面的返回层级。
 *
 * 应用的 [Screen] 是扁平状态，没有现成的返回栈；这里集中定义「返回上一级」的目标：
 * - 设置 → 首页（保留当前模式与页签）；
 * - 个性化 / 账号 → 设置（它们都只从设置页进入）；
 * - 「我的」→ 从设置进入时回设置，否则回首页（首页引导进入）；
 * - 其它（播放 / 剪辑 / 补帧）→ 首页，与原来的全局返回一致。
 *
 * 系统返回键与各页左上角返回箭头都走同一张表，避免两套行为再次分叉。
 */
object NavRules {
    fun parentOf(screen: Screen, profileFromSettings: Boolean = false): Screen? = when (screen) {
        Screen.Home -> null
        Screen.Settings -> Screen.Home
        Screen.Personalize -> Screen.Settings
        Screen.Account -> Screen.Settings
        Screen.Profile -> if (profileFromSettings) Screen.Settings else Screen.Home
        is Screen.Player, is Screen.Editor, is Screen.Enhance -> Screen.Home
    }
}
