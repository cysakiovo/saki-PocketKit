package com.saki.videocut.enhance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「候选目录 × [Vulkan, CPU]」加载尝试顺序单测（纯 JVM，不加载 so、不碰 Android）。
 *
 * ENHANCE_ENABLE_VULKAN=OFF 时原生层对 useVulkan=true 也会退回 CPU，
 * 旧实现对每个目录先试 Vulkan 再试 CPU，等于把同一个目录的自检白跑第二遍。
 */
class EnhanceNativeLoadAttemptsTest {

    private val root = "/data/user/0/com.saki.videocut/files/enhance_models"
    private val sub = root + "/" + EnhanceNative.RIFE_SUBDIR

    @Test
    fun vulkanAvailableTriesVulkanThenCpuPerDir() {
        val attempts = EnhanceNative.loadModelAttempts(listOf(root, sub), true)
        assertEquals(4, attempts.size)
        assertEquals(EnhanceNative.LoadAttempt(root, true), attempts[0])
        assertEquals(EnhanceNative.LoadAttempt(root, false), attempts[1])
        assertEquals(EnhanceNative.LoadAttempt(sub, true), attempts[2])
        assertEquals(EnhanceNative.LoadAttempt(sub, false), attempts[3])
    }

    @Test
    fun vulkanMissingOnlyTriesCpu() {
        val attempts = EnhanceNative.loadModelAttempts(listOf(root, sub), false)
        assertEquals(2, attempts.size)
        assertEquals(EnhanceNative.LoadAttempt(root, false), attempts[0])
        assertEquals(EnhanceNative.LoadAttempt(sub, false), attempts[1])
        assertFalse(attempts.any { it.useVulkan })
    }

    @Test
    fun vulkanMissingDoesNotDoubleTheSelfCheck() {
        val dirs = listOf(root, sub)
        assertEquals(dirs.size, EnhanceNative.loadModelAttempts(dirs, false).size)
        assertEquals(dirs.size * 2, EnhanceNative.loadModelAttempts(dirs, true).size)
    }

    @Test
    fun singleDirKeepsCpuAsLastResort() {
        val withVulkan = EnhanceNative.loadModelAttempts(listOf(root), true)
        assertEquals(2, withVulkan.size)
        assertTrue(withVulkan[0].useVulkan)
        assertFalse(withVulkan[1].useVulkan)
        assertEquals(root, withVulkan[1].modelDir)

        val withoutVulkan = EnhanceNative.loadModelAttempts(listOf(root), false)
        assertEquals(1, withoutVulkan.size)
        assertFalse(withoutVulkan[0].useVulkan)
    }

    @Test
    fun emptyCandidatesGiveNoAttempts() {
        assertTrue(EnhanceNative.loadModelAttempts(emptyList(), true).isEmpty())
        assertTrue(EnhanceNative.loadModelAttempts(emptyList(), false).isEmpty())
    }

    @Test
    fun dirOrderIsPreservedAndCpuAlwaysComesAfterVulkan() {
        val dirs = listOf("a", "b", "c")
        val attempts = EnhanceNative.loadModelAttempts(dirs, true)
        assertEquals(listOf("a", "a", "b", "b", "c", "c"), attempts.map { it.modelDir })
        for (i in dirs.indices) {
            assertTrue(attempts[i * 2].useVulkan)
            assertFalse(attempts[i * 2 + 1].useVulkan)
        }
    }
}
