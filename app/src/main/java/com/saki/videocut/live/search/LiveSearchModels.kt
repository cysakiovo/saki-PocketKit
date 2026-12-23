package com.saki.videocut.live.search

/**
 * 直播检索的 UI 模型。
 * 共享模型在 kernel-api 的 `com.saki.videocut.live`；这里保留原包名别名，减少界面层改动。
 */
typealias LiveAreaItem = com.saki.videocut.live.LiveAreaItem
typealias LiveAreaGroup = com.saki.videocut.live.LiveAreaGroup
typealias LiveSearchPage = com.saki.videocut.live.LivePage

/** 一次检索的目标：关键词（主播 / 房间名 / 标签）或某个分区。 */
sealed interface LiveSearchTarget {
    data class Keyword(val keyword: String) : LiveSearchTarget
    data class Area(val item: LiveAreaItem) : LiveSearchTarget
}
