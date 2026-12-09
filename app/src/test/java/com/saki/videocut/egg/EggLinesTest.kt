package com.saki.videocut.egg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * S3：彩蛋取词单测。
 *
 * 纯 JVM 测试，不依赖 Robolectric：四语言资源完整性直接读源 XML 校验。
 * 断言消息用英文，避免 Kotlin 源码里出现硬编码文案。
 */
class EggLinesTest {

    // ---------- 场景契约 ----------

    @Test
    fun textRes_mapsEverySceneToDistinctResource() {
        val seen = mutableSetOf<Int>()
        for (scene in EggScene.entries) {
            val res = EggLines.textRes(scene)
            assertNotEquals("no resource for ${scene.name}", 0, res)
            assertTrue("resource reused by ${scene.name}", seen.add(res))
        }
        assertEquals(SCENE_COUNT, seen.size)
    }

    @Test
    fun resName_matchesEggPrefixAndKey() {
        for (scene in EggScene.entries) {
            assertEquals("egg_" + scene.key, EggLines.resName(scene))
        }
    }

    @Test
    fun sceneKeys_areUniqueAndResourceFriendly() {
        val keys = EggScene.entries.map { it.key }
        assertEquals(SCENE_COUNT, keys.size)
        assertEquals("duplicate scene key", keys.size, keys.toSet().size)
        for (key in keys) {
            assertTrue("bad key: $key", Regex("[a-z][a-z0-9_]*").matches(key))
        }
    }

    @Test
    fun parseFailScenesRequireReason() {
        assertTrue(EggScene.PARSE_FAIL_A.hasReason)
        assertTrue(EggScene.PARSE_FAIL_B.hasReason)
        val others = EggScene.entries.filter { it != EggScene.PARSE_FAIL_A && it != EggScene.PARSE_FAIL_B }
        assertEquals(SCENE_COUNT - 2, others.size)
        assertTrue("only parse-fail scenes need a reason", others.none { it.hasReason })
    }

    // ---------- 四语言资源 ----------

    @Test
    fun stringsEgg_allLanguagesContainEveryKey() {
        val base = stringsOf("values/strings_egg.xml")
        // 除 12 个场景梗外还允许附加文案（如 egg_hidden_seven_taps）
        assertTrue("base key count", base.size >= SCENE_COUNT)
        for (dir in LANGUAGE_DIRS) {
            val strings = stringsOf("$dir/strings_egg.xml")
            assertEquals("keys in $dir", base.keys.toList(), strings.keys.toList())
            for (scene in EggScene.entries) {
                val name = EggLines.resName(scene)
                assertTrue("blank value: $dir/$name", strings.getValue(name).isNotBlank())
            }
        }
    }

    @Test
    fun stringsEgg_haveNoPlaceholderLeftovers() {
        for (dir in LANGUAGE_DIRS) {
            for ((name, text) in stringsOf("$dir/strings_egg.xml")) {
                assertTrue("placeholder in $dir/$name: $text", !text.contains("%"))
                assertTrue("dangling ref in $dir/$name: $text", !text.contains("@string/"))
                assertTrue("template marker in $dir/$name: $text", !text.contains("{"))
            }
        }
    }

    @Test
    fun stringsEgg_englishHasNoCjkCharacters() {
        for ((name, text) in stringsOf("values-en/strings_egg.xml")) {
            assertTrue("cjk in $name: $text", text.none { isCjk(it) })
        }
    }

    @Test
    fun stringsEgg_japaneseContainsKana() {
        val japanese = stringsOf("values-ja/strings_egg.xml")
        val withKana = japanese.values.count { text -> text.any { it in '\u3040'..'\u30ff' } }
        assertTrue("kana lines=$withKana", withKana >= 8)
    }

    // ---------- 两行文案 ----------

    @Test
    fun withReason_putsReasonOnSecondLine() {
        val text = EggLines.withReason(EGG, REASON)
        val lines = text.split("\n")
        assertEquals("line count", 2, lines.size)
        assertEquals(EGG, lines[0])
        assertEquals(REASON, lines[1])
    }

    @Test
    fun withReason_blankReasonKeepsSingleLine() {
        assertEquals(EGG, EggLines.withReason(EGG, ""))
        assertEquals(EGG, EggLines.withReason(EGG, "   "))
    }

    // ---------- 工具方法 ----------

    private fun isCjk(ch: Char): Boolean {
        return ch in '\u3040'..'\u30ff' ||
            ch in '\u3400'..'\u4dbf' ||
            ch in '\u4e00'..'\u9fff' ||
            ch in '\uf900'..'\ufaff'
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

    /** 解析文件里所有 string 节点，返回 名称 -> 文本。 */
    private fun stringsOf(relPath: String): Map<String, String> {
        val text = resFile(relPath).readText()
        val regex = Regex("""<string\s+name="([^"]+)"\s*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
        val result = LinkedHashMap<String, String>()
        for (match in regex.findAll(text)) {
            result[match.groupValues[1]] = match.groupValues[2].trim()
        }
        return result
    }

    private companion object {
        const val SCENE_COUNT = 12
        const val EGG = "egg-line"
        const val REASON = "reason-line"

        val LANGUAGE_DIRS = listOf("values", "values-en", "values-ja", "values-zh-rTW")
    }
}
