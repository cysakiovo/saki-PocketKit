package com.saki.videocut.kernelhost

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.saki.videocut.kernel.api.ExtractorKernel
import dalvik.system.DexClassLoader
import java.io.File
import java.security.MessageDigest

/** 动态内核的 DEX 加载、APK 签名指纹校验与摘要工具。 */
object KernelLoader {
    private val HEX = "0123456789abcdef".toCharArray()

    fun load(context: Context, apkFile: File): ExtractorKernel {
        val apk = apkFile.absoluteFile
        if (apk.canWrite()) apk.setReadOnly()
        val outDir = File(context.codeCacheDir, "download-kernel/" + (apk.parentFile?.name ?: "v")).apply { mkdirs() }
        val loader = ChildFirstDexClassLoader(
            apk.absolutePath,
            outDir.absolutePath,
            null,
            KernelLoader::class.java.classLoader
        )
        val cls = loader.loadClass(KernelConfig.IMPL_CLASS)
        val instance = cls.getDeclaredConstructor().newInstance()
        return instance as? ExtractorKernel
            ?: throw KernelUpdateException(KernelError.VERIFY_FAILED, "not an ExtractorKernel")
    }

    /** 校验 APK 的签名证书 SHA-256 是否等于内置 pin。 */
    @Suppress("DEPRECATION")
    fun verifyApkSignature(context: Context, apkFile: File, pinnedSha256: String = KernelConfig.CERT_SHA256): Boolean {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val info = try {
            context.packageManager.getPackageArchiveInfo(apkFile.absolutePath, flags)
        } catch (_: Exception) {
            null
        } ?: return false
        val digests: List<ByteArray> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo ?: return false
            signingInfo.apkContentsSigners?.map { it.toByteArray() }.orEmpty()
        } else {
            info.signatures?.map { it.toByteArray() }.orEmpty()
        }
        if (digests.isEmpty()) return false
        return digests.any { sha256Hex(it).equals(pinnedSha256, ignoreCase = true) }
    }

    fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return hex(md.digest())
    }

    fun sha256Hex(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun hex(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        for ((i, b) in bytes.withIndex()) {
            val v = b.toInt() and 0xff
            out[i * 2] = HEX[v ushr 4]
            out[i * 2 + 1] = HEX[v and 0x0f]
        }
        return String(out)
    }
}

/**
 * 只对实现包（com.saki.videocut.kernel.impl.*）子优先，其余全部父优先：
 * - 更新版的 DownloadKernelImpl / 解析器 / KernelVersion 从下载 APK 的 DEX 加载；
 * - Extractor、模型、ExtractHttp、B站核心、OkHttp/Gson/协程等共享类型仍是 App 父 classloader 的同一份。
 */
internal class ChildFirstDexClassLoader(
    dexPath: String,
    optimizedDirectory: String,
    librarySearchPath: String?,
    parent: ClassLoader?
) : DexClassLoader(dexPath, optimizedDirectory, librarySearchPath, parent) {
    private val classLock = Any()

    override fun loadClass(name: String, resolve: Boolean): Class<*> {
        if (!name.startsWith(KernelConfig.IMPL_PREFIX)) return super.loadClass(name, resolve)
        synchronized(classLock) {
            val loaded = findLoadedClass(name)
            if (loaded != null) {
                if (resolve) resolveClass(loaded)
                return loaded
            }
            val child = try {
                findClass(name)
            } catch (_: ClassNotFoundException) {
                null
            }
            if (child != null) {
                if (resolve) resolveClass(child)
                return child
            }
            return super.loadClass(name, resolve)
        }
    }
}
