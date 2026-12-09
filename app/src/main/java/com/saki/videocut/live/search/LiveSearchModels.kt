package com.saki.videocut.live.search

import com.saki.videocut.live.LiveCard

/**
 * 一个可选分区。
 *
 * 三个平台的「分区」粒度不一样，这里统一成两层：
 * - B 站：[group] 是一级分区（网游 / 手游 …），[parentId] 是 parent_area_id，[id] 是二级分区 area_id；
 * - 斗鱼：[group] 是一级分类（网游竞技 …），[parentId] 是 cid1，[id] 是 cid2；
 * - 虎牙：[group] 为空串（首页只有扁平的游戏标签），[parentId] 与 [id] 都是 gameId。
 */
data class LiveAreaItem(
    val id: String,
    val name: String,
    val group: String = "",
    val parentId: String = ""
)

/** 分区面板里的一组分区；[name] 为空表示不显示分组标题。 */
data class LiveAreaGroup(
    val name: String,
    val areas: List<LiveAreaItem>
)

/** 一次检索的目标：关键词（主播 / 房间名 / 标签）或某个分区。 */
sealed interface LiveSearchTarget {
    data class Keyword(val keyword: String) : LiveSearchTarget

    data class Area(val item: LiveAreaItem) : LiveSearchTarget
}

/** 一页检索结果。[hasMore] 由各平台自己判断，判断不出来时按「已到末页」处理，避免无限拉。 */
data class LiveSearchPage(
    val cards: List<LiveCard>,
    val hasMore: Boolean
)
