package com.saki.videocut

import android.app.Application
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.saki.videocut.bili.BiliHttp
import com.saki.videocut.bili.FileDownloader
import com.saki.videocut.bili.SubtitleApi
import com.saki.videocut.bili.SubtitleTrack
import com.saki.videocut.model.Platform
import com.saki.videocut.extract.ExtractException
import com.saki.videocut.extract.Extractor
import com.saki.videocut.extract.ExtractorHub
import com.saki.videocut.extract.SourceRef
import com.saki.videocut.extract.WebViewExtractor
import com.saki.videocut.extract.Resolved
import com.saki.videocut.data.HistoryQuery
import com.saki.videocut.data.HistorySortKey
import com.saki.videocut.data.HistoryStore
import com.saki.videocut.data.selectSortKey
import com.saki.videocut.data.LocalStore
import com.saki.videocut.data.SettingsStore
import com.saki.videocut.model.VideoInfo
import com.saki.videocut.data.MediaStoreSaver
import com.saki.videocut.media.EditSpec
import com.saki.videocut.media.FrameGrabber
import com.saki.videocut.media.HlsDownloader
import com.saki.videocut.media.Muxer
import com.saki.videocut.media.LocalVideoInfo
import com.saki.videocut.media.VideoEditor
import com.saki.videocut.util.CacheCleaner
import com.saki.videocut.util.LocaleManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import com.google.gson.JsonSyntaxException
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.os.Build
import android.os.StatFs
import com.saki.videocut.enhance.EnhanceConcurrency
import com.saki.videocut.enhance.EnhanceJob
import com.saki.videocut.enhance.EnhanceMath
import com.saki.videocut.enhance.EnhanceNative
import com.saki.videocut.enhance.EnhancePipeline
import com.saki.videocut.enhance.EnhancePipelineImpl
import com.saki.videocut.enhance.EnhanceService
import com.saki.videocut.enhance.EnhanceTuning
import com.saki.videocut.update.UpdateManager
import com.saki.videocut.update.UpdateSource
import com.saki.videocut.update.cooldownRemainingMs
import com.saki.videocut.update.markChecked
import com.saki.videocut.ui.BackgroundAnalyzer
import com.saki.videocut.ui.BgPalette
import com.saki.videocut.ui.ImageCache
import java.text.SimpleDateFormat
import java.util.Date

fun EditSpec.isDefault(): Boolean =
    startMs < 0 && endMs < 0 && cropAspect == 0f && rotateDegrees == 0 && !flipHorizontal &&
        targetHeight == 0 && brightness == 0f && contrast == 1f && saturation == 1f &&
        speed == 1f && volume == 1f && !mute && watermarkText.isBlank()

class AppViewModel(application: Application) : AndroidViewModel(application) {

    private val ctx: Application get() = getApplication()
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var resolved: Resolved? = null
    private var candidates: List<Extractor> = emptyList()
    private var candidatePos: Int = -1
    private var lastInput: String = ""
    /** 本次解析是否由用户手动指定平台；手动指定时不再自动换解析器 */
    private var forcedPlatform: String = ""
    private var job: Job? = null
    private var updateJob: Job? = null
    private val editor by lazy { VideoEditor(ctx) }
    private val historyStore by lazy { HistoryStore(ctx) }
    private val filesRefreshSeq = AtomicLong(0)
    private val settingsStore by lazy { SettingsStore(ctx) }

    init {
        // WebView 兜底解析器需要 Application Context（抖音/西瓜/小红书/快手走 WebView 嗅探）
        WebViewExtractor.init(application)
        refreshFiles()
        // 目录扫描、SharedPreferences 读取与 Gson 解析都放到 IO 线程，别拖慢首帧
        viewModelScope.launch(Dispatchers.IO) {
            val history = historyStore.load()
            // 排序方式跟着上次的选择走；来源筛选不持久化，免得来源删光后列表空着
            val historyQuery = historyStore.loadSort() ?: HistoryQuery()
            val appearance = settingsStore.appearance
            val sessdata = settingsStore.sessdata
            val securityOpen = !settingsStore.securityAccepted
            val noticeOpen = settingsStore.shouldShowNoticeToday()
            val language = LocaleManager.normalize(settingsStore.language)
            val autoCheckUpdate = settingsStore.autoCheckUpdate
            val noticeEnabled = settingsStore.noticeEnabled
            // 启动时清理旧的更新安装包（保留最近一个 .part 供断点续传）
            UpdateManager.cleanupOldApks(application)
            // 读出用户上次选的更新源（默认国内镜像）；检查 / 下载都按它回落
            val preferredSource = UpdateManager.preferredSource(application)
            upd {
                it.copy(
                    history = history,
                    historyQuery = historyQuery,
                    appearance = appearance,
                    sessdata = sessdata,
                    securityOpen = securityOpen,
                    noticeOpen = noticeOpen,
                    language = language,
                    autoCheckUpdate = autoCheckUpdate,
                    noticeEnabled = noticeEnabled,
                    update = it.update.copy(source = preferredSource)
                )
            }
            refreshPalette(appearance)
            // 静默检查更新（失败不打扰）；设置页关掉自动检查后启动不再查
            if (autoCheckUpdate) checkUpdate(manual = false)
        }
    }

    /** 原子读-改-写（CAS）：后台线程迟到的进度回调不会覆盖主线程刚写入的完成 / 失败态 */
    private fun upd(block: (UiState) -> UiState) {
        _state.update(block)
    }

    private fun report(fraction: Float) =
        upd { s -> s.copy(task = s.task?.copy(fraction = fraction.coerceIn(0f, 1f))) }

    private fun launchTask(label: String, dialogOnError: Boolean = false, block: suspend () -> Unit) {
        job?.cancel()
        job = viewModelScope.launch {
            upd { it.copy(task = TaskProgress(label), message = null) }
            try {
                block()
                upd { it.copy(task = null) }
            } catch (e: CancellationException) {
                upd { it.copy(task = null, message = "已取消") }
                throw e
            } catch (e: Exception) {
                if (dialogOnError) {
                    upd { it.copy(task = null, error = classifyError(e)) }
                } else {
                    upd { it.copy(task = null, message = "失败：" + (e.message ?: e.javaClass.simpleName)) }
                }
            }
        }
    }

    // ---------- 输入 ----------

    fun setInput(s: String) = upd { it.copy(input = s) }
    fun setSessdata(s: String) {
        val v = s.trim()
        settingsStore.sessdata = v
        upd { it.copy(sessdata = v) }
    }
    fun clearMessage() = upd { it.copy(message = null) }

    /** 手动指定解析平台（Platform.id），传空串恢复自动识别 */
    fun setPlatformHint(id: String) = upd { it.copy(platformHint = id) }

    fun parse() {
        val input = _state.value.input.trim()
        if (input.isEmpty()) {
            upd { it.copy(message = "先粘贴视频链接或分享文案") }
            return
        }
        launchTask("解析视频", true) { doParse() }
    }

    /**
     * 解析主体（parse / openRecent / previewHistory 共用）：按当前输入解析，
     * 手动指定平台时走 pickForced，否则按注册顺序挑解析器；成功后写回 info / 历史 / 封面 / 播放地址。
     * @return 解析成功（state.info != null）时为 true
     */
    private suspend fun doParse(): Boolean {
        val input = _state.value.input.trim()
        if (input.isEmpty()) {
            upd { it.copy(message = "先粘贴视频链接或分享文案") }
            return false
        }
        lastInput = input
        val hint = _state.value.platformHint
        forcedPlatform = hint
        val p = if (hint.isBlank()) pickExtractor(input, 0) else pickForced(input, hint)
        resolved = Resolved(p.extractor, p.ref)
        candidatePos = p.pos
        val info = p.info
        val idx = pageIndexOf(info, p.ref)
        upd { it.copy(info = info, pageIndex = idx, play = null, selectedQn = 0, cover = null) }
        addHistory(info, input)
        loadCover(info)
        loadPlay()
        return _state.value.info != null
    }

