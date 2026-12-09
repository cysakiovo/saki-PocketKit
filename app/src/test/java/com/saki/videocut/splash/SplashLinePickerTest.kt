package com.saki.videocut.splash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * S2：开屏短句选句器单测。
 *
 * 纯 JVM 测试，不依赖 Robolectric：句库字数直接读源 XML 校验，
 * 选句行为只依赖 [SplashLinePicker] 的纯逻辑。
 * 断言消息用英文，避免 Kotlin 源码里出现硬编码文案。
 */
class SplashLinePickerTest {

    private val general = listOf("g0", "g1", "g2", "g3")

    private val byPeriod = mapOf(
        DayPeriod.EARLY_MORNING to listOf("e0", "e1"),
        DayPeriod.MORNING to listOf("m0", "m1", "m2"),
        DayPeriod.NOON to listOf("n0", "n1"),
        DayPeriod.AFTERNOON to listOf("a0", "a1"),
        DayPeriod.EVENING to listOf("v0", "v1"),
        DayPeriod.LATE_NIGHT to listOf("l0", "l1"),
    )

    // ---------- 时段边界 ----------

    @Test
    fun periodOf_coversBoundaryHours() {
        assertEquals(DayPeriod.LATE_NIGHT, SplashLinePicker.periodOf(4))
        assertEquals(DayPeriod.EARLY_MORNING, SplashLinePicker.periodOf(5))
        assertEquals(DayPeriod.EARLY_MORNING, SplashLinePicker.periodOf(8))
        assertEquals(DayPeriod.MORNING, SplashLinePicker.periodOf(9))
        assertEquals(DayPeriod.MORNING, SplashLinePicker.periodOf(11))
        assertEquals(DayPeriod.NOON, SplashLinePicker.periodOf(12))
        assertEquals(DayPeriod.NOON, SplashLinePicker.periodOf(13))
        assertEquals(DayPeriod.AFTERNOON, SplashLinePicker.periodOf(14))
        assertEquals(DayPeriod.AFTERNOON, SplashLinePicker.periodOf(17))
        assertEquals(DayPeriod.EVENING, SplashLinePicker.periodOf(18))
        assertEquals(DayPeriod.EVENING, SplashLinePicker.periodOf(22))
        assertEquals(DayPeriod.LATE_NIGHT, SplashLinePicker.periodOf(23))
        assertEquals(DayPeriod.LATE_NIGHT, SplashLinePicker.periodOf(0))
    }

    @Test
    fun periodOf_outOfRangeHourFoldsBack() {
        assertEquals(DayPeriod.LATE_NIGHT, SplashLinePicker.periodOf(24))
        assertEquals(DayPeriod.LATE_NIGHT, SplashLinePicker.periodOf(25))
        assertEquals(DayPeriod.MORNING, SplashLinePicker.periodOf(33))
        assertEquals(DayPeriod.LATE_NIGHT, SplashLinePicker.periodOf(-1))
        assertEquals(DayPeriod.EARLY_MORNING, SplashLinePicker.periodOf(-19))
        assertEquals(DayPeriod.LATE_NIGHT, SplashLinePicker.periodOf(-24))
        assertTrue(SplashLinePicker.periodOf(Int.MIN_VALUE) in DayPeriod.entries)
        assertTrue(SplashLinePicker.periodOf(Int.MAX_VALUE) in DayPeriod.entries)
    }

    @Test
    fun periodOf_isPeriodicOverFullDay() {
        for (hour in 0..23) {
            val base = SplashLinePicker.periodOf(hour)
            assertEquals(base, SplashLinePicker.periodOf(hour + 24))
            assertEquals(base, SplashLinePicker.periodOf(hour - 24))
            assertEquals(base, SplashLinePicker.periodOf(hour + 24 * 365))
        }
    }

    // ---------- 选句稳定性 ----------

    @Test
    fun pick_sameSeedProducesSameSequence() {
        assertEquals(pickSequence(42), pickSequence(42))
    }

    @Test
    fun pick_differentSeedsCoverMoreThanOneSequence() {
        val sequences = (0 until 40).map { pickSequence(it).toList() }.toSet()
        assertTrue("distinct sequences: ${sequences.size}", sequences.size > 1)
    }

    @Test
    fun pick_neverRepeatsPreviousLine() {
        val rnd = Random(7)
        var last: String? = null
        repeat(200) {
            val line = SplashLinePicker.pick(20, general, byPeriod, last, rnd)
            assertNotEquals(last, line)
            last = line
        }
    }

