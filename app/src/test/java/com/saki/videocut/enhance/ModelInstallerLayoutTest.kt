package com.saki.videocut.enhance

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 模型目录解析单测（纯 JVM，不触碰 Android Context 与原生库）。
 *
 * 真机 1.0.0 故障回归：原生 loadModel 把入参当「模型根目录」，自己再拼一层子目录
 * （app/src/main/cpp/enhance_core.cpp:239），旧 Kotlin 侧却传了 root/<subdir>，
 * 原生于是去找 root/<subdir>/<subdir>/flownet.param，必然返回 false。
 * 这里把「第一个候选必须能让原生拼出真实存在的文件」钉成断言。
 */
class ModelInstallerLayoutTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun writeNonEmpty(f: File) {
        f.parentFile?.mkdirs()
        f.writeText("x")
    }

    private fun installRife(root: File) {
        val dir = File(root, EnhanceNative.RIFE_SUBDIR)
        writeNonEmpty(File(dir, "flownet.param"))
        writeNonEmpty(File(dir, "flownet.bin"))
    }

    @Test
    fun nativeCandidatesPutRootFirst() {
        val root = tmp.newFolder("enhance_models")
        installRife(root)
        val cands = ModelInstaller.nativeModelDirCandidates(root, EnhanceNative.RIFE_SUBDIR)
        assertEquals(2, cands.size)
        assertEquals(root.absolutePath, cands[0])
        assertEquals(File(root, EnhanceNative.RIFE_SUBDIR).absolutePath, cands[1])
    }

    @Test
    fun firstCandidateLetsNativeResolveRealFiles() {
        val root = tmp.newFolder("enhance_models")
        installRife(root)
        val cands = ModelInstaller.nativeModelDirCandidates(root, EnhanceNative.RIFE_SUBDIR)
        // 复现原生侧拼路径的方式：dir = modelDir + "/" + 子目录，再拼文件名
        val nativeDir = File(cands[0], EnhanceNative.RIFE_SUBDIR)
        assertTrue(File(nativeDir, "flownet.param").isFile)
        assertTrue(File(nativeDir, "flownet.bin").isFile)
    }

    @Test
    fun onlyRootWhenSubdirMissing() {
        val root = tmp.newFolder("enhance_models")
        val cands = ModelInstaller.nativeModelDirCandidates(root, EnhanceNative.RIFE_SUBDIR)
        assertEquals(1, cands.size)
        assertEquals(root.absolutePath, cands[0])
        assertFalse(ModelInstaller.modelFilesReady(root, EnhanceNative.RIFE_SUBDIR))
    }

    @Test
    fun modelFilesReadyNeedsBothFilesNonEmpty() {
        val root = tmp.newFolder("enhance_models")
        val dir = File(root, EnhanceNative.UPSCALE_SUBDIR)
        dir.mkdirs()
        File(dir, "model.param").writeText("p")
        File(dir, "model.bin").writeText("")
        assertFalse(ModelInstaller.modelFilesReady(root, EnhanceNative.UPSCALE_SUBDIR))
        File(dir, "model.bin").writeText("b")
        assertTrue(ModelInstaller.modelFilesReady(root, EnhanceNative.UPSCALE_SUBDIR))
    }

    @Test
    fun resolveModelDirPrefersSubdirThenFlat() {
        val root = tmp.newFolder("enhance_models")
        installRife(root)
        assertEquals(
            File(root, EnhanceNative.RIFE_SUBDIR).absolutePath,
            ModelInstaller.resolveModelDir(root, EnhanceNative.RIFE_SUBDIR)?.absolutePath
        )

        val flat = tmp.newFolder("flat_models")
        writeNonEmpty(File(flat, "flownet.param"))
        writeNonEmpty(File(flat, "flownet.bin"))
        assertEquals(
            flat.absolutePath,
            ModelInstaller.resolveModelDir(flat, EnhanceNative.RIFE_SUBDIR)?.absolutePath
        )
    }

    @Test
    fun unknownSubdirIsNotReady() {
        val root = tmp.newFolder("enhance_models")
        assertFalse(ModelInstaller.modelFilesReady(root, "no-such-model"))
        assertTrue(ModelInstaller.nativeModelDirCandidates(root, "no-such-model").isNotEmpty())
    }
}
