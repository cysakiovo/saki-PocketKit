package com.saki.videocut.data

import androidx.annotation.StringRes
import com.saki.videocut.HistoryEntry
import com.saki.videocut.R
import java.util.Locale

/** 历史页排序键；展示名走 [labelRes] 资源，数据层不再写死中文 */
enum class HistorySortKey(@StringRes val labelRes: Int) {
    TIME(R.string.vm_history_sort_time),
    DURATION(R.string.vm_history_sort_duration),
    SIZE(R.string.vm_history_sort_size)
}

/** 历史页筛选 / 排序条件 */
data class HistoryQuery(
    /** 来源筛选：Platform.id；空串表示「全部」 */
    val source: String = "",
    val sortKey: HistorySortKey = HistorySortKey.TIME,
    /** true 升序 / false 降序；默认时间降序 */
    val ascending: Boolean = false
)

/** 选排序键：点新键回到降序，再点一次当前键切换升降序 */
fun HistoryQuery.selectSortKey(key: HistorySortKey): HistoryQuery =
    if (sortKey == key) copy(ascending = !ascending) else copy(sortKey = key, ascending = false)

/** 数据里实际出现过的来源（Platform.id），按首次出现顺序去重 */
fun sourceOptions(entries: List<HistoryEntry>): List<String> =
    entries.map { it.platform.trim() }.filter { it.isNotEmpty() }.distinct()

/** 按来源筛选；source 为空串表示全部 */
fun filterBySource(entries: List<HistoryEntry>, source: String): List<HistoryEntry> {
    val target = source.trim()
    if (target.isEmpty()) return entries
    return entries.filter { it.platform.trim() == target }
}

/** 关键词过滤：标题 / 标识 / 作者 / 输入链接任一命中；空串不过滤 */
fun searchByKeyword(entries: List<HistoryEntry>, keyword: String): List<HistoryEntry> {
    val q = keyword.trim().lowercase(Locale.getDefault())
    if (q.isEmpty()) return entries
    return entries.filter {
        it.title.lowercase(Locale.getDefault()).contains(q) ||
            it.bvid.lowercase(Locale.getDefault()).contains(q) ||
            it.ownerName.lowercase(Locale.getDefault()).contains(q) ||
            it.input.lowercase(Locale.getDefault()).contains(q)
    }
}

/** 排序取值；<= 0 视为缺值（时长 / 大小拿不到时存 0，旧存档缺字段也是 0） */
private fun HistoryEntry.sortValue(key: HistorySortKey): Long = when (key) {
    HistorySortKey.TIME -> timestamp
    HistorySortKey.DURATION -> durationSec.toLong()
    HistorySortKey.SIZE -> sizeBytes
}

/**
 * 排序：缺值的条目统一排到最后（不论升降序），其余按 key 升 / 降序。
 * 相同值与缺值之间保持原有相对顺序（sortedWith 是稳定排序）。
 */
fun sortEntries(entries: List<HistoryEntry>, key: HistorySortKey, ascending: Boolean): List<HistoryEntry> {
    val comparator = Comparator<HistoryEntry> { a, b ->
        val va = a.sortValue(key)
        val vb = b.sortValue(key)
        val missingA = va <= 0L
        val missingB = vb <= 0L
        when {
            missingA && missingB -> 0
            missingA -> 1
            missingB -> -1
            else -> if (ascending) va.compareTo(vb) else vb.compareTo(va)
        }
    }
    return entries.sortedWith(comparator)
}

/** 筛选 + 排序 */
fun applyQuery(entries: List<HistoryEntry>, query: HistoryQuery): List<HistoryEntry> =
    sortEntries(filterBySource(entries, query.source), query.sortKey, query.ascending)