    // ---------- 空库与退化输入 ----------

    @Test
    fun pick_emptyPeriodPoolFallsBackToGeneral() {
        val rnd = Random(3)
        repeat(50) {
            val line = SplashLinePicker.pick(9, general, emptyMap(), null, rnd, timeChance = 1f)
            assertTrue("unexpected line: $line", line in general)
        }
    }

    @Test(timeout = 2_000L)
    fun pick_singleLinePoolDoesNotLoop() {
        val single = listOf("only")
        assertEquals("only", SplashLinePicker.pick(9, single, emptyMap(), "only", Random(1), timeChance = 0f))
        val onlyPeriod = mapOf(DayPeriod.MORNING to single)
        assertEquals("only", SplashLinePicker.pick(9, emptyList(), onlyPeriod, "only", Random(1), timeChance = 1f))
    }

    @Test
    fun pick_emptyPoolsReturnEmptyString() {
        val rnd = Random(1)
        assertEquals("", SplashLinePicker.pick(9, emptyList(), emptyMap(), null, rnd))
        assertEquals("", SplashLinePicker.pick(9, emptyList(), emptyMap(), "x", rnd, timeChance = 1f))
        assertEquals("", SplashLinePicker.pick(23, emptyList(), byPeriod.mapValues { emptyList() }, null, rnd))
    }

    @Test
    fun pick_lastLineNotInPoolIsIgnored() {
        val rnd = Random(11)
        repeat(50) {
            val line = SplashLinePicker.pick(9, general, byPeriod, "not-in-pool", rnd, timeChance = 0f)
            assertTrue("unexpected line: $line", line in general)
        }
    }

    // ---------- 时段概率 ----------

    @Test
    fun pick_timeChanceZeroAlwaysUsesGeneralPool() {
        val rnd = Random(11)
        repeat(80) {
            val line = SplashLinePicker.pick(9, general, byPeriod, null, rnd, timeChance = 0f)
            assertTrue("unexpected line: $line", line in general)
        }
    }

    @Test
    fun pick_timeChanceOneAlwaysUsesPeriodPool() {
        val rnd = Random(11)
        repeat(80) { i ->
            val hour = i % 24
            val line = SplashLinePicker.pick(hour, general, byPeriod, null, rnd, timeChance = 1f)
            val pool = byPeriod.getValue(SplashLinePicker.periodOf(hour))
            assertTrue("hour=$hour line=$line", line in pool)
        }
    }

    @Test
    fun pick_timeChanceOutOfRangeIsClamped() {
        val rnd = Random(5)
        repeat(40) {
            assertTrue(SplashLinePicker.pick(9, general, byPeriod, null, rnd, timeChance = -5f) in general)
            val morning = byPeriod.getValue(DayPeriod.MORNING)
            assertTrue(SplashLinePicker.pick(9, general, byPeriod, null, rnd, timeChance = 9f) in morning)
        }
    }

    // ---------- 下标级纯函数 ----------

    @Test
    fun pickIndex_staysInRangeAndAvoidsLast() {
        for (seed in 0 until 200) {
            val rnd = Random(seed)
            repeat(10) {
                val index = SplashLinePicker.pickIndex(5, 2, rnd)
                assertTrue("index=$index", index in 0..4)
                assertNotEquals(2, index)
            }
        }
    }

    @Test
    fun pickIndex_handlesDegenerateSizes() {
        val rnd = Random(1)
        assertEquals(0, SplashLinePicker.pickIndex(0, 0, rnd))
        assertEquals(0, SplashLinePicker.pickIndex(-3, 1, rnd))
        assertEquals(0, SplashLinePicker.pickIndex(1, 0, rnd))
        assertEquals(0, SplashLinePicker.pickIndex(1, 7, rnd))
    }

    @Test
    fun pickIndex_outOfRangeLastIndexIsIgnored() {
        for (seed in 0 until 100) {
            val rnd = Random(seed)
            assertTrue(SplashLinePicker.pickIndex(3, -1, rnd) in 0..2)
            assertTrue(SplashLinePicker.pickIndex(3, 3, rnd) in 0..2)
            assertTrue(SplashLinePicker.pickIndex(3, 99, rnd) in 0..2)
        }
    }