    private data class Pick(
        val pos: Int,
        val extractor: Extractor,
        val ref: SourceRef,
        val info: VideoInfo
    )

    private fun pageIndexOf(info: VideoInfo, ref: SourceRef): Int =
        (ref.page - 1).coerceIn(0, (info.pages.size - 1).coerceAtLeast(0))

    /** 按注册顺序逐个尝试能识别该链接的解析器，第一个能拿到视频信息的胜出 */
    private suspend fun pickExtractor(input: String, startFrom: Int): Pick {
        val list = ExtractorHub.extractors.filter {
            runCatching { it.matches(input) }.getOrDefault(false)
        }
        if (list.isEmpty()) throw ExtractException("没认出来这是哪个平台的链接，检查一下链接有没有复制完整")
        candidates = list
        var last: Exception? = null
        for (i in startFrom.coerceAtLeast(0) until list.size) {
            val ex = list[i]
            try {
                val ref = ex.resolve(input)
                val info = ex.fetchInfo(ref)
                if (info.pages.isEmpty()) throw ExtractException("这个链接没有解析出可播放的视频")
                return Pick(i, ex, ref, info)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: ExtractException("解析失败")
    }

    /** 用户手动指定了平台：只走该平台的解析器，不做 matches 判断，失败直接抛错 */
    private suspend fun pickForced(input: String, platformId: String): Pick {
        val ex = ExtractorHub.extractors.firstOrNull { it.platform.id == platformId }
            ?: throw ExtractException("没有「" + Platform.fromId(platformId).label + "」的解析器")
        candidates = listOf(ex)
        val ref = ex.resolve(input)
        val info = ex.fetchInfo(ref)
        if (info.pages.isEmpty()) throw ExtractException("这个链接没有解析出可播放的视频")
        return Pick(0, ex, ref, info)
    }

    private suspend fun loadPlay() {
        var r = resolved ?: throw ExtractException("没有可用的视频引用")
        val st = _state.value
        var info = st.info ?: throw ExtractException("没有视频信息")
        var page = info.pages.getOrNull(st.pageIndex) ?: info.pages.firstOrNull()
            ?: throw ExtractException("该视频没有可用的分P")
        val play = try {
            // SESSDATA 只交给 B 站解析器；其它平台一律 null（见 sessionTokenFor）
            r.extractor.fetchPlay(r.ref, page, 0, sessionTokenFor(r.extractor.platform, st.sessdata))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 当前解析器取不到播放地址：换排在它后面的候选解析器再试一次
            if (lastInput.isBlank() || forcedPlatform.isNotBlank()) throw e
            val p = pickExtractor(lastInput, candidatePos + 1)
            val next = Resolved(p.extractor, p.ref)
            resolved = next
            r = next
            candidatePos = p.pos
            info = p.info
            val idx = pageIndexOf(info, p.ref)
            page = info.pages.getOrNull(idx) ?: info.pages.firstOrNull()
                ?: throw ExtractException("该视频没有可用的分P")
            upd { it.copy(info = info, pageIndex = idx, cover = null) }
            // 换了解析器：token 必须按新解析器的平台重新判定，不能复用上面那份
            r.extractor.fetchPlay(p.ref, page, 0, sessionTokenFor(p.extractor.platform, st.sessdata))
        }
        val qn = play.streamFor(0)?.qualityId ?: play.currentQuality
        upd { it.copy(play = play, selectedQn = qn) }
        // 播放地址到手后回填刚写的那条历史的视频大小
        backfillHistorySize(
            info,
            (play.streamFor(qn) ?: play.streamFor(0))?.estimatedBytes(info.durationSec) ?: 0L
        )
    }

    fun selectPage(index: Int) {
        val info = _state.value.info ?: return
        if (index !in info.pages.indices) return
        upd { it.copy(pageIndex = index, play = null) }
        launchTask("读取分P", true) { loadPlay() }
    }

    fun selectQuality(qn: Int) = upd { it.copy(selectedQn = qn) }

    private fun loadCover(info: VideoInfo) {
        viewModelScope.launch(Dispatchers.IO) {
            val bmp = runCatching {
                val req = Request.Builder().url(info.coverUrl).apply {
                    headersOf(info.headers).forEach { (k, v) -> header(k, v) }
                }.build()
                BiliHttp.client.newCall(req).execute().use { resp ->
                    BitmapFactory.decodeStream(resp.body?.byteStream())
                }
            }.getOrNull()
            upd { it.copy(cover = bmp) }
        }
    }

    /** 流或视频信息自带的请求头优先，缺失时回落到 B 站 CDN 头 */
    private fun headersOf(headers: Map<String, String>): Map<String, String> =
        if (headers.isEmpty()) BiliHttp.cdnHeaders() else headers

    private fun currentStream() = _state.value.let { st ->
        st.play?.streamFor(st.selectedQn)
    }

    // ---------- 在线预览 ----------

    fun previewOnline() {
        doPreviewOnline()
    }

    /** 在线预览主体（previewOnline / previewHistory 共用）：用当前清晰度打开播放器 */
    private fun doPreviewOnline() {
        val st = _state.value
        val info = st.info ?: return
        val stream = currentStream() ?: run {
            upd { it.copy(message = "没有可用的清晰度") }
            return
        }
        val pages = info.pages
        val multi = pages.size > 1
        upd {
            it.copy(
                screen = Screen.Player(
                    PlaySource(
                        title = info.title + " · " + stream.label,
                        videoUrl = stream.videoUrl,
                        audioUrl = stream.audioUrl,
                        directUrl = stream.directUrl,
                        headers = headersOf(stream.headers),
                        container = stream.container,
                        pageIndex = if (multi) st.pageIndex else -1,
                        pageLabels = if (multi) pages.map { p -> "P" + p.page + " " + p.part } else emptyList()
                    )
                )
            )
        }
    }

    /** 播放页里切换分P：重新取该分P的播放地址后换成新的播放源 */
    fun previewPage(index: Int) {
        val st = _state.value
        val info = st.info ?: return
        if (index !in info.pages.indices || index == st.pageIndex) return
        launchTask("读取分P", true) {
            upd { it.copy(pageIndex = index, play = null) }
            loadPlay()
            doPreviewOnline()
        }
    }

    private val localPageRegex = Regex("^(.*)_P(\\d+)_")

    /** 找出同一目录下同一条帖子的其它分P文件（下载时文件名形如 标题_P2_分P名.mp4） */
    private fun localPageSiblings(f: File): List<File> {
        val base = localPageRegex.find(f.name)?.groupValues?.get(1) ?: return listOf(f)
        val parent = f.parentFile ?: return listOf(f)
        val all = parent.listFiles()?.filter { it.isFile && localPageRegex.find(it.name)?.groupValues?.get(1) == base }
            ?: return listOf(f)
        val sorted = all.sortedBy { localPageRegex.find(it.name)?.groupValues?.get(2)?.toIntOrNull() ?: 0 }
        return if (sorted.size > 1 && sorted.any { it.absolutePath == f.absolutePath }) sorted else listOf(f)
    }

    fun playLocal(f: LocalFile) {
        if (!f.file.exists() || f.file.length() <= 0L) {
            upd { it.copy(message = "文件不存在或大小为 0，无法播放") }
            return
        }
        val sib = localPageSiblings(f.file)
        val multi = sib.size > 1
        val idx = if (multi) sib.indexOfFirst { it.absolutePath == f.file.absolutePath }.coerceAtLeast(0) else -1
        upd {
            it.copy(
                screen = Screen.Player(
                    PlaySource(
                        title = f.name,
                        localFile = f.file,
                        pageIndex = idx,
                        pageLabels = if (multi) sib.map { s -> "P" + (localPageRegex.find(s.name)?.groupValues?.get(2) ?: "") } else emptyList(),
                        siblings = if (multi) sib else emptyList()
                    )
                )
            )
        }
    }

    /** 本地播放页里切换到同一条帖子的另一个分P文件 */
    fun playLocalSibling(index: Int) {
        val src = (_state.value.screen as? Screen.Player)?.source ?: return
        val target = src.siblings.getOrNull(index) ?: return
        if (!target.exists() || target.length() <= 0L) {
            upd { it.copy(message = "文件不存在或大小为 0，无法播放") }
            return
        }
        upd { it.copy(screen = Screen.Player(src.copy(title = target.name, localFile = target, pageIndex = index))) }
    }

    /** 界面层直接提示一条消息（走全局 Snackbar） */
    fun notify(msg: String) = upd { it.copy(message = msg) }

    fun editFile(f: LocalFile) = upd { it.copy(screen = Screen.Editor(f.file)) }

    fun goHome() = upd { it.copy(screen = Screen.Home) }

    // ---------- 下载 ----------

    fun downloadCurrent() {
        val stream = currentStream() ?: run {
            upd { it.copy(message = "没有可用的清晰度") }
            return
        }
        launchTask("下载 " + stream.label) { doDownloadCurrent() }
    }

    /** 下载主体：按当前 state 的分P与清晰度落盘（downloadCurrent / downloadPages 共用） */
    private suspend fun doDownloadCurrent(quiet: Boolean = false) {
        val st = _state.value
        val info = st.info ?: return
        val stream = currentStream() ?: throw ExtractException("没有可用的清晰度")
        val page = info.pages.getOrNull(st.pageIndex)
        val suffix = if (info.pages.size > 1 && page != null) "_P" + page.page + "_" + page.part else ""
        val fileName = LocalStore.safeName(info.title + suffix, "mp4")
        val duration = page?.durationSec ?: info.durationSec
        val streamHeaders = headersOf(stream.headers)

        run {
            val out = LocalStore.uniqueFile(LocalStore.downloads(ctx), fileName)
            if (stream.isDash) {
                val audioUrl = stream.audioUrl ?: throw ExtractException("该清晰度没有音频轨")
                val videoUrl = stream.videoUrl ?: throw ExtractException("该清晰度没有视频轨")
                val tmpV = LocalStore.temp(ctx).resolve(out.nameWithoutExtension + ".video.m4s")
                val tmpA = LocalStore.temp(ctx).resolve(out.nameWithoutExtension + ".audio.m4s")
                val total = stream.estimatedBytes(duration).coerceAtLeast(1L)
                val doneV = AtomicLong(0)
                val doneA = AtomicLong(0)
                try {
                    coroutineScope {
                        launch(Dispatchers.IO) {
                            FileDownloader.download(videoUrl, stream.videoBackupUrls, tmpV, streamHeaders) { d, _ ->
                                doneV.set(d)
                                report((doneV.get() + doneA.get()).toFloat() / total)
                            }
                        }
                        launch(Dispatchers.IO) {
                            FileDownloader.download(audioUrl, stream.audioBackupUrls, tmpA, streamHeaders) { d, _ ->
                                doneA.set(d)
                                report((doneV.get() + doneA.get()).toFloat() / total)
                            }
                        }
                    }
                    upd { it.copy(task = TaskProgress("合并 MP4", 0f)) }
                    Muxer.mergeVideoAudio(tmpV, tmpA, out) { p -> report(p) }
                } finally {
                    tmpV.delete()
                    tmpA.delete()
                }
            } else {
                val direct = stream.directUrl ?: throw ExtractException("没有可用的下载地址")
                val isHls = stream.container == "m3u8" ||
                    direct.substringBefore('?').endsWith(".m3u8", ignoreCase = true)
                if (isHls) {
                    val tmp = LocalStore.temp(ctx).resolve(out.nameWithoutExtension + ".hls")
                    val res = HlsDownloader.download(direct, tmp, streamHeaders) { p -> report(p) }
                    if (res.fragmentedMp4) {
                        res.file.copyTo(out, overwrite = true)
                    } else {
                        upd { it.copy(task = TaskProgress("转封装 MP4", 0f)) }
                        try {
                            Muxer.remux(res.file, out) { p -> report(p) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            res.file.copyTo(out, overwrite = true)
                        }
                    }
                    res.file.delete()
                } else {
                    val isFlv = direct.substringBefore('?').endsWith(".flv", ignoreCase = true)
                    val target = if (isFlv) LocalStore.temp(ctx).resolve(out.nameWithoutExtension + ".flv") else out
                    FileDownloader.download(direct, stream.directBackupUrls, target, streamHeaders) { d, t ->
                        report(if (t > 0) d.toFloat() / t else -1f)
                    }
                    if (isFlv) {
                        upd { it.copy(task = TaskProgress("转封装 MP4", 0f)) }
                        Muxer.remux(target, out) { p -> report(p) }
                        target.delete()
                    }
                }
            }
            refreshFiles()
            if (!quiet) upd { it.copy(message = "已保存：" + out.name) }
        }
    }

    /** 批量下载选中的分P：逐个取播放地址再落盘，单个失败不中断，最后汇总提示 */
    fun downloadPages(indices: List<Int>) {
        val info = _state.value.info ?: return
        val targets = indices.filter { it in info.pages.indices }.distinct().sorted()
        if (targets.isEmpty()) {
            upd { it.copy(message = "请先勾选要下载的分P") }
            return
        }
        if (targets.size == 1 && targets[0] == _state.value.pageIndex) {
            downloadCurrent()
            return
        }
        launchTask("批量下载 " + targets.size + " 个分P") {
            val original = _state.value.pageIndex
            val ok = ArrayList<String>()
            val failed = ArrayList<String>()
            targets.forEachIndexed { i, idx ->
                val page = info.pages[idx]
                upd {
                    it.copy(
                        pageIndex = idx,
                        play = null,
                        task = TaskProgress("批量下载 " + (i + 1) + "/" + targets.size + " · P" + page.page, -1f)
                    )
                }
                try {
                    loadPlay()
                    doDownloadCurrent(quiet = true)
                    ok.add("P" + page.page)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed.add("P" + page.page + "（" + (e.message ?: e.javaClass.simpleName) + "）")
                }
            }
            upd { it.copy(pageIndex = original, play = null) }
            try {
                loadPlay()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
            val msg = buildString {
                append("批量下载完成：成功 " + ok.size + " 个")
                if (failed.isNotEmpty()) {
                    append("，失败 " + failed.size + " 个（" + failed.joinToString("；") + "）")
                }
            }
            upd { it.copy(task = null, message = msg) }
        }
    }

    fun downloadCover() {
        val info = _state.value.info ?: return
        launchTask("下载封面") {
            val out = LocalStore.uniqueFile(
                LocalStore.exports(ctx),
                LocalStore.safeName(info.title + "_cover", "jpg")
            )
            val req = Request.Builder().url(info.coverUrl).apply {
                headersOf(info.headers).forEach { (k, v) -> header(k, v) }
            }.build()
            BiliHttp.client.newCall(req).execute().use { resp ->
                val body = resp.body ?: throw ExtractException("封面下载失败")
                out.outputStream().use { body.byteStream().copyTo(it) }
            }
            refreshFiles()
            upd { it.copy(message = "封面已保存：" + out.name) }
        }
    }

    fun cancelTask() {
        job?.cancel()
        editor.cancel()
    }

    // ---------- 本地文件 ----------

    /**
     * 目录扫描 + 完整性检测放到 IO 线程；用序号丢弃过期结果，
     * 避免连续操作时旧扫描覆盖新状态（例如已删除的文件又出现）。
     */
    fun refreshFiles() {
        val seq = filesRefreshSeq.incrementAndGet()
        viewModelScope.launch(Dispatchers.IO) {
            val files = runCatching { LocalStore.list(ctx) }.getOrNull() ?: return@launch
            if (seq == filesRefreshSeq.get()) upd { it.copy(files = files) }
        }
    }

    fun deleteFile(f: LocalFile) {
        f.file.delete()
        refreshFiles()
        upd { it.copy(message = "已删除：" + f.name) }
    }

    fun saveToGallery(f: LocalFile) {
        viewModelScope.launch(Dispatchers.IO) {
            val uri = MediaStoreSaver.save(ctx, f.file)
            upd { it.copy(message = if (uri != null) "已存入系统相册/音乐库：" + f.name else "保存失败：" + f.name) }
        }
    }

    fun importLocal(uri: Uri) {
        launchTask("导入视频") {
            val raw = queryName(uri) ?: ("import_" + System.currentTimeMillis() + ".mp4")
            val ext = raw.substringAfterLast('.', "mp4").ifBlank { "mp4" }
            val out = LocalStore.uniqueFile(
                LocalStore.downloads(ctx),
                LocalStore.safeName(raw.substringBeforeLast('.', raw), ext)
            )
            ctx.contentResolver.openInputStream(uri).use { input ->
                requireNotNull(input) { "无法读取所选文件" }
                out.outputStream().use { input.copyTo(it) }
            }
            refreshFiles()
            upd { it.copy(message = "已导入：" + out.name) }
        }
    }

    private fun queryName(uri: Uri): String? = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    // ---------- 剪辑 ----------

    fun exportEdited(src: File, spec: EditSpec, concat: List<File>) {
        launchTask("导出中") {
            val out = LocalStore.uniqueFile(
                LocalStore.exports(ctx),
                LocalStore.safeName(src.nameWithoutExtension + "_edit", "mp4")
            )
            if (concat.isEmpty()) {
                editor.export(src, spec, out) { p -> report(p) }
            } else if (spec.isDefault()) {
                editor.concat(listOf(src) + concat, out) { p -> report(p) }
            } else {
                val head = LocalStore.temp(ctx).resolve("head_" + System.currentTimeMillis() + ".mp4")
                try {
                    editor.export(src, spec, head) { p -> report(p * 0.5f) }
                    editor.concat(listOf(head) + concat, out) { p -> report(0.5f + p * 0.5f) }
                } finally {
                    head.delete()
                }
            }
            refreshFiles()
            upd { it.copy(message = "导出完成：" + out.name) }
        }
    }

    fun grabFrame(src: File, timeMs: Long) {
        launchTask("截取当前帧") {
            val out = LocalStore.uniqueFile(
                LocalStore.exports(ctx),
                LocalStore.safeName(src.nameWithoutExtension + "_frame_" + (timeMs / 1000) + "s", "jpg")
            )
            FrameGrabber.grab(src, timeMs, out)
            refreshFiles()
            upd { it.copy(message = "已截帧：" + out.name) }
        }
    }

    fun extractAudio(src: File) {
        launchTask("提取音频") {
            val out = LocalStore.uniqueFile(
                LocalStore.exports(ctx),
                LocalStore.safeName(src.nameWithoutExtension + "_audio", "m4a")
            )
            Muxer.extractAudio(src, out) { p -> report(p) }
            refreshFiles()
            upd { it.copy(message = "音频已提取：" + out.name) }
        }
    }

    // ---------- 导航 / 历史 / 外观 ----------

    fun setTab(t: Tab) = upd { it.copy(tab = t) }

    fun toggleRail() = upd { it.copy(railCollapsed = !it.railCollapsed) }

    /** 打开个性化配置页 */
    fun openPersonalize() = upd { it.copy(screen = Screen.Personalize) }

    /** 进入设置页，并顺手刷新封面缓存占用 */
    fun openSettings() {
        upd { it.copy(screen = Screen.Settings) }
        refreshImageCacheSize()
    }

    /** 首页「最近解析」点一条：切到历史页并定位高亮那一条（不再重新解析） */
    fun openHistoryFromHome(entry: HistoryEntry) =
        upd { it.copy(tab = Tab.HISTORY, historyFocus = entry.timestamp) }

    /** 历史页高亮结束后清掉定位标记 */
    fun clearHistoryFocus() = upd { it.copy(historyFocus = 0L) }

    /** 把一条历史记录的输入与平台填回状态并回到首页（不触发解析） */
    private fun applyHistoryEntry(entry: HistoryEntry) {
        upd {
            it.copy(
                input = entry.input.ifBlank { entry.url },
                platformHint = entry.platform,
                tab = Tab.HOME,
                screen = Screen.Home
            )
        }
    }

    /** 首页「最近解析」/ 历史里点一条：回到首页重新解析，解析成功后让首页聚焦视频详情卡片 */
    fun openRecent(entry: HistoryEntry) {
        applyHistoryEntry(entry)
        launchTask("解析视频", true) {
            if (doParse()) upd { it.copy(detailFocus = System.currentTimeMillis()) }
        }
    }

    /** 历史里点「在线预览」：回到首页重新解析，解析成功后直接进播放器 */
    fun previewHistory(entry: HistoryEntry) {
        applyHistoryEntry(entry)
        launchTask("解析视频", true) {
            if (doParse()) {
                upd { it.copy(detailFocus = System.currentTimeMillis()) }
                doPreviewOnline()
            }
        }
    }

    /** 历史里点「复制链接」：把链接复制到系统剪贴板 */
    fun copyHistoryLink(entry: HistoryEntry) {
        val link = entry.url.ifBlank { entry.input }
        if (link.isBlank()) {
            notify("没有可复制的链接")
            return
        }
        val copied = runCatching {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: throw IllegalStateException("clipboard unavailable")
            cm.setPrimaryClip(ClipData.newPlainText("视频链接", link))
        }.isSuccess
        notify(if (copied) "链接已复制" else "复制失败")
    }

    /** 关闭报错弹窗 */
    fun dismissError() = upd { it.copy(error = null) }

    /** 报错弹窗里的「复制群号」：把反馈群号复制到系统剪贴板 */
    fun copyFeedbackGroup() {
        val copied = runCatching {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: throw IllegalStateException("clipboard unavailable")
            cm.setPrimaryClip(ClipData.newPlainText("反馈群号", FEEDBACK_QQ))
        }.isSuccess
        notify(if (copied) "已复制群号 " + FEEDBACK_QQ else "复制失败")
    }

    /** 按报错类型把异常整理成给用户看的礼貌说明（标题 / 原因 / 原始报错 / 建议） */
    private fun classifyError(e: Throwable): ErrorInfo {
        val raw = e.message?.trim().orEmpty()
        val detail = if (raw.isEmpty()) e.javaClass.simpleName else raw + "（" + e.javaClass.simpleName + "）"
        val code = (e as? ExtractException)?.code ?: 0
        return when {
            code in setOf(-412, -352, -509, -799) -> ErrorInfo(
                title = "对方平台临时拒绝了这次请求",
                reason = "平台的风控或登录校验把这次请求拦了下来（错误码 " + code + "）。",
                detail = detail,
                advice = "请稍等几分钟再试一次；如果是 B 站的高清清晰度或字幕，需要先到「我的」页填写 SESSDATA。"
            )
            e is UnknownHostException || e is SocketTimeoutException || e is ConnectException ->
                ErrorInfo(
                    title = "网络没连上",
                    reason = "没能连到对方的服务器，可能是网络不稳，或者对方站点暂时打不开。",
                    detail = detail,
                    advice = "请检查网络后重试；如果只有这一个平台连不上，多半是对方站点在维护。"
                )
            raw.contains("没认出来") || raw.contains("不属于已知平台") || raw.contains("没有「") ->
                ErrorInfo(
                    title = "没能识别这个链接",
                    reason = "这条链接不属于目前支持的平台，或者复制的时候少了字符。",
                    detail = detail,
                    advice = "请确认链接复制完整；也可以点链接框左边的平台方块，手动指定平台后再试。"
                )
            raw.contains("暂不支持") || raw.contains("暂无法解析") || raw.contains("无法解析") ->
                ErrorInfo(
                    title = "这个平台暂时解析不了",
                    reason = raw,
                    detail = detail,
                    advice = "这类平台需要登录态或只能在官方客户端里播放，App 暂时无能为力。"
                )
            e is IOException || e is JsonSyntaxException || e is IllegalStateException ||
                e is NullPointerException || e is IndexOutOfBoundsException || e is NumberFormatException ->
                ErrorInfo(
                    title = "解析过程出了点问题",
                    reason = "页面结构和程序预期的不一样，没能读出视频信息。",
                    detail = detail,
                    advice = "这多半是平台改了页面，我们会在后续更新里修；先换一条链接试试。"
                )
            else -> ErrorInfo(
                title = "出了点问题",
                reason = if (raw.isEmpty()) "程序在处理这条链接时遇到了意料之外的错误。" else raw,
                detail = detail,
                advice = "可以先重试一次；如果反复出现，欢迎把下面的报错信息发到交流群。"
            )
        }
    }

    private fun addHistory(info: VideoInfo, input: String) {
        val entry = HistoryEntry(
            input = input,
            bvid = info.displayId,
            aid = info.aid,
            title = info.title,
            coverUrl = info.coverUrl,
            ownerName = info.ownerName,
            durationSec = info.durationSec,
            pageCount = info.pages.size,
            timestamp = System.currentTimeMillis(),
            platform = info.platform.id,
            url = info.sourceUrl,
            // 播放地址要等 loadPlay 才拿到，这里先记 0（未知），拿到后回填
            sizeBytes = 0L
        )
        val list = (_state.value.history.filterNot { it.platform == entry.platform && it.bvid == entry.bvid } + entry)
            .sortedByDescending { it.timestamp }
            .take(HistoryStore.MAX)
        historyStore.save(list)
        upd { it.copy(history = list) }
    }

    /** 从历史里点一条：填回输入、回到首页并重新解析 */
    fun openHistory(entry: HistoryEntry) {
        upd {
            it.copy(
                input = entry.url.ifBlank { entry.bvid }.ifBlank { entry.input },
                tab = Tab.HOME,
                screen = Screen.Home
            )
        }
        parse()
    }

    fun deleteHistory(entry: HistoryEntry) {
        val list = _state.value.history.filterNot { it.platform == entry.platform && it.bvid == entry.bvid && it.timestamp == entry.timestamp }
        historyStore.save(list)
        upd { it.copy(history = list) }
    }

    fun clearHistory() {
        historyStore.save(emptyList())
        upd { it.copy(history = emptyList()) }
    }

    /** 播放地址到手后把视频大小回填进历史里对应的最新一条（按 平台 + 标识 找） */
    private fun backfillHistorySize(info: VideoInfo, bytes: Long) {
        if (bytes <= 0L) return
        val old = _state.value.history
        val idx = old.indexOfFirst { it.platform == info.platform.id && it.bvid == info.displayId }
        if (idx < 0 || old[idx].sizeBytes == bytes) return
        val list = old.toMutableList().also { it[idx] = it[idx].copy(sizeBytes = bytes) }
        historyStore.save(list)
        upd { it.copy(history = list) }
    }

    /** 历史页：按来源筛选；空串表示「全部」 */
    fun setHistorySource(source: String) {
        upd { it.copy(historyQuery = it.historyQuery.copy(source = source.trim())) }
    }

    /** 历史页：点排序键——换键回到降序，再点一次当前键切换升 / 降序 */
    fun setHistorySort(key: HistorySortKey) {
        val next = _state.value.historyQuery.selectSortKey(key)
        historyStore.saveSort(next.sortKey, next.ascending)
        upd { it.copy(historyQuery = next) }
    }

    fun setAppearance(a: Appearance) {
        settingsStore.appearance = a
        upd { it.copy(appearance = a) }
        refreshPalette(a)
    }

    /** 自定义背景图片取色：只在 bgMode==2（图片）时解码缩略图做分析，结果进 state.bgPalette */
    private var paletteKey: String = ""

    private fun refreshPalette(a: Appearance) {
        if (a.bgMode != 2 || a.imageUri.isBlank()) {
            paletteKey = ""
            upd { it.copy(bgPalette = BgPalette()) }
            return
        }
        val key = a.imageUri + "|" + a.dim
        if (key == paletteKey) return
        paletteKey = key
        viewModelScope.launch {
            val bmp = ImageCache.loadLocal(ctx, a.imageUri, maxWidth = 96)
            val palette = if (bmp != null) BackgroundAnalyzer.analyze(bmp, a.dim) else BgPalette()
            upd { it.copy(bgPalette = palette) }
        }
    }

    // ---------- 字幕（仅哔哩哔哩官方字幕） ----------

    /** 打开字幕弹窗并拉取字幕轨列表 */
    fun openSubtitles() {
        val st = _state.value
        val info = st.info ?: return
        if (info.platform != Platform.BILI) {
            notify("目前只有哔哩哔哩支持官方字幕提取")
            return
        }
        upd {
            it.copy(
                subtitleOpen = true,
                subtitleLoading = true,
                subtitleTracks = emptyList(),
                subtitleCues = emptyList(),
                subtitleText = "",
                subtitleTrackId = 0L
            )
        }
        viewModelScope.launch {
            try {
                val page = info.pages.getOrNull(_state.value.pageIndex) ?: info.pages.firstOrNull()
                val cid = page?.cid ?: throw ExtractException("缺少分P信息")
                val token = _state.value.sessdata.ifBlank { null }
                val tracks = SubtitleApi.listTracks(info.bvid, info.aid, cid, token)
                val tip = when {
                    tracks.isNotEmpty() -> null
                    token == null -> "没拿到字幕：这个视频可能没有字幕，或需要先在「我的」里填 SESSDATA"
                    else -> "这个视频没有可用字幕"
                }
                upd { it.copy(subtitleTracks = tracks, subtitleLoading = false, message = tip) }
                tracks.firstOrNull()?.let { selectSubtitleTrack(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                upd {
                    it.copy(
                        subtitleLoading = false,
                        message = "字幕获取失败：" + (e.message ?: e.javaClass.simpleName)
                    )
                }
            }
        }
    }

    fun closeSubtitles() = upd { it.copy(subtitleOpen = false) }

    /** 拉取某条字幕轨的正文 */
    fun selectSubtitleTrack(track: SubtitleTrack) {
        upd { it.copy(subtitleLoading = true, subtitleTrackId = track.id) }
        viewModelScope.launch {
            try {
                val cues = SubtitleApi.fetchCues(track, _state.value.sessdata.ifBlank { null })
                upd {
                    it.copy(
                        subtitleCues = cues,
                        subtitleText = SubtitleApi.toPlainText(cues),
                        subtitleLoading = false
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                upd {
                    it.copy(
                        subtitleLoading = false,
                        message = "字幕下载失败：" + (e.message ?: e.javaClass.simpleName)
                    )
                }
            }
        }
    }

    /** 把当前字幕存成 txt（exports 目录） */
    fun saveSubtitleTxt() {
        val st = _state.value
        val text = st.subtitleText
        if (text.isBlank()) {
            notify("没有可保存的字幕")
            return
        }
        launchTask("保存字幕") {
            val title = st.info?.title?.ifBlank { "subtitle" } ?: "subtitle"
            val out = LocalStore.uniqueFile(
                LocalStore.exports(ctx),
                LocalStore.safeName(title + "_字幕", "txt")
            )
            out.writeText(text, Charsets.UTF_8)
            refreshFiles()
            notify("字幕已保存：" + out.name)
        }
    }

    // ---------- 补帧 / 画质增强 ----------

    /** 增强管线全局只持有一份：模型加载与线程配置都在里面，不能每次新建 */
    private val enhancePipeline: EnhancePipeline by lazy { EnhancePipelineImpl(ctx) }

    /** 原生库只有 arm64-v8a 一种 ABI */
    private fun enhanceSupported(): Boolean = Build.SUPPORTED_ABIS.contains("arm64-v8a")

    private fun unsupportedText(): String = "当前设备不支持（仅 64 位 ARM）"

    private fun currentEnhanceFile(): File? = (_state.value.screen as? Screen.Enhance)?.file

    /** 页面已经切走（或换了文件）时不再回写状态，避免串页 */
    private fun sameEnhanceFile(file: File): Boolean =
        currentEnhanceFile()?.absolutePath == file.absolutePath

    private fun msText(ms: Float): String = String.format(Locale.US, "%.1f", ms)

    private fun mbText(bytes: Long): String = String.format(Locale.US, "%.1f MB", bytes / 1048576.0)

    /** 补帧 / 增强失败（含异常）：标题 + 原因 + 报错原文 + 建议，页内红色错误卡片用 */
    private fun enhanceFailure(title: String, e: Throwable): ErrorInfo {
        val raw = e.message?.trim().orEmpty()
        val detail = if (raw.isEmpty()) e.javaClass.simpleName else raw + "（" + e.javaClass.simpleName + "）"
        return ErrorInfo(
            title = title,
            reason = if (raw.isEmpty()) "处理过程中出现了意料之外的错误。" else raw,
            detail = detail,
            advice = "可以点「重新开始」再试一次；如果反复出现，请点「复制群号」加交流群，把上面的报错信息一起发过来。"
        )
    }

    /** 补帧 / 增强没跑起来就被拦下（空间不足 / 服务起不来等）：只有原因，没有异常原文 */
    private fun enhanceRejected(title: String, reason: String): ErrorInfo =
        ErrorInfo(
            title = title,
            reason = reason,
            detail = reason,
            advice = "调整后点「重新开始」再试一次。"
        )

    /** 记下补帧 / 增强失败：页内错误卡片 + 冻结最后一次阶段与百分比（不再走全局 Snackbar） */
    private fun setEnhanceError(info: ErrorInfo, freezeTask: Boolean = false) {
        val frozen = if (freezeTask) _state.value.task else null
        upd { it.copy(enhanceError = info, enhanceFailedTask = frozen) }
    }

    /** 用户点「重新开始」或「清除错误」后复位失败态 */
    fun clearEnhanceError() = upd { it.copy(enhanceError = null, enhanceFailedTask = null) }

    // ---------- C3：CPU 推理调优（线程 / fp16） ----------

    /**
     * 把持久化的线程 / fp16 选择同步到 native，并回写 CPU 能力探测结果。必须在 IO 线程调用。
     *
     * - 线程：持久化值归一化后交给 setThreadsSafe（<= 0 即「自动」，按物理大核数规划）；
     * - fp16：只有 CPU 支持（asimdhp）才真正打开，否则置灰并写明原因；
     * - 任一步失败都只记日志，绝不让异常逃到 UI 线程。
     */
    private fun applyEnhanceTuning() {
        if (!enhanceSupported()) return
        if (!runCatching { EnhanceNative.init() }.getOrDefault(false)) return
        val detected = EnhanceNative.detectedCoresSafe()
        val threads = EnhanceTuning.normalizeThreadChoice(settingsStore.enhanceThreads, detected)
        val supported = EnhanceNative.fp16SupportedSafe()
        val wantFp16 = settingsStore.enhanceFp16 && supported
        if (settingsStore.enhanceThreads != threads) settingsStore.enhanceThreads = threads
        if (settingsStore.enhanceFp16 != wantFp16) settingsStore.enhanceFp16 = wantFp16
        runCatching { EnhanceNative.setThreadsSafe(threads) }
        runCatching { EnhanceNative.setFp16Safe(wantFp16) }
        upd {
            it.copy(
                enhanceThreads = threads,
                enhanceDetectedCores = detected,
                enhanceFp16 = wantFp16,
                enhanceFp16Supported = supported
            )
        }
    }

    /** fp16 与 fp32 的误差超阈值、被 native 自动回退：关掉持久化开关 + 在补帧页给一条可见提示 */
    private fun checkEnhanceFp16Fallback() {
        if (!EnhanceNative.fp16FallbackTriggeredSafe()) return
        EnhanceNative.clearFp16FallbackSafe()
        settingsStore.enhanceFp16 = false
        upd {
            it.copy(
                enhanceFp16 = false,
                enhanceFp16Notice = "超分 fp16 与 fp32 的输出误差超过阈值，已自动回退到 fp32。"
            )
        }
    }

    /** 补帧页「高级」：改 CPU 推理线程数（0 = 自动）；立即持久化并同步到 native，下一次 loadModel 生效 */
    fun setEnhanceThreads(n: Int) {
        val choice = EnhanceTuning.normalizeThreadChoice(n, _state.value.enhanceDetectedCores)
        upd { it.copy(enhanceThreads = choice) }
        viewModelScope.launch(Dispatchers.IO) {
            settingsStore.enhanceThreads = choice
            applyEnhanceTuning()
        }
    }

    /** 补帧页「高级」：实验性超分 fp16 开关；CPU 不支持时拒绝并说明原因 */
    fun setEnhanceFp16(on: Boolean) {
        if (on && !_state.value.enhanceFp16Supported) {
            notify("当前 CPU 不支持 ARMv8.2 半精度（asimdhp），无法开启 fp16")
            return
        }
        upd { it.copy(enhanceFp16 = on, enhanceFp16Notice = null) }
        viewModelScope.launch(Dispatchers.IO) {
            settingsStore.enhanceFp16 = on
            applyEnhanceTuning()
        }
    }

    /** 关掉 fp16 回退提示 */
    fun dismissEnhanceFp16Notice() = upd { it.copy(enhanceFp16Notice = null) }

    /** 进入补帧 / 增强页，并后台探测源视频信息 */
    fun openEnhance(file: File) {
        if (!enhanceSupported()) {
            notify(unsupportedText())
            return
        }
        upd {
            it.copy(
                screen = Screen.Enhance(file),
                enhanceProbing = true,
                enhanceInfo = null,
                enhanceBenchmarking = false,
                enhanceBenchmark = null,
                enhanceOutput = null,
                enhanceError = null,
                enhanceFailedTask = null,
                enhanceFp16Notice = null
            )
        }
        refreshEnhanceInfo()
        // C3：把持久化的线程 / fp16 选择同步到 native，并探测 CPU 能力（线程数 / asimdhp）
        viewModelScope.launch(Dispatchers.IO) { applyEnhanceTuning() }
    }

    /** 重新探测当前增强页的源视频信息 */
    fun refreshEnhanceInfo() {
        val file = currentEnhanceFile() ?: return
        if (!enhanceSupported()) {
            notify(unsupportedText())
            return
        }
        viewModelScope.launch {
            if (sameEnhanceFile(file)) upd { it.copy(enhanceProbing = true) }
            try {
                val info = withContext(Dispatchers.IO) { enhancePipeline.probe(file) }
                if (sameEnhanceFile(file)) upd { it.copy(enhanceProbing = false, enhanceInfo = info) }
            } catch (e: CancellationException) {
                if (sameEnhanceFile(file)) upd { it.copy(enhanceProbing = false) }
                throw e
            } catch (e: Exception) {
                val text = "读取视频信息失败：" + (e.message ?: e.javaClass.simpleName)
                if (sameEnhanceFile(file)) {
                    upd { it.copy(enhanceProbing = false) }
                    // 失败留在补帧页内显示，不走全局 Snackbar
                    setEnhanceError(enhanceFailure("读取视频信息失败", e))
                } else {
                    notify(text)
                }
            }
        }
    }

    /** 跑 10 帧微基准，把单帧耗时 / 后端写进 state */
    fun runEnhanceBenchmark(job: EnhanceJob) {
        if (!enhanceSupported()) {
            notify(unsupportedText())
            return
        }
        // 微基准会取消当前任务并在结束时释放全部模型，补帧 / 其他任务进行中必须拒绝（不能只靠按钮禁用）
        val st = _state.value
        if (!EnhanceConcurrency.canStartBenchmark(st.enhanceRunning, st.task != null)) {
            val reason = EnhanceConcurrency.benchmarkRejectReason(st.enhanceRunning, st.task != null)
                ?: EnhanceConcurrency.REJECT_TASK_ACTIVE
            setEnhanceError(enhanceRejected("微基准没有开始", reason))
            return
        }
        val file = job.input
        launchTask("微基准（10 帧）") {
            if (sameEnhanceFile(file)) upd { it.copy(enhanceBenchmarking = true) }
            try {
                val result = withContext(Dispatchers.IO) {
                    // C3：基准前把线程 / fp16 选择同步到 native（下次 loadModel 生效）
                    applyEnhanceTuning()
                    val r = enhancePipeline.benchmark(file, job, 10)
                    // C3：fp16 误差超阈值被自动回退时，关掉开关并在补帧页给一条可见提示
                    checkEnhanceFp16Fallback()
                    r
                }
                if (sameEnhanceFile(file)) {
                    upd { it.copy(enhanceBenchmarking = false, enhanceBenchmark = result) }
                }
                when {
                    !result.ok -> if (sameEnhanceFile(file)) {
                        // 失败留在补帧页内显示，不走全局 Snackbar
                        setEnhanceError(
                            enhanceRejected("微基准失败", result.message.ifBlank { "微基准没有跑成功。" })
                        )
                    } else {
                        notify("微基准失败：" + result.message)
                    }
                    result.backend == EnhanceNative.BACKEND_CPU ->
                        notify("当前设备 Vulkan 不可用，已回退 CPU，速度会慢很多")
                    else -> notify("微基准完成：单帧约 " + msText(result.msPerFrame) + " 毫秒")
                }
            } catch (e: CancellationException) {
                if (sameEnhanceFile(file)) upd { it.copy(enhanceBenchmarking = false) }
                throw e
            } catch (e: Exception) {
                if (sameEnhanceFile(file)) {
                    upd { it.copy(enhanceBenchmarking = false) }
                    // 失败留在补帧页内：冻结最后一次阶段与百分比 + 红色错误卡片，不走全局 Snackbar
                    setEnhanceError(enhanceFailure("微基准失败", e), freezeTask = true)
                }
            }
        }
    }

    /** 开始增强：起前台服务 -> 跑管线 -> 完成后刷新列表并停服务 */
    fun startEnhance(job: EnhanceJob) {
        if (!enhanceSupported()) {
            notify(unsupportedText())
            return
        }
        val st = _state.value
        if (st.task != null) {
            setEnhanceError(enhanceRejected("补帧 / 增强没有开始", "已有任务在进行，请先等待完成或取消。"))
            return
        }
        val info = st.enhanceInfo
        if (info == null) {
            setEnhanceError(enhanceRejected("补帧 / 增强没有开始", "尚未读取到视频信息，请稍候再试。"))
            return
        }
        val output = LocalStore.uniqueFile(
            LocalStore.exports(ctx),
            LocalStore.safeName(job.input.nameWithoutExtension + "_enhance", "mp4")
        )
        if (runCatching { output.canonicalPath == job.input.canonicalPath }.getOrDefault(false)) {
            setEnhanceError(enhanceRejected("补帧 / 增强没有开始", "输出不能覆盖原视频，已取消处理。"))
            return
        }
        val runJob = job.copy(output = output)
        // 开始前估算体积并检查剩余空间（留 10% 余量）
        val estimate = EnhanceMath.estimate(info, runJob, st.enhanceBenchmark?.msPerFrame ?: 0f, info.videoBitrate)
        val free = freeBytes()
        if (free != null && estimate.estBytes > 0 && free < estimate.estBytes + estimate.estBytes / 10) {
            setEnhanceError(
                enhanceRejected(
                    "补帧 / 增强没有开始",
                    "剩余空间不足：预计需要 " + mbText(estimate.estBytes) + "，当前可用 " + mbText(free) + "。"
                )
            )
            return
        }
        val intent = Intent(ctx, EnhanceService::class.java)
        // 上一次任务的降级 / 超时提示不带进这次任务
        EnhanceService.resetBackgroundRisk()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(intent)
            } else {
                ctx.startService(intent)
            }
        } catch (e: Exception) {
            setEnhanceError(
                enhanceRejected(
                    "补帧 / 增强没有开始",
                    "无法启动前台服务：" + (e.message ?: e.javaClass.simpleName)
                )
            )
            return
        }
        launchTask("补帧 / 增强") {
            if (isLowBattery()) notify("电量低于 15% 且未充电，建议先充电；任务仍会继续")
            upd {
                it.copy(
                    enhanceRunning = true,
                    enhanceOutput = null,
                    enhanceError = null,
                    enhanceFailedTask = null,
                    enhanceBackgroundRisk = false
                )
            }
            try {
                val out = withContext(Dispatchers.IO) {
                    // C3：推理前把线程 / fp16 选择同步到 native（下次 loadModel 生效）
                    applyEnhanceTuning()
                    val result = enhancePipeline.run(runJob) { p ->
                        report(p)
                        val percent = (p * 100f).toInt().coerceIn(0, 100)
                        EnhanceService.update(ctx, percent, "处理中 " + percent + "%")
                        // 前台保活降级 / 到达系统时限：第一次发现时在补帧页提示用户
                        if (EnhanceService.hasBackgroundRisk() && !_state.value.enhanceBackgroundRisk) {
                            upd { it.copy(enhanceBackgroundRisk = true) }
                        }
                    }
                    // C3：fp16 误差超阈值被自动回退时，关掉开关并在补帧页给一条可见提示
                    checkEnhanceFp16Fallback()
                    result
                }
                refreshFiles()
                upd { it.copy(enhanceOutput = out, message = "增强完成：" + out.absolutePath) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 失败留在补帧页内：进度条停在失败态 + 红色错误卡片，不再走全局 Snackbar
                setEnhanceError(enhanceFailure("补帧 / 增强失败", e), freezeTask = true)
            } finally {
                // 两次进度回调之间也可能降级，结束前再确认一次
                if (EnhanceService.hasBackgroundRisk()) upd { it.copy(enhanceBackgroundRisk = true) }
                upd { it.copy(enhanceRunning = false) }
                EnhanceService.stop(ctx)
            }
        }
    }

    /** 取消增强：通知管线停止 + 取消协程 + 停服务 */
    fun cancelEnhance() {
        if (_state.value.enhanceRunning) enhancePipeline.cancel()
        job?.cancel()
        EnhanceService.stop(ctx)
    }

    /** 导出目录所在分区的可用字节数；取不到时返回 null（跳过空间检查） */
    private fun freeBytes(): Long? {
        val dir = LocalStore.exports(ctx)
        val path = if (dir.isDirectory) dir.absolutePath else ctx.filesDir.absolutePath
        return try {
            StatFs(path).availableBytes
        } catch (e: Exception) {
            null
        }
    }

    /** 电量低于 15% 且未充电 */
    private fun isLowBattery(): Boolean {
        val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return false
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        // 读不到电量时返回 0 或 Integer.MIN_VALUE，此时不提示
        return level in 1..14 && !bm.isCharging
    }

    // ---------- 公告 / 安全声明 ----------

    fun dismissSecurity() {
        settingsStore.securityAccepted = true
        upd { it.copy(securityOpen = false) }
    }

    /** 手动打开公告（设置页 / 「我的」页） */
    fun showNotice() = upd { it.copy(noticeOpen = true) }

    /** 手动打开安全声明 */
    fun showSecurity() = upd { it.copy(securityOpen = true) }

    /** 每日公告开关：关掉后启动不再自动弹，仍可手动查看 */
    fun setNoticeEnabled(on: Boolean) {
        upd { it.copy(noticeEnabled = on) }
        viewModelScope.launch(Dispatchers.IO) { settingsStore.noticeEnabled = on }
    }

    /** 关闭公告；dontShowToday 为真时今天不再弹 */
    fun dismissNotice(dontShowToday: Boolean) {
        if (dontShowToday) settingsStore.noticeMutedDate = settingsStore.todayString()
        upd { it.copy(noticeOpen = false) }
    }

    // ---------- 应用内更新 ----------

    /** 剩余冷却时间文案：X 小时 Y 分钟（不足一分钟按一分钟算） */
    private fun cooldownWaitText(ms: Long): String {
        val minutes = ((ms + 59_999L) / 60_000L).coerceAtLeast(1L)
        return (minutes / 60).toString() + " 小时 " + (minutes % 60).toString() + " 分钟"
    }

    /** 启动时静默检查更新开关（设置页） */
    fun setAutoCheckUpdate(on: Boolean) {
        upd { it.copy(autoCheckUpdate = on) }
        viewModelScope.launch(Dispatchers.IO) { settingsStore.autoCheckUpdate = on }
    }

    /** 切换界面语言：落盘后由界面 recreate() 重新加载资源 */
    fun setLanguage(tag: String) {
        val normalized = LocaleManager.normalize(tag)
        upd { it.copy(language = normalized) }
        viewModelScope.launch(Dispatchers.IO) { LocaleManager.save(ctx, normalized) }
    }

    /** 设置页：刷新封面缓存占用 */
    fun refreshImageCacheSize() {
        viewModelScope.launch(Dispatchers.IO) {
            val size = CacheCleaner.dirSize(File(ctx.cacheDir, "img"))
            upd { it.copy(imageCacheBytes = size) }
        }
    }

    /** 设置页：清掉封面图磁盘缓存 */
    fun clearImageCache() {
        viewModelScope.launch(Dispatchers.IO) {
            val freed = CacheCleaner.deleteContents(File(ctx.cacheDir, "img"))
            upd { it.copy(imageCacheBytes = 0L) }
            notify(
                if (freed > 0L) "已清理封面缓存 " + LocalVideoInfo.formatSize(freed)
                else "没有可清理的封面缓存"
            )
        }
    }

    /** manual=true 时把「已是最新 / 检查失败」用 Snackbar 告诉用户；启动静默检查失败不打扰 */
    fun checkUpdate(manual: Boolean) {
        if (_state.value.update.checking) return
        // 冷却按源区分：仓库路线（镜像 / 直连）不设冷却；只有首选 OSS 且上次真的打了 OSS 才受 24 小时冷却
        val preferred = _state.value.update.source
        val remaining = if (preferred == UpdateSource.OSS) cooldownRemainingMs(ctx) else 0L
        if (remaining > 0L) {
            if (manual) notify("距离上次 OSS 检查不足 24 小时，还需等待 " + cooldownWaitText(remaining))
            return
        }
        // 首选源；OSS 未配置时只是不在回落链里，不再直接拦截
        upd { it.copy(update = it.update.copy(checking = true, error = null)) }
        viewModelScope.launch {
            try {
                val (info, used) = UpdateManager.fetchVersionAuto(preferred)
                // 请求成功才记录冷却；失败不记录，允许重试
                withContext(Dispatchers.IO) { markChecked(ctx, used) }
                if (UpdateManager.isNewer(info.versionCode, BuildConfig.VERSION_CODE)) {
                    upd {
                        it.copy(
                            update = UpdateState(
                                info = info,
                                dialogOpen = true,
                                source = preferred,
                                usedSource = used
                            )
                        )
                    }
                } else {
                    upd { it.copy(update = UpdateState(source = preferred, usedSource = used)) }
                    if (manual) notify("已是最新版本（" + BuildConfig.VERSION_NAME + "）")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                upd { it.copy(update = UpdateState(source = preferred)) }
                // fetchVersionAuto 的消息里已经列出试过的源
                if (manual) notify("检查更新失败：" + (e.message ?: e.javaClass.simpleName))
            }
        }
    }

    fun dismissUpdate() = upd { it.copy(update = it.update.copy(dialogOpen = false)) }

    /** 切换首选更新源（持久化到 saki_update/source）；下次检查 / 下载按新源回落 */
    fun setUpdateSource(source: UpdateSource) {
        UpdateManager.setPreferredSource(ctx, source)
        upd { it.copy(update = it.update.copy(source = source)) }
    }

    fun startUpdateDownload() {
        val info = _state.value.update.info ?: return
        if (_state.value.update.downloading) return
        upd {
            it.copy(
                update = it.update.copy(
                    downloading = true,
                    downloaded = 0L,
                    total = info.size,
                    error = null,
                    apk = null,
                    needPermission = false,
                    resumedFrom = 0L
                )
            )
        }
        updateJob?.cancel()
        updateJob = viewModelScope.launch {
            try {
                val preferred = _state.value.update.source
                val f = UpdateManager.download(
                    context = ctx,
                    info = info,
                    preferred = preferred,
                    onProgress = { done, total ->
                        upd { s ->
                            s.copy(
                                update = s.update.copy(
                                    downloaded = done,
                                    total = if (total > 0) total else info.size
                                )
                            )
                        }
                    },
                    onResume = { resumed ->
                        upd { s -> s.copy(update = s.update.copy(resumedFrom = resumed)) }
                    },
                    onSource = { used ->
                        upd { s -> s.copy(update = s.update.copy(usedSource = used)) }
                    }
                )
                upd {
                    it.copy(
                        update = it.update.copy(
                            downloading = false,
                            apk = f,
                            downloaded = f.length(),
                            total = f.length()
                        )
                    )
                }
                // 下载完成直接拉起系统安装
                installUpdate()
            } catch (e: CancellationException) {
                upd { it.copy(update = it.update.copy(downloading = false)) }
                throw e
            } catch (e: Exception) {
                upd {
                    it.copy(
                        update = it.update.copy(
                            downloading = false,
                            error = e.message ?: e.javaClass.simpleName
                        )
                    )
                }
            }
        }
    }

    fun cancelUpdateDownload() {
        updateJob?.cancel()
        updateJob = null
        upd { it.copy(update = it.update.copy(downloading = false)) }
    }

    /** 拉起系统安装；未授权「安装未知应用」时先引导去设置 */
    fun installUpdate() {
        val apk = _state.value.update.apk ?: return
        if (!UpdateManager.canInstallPackages(ctx)) {
            upd { it.copy(update = it.update.copy(needPermission = true)) }
            return
        }
        upd { it.copy(update = it.update.copy(needPermission = false)) }
        runCatching { ctx.startActivity(UpdateManager.installIntent(ctx, apk)) }
            .onFailure { e ->
                upd { s -> s.copy(update = s.update.copy(error = "无法拉起安装：" + (e.message ?: ""))) }
            }
    }

    fun openUnknownSourceSettings() {
        runCatching { ctx.startActivity(UpdateManager.unknownSourceSettingsIntent(ctx)) }
            .onFailure { e -> notify("无法打开设置：" + (e.message ?: "")) }
    }
}

/**
 * SESSDATA 只交给 B 站解析器；其它平台（腾讯 / 抖音 / 西瓜 / 小红书 / 快手 / WebView 兜底）一律拿 null。
 * 纯函数，便于单测。
 */
internal fun sessionTokenFor(platform: Platform, sessdata: String): String? =
    if (platform == Platform.BILI) sessdata.ifBlank { null } else null
