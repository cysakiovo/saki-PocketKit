package com.saki.videocut.media

import com.saki.videocut.extract.ExtractException
import com.saki.videocut.extract.ExtractHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * HLS 下载结果。
 *
 * 返回语义（调用方按这个来，别再写「转封装失败就复制 TS」的兜底）：
 * - [file] 一定是可直接播放的 MP4：
 *   * 单轨 TS 流：download 内已用 [Muxer.remux] 转封装；
 *   * fMP4（带 EXT-X-MAP）单轨：已拼接好 init + 分片；
 *   * 带独立音轨的 master：视频与独立音轨已用 [Muxer.remux] / [Muxer.mergeVideoAudio] 合并成 MP4。
 *   任何转封装 / 合并失败都会抛 [ExtractException]，不会把裸 TS 留在 [file] 假装 MP4。
 * - [segments]：主轨分片数（含续传时跳过的）。
 * - [audioSegments]：独立音轨分片数；没有独立音轨时为 0。
 * - [mergedAudio]：true 表示独立音轨已经合并进 [file]；没有独立音轨为 false。
 * - [fragmentedMp4]：仅为兼容旧调用方保留，现在恒为 true；新代码直接使用 [file]。
 */
data class HlsResult(
    val file: File,
    val segments: Int,
    val audioSegments: Int = 0,
    val mergedAudio: Boolean = false,
    @Deprecated("HlsDownloader 现在总是返回可直接播放的 MP4，直接使用 file")
    val fragmentedMp4: Boolean = true
)

/**
 * m3u8 (HLS) 下载器：master 选档 -> （可选）选独立音轨 -> media 列表解析 ->
 * 分片顺序下载（AES-128/PKCS#7 解密，分片级续传）-> 拼装 -> 转封装 / 合并成 MP4。
 *
 * 续传：
 * - 工作目录固定为 `<dest>.hls-work/`（见 [HlsWork]），分片先写 .part 再原子改名；
 * - 再次调用 [download] 时按 playlist 指纹判断：一致则跳过已完成分片，不一致则清空重来；
 * - 成功后会清理工作目录；失败 / 取消默认保留工作目录供续传，调用 [cleanupWork] 可彻底清理；
 * - 请求头只在内存里使用，不落盘。
 *
 * 取消：协程取消（CancellationException）会原样抛出，已完成的分片保留在工作目录里。
 */
object HlsDownloader {

    /**
     * 探测 master / media 列表，返回清晰度列表与时长 / 是否直播。
     * 带独立音轨的 master 也会正常探测（时长取所选清晰度的视频轨）。
     */
    suspend fun probe(url: String, headers: Map<String, String> = emptyMap()): HlsMeta = withContext(Dispatchers.IO) {
        val text = playlist(url, headers)
        if (HlsPlaylistParser.isMaster(text)) {
            val master = HlsPlaylistParser.parseMaster(text, url)
            if (master.variants.isEmpty()) throw ExtractException("m3u8 里没有可用的清晰度")
            val best = HlsPlaylistParser.pickVariant(master.variants, 0)
            val media = HlsPlaylistParser.parseMedia(playlist(best.url, headers), best.url)
            HlsMeta(master.variants, media.durationSec, media.isLive)
        } else {
            val media = HlsPlaylistParser.parseMedia(text, url)
            HlsMeta(emptyList(), media.durationSec, media.isLive)
        }
    }

