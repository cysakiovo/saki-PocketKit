package com.saki.videocut.data

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.saki.videocut.HistoryEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private fun entry(
    id: String,
    platform: String = "bili",
    durationSec: Int = 60,
    sizeBytes: Long = 0L,
    timestamp: Long = 1L,
    title: String = "标题-$id",
    ownerName: String = "UP-$id",
    input: String = "https://example.com/$id"
) = HistoryEntry(
    input = input,
    bvid = id,
    aid = 0L,
    title = title,
    coverUrl = "",
    ownerName = ownerName,
    durationSec = durationSec,
    pageCount = 1,
    timestamp = timestamp,
    platform = platform,
    sizeBytes = sizeBytes
)

private fun ids(list: List<HistoryEntry>) = list.map { it.bvid }

class HistoryQueryTest {

    private val mixed = listOf(
        entry("a", platform = "bili", timestamp = 300L, durationSec = 120, sizeBytes = 3000L),
        entry("b", platform = "tencent", timestamp = 100L, durationSec = 60, sizeBytes = 1000L),
        entry("c", platform = "bili", timestamp = 200L, durationSec = 300, sizeBytes = 2000L),
        entry("d", platform = "sohu", timestamp = 400L, durationSec = 180, sizeBytes = 4000L)
    )

    @Test
    fun `来源筛选_空串表示全部`() {
        assertEquals(ids(mixed), ids(filterBySource(mixed, "")))
        assertEquals(ids(mixed), ids(filterBySource(mixed, "   ")))
    }

    @Test
    fun `来源筛选_只留指定来源`() {
        assertEquals(listOf("a", "c"), ids(filterBySource(mixed, "bili")))
        assertEquals(listOf("b"), ids(filterBySource(mixed, " tencent ")))
        assertTrue(filterBySource(mixed, "youku").isEmpty())
    }

    @Test
    fun `来源列表_按首次出现顺序去重且不留空串`() {
        val entries = mixed + entry("e", platform = "bili") + entry("f", platform = "  ")
        assertEquals(listOf("bili", "tencent", "sohu"), sourceOptions(entries))
        assertTrue(sourceOptions(emptyList()).isEmpty())
    }

    @Test
    fun `排序_按时间升序与降序`() {
        assertEquals(listOf("b", "c", "a", "d"), ids(sortEntries(mixed, HistorySortKey.TIME, ascending = true)))
        assertEquals(listOf("d", "a", "c", "b"), ids(sortEntries(mixed, HistorySortKey.TIME, ascending = false)))
    }

    @Test
    fun `排序_按时长升序与降序`() {
        assertEquals(listOf("b", "a", "d", "c"), ids(sortEntries(mixed, HistorySortKey.DURATION, ascending = true)))
        assertEquals(listOf("c", "d", "a", "b"), ids(sortEntries(mixed, HistorySortKey.DURATION, ascending = false)))
    }

    @Test
    fun `排序_按视频大小升序与降序`() {
        assertEquals(listOf("b", "c", "a", "d"), ids(sortEntries(mixed, HistorySortKey.SIZE, ascending = true)))
        assertEquals(listOf("d", "a", "c", "b"), ids(sortEntries(mixed, HistorySortKey.SIZE, ascending = false)))
    }

    @Test
    fun `缺值排最后_时长为0或负数升降序都一样`() {
        val entries = listOf(
            entry("zero", durationSec = 0, timestamp = 900L),
            entry("mid", durationSec = 100, timestamp = 500L),
            entry("neg", durationSec = -1, timestamp = 800L),
            entry("big", durationSec = 200, timestamp = 100L)
        )
        assertEquals(listOf("mid", "big", "zero", "neg"), ids(sortEntries(entries, HistorySortKey.DURATION, ascending = true)))
        assertEquals(listOf("big", "mid", "zero", "neg"), ids(sortEntries(entries, HistorySortKey.DURATION, ascending = false)))
    }

    @Test
    fun `缺值排最后_视频大小未知升降序都一样`() {
        val entries = listOf(
            entry("unknown", sizeBytes = 0L, timestamp = 900L),
            entry("small", sizeBytes = 100L, timestamp = 500L),
            entry("large", sizeBytes = 900L, timestamp = 100L)
        )
        assertEquals(listOf("small", "large", "unknown"), ids(sortEntries(entries, HistorySortKey.SIZE, ascending = true)))
        assertEquals(listOf("large", "small", "unknown"), ids(sortEntries(entries, HistorySortKey.SIZE, ascending = false)))
    }

    @Test
    fun `缺值排最后_时间戳缺失也是最后`() {
        val entries = listOf(entry("none", timestamp = 0L), entry("old", timestamp = 10L), entry("new", timestamp = 20L))
        assertEquals(listOf("old", "new", "none"), ids(sortEntries(entries, HistorySortKey.TIME, ascending = true)))
        assertEquals(listOf("new", "old", "none"), ids(sortEntries(entries, HistorySortKey.TIME, ascending = false)))
    }

