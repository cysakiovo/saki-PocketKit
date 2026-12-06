package com.saki.videocut.enhance

import android.content.Context
import java.io.File
import java.io.IOException

/**
 * 把 assets/enhance/ 下的模型拷到应用私有目录，返回模型根目录。
 *
 * 目录布局（与 [EnhanceNative.RIFE_SUBDIR] / [EnhanceNative.UPSCALE_SUBDIR] 一致）：
 * <root>/rife-v4.6/flownet.param, flownet.bin
 * <root>/realesr-general-x4v3/model.param, model.bin
 *
 * 首次调用会拷贝约 13 MB，之后只做完整性校验。
 */
object ModelInstaller {

    private const val ASSET_ROOT = "enhance"
    private const val STAMP = ".installed_v1"

    private val MODELS: Map<String, List<String>> = mapOf(
        EnhanceNative.RIFE_SUBDIR to listOf("flownet.param", "flownet.bin"),
        EnhanceNative.UPSCALE_SUBDIR to listOf("model.param", "model.bin")
    )

    @Volatile
    private var cached: File? = null

    /** 线程安全；资源缺失或写入失败时抛 [IOException]。 */
    @Synchronized
    @Throws(IOException::class)
    fun ensure(context: Context): File {
        cached?.let { if (isComplete(it)) return it }
        val root = File(context.filesDir, "enhance_models")
        if (!isComplete(root)) install(context, root)
        if (!isComplete(root)) throw IOException("模型文件不完整：" + root.absolutePath)
        cached = root
        return root
    }

    /** 模型根目录是否已就绪（标记文件 + 每个模型文件非空）。 */
    fun isComplete(root: File): Boolean {
        if (!File(root, STAMP).isFile) return false
        for ((dir, files) in MODELS) {
            val sub = File(root, dir)
            for (name in files) {
                val f = File(sub, name)
                if (!f.isFile || f.length() <= 0L) return false
            }
        }
        return true
    }

    private fun install(context: Context, root: File) {
        val assets = context.assets
        // 先删标记，避免中途被打断后留下「看起来装好了」的半成品
        File(root, STAMP).delete()
        if (!root.isDirectory && !root.mkdirs()) {
            throw IOException("无法创建模型目录：" + root.absolutePath)
        }
        for ((dir, files) in MODELS) {
            val target = File(root, dir)
            if (!target.isDirectory && !target.mkdirs()) {
                throw IOException("无法创建模型目录：" + target.absolutePath)
            }
            for (name in files) {
                val assetPath = "$ASSET_ROOT/$dir/$name"
                val tmp = File(target, name + ".part")
                try {
                    assets.open(assetPath).use { input ->
                        tmp.outputStream().use { output -> input.copyTo(output, 1 shl 16) }
                    }
                } catch (e: IOException) {
                    tmp.delete()
                    throw IOException("缺少模型资源：$assetPath", e)
                }
                val finalFile = File(target, name)
                if (finalFile.exists() && !finalFile.delete()) {
                    throw IOException("无法覆盖 " + finalFile.absolutePath)
                }
                if (!tmp.renameTo(finalFile)) {
                    throw IOException("无法写入 " + finalFile.absolutePath)
                }
                if (!finalFile.isFile || finalFile.length() <= 0L) {
                    throw IOException("模型文件为空：" + finalFile.absolutePath)
                }
            }
        }
        try {
            File(root, STAMP).writeText("1")
        } catch (t: Throwable) {
            // 磁盘满 / 只读目录时 writeText 会抛裸异常，这里统一成中文错误，并且不能留下「装好了」的假象
            try {
                File(root, STAMP).delete()
            } catch (ignored: Throwable) {
            }
            throw IOException("无法写入模型安装标记：" + File(root, STAMP).absolutePath, t)
        }
    }

    /**
     * 某个模型子目录的 param/bin 是否成对存在且非空。
     * 原生 loadModel 之前必须过这一关：缺文件时 ncnn 会直接返回错误码甚至在旧版本里崩。
     */
    fun modelFilesReady(root: File, subdir: String): Boolean {
        val names = MODELS[subdir] ?: return false
        val dir = File(root, subdir)
        for (name in names) {
            val f = File(dir, name)
            if (!f.isFile || f.length() <= 0L) return false
        }
        return true
    }

    /**
     * 返回真正装着模型的目录：先看 root/subdir，再看 root 本身（历史布局），都没有返回 null。
     */
    fun resolveModelDir(root: File, subdir: String): File? {
        if (modelFilesReady(root, subdir)) return File(root, subdir)
        val names = MODELS[subdir] ?: return null
        for (name in names) {
            val f = File(root, name)
            if (!f.isFile || f.length() <= 0L) return null
        }
        return root
    }
}
