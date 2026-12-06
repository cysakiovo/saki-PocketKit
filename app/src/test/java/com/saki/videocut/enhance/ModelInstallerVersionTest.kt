package com.saki.videocut.enhance

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 模型安装标记的版本绑定单测（纯 JVM，不触碰 Android Context 与原生库）。
 *
 * 旧实现标记文件只写死一个 "1"，与 assets 里的模型内容无关：
 * 将来 assets 换了模型，已安装的设备永远不会重装。现在标记里写「版本串」，
 * 由 MODEL_VERSION + 各模型文件字节数拼成，对不上就重装一次。
 */
class ModelInstallerVersionTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** 与 ModelInstaller.STAMP 保持一致（私有常量，这里按布局约定写死） */
    private val stampName = ".installed_v1"

    private val sizes = mapOf(
        EnhanceNative.RIFE_SUBDIR + "/flownet.param" to 12_345L,
        EnhanceNative.RIFE_SUBDIR + "/flownet.bin" to 11_000_000L,
        EnhanceNative.UPSCALE_SUBDIR + "/model.param" to 6_789L,
        EnhanceNative.UPSCALE_SUBDIR + "/model.bin" to 2_000_000L
    )

    private val version = ModelInstaller.stampContentFor(sizes)

    private fun writeNonEmpty(f: File) {
        f.parentFile?.mkdirs()
        f.writeText("x")
    }

    /** 装好全部模型文件，并写入给定的标记内容 */
    private fun installAll(root: File, stampContent: String?) {
        writeNonEmpty(File(File(root, EnhanceNative.RIFE_SUBDIR), "flownet.param"))
        writeNonEmpty(File(File(root, EnhanceNative.RIFE_SUBDIR), "flownet.bin"))
        writeNonEmpty(File(File(root, EnhanceNative.UPSCALE_SUBDIR), "model.param"))
        writeNonEmpty(File(File(root, EnhanceNative.UPSCALE_SUBDIR), "model.bin"))
        if (stampContent != null) File(root, stampName).writeText(stampContent)
    }

    @Test
    fun sameVersionStampMeansNoReinstall() {
        val root = tmp.newFolder("models")
        installAll(root, version)
        assertTrue(ModelInstaller.isComplete(root, version))
    }

    @Test
    fun stampWithTrailingNewlineStillMatches() {
        val root = tmp.newFolder("models")
        installAll(root, version + "\n")
        assertTrue(ModelInstaller.isComplete(root, version))
    }

    @Test
    fun differentVersionStampForcesReinstall() {
        val root = tmp.newFolder("models")
        installAll(root, ModelInstaller.stampContentFor(sizes + ("rife-v4.6/flownet.bin" to 11_000_001L)))
        assertFalse(ModelInstaller.isComplete(root, version))
    }

    @Test
    fun missingStampForcesReinstall() {
        val root = tmp.newFolder("models")
        installAll(root, null)
        assertFalse(ModelInstaller.isComplete(root, version))
    }

    @Test
    fun legacyStampForcesReinstallOnce() {
        val root = tmp.newFolder("models")
        // 旧版本写的标记内容就是 "1"，没有版本串
        installAll(root, "1")
        assertFalse(ModelInstaller.isComplete(root, version))
        // 单参重载保持旧行为：只看布局，不看标记内容
        assertTrue(ModelInstaller.isComplete(root))
    }

    @Test
    fun emptyStampForcesReinstall() {
        val root = tmp.newFolder("models")
        installAll(root, "")
        assertFalse(ModelInstaller.isComplete(root, version))
    }

    @Test
    fun matchingStampButMissingOrEmptyModelFileStillIncomplete() {
        val root = tmp.newFolder("models")
        installAll(root, version)
        File(File(root, EnhanceNative.RIFE_SUBDIR), "flownet.bin").writeText("")
        assertFalse(ModelInstaller.isComplete(root, version))

        File(File(root, EnhanceNative.RIFE_SUBDIR), "flownet.bin").delete()
        assertFalse(ModelInstaller.isComplete(root, version))
    }

    @Test
    fun nullVersionFallsBackToLayoutOnly() {
        val root = tmp.newFolder("models")
        // 读不到 assets（version 为 null）时只校验布局，避免每次启动都重装 13 MB
        installAll(root, "1")
        assertTrue(ModelInstaller.isComplete(root, null))
        installAll(tmp.newFolder("models2"), null)
        assertFalse(ModelInstaller.isComplete(File(root.parentFile, "models2"), null))
    }

    @Test
    fun stampContentIsStableAndOrderIndependent() {
        val reversed = LinkedHashMap<String, Long>()
        for (k in sizes.keys.reversed()) reversed[k] = sizes.getValue(k)
        assertEquals(version, ModelInstaller.stampContentFor(reversed))
        assertEquals(version, ModelInstaller.stampContentFor(sizes))
    }

    @Test
    fun stampContentChangesWithFileSize() {
        val changed = ModelInstaller.stampContentFor(sizes + ("realesr-general-x4v3/model.bin" to 2_000_001L))
        assertNotEquals(version, changed)
        assertTrue(changed.startsWith("v" + ModelInstaller.MODEL_VERSION + "|"))
    }
}
