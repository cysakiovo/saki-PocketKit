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

    /**
     * 模型版本常量：与各模型文件的字节数一起写进安装标记。
     * 换模型时如果文件大小恰好没变，把这里 +1 即可让所有设备重装一次。
     */
    const val MODEL_VERSION = 1

    private val MODELS: Map<String, List<String>> = mapOf(
        EnhanceNative.RIFE_SUBDIR to listOf("flownet.param", "flownet.bin"),
        EnhanceNative.UPSCALE_SUBDIR to listOf("model.param", "model.bin")
    )

    @Volatile
    private var cached: File? = null

    /** assets 版本串的进程内缓存：同一份 APK 的 assets 不会变，没必要每次都去读 13 MB。 */
    @Volatile
    private var cachedVersion: String? = null

    /**
     * 线程安全；资源缺失或写入失败时抛 [IOException]。
     *
     * **阻塞调用**：首次会从 assets 拷约 13 MB（磁盘 I/O），必须在 Dispatchers.IO 上调用，
     * 绝不能在主线程直接调，否则会 ANR。
     */
    @Synchronized
    @Throws(IOException::class)
    fun ensure(context: Context): File {
        // 标记文件里记了 assets 的版本串：assets 里换了模型（大小变了）→ 版本串对不上 → 这里会重装一次
        val version = assetVersion(context)
        cached?.let { if (isComplete(it, version)) return it }
        val root = File(context.filesDir, "enhance_models")
        if (!isComplete(root, version)) {
            // 老版本曾把模型摊在根目录；原生 loadModel 会自己在 modelDir 下再拼一层子目录
            // （app/src/main/cpp/enhance_core.cpp:239），摊平布局必然加载失败，先迁回标准布局。
            migrateFlatLayout(root)
            if (!isComplete(root, version)) {
                install(context, root, version ?: throw IOException("无法读取模型资源：" + ASSET_ROOT))
            }
        }
        if (!isComplete(root, version)) throw IOException("模型文件不完整：" + root.absolutePath)
        cached = root
        return root
    }

    /**
     * 把历史「摊平」布局（<root>/flownet.param 等）迁到 <root>/<subdir>/。
     * 只搬已存在且非空的文件；迁移失败不抛异常，交给 [install] 从 assets 重新安装兜底。
     */
    private fun migrateFlatLayout(root: File) {
        if (!root.isDirectory) return
        for ((subdir, names) in MODELS) {
            val flat = names.map { File(root, it) }.filter { it.isFile && it.length() > 0L }
            if (flat.isEmpty()) continue
            val target = File(root, subdir)
            if (!target.isDirectory && !target.mkdirs()) continue
            for (src in flat) {
                val dst = File(target, src.name)
                if (dst.isFile && dst.length() > 0L) {
                    // 目标已就绪，摊平的旧文件直接清掉，避免两条布局继续打架
                    try { src.delete() } catch (_: Exception) {}
                    continue
                }
                if (dst.exists()) {
                    try { dst.delete() } catch (_: Exception) {}
                }
                val moved = try {
                    src.renameTo(dst)
                } catch (_: Exception) {
                    false
                }
                if (moved) continue
                try {
                    src.copyTo(dst, overwrite = true)
                    src.delete()
                } catch (_: IOException) {
                    // 拷贝失败也没关系：isComplete 仍为 false，install() 会从 assets 重装
                }
            }
        }
    }

    /** 模型根目录是否已就绪（标记文件 + 每个模型文件非空），不比对版本串。 */
    fun isComplete(root: File): Boolean = isComplete(root, null)

    /**
     * 模型根目录是否已就绪，且安装标记里写的版本串与 [version] 完全一致。
     * - 标记缺失 / 标记为空 / 旧格式标记（只有 "1"）/ 版本串对不上 → false，调用方据此重装；
     * - [version] 为 null（读不到 assets）时退化为只校验布局，避免读不到 assets 就反复重装。
     */
    fun isComplete(root: File, version: String?): Boolean {
        val stamp = File(root, STAMP)
        if (!stamp.isFile) return false
        if (version != null) {
            val written = try {
                stamp.readText().trim()
            } catch (t: Throwable) {
                // 读不出来就当没装好，走重装；不能让异常穿过 ensure 把管线打断
                return false
            }
            if (written != version) return false
        }
        for ((dir, files) in MODELS) {
            val sub = File(root, dir)
            for (name in files) {
                val f = File(sub, name)
                if (!f.isFile || f.length() <= 0L) return false
            }
        }
        return true
    }

    /**
     * 安装标记里写的「模型版本串」（纯函数，无 Android 依赖，便于单测）。
     * 由 [MODEL_VERSION] 与 assets 里每个模型文件的字节数拼成，键按字典序排列保证稳定：
     * assets 里换了模型 → 字节数变化 → 版本串变化 → 已安装的设备会重装一次。
     */
    fun stampContentFor(assetSizes: Map<String, Long>): String {
        val sb = StringBuilder("v").append(MODEL_VERSION)
        for ((key, size) in assetSizes.entries.sortedBy { it.key }) {
            sb.append('|').append(key).append('=').append(size)
        }
        return sb.toString()
    }

    /**
     * 读 assets 里各模型文件的字节数并拼出版本串；读不到时返回 null。
     * 结果按进程缓存：同一份 APK 的 assets 不会变，没必要每次调用都重读一遍。
     */
    private fun assetVersion(context: Context): String? {
        cachedVersion?.let { return it }
        return try {
            val sizes = LinkedHashMap<String, Long>()
            for ((dir, files) in MODELS) {
                for (name in files) {
                    val path = "$ASSET_ROOT/$dir/$name"
                    val size = context.assets.open(path).use { input -> drainLength(input) }
                    if (size <= 0L) return null
                    sizes["$dir/$name"] = size
                }
            }
            val version = stampContentFor(sizes)
            cachedVersion = version
            version
        } catch (t: Throwable) {
            null
        }
    }

    /** 数一遍流里到底有多少字节（不依赖 available()，压缩过的 assets 也能数准）。 */
    private fun drainLength(input: java.io.InputStream): Long {
        val buf = ByteArray(1 shl 16)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
        }
        return total
    }

    private fun install(context: Context, root: File, version: String) {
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
            File(root, STAMP).writeText(version)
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
     *
     * 注意：**不要**把这里返回的路径直接喂给 [EnhanceNative.loadModelSafe]——
     * 原生侧会把入参当成「模型根目录」并自己再拼一层子目录（app/src/main/cpp/enhance_core.cpp:239），
     * 传 root/subdir 会得到 root/subdir/subdir/flownet.param 这种不存在的路径，loadModel 必然返回 false。
     * 传给原生请用 [nativeModelDirCandidates]。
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

    /**
     * 传给原生 loadModel 的候选 modelDir，按「最可能成功」排序：
     *
     * 1. root 本身 —— 当前原生实现的约定：modelDir + "/" + 子目录 + "/" + 文件名
     *    （app/src/main/cpp/enhance_core.cpp:239-241）。
     * 2. root/子目录 —— 兼容把 modelDir 当成「模型目录本身」的旧原生实现。
     *
     * 调用方应按顺序尝试，第一个返回 true 即停；只有 root/子目录 里真的放着成对模型文件时才追加第 2 项。
     */
    fun nativeModelDirCandidates(root: File, subdir: String): List<String> {
        val out = ArrayList<String>(2)
        out.add(root.absolutePath)
        if (modelFilesReady(root, subdir)) {
            val sub = File(root, subdir).absolutePath
            if (sub != root.absolutePath) out.add(sub)
        }
        return out
    }
}
