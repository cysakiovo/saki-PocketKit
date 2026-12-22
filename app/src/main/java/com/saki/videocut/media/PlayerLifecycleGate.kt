package com.saki.videocut.media

/**
 * 页面生命周期与播放器「自动暂停 / 自动恢复」策略（纯 Kotlin，无 Android 依赖，便于单测）。
 *
 * 规则：
 * - 生命周期 ON_STOP：只有当播放器此刻 `playWhenReady == true` 时才标记为「自动暂停」并让调用方暂停；
 *   用户已经手动暂停（`playWhenReady == false`）则什么都不记，后续 ON_START 不会自动恢复。
 * - 生命周期 ON_START：只有存在「自动暂停」标记时才让调用方恢复播放，并且只恢复一次。
 * - 用户手动播放 / 暂停（含 PlayerView 控制条、直播页自绘按钮）调用 [onUserPlayWhenReady]，
 *   立即清掉「自动暂停」标记，避免用户手动暂停后被生命周期误恢复。
 * - 重复 ON_STOP（多窗口 / 生命周期回调抖动）不会清掉已经记下的自动暂停标记。
 */
class PlayerLifecycleGate {

    private var stopped = false
    private var autoPaused = false

    /**
     * 生命周期进入后台（ON_STOP）。
     * @param playWhenReady 当前播放器是否处于「准备播放 / 正在播放」
     * @return true 表示调用方应执行暂停；false 表示无需暂停（也没记自动暂停）
     */
    fun onStop(playWhenReady: Boolean): Boolean {
        if (stopped) return false
        stopped = true
        autoPaused = playWhenReady
        return playWhenReady
    }

    /**
     * 生命周期回到前台（ON_START）。
     * @return true 表示调用方应把 playWhenReady 设回 true（仅限 ON_STOP 时确实在播的情况）
     */
    fun onStart(): Boolean {
        if (!stopped) return false
        stopped = false
        val resume = autoPaused
        autoPaused = false
        return resume
    }

    /**
     * 用户手动改变了播放 / 暂停状态（UI 点击、通知栏控制等）。
     * 清掉「自动暂停」标记：用户手动暂停后，切回前台不应自动恢复。
     */
    @Suppress("UNUSED_PARAMETER")
    fun onUserPlayWhenReady(playWhenReady: Boolean) {
        autoPaused = false
    }
}
