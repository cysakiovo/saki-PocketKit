// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 saki-LinkDeck contributors
package com.saki.videocut.photo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [BatchRename] 的纯 JVM 单测。
 *
 * 全部是字符串运算，不碰文件系统，所以不需要 Robolectric。
 */
class BatchRenameTest {

    private val day = "20261209"

    // ---------- apply：占位符 ----------

    @Test
    fun apply_replacesNameAndKeepsExtension() {
        assertEquals("photo_wm.jpg", BatchRename.apply("{name}_wm", 0, 1, "photo.jpg", day))
    }

    @Test
    fun apply_combinesAllPlaceholders() {
        assertEquals(
            "20261209_IMG_0001_WM.JPG",
            BatchRename.apply("{date}_{name}_WM.{ext}", 0, 1, "IMG_0001.JPG", day),
        )
    }

    @Test
    fun apply_padsSequenceToWidth() {
        assertEquals("001.jpg", BatchRename.apply("{n:3}", 0, 1, "a.jpg", day))
        assertEquals("012.jpg", BatchRename.apply("{n:3}", 4, 8, "a.jpg", day))
        assertEquals("7.jpg", BatchRename.apply("{n}", 0, 7, "a.jpg", day))
    }

    @Test
    fun apply_clampsNegativeSequenceToZero() {
        assertEquals("0.jpg", BatchRename.apply("{n}", 0, -5, "a.jpg", day))
    }

    @Test
    fun apply_handlesOriginalNameWithoutExtension() {
        assertEquals("noext_1", BatchRename.apply("{name}_{n}", 0, 1, "noext", day))
        // 没有扩展名时 {ext} 展开为空串
        assertEquals("noext_", BatchRename.apply("{name}_{ext}", 0, 1, "noext", day))
    }

    @Test
    fun apply_keepsCjkNames() {
        assertEquals("旅行 照片_01.png", BatchRename.apply("{name}_{n:2}", 0, 1, "旅行 照片.png", day))
        assertEquals("東京_001.jpg", BatchRename.apply("{name}_{n:3}", 0, 1, "東京.jpg", day))
    }

    @Test
    fun apply_returnsOriginalForBlankPattern() {
        assertEquals("photo.jpg", BatchRename.apply("", 0, 1, "photo.jpg", day))
        assertEquals("photo.jpg", BatchRename.apply("   ", 0, 1, "photo.jpg", day))
    }

    @Test
    fun apply_keepsUnknownPlaceholder() {
        assertEquals("{foo}_a.jpg", BatchRename.apply("{foo}_{name}", 0, 1, "a.jpg", day))
    }

    @Test
    fun apply_appendsExtensionWhenTemplateOmitsIt() {
        assertEquals("fixed.jpg", BatchRename.apply("fixed", 0, 1, "a.jpg", day))
    }

    @Test
    fun apply_doesNotDoubleAppendExtension() {
        assertEquals("a.jpg", BatchRename.apply("{name}.{ext}", 0, 1, "a.jpg", day))
    }

    // ---------- dedupe：重名冲突 ----------

    @Test
    fun dedupe_appendsIndexBeforeExtension() {
        assertEquals(
            listOf("a.jpg", "a-1.jpg", "a-2.jpg"),
            BatchRename.dedupe(listOf("a.jpg", "a.jpg", "a.jpg")),
        )
    }

    @Test
    fun dedupe_skipsAlreadyOccupiedNames() {
        assertEquals(
            listOf("a.jpg", "a-1.jpg", "a-2.jpg"),
            BatchRename.dedupe(listOf("a.jpg", "a-1.jpg", "a.jpg")),
        )
    }

    @Test
    fun dedupe_isCaseInsensitive() {
        assertEquals(
            listOf("A.JPG", "a-1.jpg"),
            BatchRename.dedupe(listOf("A.JPG", "a.jpg")),
        )
    }

    @Test
    fun dedupe_handlesNamesWithoutExtension() {
        assertEquals(listOf("x", "x-1"), BatchRename.dedupe(listOf("x", "x")))
    }

    @Test
    fun dedupe_keepsListSize() {
        val input = listOf("p.png", "q.png", "p.png")
        val output = BatchRename.dedupe(input)
        assertEquals(input.size, output.size)
        assertEquals(output.size, output.map { it.lowercase() }.toSet().size)
    }

    @Test
    fun dedupe_returnsEmptyForEmptyInput() {
        assertTrue(BatchRename.dedupe(emptyList()).isEmpty())
    }

    @Test
    fun dedupe_leavesUniqueNamesUntouched() {
        val input = listOf("a.jpg", "b.jpg", "c.jpg")
        assertEquals(input, BatchRename.dedupe(input))
    }

    // ---------- sanitize：非法字符与限长 ----------

    @Test
    fun sanitize_replacesIllegalChars() {
        assertEquals("a_b_c_.jpg", BatchRename.sanitize("a:b*c?.jpg"))
        assertEquals("x_y_z_.png", BatchRename.sanitize("x/y\\z|.png"))
    }

    @Test
    fun sanitize_replacesControlChars() {
        assertEquals("a_b.png", BatchRename.sanitize("a\u0000b.png"))
        assertEquals("a_b.png", BatchRename.sanitize("a\u001fb.png"))
    }

    @Test
    fun sanitize_trimsSpacesAndTrailingDot() {
        assertEquals("file", BatchRename.sanitize("file."))
        assertEquals("file", BatchRename.sanitize("  file  "))
    }

    @Test
    fun sanitize_fallsBackToUnderscoreWhenEmpty() {
        assertEquals("_", BatchRename.sanitize("   "))
        assertEquals("_", BatchRename.sanitize("..."))
    }

    @Test
    fun sanitize_truncatesKeepingExtension() {
        val long = "x".repeat(200) + ".jpg"
        val result = BatchRename.sanitize(long, 20)
        assertEquals(20, result.length)
        assertTrue(result.endsWith(".jpg"))
        assertEquals("x".repeat(16) + ".jpg", result)
    }

    @Test
    fun sanitize_usesDefaultMaxLength() {
        val result = BatchRename.sanitize("y".repeat(300))
        assertEquals(BatchRename.DEFAULT_MAX_LENGTH, result.length)
    }

    @Test
    fun sanitize_fallsBackToPlainTruncationWhenExtensionDoesNotFit() {
        assertEquals("a.", BatchRename.sanitize("a.jpg", 2))
    }

    // ---------- 组合用法 ----------

    @Test
    fun applyThenSanitizeThenDedupe_producesUniqueSafeNames() {
        val originals = listOf("a:b.jpg", "a:b.jpg", "c.jpg")
        val renamed = originals.mapIndexed { index, name ->
            BatchRename.sanitize(BatchRename.apply("{name}_{n:2}.{ext}", index, 1, name, day))
        }
        val unique = BatchRename.dedupe(renamed)
        assertEquals(listOf("a_b_01.jpg", "a_b_02.jpg", "c_03.jpg"), unique)
    }
}
