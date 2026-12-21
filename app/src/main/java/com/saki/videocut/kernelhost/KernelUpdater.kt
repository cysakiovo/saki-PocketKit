package com.saki.videocut.kernelhost

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.saki.videocut.extract.ExtractHttp
import com.saki.videocut.update.UpdateSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** 下载解析内核的检查与下载。全部网络操作在 IO 线程执行，调用方负责进度 / 文案状态。 */
object KernelUpdater {

    data class Fetched(val manifest: KernelManifest, val raw: String, val source: UpdateSource)

    /** 按更新源链拉 kernel.json；某个源失败自动换下一个。 */
    suspend fun fetchManifest(preferred: UpdateSource, channel: KernelChannel): Fetched {
        var last: KernelUpdateException? = null
        for (source in KernelConfig.chainFor(preferred)) {
            val url = KernelConfig.manifestUrl(channel, source)
            try {
                val text = withContext(Dispatchers.IO) {
                    ExtractHttp.getText(url, ExtractHttp.headers(ua = ExtractHttp.BROWSER_UA))
                }
                return Fetched(KernelManifestParser.parse(text), text, source)
            } catch (e: CancellationException) {
                throw e
            } catch (e: KernelUpdateException) {
                last = e
            } catch (e: Exception) {
                last = KernelUpdateException(KernelError.NETWORK, e.message ?: e.javaClass.simpleName)
            }
        }
        throw last ?: KernelUpdateException(KernelError.NO_SOURCE)
    }

    /**
     * 下载并校验：大小 + SHA-256 + APK 签名指纹。先试成功拿到清单的源，再试另一个源兜底。
     * 校验失败会删掉临时文件，不污染已有版本。
     */
    suspend fun downloadVerified(
        context: Context,
        manifest: KernelManifest,
        preferred: UpdateSource,
        channel: KernelChannel,
        dest: File,
        onProgress: (Float) -> Unit
    ) {
        val sources = listOf(preferred) + KernelConfig.chainFor(preferred).filter { it != preferred }
        var last: KernelUpdateException? = null
        for (source in sources) {
            try {
                withContext(Dispatchers.IO) {
                    downloadOnce(context, manifest, channel, source, dest, onProgress)
                }
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: KernelUpdateException) {
                dest.delete()
                if (e.error == KernelError.SIGNATURE_FAILED) throw e
                last = e
            } catch (e: Exception) {
                dest.delete()
                last = KernelUpdateException(KernelError.NETWORK, e.message ?: e.javaClass.simpleName)
            }
        }
        throw last ?: KernelUpdateException(KernelError.NO_SOURCE)
    }

    private fun downloadOnce(
        context: Context,
        manifest: KernelManifest,
        channel: KernelChannel,
        source: UpdateSource,
        dest: File,
        onProgress: (Float) -> Unit
    ) {
        val url = KernelConfig.assetUrl(manifest, channel, source)
        val request = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", ExtractHttp.BROWSER_UA)
            .build()
        ExtractHttp.client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw KernelUpdateException(KernelError.NETWORK, "HTTP ${response.code}")
            }
            val body = response.body ?: throw KernelUpdateException(KernelError.NETWORK, "empty body")
            dest.parentFile?.mkdirs()
            try {
                FileOutputStream(dest).use { out ->
                    body.byteStream().use { input ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            onProgress((done.toFloat() / manifest.size.coerceAtLeast(1L)).coerceIn(0f, 1f))
                        }
                    }
                }
            } catch (e: IOException) {
                throw KernelUpdateException(KernelError.DISK, e.message ?: "write")
            }
        }
        val actualSize = dest.length()
        if (actualSize != manifest.size) {
            throw KernelUpdateException(KernelError.VERIFY_FAILED, "size $actualSize != ${manifest.size}")
        }
        val actualSha = KernelLoader.sha256Hex(dest)
        if (!actualSha.equals(manifest.sha256, ignoreCase = true)) {
            throw KernelUpdateException(KernelError.VERIFY_FAILED, "sha256")
        }
        if (!KernelLoader.verifyApkSignature(context, dest)) {
            throw KernelUpdateException(KernelError.SIGNATURE_FAILED, "signature")
        }
        onProgress(1f)
    }

    /** 仅在不计费且可用的网络（通常为 Wi‑Fi）上允许自动检查 / 后台下载。 */
    fun isUnmeteredNetwork(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && !cm.isActiveNetworkMetered
        } catch (_: Exception) {
            false
        }
    }
}