    @Test
    fun `缺值与相同值之间保持原有相对顺序`() {
        val entries = listOf(
            entry("same1", durationSec = 60),
            entry("missing1", durationSec = 0),
            entry("same2", durationSec = 60),
            entry("missing2", durationSec = 0)
        )
        assertEquals(listOf("same1", "same2", "missing1", "missing2"), ids(sortEntries(entries, HistorySortKey.DURATION, ascending = true)))
        assertEquals(listOf("same1", "same2", "missing1", "missing2"), ids(sortEntries(entries, HistorySortKey.DURATION, ascending = false)))
    }

    @Test
    fun `默认条件是时间降序`() {
        val query = HistoryQuery()
        assertEquals(HistorySortKey.TIME, query.sortKey)
        assertEquals(false, query.ascending)
        assertEquals("", query.source)
        assertEquals(listOf("d", "a", "c", "b"), ids(applyQuery(mixed, query)))
    }

    @Test
    fun `筛选加排序组合`() {
        val biliDesc = HistoryQuery(source = "bili", sortKey = HistorySortKey.TIME, ascending = false)
        assertEquals(listOf("a", "c"), ids(applyQuery(mixed, biliDesc)))
        val biliSizeAsc = HistoryQuery(source = "bili", sortKey = HistorySortKey.SIZE, ascending = true)
        assertEquals(listOf("c", "a"), ids(applyQuery(mixed, biliSizeAsc)))
        val tencentDuration = HistoryQuery(source = "tencent", sortKey = HistorySortKey.DURATION, ascending = false)
        assertEquals(listOf("b"), ids(applyQuery(mixed, tencentDuration)))
        // 筛选后剩下的缺值条目仍然排最后
        val withUnknown = mixed + entry("u", platform = "bili", sizeBytes = 0L, timestamp = 999L)
        assertEquals(listOf("c", "a", "u"), ids(applyQuery(withUnknown, biliSizeAsc)))
    }

    @Test
    fun `点排序键_换键回到降序再点切换升降序`() {
        val start = HistoryQuery(sortKey = HistorySortKey.TIME, ascending = true)
        val switched = start.selectSortKey(HistorySortKey.SIZE)
        assertEquals(HistorySortKey.SIZE, switched.sortKey)
        assertEquals(false, switched.ascending)
        val flipped = switched.selectSortKey(HistorySortKey.SIZE)
        assertEquals(HistorySortKey.SIZE, flipped.sortKey)
        assertEquals(true, flipped.ascending)
        assertEquals(HistorySortKey.DURATION, flipped.selectSortKey(HistorySortKey.DURATION).sortKey)
    }

    @Test
    fun `关键词_命中标题标识作者链接且忽略大小写`() {
        val entries = listOf(
            entry("BV1xx", title = "猫咪日常", ownerName = "橘猫UP", input = "https://b23.tv/abc"),
            entry("BV2yy", title = "Kotlin 教程", ownerName = "码农", input = "https://v.qq.com/x/1")
        )
        assertEquals(listOf("BV1xx"), ids(searchByKeyword(entries, "猫咪")))
        assertEquals(listOf("BV1xx"), ids(searchByKeyword(entries, "bv1XX")))
        assertEquals(listOf("BV2yy"), ids(searchByKeyword(entries, "码农")))
        assertEquals(listOf("BV1xx"), ids(searchByKeyword(entries, "B23.TV")))
        assertTrue(searchByKeyword(entries, "不存在的词").isEmpty())
    }

    @Test
    fun `关键词为空不过滤`() {
        assertEquals(ids(mixed), ids(searchByKeyword(mixed, "")))
        assertEquals(ids(mixed), ids(searchByKeyword(mixed, "   ")))
    }

    @Test
    fun `旧存档缺少新字段也能反序列化`() {
        val legacy = """[
            {"input":"https://b23.tv/1","bvid":"BV1","aid":1,"title":"旧记录","coverUrl":"","ownerName":"UP","durationSec":90,"pageCount":1,"timestamp":1000},
            {"input":"https://v.qq.com/2","bvid":"x2","aid":2,"title":"另一条","coverUrl":"","ownerName":"UP2","durationSec":0,"pageCount":1,"timestamp":2000,"platform":"tencent","sizeBytes":2048}
        ]"""
        val type = object : TypeToken<List<HistoryEntry>>() {}.type
        val list: List<HistoryEntry> = Gson().fromJson(legacy, type)
        assertEquals(2, list.size)
        // 老记录没有 sizeBytes：Gson 留 0，HistoryStore.load() 再兜底，不会炸
        assertEquals(0L, list[0].sizeBytes)
        assertEquals("BV1", list[0].bvid)
        assertEquals(90, list[0].durationSec)
        assertEquals(2048L, list[1].sizeBytes)
        assertEquals("tencent", list[1].platform)
        // 缺大小的老记录排序时排最后
        assertEquals(listOf("x2", "BV1"), ids(sortEntries(list, HistorySortKey.SIZE, ascending = true)))
    }
}