    /**
     * 下载 HLS 到 [dest]（最终得到可直接播放的 MP4 内容）。
     *
     * @param headers 请求头（Referer / Cookie / UA 等），只在内存使用，不写磁盘。
     * @param maxHeight >0 时优先选不超过该高度的清晰度。
     * @param onProgress 0..1 单调前进：主轨下载 -> 独立音轨下载 -> 转封装/合并。
     * @return 见 [HlsResult]；[HlsResult.file] 即 [dest]。
     * @throws ExtractException 直播流、无分片、加密不支持、分片下载 / 解密失败、
     * 独立音轨下载失败、转封装或合并失败等；错误消息直接给用户看。
     */
    suspend fun download(
        url: String,
        dest: File,
        headers: Map<String, String> = emptyMap(),
        maxHeight: Int = 0,
        onProgress: (Float) -> Unit = {}
    ): HlsResult = withContext(Dispatchers.IO) {
        val firstText = playlist(url, headers)
        val master: HlsMaster? = if (HlsPlaylistParser.isMaster(firstText)) {
            HlsPlaylistParser.parseMaster(firstText, url).also {
                if (it.variants.isEmpty()) throw ExtractException("m3u8 里没有可用的清晰度")
            }
        } else {
            null
        }
        val variant = master?.let { HlsPlaylistParser.pickVariant(it.variants, maxHeight) }
        val mainBase: String
        val mainText: String
        if (variant != null) {
            mainBase = variant.url
            mainText = playlist(variant.url, headers)
        } else {
            mainBase = url
            mainText = firstText
        }
        val main = HlsPlaylistParser.parseMedia(mainText, mainBase)
        if (main.isLive) throw ExtractException("这是直播流，没有结束标记，暂时不能下载")
        if (main.segments.isEmpty()) throw ExtractException("m3u8 里没有分片")

        // 独立音轨：master 的 AUDIO 属性指向的音轨组里选出的默认 / 自动音轨。
        // 拿到独立音轨就一定要下载并合并，失败直接抛错，不允许回退成无声视频。
        val audioRendition = variant?.audio
        val audioUri = audioRendition?.uri
        val audioPlaylist: HlsMediaPlaylist? = if (audioUri != null) {
            val parsed = HlsPlaylistParser.parseMedia(playlist(audioUri, headers), audioUri)
            if (parsed.isLive) throw ExtractException("独立音轨是直播流，没有结束标记，暂时不能下载")
            if (parsed.segments.isEmpty()) throw ExtractException("独立音轨的 m3u8 里没有分片")
            parsed
        } else {
            null
        }
        val mainFmp4 = main.initUrl != null
        val audioFmp4 = audioPlaylist?.initUrl != null

        dest.parentFile?.mkdirs()
        val root = HlsWork.rootFor(dest)
        val mainWork = HlsTrackWork(root, HlsWork.TRACK_MAIN)
        mainWork.prepare(HlsWork.fingerprint(HlsWork.TRACK_MAIN, main), main.segments.size)
        val audioWork = audioPlaylist?.let { audio ->
            HlsTrackWork(root, HlsWork.TRACK_AUDIO).also {
                it.prepare(HlsWork.fingerprint(HlsWork.TRACK_AUDIO, audio), audio.segments.size)
            }
        }

        // 进度权重：有独立音轨时 主轨 0.62 + 音轨 0.18 + 收尾 0.20；单轨时 主轨 0.85 + 收尾 0.15
        val mainSpan = if (audioPlaylist != null) 0.62f else 0.85f
        val audioSpan = if (audioPlaylist != null) 0.18f else 0f
        val finalBase = mainSpan + audioSpan

        downloadTrack(main, mainWork, headers, 0f, mainSpan, onProgress)
        if (audioPlaylist != null && audioWork != null) {
            downloadTrack(audioPlaylist, audioWork, headers, mainSpan, audioSpan, onProgress)
        }

        // 拼装各轨（本地 IO，仍需响应取消；组装内部每片检查一次协程存活）
        val assemblyContext = currentCoroutineContext()
        assemblyContext.ensureActive()
        val assembledMain = File(root, if (mainFmp4) "main.assembled.mp4" else "main.assembled.ts")
        val assembledAudio: File? = if (audioPlaylist != null && audioWork != null) {
            File(root, if (audioFmp4) "audio.assembled.mp4" else "audio.assembled.ts").also { out ->
                try {
                    audioWork.assemble(out) { assemblyContext.ensureActive() }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    throw ExtractException("HLS 独立音轨组装失败：" + (e.message ?: e.javaClass.simpleName))
                }
            }
        } else {
            null
        }
        try {
            mainWork.assemble(assembledMain) { assemblyContext.ensureActive() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ExtractException("HLS 主轨组装失败：" + (e.message ?: e.javaClass.simpleName))
        }

        finalizeOutput(
            root = root,
            dest = dest,
            assembledMain = assembledMain,
            mainFmp4 = mainFmp4,
            assembledAudio = assembledAudio,
            audioFmp4 = audioFmp4,
            progressFrom = finalBase,
            progressTo = 1f,
            onProgress = onProgress
        )

        // 成功后清理工作目录；清理失败不影响已成功产出的 MP4（下次会再次尝试 / 覆盖）
        runCatching { HlsWork.cleanup(dest) }
        onProgress(1f)
        HlsResult(
            file = dest,
            segments = main.segments.size,
            audioSegments = audioPlaylist?.segments?.size ?: 0,
            mergedAudio = audioPlaylist != null
        )
    }

    /**
     * 清理某次下载的工作目录 `<dest>.hls-work`。
     * download() 成功后已自动清理；失败 / 取消时默认保留以支持续传，
     * 用户明确放弃下载或删除任务时应由调用方调用本方法清理。
     */
    fun cleanupWork(dest: File) {
        HlsWork.cleanup(dest)
    }

    /** 返回某次下载的工作目录，供调用方诊断或额外清理 */
    fun workDirFor(dest: File): File = HlsWork.rootFor(dest)

    /** 下载一条轨道（主轨或独立音轨），跳过已完成分片 */
    private suspend fun downloadTrack(
        playlist: HlsMediaPlaylist,
        work: HlsTrackWork,
        headers: Map<String, String>,
        progressFrom: Float,
        progressSpan: Float,
        onProgress: (Float) -> Unit
    ) {
        val total = playlist.segments.size
        val initUrl = playlist.initUrl
        if (initUrl != null && !work.hasInit()) {
            currentCoroutineContext().ensureActive()
            work.writeInit(fetch(initUrl, headers, "初始化分片"))
        }
        val keyCache = HashMap<String, ByteArray>()
        playlist.segments.forEachIndexed { index, seg ->
            currentCoroutineContext().ensureActive()
            if (!work.isCompleted(index)) {
                var data = fetch(seg.url, headers, "分片 #" + (index + 1))
                val keyUrl = seg.keyUrl
                if (keyUrl != null) {
                    val key = keyCache[keyUrl]
                        ?: fetch(keyUrl, headers, "AES-128 密钥").also { keyCache[keyUrl] = it }
                    data = HlsCrypto.decryptAes128Cbc(data, key, seg.iv ?: HlsPlaylistParser.seqIv(seg.seq))
                }
                try {
                    work.writeSegment(index, data)
                } catch (e: Exception) {
                    throw ExtractException("HLS 分片写入续传目录失败（#" + (index + 1) + "）：" + (e.message ?: e.javaClass.simpleName))
                }
            }
            // 续传时也按进度走一遍，界面能看到「跳过已完成 / 继续剩余」的整体进度
            onProgress(progressFrom + progressSpan * (index + 1).toFloat() / total)
        }
    }

    /**
     * 把拼装好的轨道变成最终 MP4 并放到 [dest]。
     * 任何一步失败都会抛异常，绝不返回裸 TS / 无声视频。
     */
    private suspend fun finalizeOutput(
        root: File,
        dest: File,
        assembledMain: File,
        mainFmp4: Boolean,
        assembledAudio: File?,
        audioFmp4: Boolean,
        progressFrom: Float,
        progressTo: Float,
        onProgress: (Float) -> Unit
    ) {
        val finalTmp = File(root, "final.mp4")
        finalTmp.delete()

        // 情况 1：只有主轨
        if (assembledAudio == null) {
            if (mainFmp4) {
                // fMP4 拼接后本身就是可播 MP4，直接产出
                promote(assembledMain, dest)
                onProgress(progressTo)
                return
            }
            val span = progressTo - progressFrom
            try {
                Muxer.remux(assembledMain, finalTmp) { p ->
                    onProgress(progressFrom + span * p.coerceIn(0f, 1f))
                }
            } catch (e: CancellationException) {
                finalTmp.delete()
                throw e
            } catch (e: Exception) {
                finalTmp.delete()
                throw failure("HLS 转封装 MP4 失败（不会回退为裸 TS）", e)
            }
            promote(finalTmp, dest)
            onProgress(progressTo)
            return
        }

        // 情况 2：主轨 + 独立音轨。先按需把 TS 轨转成 MP4/m4a，再合并。
        val stages = 1 + (if (!mainFmp4) 1 else 0) + (if (!audioFmp4) 1 else 0)
        var doneStages = 0
        fun stageRange(): Pair<Float, Float> {
            val start = progressFrom + (progressTo - progressFrom) * doneStages / stages
            val end = progressFrom + (progressTo - progressFrom) * (doneStages + 1) / stages
            doneStages++
            return Pair(start, end)
        }

        val videoForMerge: File
        if (mainFmp4) {
            videoForMerge = assembledMain
        } else {
            videoForMerge = File(root, "main.video.mp4")
            videoForMerge.delete()
            val range = stageRange()
            try {
                Muxer.remux(assembledMain, videoForMerge) { p ->
                    onProgress(range.first + (range.second - range.first) * p.coerceIn(0f, 1f))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw failure("HLS 视频轨转封装 MP4 失败（不会回退为裸 TS）", e)
            }
        }

        val audioForMerge: File
        if (audioFmp4) {
            audioForMerge = assembledAudio
        } else {
            audioForMerge = File(root, "audio.m4a")
            audioForMerge.delete()
            val range = stageRange()
            try {
                Muxer.remux(assembledAudio, audioForMerge) { p ->
                    onProgress(range.first + (range.second - range.first) * p.coerceIn(0f, 1f))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw failure("HLS 独立音轨转封装失败（不会回退为无声视频）", e)
            }
        }

        val mergeRange = stageRange()
        try {
            Muxer.mergeVideoAudio(videoForMerge, audioForMerge, finalTmp) { p ->
                onProgress(mergeRange.first + (mergeRange.second - mergeRange.first) * p.coerceIn(0f, 1f))
            }
        } catch (e: CancellationException) {
            finalTmp.delete()
            throw e
        } catch (e: Exception) {
            finalTmp.delete()
            throw failure("HLS 独立音轨合并失败（不会回退为无声视频）", e)
        }
        promote(finalTmp, dest)
        onProgress(progressTo)
    }

    /** 播放列表获取 + 合法性检查 */
    private suspend fun playlist(url: String, headers: Map<String, String>): String {
        val text = ExtractHttp.getText(url, headers)
        if (!text.trimStart().startsWith("#EXTM3U")) {
            throw ExtractException("这不是 m3u8 播放列表，地址可能已失效")
        }
        return text
    }

    /**
     * 把 root 下的成品文件移到 dest。
     * 工作目录与 dest 同父目录，正常情况 rename 即可原子替换；
     * rename 失败（极少见的文件系统差异）则复制到同级临时文件再替换。
     */
    private fun promote(src: File, dest: File) {
        if (!src.isFile) throw ExtractException("HLS 输出文件不存在：" + src.absolutePath)
        dest.parentFile?.mkdirs()
        if (src.renameTo(dest)) return
        val tmp = File(dest.parentFile, dest.name + ".hlstmp")
        try {
            src.inputStream().use { input ->
                FileOutputStream(tmp).use { output -> input.copyTo(output) }
            }
            if (dest.exists() && !dest.delete()) {
                throw IOException("无法替换已存在的输出文件：" + dest.absolutePath)
            }
            if (!tmp.renameTo(dest)) throw IOException("输出文件改名失败：" + dest.absolutePath)
            src.delete()
        } catch (e: Exception) {
            tmp.delete()
            throw ExtractException("HLS 输出文件写入失败：" + (e.message ?: e.javaClass.simpleName))
        }
    }

    /** 下载单个资源（分片 / 密钥 / init），网络或非 2xx 时重试 2 次；协程取消会立刻 cancel OkHttp 请求 */
    private suspend fun fetch(url: String, headers: Map<String, String>, what: String): ByteArray {
        var last: Exception? = null
        repeat(3) { attempt ->
            currentCoroutineContext().ensureActive()
            try {
                return fetchOnce(url, headers, what)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                last = e
                if (attempt < 2) kotlinx.coroutines.delay(600L * (attempt + 1))
            }
        }
        // 保留 ExtractException 的原始可读消息，不再套一层重复的「下载失败」
        val e = last
        throw if (e is ExtractException) e else ExtractException(what + "下载失败：" + (e?.message ?: "未知错误"))
    }

    /** 单次网络请求，用 OkHttp enqueue + 协程取消回调，避免 execute() 阻塞导致取消不响应 */
    private suspend fun fetchOnce(url: String, headers: Map<String, String>, what: String): ByteArray =
        suspendCancellableCoroutine { cont ->
            val req = Request.Builder().url(url).apply {
                headers.forEach { (k, v) -> header(k, v) }
            }.build()
            val call = ExtractHttp.client.newCall(req)
            cont.invokeOnCancellation { runCatching { call.cancel() } }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) {
                        cont.resumeWithException(ExtractException(what + "下载失败：" + (e.message ?: e.javaClass.simpleName)))
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    // 不在 use 的 inline lambda 里做 non-local return：先收集结果/错误，关闭 response 后再恢复协程
                    var error: ExtractException? = null
                    var bytes: ByteArray? = null
                    try {
                        response.use { resp ->
                            if (!resp.isSuccessful) {
                                error = ExtractException(what + "下载失败（HTTP " + resp.code + "）")
                            } else {
                                val body = resp.body
                                if (body == null) {
                                    error = ExtractException(what + "是空的")
                                } else {
                                    val data: ByteArray? = try {
                                        body.bytes()
                                    } catch (e: Exception) {
                                        error = ExtractException(what + "读取失败：" + (e.message ?: e.javaClass.simpleName))
                                        null
                                    }
                                    if (data != null) {
                                        if (data.isEmpty()) {
                                            error = ExtractException(what + "是空的")
                                        } else {
                                            bytes = data
                                        }
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        error = ExtractException(what + "读取失败：" + (e.message ?: e.javaClass.simpleName))
                    }
                    if (!cont.isActive) return
                    val err = error
                    if (err != null) {
                        cont.resumeWithException(err)
                    } else {
                        val data = bytes
                        if (data != null) {
                            cont.resume(data)
                        } else {
                            cont.resumeWithException(ExtractException(what + "是空的"))
                        }
                    }
                }
            })
        }

    /** 构造带原始异常信息的 ExtractException（ExtractException 构造器不接收 cause，这里补上） */
    private fun failure(message: String, cause: Throwable): ExtractException {
        val detail = cause.message?.takeIf { it.isNotBlank() } ?: cause.javaClass.simpleName
        val ex = ExtractException(message + "：" + detail)
        runCatching { ex.initCause(cause) }
        return ex
    }
}