    @Test
    fun pickIndex_avoidsSlotButCoversAllOthers() {
        val rnd = Random(2024)
        val seen = sortedSetOf<Int>()
        repeat(500) { seen.add(SplashLinePicker.pickIndex(3, 1, rnd)) }
        assertEquals(listOf(0, 2), seen.toList())
    }

    // ---------- 句库字数（S2 验收项） ----------

    @Test
    fun splashArrays_haveExpectedSize() {
        val arrays = arraysOf("values/strings_splash.xml")
        val generalSize = arrays.getValue(ARRAY_GENERAL).size
        assertTrue("general pool size=$generalSize", generalSize in 20..30)
        for (name in PERIOD_ARRAYS) {
            val size = arrays.getValue(name).size
            assertTrue("$name size=$size", size in 3..5)
        }
    }

    @Test
    fun splashArrays_sameKeysInEveryLanguage() {
        val base = arraysOf("values/strings_splash.xml").keys.toList()
        assertEquals(7, base.size)
        for (dir in LANGUAGE_DIRS) {
            assertEquals("keys in $dir", base, arraysOf("$dir/strings_splash.xml").keys.toList())
        }
    }

    @Test
    fun splashArrays_respectLengthLimits() {
        for ((dir, limit) in LENGTH_LIMITS) {
            val arrays = arraysOf("$dir/strings_splash.xml")
            for ((name, lines) in arrays) {
                for (line in lines) {
                    assertTrue("blank line in $dir/$name", line.isNotBlank())
                    assertTrue(
                        "too long (${line.length}>$limit) in $dir/$name: $line",
                        line.length <= limit,
                    )
                }
            }
        }
    }

    @Test
    fun splashArrays_haveNoDuplicateLineInsidePool() {
        for (dir in LANGUAGE_DIRS) {
            val arrays = arraysOf("$dir/strings_splash.xml")
            for ((name, lines) in arrays) {
                assertEquals("duplicate line in $dir/$name", lines.size, lines.toSet().size)
            }
        }
    }

    // ---------- 工具方法 ----------

    private fun pickSequence(seed: Int): List<String> {
        val rnd = Random(seed)
        val out = mutableListOf<String>()
        var last: String? = null
        repeat(60) { i ->
            val line = SplashLinePicker.pick(i % 24, general, byPeriod, last, rnd)
            out.add(line)
            last = line
        }
        return out
    }

    /** 定位 app/src/main/res 下的资源文件；单测工作目录可能是仓库根、app 模块或 res 目录。 */
    private fun resFile(relPath: String): File {
        val candidates = listOf(
            File(relPath),
            File("src/main/res/$relPath"),
            File("app/src/main/res/$relPath"),
            File("../app/src/main/res/$relPath"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: throw AssertionError("resource not found: $relPath, tried ${candidates.map { it.absolutePath }}")
    }

    /** 解析文件里所有 string-array，返回 名称 -> 条目列表。 */
    private fun arraysOf(relPath: String): Map<String, List<String>> {
        val text = resFile(relPath).readText()
        val arrayRegex = Regex("""<string-array\s+name="([^"]+)"\s*>(.*?)</string-array>""", RegexOption.DOT_MATCHES_ALL)
        val itemRegex = Regex("""<item>(.*?)</item>""", RegexOption.DOT_MATCHES_ALL)
        val result = LinkedHashMap<String, List<String>>()
        for (match in arrayRegex.findAll(text)) {
            val items = itemRegex.findAll(match.groupValues[2]).map { unescape(it.groupValues[1].trim()) }.toList()
            result[match.groupValues[1]] = items
        }
        return result
    }

    /** 还原句库里实际用到的 XML 转义（内容审查已确认无引号类转义）。 */
    private fun unescape(raw: String): String {
        return raw
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
    }

    private companion object {
        const val ARRAY_GENERAL = "splash_lines_general"

        val PERIOD_ARRAYS = listOf(
            "splash_lines_early_morning",
            "splash_lines_morning",
            "splash_lines_noon",
            "splash_lines_afternoon",
            "splash_lines_evening",
            "splash_lines_late_night",
        )

        val LANGUAGE_DIRS = listOf("values", "values-en", "values-ja", "values-zh-rTW")

        /** 简中与繁中一句 ≤14 字，英文 ≤60 字符，日文 ≤28 字。 */
        val LENGTH_LIMITS = listOf(
            "values" to 14,
            "values-zh-rTW" to 14,
            "values-en" to 60,
            "values-ja" to 28,
        )
    }
}
