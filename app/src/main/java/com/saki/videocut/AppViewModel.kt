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
import com.saki.videocut.filemode.download.ResumePolicy
import com.saki.videocut.model.MediaStream
import com.saki.videocut.model.Platform
import com.saki.videocut.model.PlayResult
import com.saki.videocut.extract.ExtractException
import com.saki.videocut.extract.Extractor
import com.saki.videocut.extract.ExtractorHub
import com.saki.videocut.extract.SourceRef
import com.saki.videocut.extract.Resolved
import com.saki.videocut.data.HistoryQuery
import com.saki.videocut.data.HistorySortKey
import com.saki.videocut.data.HistoryStore
import com.saki.videocut.data.selectSortKey
import com.saki.videocut.data.LocalStore
import com.saki.videocut.data.SettingsStore
import com.saki.videocut.data.LiveCredentialStore
import com.saki.videocut.live.LiveHttp
import com.saki.videocut.live.LiveImageLoader
import com.saki.videocut.live.login.DeviceLoginStart
import com.saki.videocut.live.login.LiveOAuthManager
import com.saki.videocut.live.login.OAuthLoginResult
import com.saki.videocut.imagetext.ImageTextHub
import com.saki.videocut.model.ImageTextPost
import com.saki.videocut.model.VideoInfo
import com.saki.videocut.data.MediaStoreSaver
import com.saki.videocut.media.EditSpec
import com.saki.videocut.media.FrameGrabber
import com.saki.videocut.media.HlsDownloader
import com.saki.videocut.media.HlsWork
import com.saki.videocut.media.Muxer
import com.saki.videocut.media.LocalVideoInfo
import com.saki.videocut.media.VideoEditor
import com.saki.videocut.mode.AppMode
import com.saki.videocut.mode.ModeSpecs
import com.saki.videocut.util.CacheCleaner
import com.saki.videocut.util.ErrorCatalog
import com.saki.videocut.util.ErrorKind
import com.saki.videocut.util.LocaleManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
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
import java.security.MessageDigest
import com.google.gson.JsonSyntaxException
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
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
import com.saki.videocut.kernel.api.KernelApi
import com.saki.videocut.kernel.api.KernelRuntime
import com.saki.videocut.kernelhost.ExtractorKernelHost
import com.saki.videocut.kernelhost.KernelChannel
import com.saki.videocut.kernelhost.KernelError
import com.saki.videocut.kernelhost.KernelHostState
import com.saki.videocut.kernelhost.KernelRules
import com.saki.videocut.kernelhost.KernelStore
import com.saki.videocut.kernelhost.KernelUpdateCheck
import com.saki.videocut.kernelhost.KernelUpdateException
import com.saki.videocut.kernelhost.KernelUpdater
import com.saki.videocut.update.UpdateManager
import com.saki.videocut.update.UpdateSource
import com.saki.videocut.update.cooldownRemainingMs
import com.saki.videocut.update.markChecked
import com.saki.videocut.ui.BackgroundAnalyzer
import com.saki.videocut.ui.BgPalette
import com.saki.videocut.ui.ImageCache
import com.saki.videocut.ui.NavRules
import java.text.SimpleDateFormat
import java.util.Date

private const val KERNEL_AUTO_CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000
private const val TEMP_STALE_MS = 24L * 60 * 60 * 1000
private const val HLS_WORK_KEEP_MS = 7L * 24 * 60 * 60 * 1000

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
    private var pendingTask: PendingTask? = null

    private class PendingTask(
        val label: String,
        val kind: TaskKind,
        val dialogOnError: Boolean,
        val block: suspend () -> Unit
    )

    /** 发起当前任务的页面；点后台悬浮窗恢复时回到这里 */
    private var taskOrigin: Screen = Screen.Home
    private var updateJob: Job? = null
    private val kernelUpdateLock = AtomicBoolean(false)
    private var kernelRetryChecked = false
    private val editor by lazy { VideoEditor(ctx) }
    private val historyStore by lazy { HistoryStore(ctx) }
    private val filesRefreshSeq = AtomicLong(0)
    /** 封面加载序号：快速连续解析或解析器回退时，只允许最新一次结果写回 cover。 */
    private val coverLoadSeq = AtomicLong(0)
    private val settingsStore by lazy { SettingsStore(ctx) }
    private val liveCredentialStore by lazy { LiveCredentialStore(ctx) }
    private val liveOAuthManager by lazy { LiveOAuthManager(ctx) }

    /** OAuth access token（平台 key → token）；只给 LiveModeHost 构造 LiveAuth，绝不放进 UiState。 */
    val liveOAuthTokens: StateFlow<Map<String, String>>
        get() = liveOAuthManager.tokens

    init {
        // WebView 兜底解析器需要 Application Context（抖音/西瓜/小红书/快手走 WebView 嗅探）
        KernelRuntime.attach(application)
        val builtinKernel = ExtractorKernelHost.builtinKernel()
        upd {
            it.copy(
                kernel = it.kernel.copy(
                    builtinVersion = builtinKernel.versionName,
                    builtinCode = builtinKernel.versionCode,
                    activeVersion = builtinKernel.versionName,
                    activeCode = builtinKernel.versionCode
                )
            )
        }
        // OAuth 账号状态只把显示名/重连提示同步到 UiState；token 仍由凭据管理器单独持有。
        viewModelScope.launch {
            liveOAuthManager.accounts.collect { accounts ->
                upd { it.copy(liveOAuthAccounts = accounts) }
            }
        }
        refreshFiles()
        // 目录扫描、SharedPreferences 读取与 Gson 解析都放到 IO 线程，别拖慢首帧
        viewModelScope.launch(Dispatchers.IO) {
            val history = historyStore.load()
            // 排序方式跟着上次的选择走；来源筛选不持久化，免得来源删光后列表空着
            val historyQuery = historyStore.loadSort() ?: HistoryQuery()
            // 旧版本存档缺字段时 Gson 会给 0f，统一过一遍 sanitized() 夹回默认值（任务 H1）
            val appearance = settingsStore.appearance.sanitized()
            val sessdata = settingsStore.sessdata
            val liveCookies = liveCredentialStore.readAll()
            val securityOpen = !settingsStore.securityAccepted
            val noticeOpen = settingsStore.shouldShowNoticeToday()
            val language = LocaleManager.normalize(settingsStore.language)
            val autoCheckUpdate = settingsStore.autoCheckUpdate
            val noticeEnabled = settingsStore.noticeEnabled
            val taskFloatEnabled = settingsStore.taskFloatEnabled
            val taskFloatSnap = settingsStore.taskFloatSnap
            // C：恢复上次停留的模式与底栏项（杀进程重开回到原处）。
            // 存档里的 tab 必须仍属于该模式，否则只恢复模式、底栏回该模式第一项。
            val savedMode = AppMode.fromId(settingsStore.lastMode.ifBlank { null })
            val savedTabId = settingsStore.lastModeTab
            val savedTabOk = ModeSpecs.of(savedMode).tabs.any { it.id == savedTabId }
            // 启动时清理旧的更新安装包（保留最近一个 .part 供断点续传）
            UpdateManager.attach(application)
            UpdateManager.cleanupOldApks(application)
            cleanupStaleDownloadTemps()
            // 读出用户上次选的更新源（默认国内镜像）；检查 / 下载都按它回落
            val preferredSource = UpdateManager.preferredSource(application)
            upd {
                it.copy(
                    history = history,
                    historyQuery = historyQuery,
                    appearance = appearance,
                    sessdata = sessdata,
                    liveCookies = liveCookies,
                    securityOpen = securityOpen,
                    noticeOpen = noticeOpen,
                    language = language,
                    autoCheckUpdate = autoCheckUpdate,
                    noticeEnabled = noticeEnabled,
                    taskFloatEnabled = taskFloatEnabled,
                    taskFloatSnap = taskFloatSnap,
                    modeId = savedMode.id,
                    tabIdByMode = if (savedTabOk) {
                        it.tabIdByMode + (savedMode.id to savedTabId)
                    } else {
                        it.tabIdByMode
                    },
                    tab = if (savedTabOk && savedMode == AppMode.VIDEO) videoTabOf(savedTabId) else it.tab,
                    update = it.update.copy(source = preferredSource)
                )
            }
            refreshPalette(appearance)
            // 下载解析内核：校验 / 激活本地已下载的版本，读取自动检查偏好
            val kernelStore = KernelStore(application)
            val kernelHost = withContext(Dispatchers.IO) { ExtractorKernelHost.prepare(application) }
            upd { s ->
                s.copy(
                    kernel = s.kernel.copy(
                        builtinVersion = kernelHost.builtinVersionName,
                        builtinCode = kernelHost.builtinVersionCode,
                        activeVersion = kernelHost.activeVersionName,
                        activeCode = kernelHost.activeVersionCode,
                        usingUpdated = kernelHost.usingUpdated,
                        pendingVersion = kernelHost.pendingVersionName,
                        pendingCode = kernelHost.pendingVersionCode,
                        autoCheck = kernelStore.autoCheck,
                        channel = kernelStore.channel,
                        warning = kernelHost.warning?.let { errorContext().getString(R.string.settings_kernel_warning_fallback) }
                    )
                )
            }
            // 静默检查更新（失败不打扰）；设置页关掉自动检查后启动不再查
            if (autoCheckUpdate) checkUpdate(manual = false)
            // 下载解析内核自动检查：每 24 小时且只在 Wi‑Fi 等不计费网络；下载后下次冷启动生效
            if (kernelStore.autoCheck &&
                System.currentTimeMillis() - kernelStore.lastCheckAt >= KERNEL_AUTO_CHECK_INTERVAL_MS &&
                KernelUpdater.isUnmeteredNetwork(application)
            ) {
                launchKernelUpdate(manual = false, activateAfter = false, retry = false)
            }
        }
    }

    /** 原子读-改-写（CAS）：后台线程迟到的进度回调不会覆盖主线程刚写入的完成 / 失败态 */
    private fun upd(block: (UiState) -> UiState) {
        _state.update(block)
    }

    private fun report(fraction: Float) =
        upd { s -> s.copy(task = s.task?.copy(fraction = fraction.coerceIn(0f, 1f))) }

    private fun launchTask(
        label: String,
        kind: TaskKind = TaskKind.OTHER,
        dialogOnError: Boolean = false,
        block: suspend () -> Unit
    ) {
        // 下载在跑时不能让新任务静默把它取消（报告 P1：悬浮窗期间点解析/导出/下载会杀掉下载）。
        // 其他长任务保持原来的“新任务替换旧任务”行为；下载冲突先弹确认，由用户决定。
        if (job?.isActive == true && _state.value.task?.kind == TaskKind.DOWNLOAD) {
            pendingTask = PendingTask(label, kind, dialogOnError, block)
            val current = _state.value.task?.label.orEmpty()
            upd { it.copy(taskConflict = TaskConflict(current, label)) }
            return
        }
        startTask(label, kind, dialogOnError, block)
    }

    private fun startTask(
        label: String,
        kind: TaskKind,
        dialogOnError: Boolean,
        block: suspend () -> Unit
    ) {
        // 旧任务先取消并等它彻底收尾，再启动新任务：避免旧协程迟到的 catch 把新任务进度/提示清掉。
        val previous = job
        previous?.cancel()
        // 记下发起页面：点悬浮窗恢复时回到这里
        taskOrigin = _state.value.screen
        job = viewModelScope.launch {
            previous?.cancelAndJoin()
            upd { it.copy(task = TaskProgress(label, kind = kind), taskMinimized = false) }
            try {
                block()
                upd { it.copy(task = null, taskMinimized = false) }
            } catch (e: CancellationException) {
                upd { it.copy(task = null, taskMinimized = false, message = errorContext().getString(R.string.vm_msg_cancelled)) }
                throw e
            } catch (e: Exception) {
                if (dialogOnError) {
                    upd { it.copy(task = null, taskMinimized = false, error = classifyError(e)) }
                    maybeCheckKernelAfterFailure()
                } else {
                    upd {
                        it.copy(
                            task = null,
                            taskMinimized = false,
                            message = errorContext().getString(R.string.error_notify_failed, e.message ?: e.javaClass.simpleName)
                        )
                    }
                }
            }
        }
    }

    /** 用户确认“取消当前下载并开始新任务” */
    fun confirmTaskConflict() {
        val p = pendingTask ?: run {
            upd { it.copy(taskConflict = null) }
            return
        }
        pendingTask = null
        upd { it.copy(taskConflict = null) }
        startTask(p.label, p.kind, p.dialogOnError, p.block)
    }

    /** 用户选择保留下载，放弃这次新任务 */
    fun dismissTaskConflict() {
        pendingTask = null
        upd { it.copy(taskConflict = null) }
    }

    /** 把长任务缩成后台悬浮窗：进度条收起，回到首页，可以先去逛别的页面 */
    fun minimizeTask() {
        if (_state.value.task == null || !_state.value.taskFloatEnabled) return
        markEnhanceNotice()
        upd { it.copy(taskMinimized = true, screen = Screen.Home) }
    }

    /** 点悬浮窗：恢复进度条并回到发起任务的页面 */
    fun restoreTask() {
        if (_state.value.task == null) return
        upd { it.copy(taskMinimized = false, screen = taskOrigin) }
    }

    /** 设置：是否允许把长任务缩成后台悬浮窗 */
    fun setTaskFloatEnabled(on: Boolean) {
        upd { it.copy(taskFloatEnabled = on, taskMinimized = if (on) it.taskMinimized else false) }
        viewModelScope.launch(Dispatchers.IO) { settingsStore.taskFloatEnabled = on }
    }

    /** 设置：悬浮窗松手后是否自动吸附屏幕边缘 */
    fun setTaskFloatSnap(on: Boolean) {
        upd { it.copy(taskFloatSnap = on) }
        viewModelScope.launch(Dispatchers.IO) { settingsStore.taskFloatSnap = on }
    }

    // ---------- 输入 ----------

    fun setInput(s: String) = upd { it.copy(input = s) }
    fun setSessdata(s: String) {
        val v = s.trim()
        settingsStore.sessdata = v
        upd { it.copy(sessdata = v) }
    }

    /**
     * 保存某个直播平台的 Cookie 并立刻更新内存态，推荐 / 搜索会带着新账号重建。
     * @return false 表示凭据格式不合法或加密写入失败（UI 需要提示重填）。
     */
    fun setLiveCookie(platform: String, cookie: String): Boolean {
        val clean = LiveCredentialStore.normalize(cookie) ?: return false
        if (!liveCredentialStore.setCookie(platform, clean)) return false
        upd { it.copy(liveCookies = it.liveCookies + (platform to clean)) }
        return true
    }

    fun removeLiveCookie(platform: String) {
        liveCredentialStore.removeCookie(platform)
        upd { it.copy(liveCookies = it.liveCookies - platform) }
    }

    /** 账号页「移除登录」：Cookie、OAuth 凭据和 B 站 SESSDATA 一并清除。 */
    fun removeLiveAccount(platform: String) {
        if (platform == LiveHttp.PLATFORM_BILIBILI) {
            setSessdata("")
        } else {
            liveCredentialStore.removeCookie(platform)
            upd { it.copy(liveCookies = it.liveCookies - platform) }
        }
        liveOAuthManager.logout(platform)
        upd { it.copy(liveOAuthAccounts = it.liveOAuthAccounts - platform) }
    }

    /** 网页登录页/账号页写入仓库后重新读取，让账号状态和直播请求立刻用上新凭据。 */
    fun reloadLiveCredentials() {
        viewModelScope.launch(Dispatchers.IO) {
            val sessdata = settingsStore.sessdata
            val liveCookies = liveCredentialStore.readAll()
            upd { it.copy(sessdata = sessdata, liveCookies = liveCookies) }
        }
    }

    suspend fun beginLiveOAuth(platform: String): DeviceLoginStart? =
        liveOAuthManager.beginDeviceLogin(platform)

    suspend fun pollLiveOAuth(platform: String): OAuthLoginResult =
        liveOAuthManager.pollDeviceLogin(platform)

    fun cancelLiveOAuth(platform: String) {
        liveOAuthManager.cancelDeviceLogin(platform)
    }

    fun clearMessage() = upd { it.copy(message = null) }

    /** 手动指定解析平台（Platform.id），传空串恢复自动识别 */
    fun setPlatformHint(id: String) = upd { it.copy(platformHint = id) }

    fun parse() {
        val input = _state.value.input.trim()
        if (input.isEmpty()) {
            upd { it.copy(message = errorContext().getString(R.string.vm_msg_paste_link_first)) }
            return
        }
        launchTask(errorContext().getString(R.string.vm_task_parse), TaskKind.PARSE, true) { doParse() }
    }

    /**
     * 解析主体（parse / openRecent / previewHistory 共用）：按当前输入解析，
     * 手动指定平台时走 pickForced，否则按注册顺序挑解析器；成功后写回 info / 历史 / 封面 / 播放地址。
     * @return 解析成功（state.info != null）时为 true
     */
    private suspend fun doParse(): Boolean {
        val input = _state.value.input.trim()
        if (input.isEmpty()) {
            upd { it.copy(message = errorContext().getString(R.string.vm_msg_paste_link_first)) }
            return false
        }
        lastInput = input
        val hint = _state.value.platformHint
        forcedPlatform = hint

        // 先看专用图文解析器：命中且确为图文就直接打开图文页；若它明确表示“不是图文（视频/直播）”，
        // 再回退原有视频解析。非 NOT_IMAGE_TEXT 的错误原样抛出（多为需要登录/风控/网络）。
        var dedicatedNotImage = false
        if (hint.isBlank()) {
            val imageExtractor = ImageTextHub.detect(input)
            if (imageExtractor != null) {
                val post = try {
                    imageExtractor.fetch(input)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (ImageTextHub.isNotImageText(e)) null else throw e
                }
                if (post != null && post.images.isNotEmpty()) {
                    applyImageText(post, input)
                    return false
                }
                // 专用解析器已确认命中平台但不是图文：视频链路失败时也不该让通用兜底把视频页当图文。
                dedicatedNotImage = true
            }
        }

        val p = try {
            if (hint.isBlank()) pickExtractor(input, 0) else pickForced(input, hint)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 视频解析失败后才用通用网页兜底；只覆盖页面本身不含视频的图文文章，不干扰正常视频链路。
            if (hint.isBlank() && !dedicatedNotImage) {
                val post = try {
                    ImageTextHub.fetchFallback(input)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    null
                }
                if (post != null && post.images.isNotEmpty()) {
                    applyImageText(post, input)
                    return false
                }
            }
            throw e
        }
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

    /** 展示图文页并写入/更新历史（历史用 imgtext: 前缀标记，点击后重新走图文解析）。 */
    private fun applyImageText(post: ImageTextPost, input: String) {
        lastInput = input
        resolved = null
        candidatePos = -1
        forcedPlatform = ""
        upd {
            it.copy(
                info = null,
                play = null,
                cover = null,
                imagePost = post,
                platformHint = "",
                message = null
            )
        }
        addImageTextHistory(post, input)
    }

    private fun addImageTextHistory(post: ImageTextPost, input: String) {
        val stableId = post.sourceId.ifBlank { post.sourceUrl }.ifBlank { post.title }
        val entry = HistoryEntry(
            input = input,
            bvid = IMAGE_TEXT_BVID_PREFIX + stableId,
            aid = 0L,
            title = post.title.ifBlank { errorContext().getString(R.string.image_text_title) },
            coverUrl = post.images.firstOrNull()?.url.orEmpty(),
            ownerName = post.author,
            durationSec = 0,
            pageCount = post.images.size,
            timestamp = System.currentTimeMillis(),
            platform = post.platform.id,
            url = post.sourceUrl,
            sizeBytes = 0L
        )
        val list = (_state.value.history.filterNot { it.platform == entry.platform && it.bvid == entry.bvid } + entry)
            .sortedByDescending { it.timestamp }
            .take(HistoryStore.MAX)
        historyStore.save(list)
        upd { it.copy(history = list) }
    }

    /** 关闭图文页 */
    fun closeImagePost() = upd { it.copy(imagePost = null) }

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
        if (list.isEmpty()) throw ExtractException(errorContext().getString(R.string.vm_err_unrecognized_link))
        candidates = list
        var last: Exception? = null
        for (i in startFrom.coerceAtLeast(0) until list.size) {
            val ex = list[i]
            try {
                val ref = ex.resolve(input)
                val info = ex.fetchInfo(ref)
                if (info.pages.isEmpty()) throw ExtractException(errorContext().getString(R.string.vm_err_no_playable_video))
                return Pick(i, ex, ref, info)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: ExtractException(errorContext().getString(R.string.vm_err_parse_failed))
    }

    /** 用户手动指定了平台：只走该平台的解析器，不做 matches 判断，失败直接抛错 */
    private suspend fun pickForced(input: String, platformId: String): Pick {
        val ex = ExtractorHub.extractors.firstOrNull { it.platform.id == platformId }
            ?: throw ExtractException(errorContext().getString(R.string.vm_err_no_parser, Platform.fromId(platformId).label))
        candidates = listOf(ex)
        val ref = ex.resolve(input)
        val info = ex.fetchInfo(ref)
        if (info.pages.isEmpty()) throw ExtractException(errorContext().getString(R.string.vm_err_no_playable_video))
        return Pick(0, ex, ref, info)
    }

    /** 解析播放地址的纯数据结果；批量和下载快照都用它，不依赖回调时 UI 的当前页/清晰度 */
    private data class PlayResolution(
        val info: VideoInfo,
        val pageIndex: Int,
        val play: PlayResult,
        val quality: Int,
        val resolved: Resolved,
        val candidatePos: Int
    )

    /**
     * 给定固定的视频信息 / 分P / 解析器快照解析播放地址；失败时只在“自动识别”模式回退到后续解析器。
     * 不写 UiState，也不改成员 resolved/candidatePos，调用方自行决定是否应用结果。
     */
    private suspend fun resolvePlay(
        sourceInfo: VideoInfo,
        sourcePageIndex: Int,
        sourceResolved: Resolved?,
        sourceCandidatePos: Int,
        input: String,
        forced: String,
        sessdata: String
    ): PlayResolution {
        var r = sourceResolved ?: throw ExtractException(errorContext().getString(R.string.vm_err_no_video_ref))
        var info = sourceInfo
        var idx = sourcePageIndex.coerceIn(0, (info.pages.size - 1).coerceAtLeast(0))
        var page = info.pages.getOrNull(idx) ?: throw ExtractException(errorContext().getString(R.string.vm_err_no_pages))
        var pos = sourceCandidatePos
        val play = try {
            // SESSDATA 只交给 B 站解析器；其它平台一律 null（见 sessionTokenFor）
            r.extractor.fetchPlay(r.ref, page, 0, sessionTokenFor(r.extractor.platform, sessdata))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 当前解析器取不到播放地址：换排在它后面的候选解析器再试一次
            if (input.isBlank() || forced.isNotBlank()) throw e
            val p = pickExtractor(input, pos + 1)
            r = Resolved(p.extractor, p.ref)
            pos = p.pos
            info = p.info
            idx = pageIndexOf(info, p.ref)
            page = info.pages.getOrNull(idx) ?: info.pages.firstOrNull()
                ?: throw ExtractException(errorContext().getString(R.string.vm_err_no_pages))
            // 换了解析器：token 必须按新解析器的平台重新判定，不能复用上面那份
            r.extractor.fetchPlay(r.ref, page, 0, sessionTokenFor(r.extractor.platform, sessdata))
        }
        val qn = play.streamFor(0)?.qualityId ?: play.currentQuality
        return PlayResolution(info, idx, play, qn, r, pos)
    }

    private suspend fun loadPlay() {
        val st = _state.value
        val info = st.info ?: throw ExtractException(errorContext().getString(R.string.vm_err_no_video_info))
        val res = resolvePlay(info, st.pageIndex, resolved, candidatePos, lastInput, forcedPlatform, st.sessdata)
        resolved = res.resolved
        candidatePos = res.candidatePos
        val infoChanged = res.info != info
        upd {
            it.copy(
                info = res.info,
                pageIndex = res.pageIndex,
                play = res.play,
                selectedQn = res.quality,
                cover = if (infoChanged) null else it.cover
            )
        }
        // 播放回退换了解析器 / 视频信息时，封面 URL/请求头也可能变了，必须按新信息重新加载；
        // 旧代码只清空 cover 不重载，导致“偶发封面空”。
        if (infoChanged) loadCover(res.info)
        // 播放地址到手后回填刚写的那条历史的视频大小
        backfillHistorySize(
            res.info,
            (res.play.streamFor(res.quality) ?: res.play.streamFor(0))?.estimatedBytes(res.info.durationSec) ?: 0L
        )
    }

    fun selectPage(index: Int) {
        val info = _state.value.info ?: return
        if (index !in info.pages.indices) return
        upd { it.copy(pageIndex = index, play = null) }
        launchTask(errorContext().getString(R.string.vm_task_read_pages), TaskKind.PARSE, true) { loadPlay() }
    }

    fun selectQuality(qn: Int) = upd { it.copy(selectedQn = qn) }

    private fun loadCover(info: VideoInfo) {
        // 每次加载递增序号：连续解析 / 播放回退换解析器时，旧协程晚到的 null 不能覆盖新封面。
        val seq = coverLoadSeq.incrementAndGet()
        if (info.coverUrl.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            val bytes = fetchCoverBytes(info)
            val bmp = bytes?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() }
            if (seq != coverLoadSeq.get()) return@launch
            upd { st -> if (st.info == info) st.copy(cover = bmp) else st }
        }
    }

    /** 封面请求候选：带平台 Referer 的 https → 无 Referer → http；只从信息自带/默认 CDN 头取展示头。 */
    private fun coverCandidates(info: VideoInfo): List<Pair<String, Map<String, String>>> {
        val base = headersOf(info.headers)
        val referer = base.entries.firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value
        val ua = base.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value
            ?: BiliHttp.cdnHeaders()["User-Agent"].orEmpty()
        return LiveImageLoader.imageCandidates(info.coverUrl, referer).map { (url, ref) ->
            val headers = LinkedHashMap(base)
            headers.keys.removeAll { it.equals("Referer", ignoreCase = true) }
            if (!ref.isNullOrBlank()) headers["Referer"] = ref
            if (ua.isNotBlank() && headers.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                headers["User-Agent"] = ua
            }
            if (headers.keys.none { it.equals("Accept", ignoreCase = true) }) {
                headers["Accept"] = "image/avif,image/webp,image/png,image/*;q=0.8,*/*;q=0.5"
            }
            url to headers
        }
    }

    private fun isDecodableImage(bytes: ByteArray): Boolean {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) }
        return options.outWidth > 0 && options.outHeight > 0
    }

    /**
     * 拉取封面字节：候选逐个尝试 + 整轮重试一次（偶发超时/连接重置/403）。
     * 只接受真正能解码成图片且不超过 24MB 的响应；全部失败返回 null。
     */
    private suspend fun fetchCoverBytes(info: VideoInfo): ByteArray? {
        val candidates = coverCandidates(info)
        if (candidates.isEmpty()) return null
        repeat(2) { attempt ->
            for ((url, headers) in candidates) {
                val bytes = try {
                    val req = Request.Builder().url(url).apply {
                        headers.forEach { (k, v) -> header(k, v) }
                    }.build()
                    BiliHttp.client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        val body = resp.body ?: return@use null
                        if (body.contentLength() > 24L * 1024 * 1024) return@use null
                        val data = body.bytes()
                        if (data.isEmpty() || data.size > 24 * 1024 * 1024) null else data
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
                if (bytes != null && isDecodableImage(bytes)) return bytes
            }
            if (attempt == 0) delay(350)
        }
        return null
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
            upd { it.copy(message = errorContext().getString(R.string.error_notify_no_quality)) }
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
        launchTask(errorContext().getString(R.string.vm_task_read_pages), TaskKind.PARSE, true) {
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
            upd { it.copy(message = errorContext().getString(R.string.error_notify_file_unplayable)) }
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
            upd { it.copy(message = errorContext().getString(R.string.error_notify_file_unplayable)) }
            return
        }
        upd { it.copy(screen = Screen.Player(src.copy(title = target.name, localFile = target, pageIndex = index))) }
    }

    /** 界面层直接提示一条消息（走全局 Snackbar） */
    fun notify(msg: String) = upd { it.copy(message = msg) }

    /** 字幕弹窗内的提示：写进弹窗，避免被弹窗遮住 */
    fun notifySubtitle(text: String) = upd { it.copy(subtitleNotice = text) }

    fun editFile(f: LocalFile) = upd { it.copy(screen = Screen.Editor(f.file)) }

    fun goHome() {
        markEnhanceNotice()
        upd { it.copy(screen = Screen.Home, profileFromSettings = false) }
    }

    /**
     * 统一的后退：按 [NavRules] 定义的层级回上一级，而不是一律回首页。
     * 系统返回键与各子页左上角箭头都调这里；首页无操作。
     */
    fun goBack() {
        val st = _state.value
        val target = NavRules.parentOf(st.screen, st.profileFromSettings) ?: return
        markEnhanceNotice()
        upd { it.copy(screen = target) }
    }

    // ---------- 下载 ----------

    /** 下载参数快照：点击时固定视频、分P和流，之后界面怎么切都不影响这一任务 */
    private data class DownloadTarget(
        val info: VideoInfo,
        val pageIndex: Int,
        val stream: MediaStream
    )

    fun downloadCurrent() {
        val st = _state.value
        val info = st.info ?: return
        val stream = st.play?.streamFor(st.selectedQn) ?: run {
            upd { it.copy(message = errorContext().getString(R.string.error_notify_no_quality)) }
            return
        }
        val target = DownloadTarget(info, st.pageIndex, stream)
        launchTask(errorContext().getString(R.string.vm_task_download, stream.label), TaskKind.DOWNLOAD) {
            doDownload(target)
        }
    }

    /** 下载主体：所有参数来自固定快照，不读之后可能变化的 pageIndex/play/selectedQn */
    private suspend fun doDownload(target: DownloadTarget, quiet: Boolean = false) {
        val info = target.info
        val stream = target.stream
        val pageIndex = target.pageIndex.coerceIn(0, (info.pages.size - 1).coerceAtLeast(0))
        val page = info.pages.getOrNull(pageIndex)
        val suffix = if (info.pages.size > 1 && page != null) "_P" + page.page + "_" + page.part else ""
        val fileName = LocalStore.safeName(info.title + suffix, "mp4")
        val duration = page?.durationSec ?: info.durationSec
        val streamHeaders = headersOf(stream.headers)

        val out = LocalStore.uniqueFile(LocalStore.downloads(ctx), fileName)
        val temp = LocalStore.temp(ctx)
        val tag = System.nanoTime().toString()
        if (stream.isDash) {
            val audioUrl = stream.audioUrl ?: throw ExtractException(errorContext().getString(R.string.vm_err_no_audio_track))
            val videoUrl = stream.videoUrl ?: throw ExtractException(errorContext().getString(R.string.vm_err_no_video_track))
            val tmpV = temp.resolve(out.nameWithoutExtension + ".$tag.video.m4s")
            val tmpA = temp.resolve(out.nameWithoutExtension + ".$tag.audio.m4s")
            val merged = temp.resolve(out.nameWithoutExtension + ".$tag.merged.mp4")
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
                upd { it.copy(task = TaskProgress(errorContext().getString(R.string.vm_task_merge_mp4), 0f, kind = TaskKind.DOWNLOAD)) }
                Muxer.mergeVideoAudio(tmpV, tmpA, merged) { p -> report(p) }
                publishTempFile(merged, out)
            } finally {
                tmpV.delete()
                ResumePolicy.metaFileFor(tmpV).delete()
                tmpA.delete()
                ResumePolicy.metaFileFor(tmpA).delete()
                merged.delete()
            }
        } else {
            val direct = stream.directUrl ?: throw ExtractException(errorContext().getString(R.string.vm_err_no_download_url))
            val isHls = stream.container == "m3u8" ||
                direct.substringBefore('?').endsWith(".m3u8", ignoreCase = true)
            if (isHls) {
                // HlsDownloader 内部完成解密、独立音轨合并和转封装，返回可直接播放的 MP4；
                // 临时目标按「视频/分P/清晰度」稳定散列，失败后重试才能命中同一个续传工作目录。
                val hlsTmp = temp.resolve("hls_" + stableHlsKey(info, pageIndex, stream) + ".mp4")
                try {
                    val res = HlsDownloader.download(direct, hlsTmp, streamHeaders) { p -> report(p) }
                    publishTempFile(res.file, out)
                } catch (e: CancellationException) {
                    // 用户明确取消：清理续传目录与未完成的输出，不留残片
                    withContext(NonCancellable + Dispatchers.IO) {
                        runCatching { HlsDownloader.cleanupWork(hlsTmp) }
                        hlsTmp.delete()
                    }
                    throw e
                } catch (e: Throwable) {
                    // 网络/转封装失败：保留分段工作目录供同一视频重试续传；半成品 MP4 不留在 temp
                    hlsTmp.delete()
                    throw e
                }
            } else {
                val isFlv = direct.substringBefore('?').endsWith(".flv", ignoreCase = true)
                if (isFlv) {
                    val tmp = temp.resolve(out.nameWithoutExtension + ".$tag.flv")
                    val remuxed = temp.resolve(out.nameWithoutExtension + ".$tag.remux.mp4")
                    try {
                        FileDownloader.download(direct, stream.directBackupUrls, tmp, streamHeaders) { d, t ->
                            report(if (t > 0) d.toFloat() / t else -1f)
                        }
                        upd { it.copy(task = TaskProgress(errorContext().getString(R.string.vm_task_remux_mp4), 0f, kind = TaskKind.DOWNLOAD)) }
                        Muxer.remux(tmp, remuxed) { p -> report(p) }
                        publishTempFile(remuxed, out)
                    } finally {
                        tmp.delete()
                        ResumePolicy.metaFileFor(tmp).delete()
                        remuxed.delete()
                    }
                } else {
                    // 直链先写 cache 临时文件，完整下载并通过校验后才原子提交到下载目录，避免半截 .mp4 残留
                    val tmp = temp.resolve(out.nameWithoutExtension + ".$tag.part")
                    try {
                        FileDownloader.download(direct, stream.directBackupUrls, tmp, streamHeaders) { d, t ->
                            report(if (t > 0) d.toFloat() / t else -1f)
                        }
                        publishTempFile(tmp, out)
                    } finally {
                        tmp.delete()
                        ResumePolicy.metaFileFor(tmp).delete()
                    }
                }
            }
        }
        refreshFiles()
        if (!quiet) upd { it.copy(message = errorContext().getString(R.string.vm_msg_saved, out.name)) }
    }

    /**
     * 把临时文件提交为最终文件：同卷优先 rename；跨卷时先写同目录 staging 再 rename。
     * 取消可能发生在复制途中（stage 删除、最终文件不出现）；rename 完成后不再挂起。
     */
    private suspend fun publishTempFile(src: File, dest: File) {
        if (!src.isFile) throw IOException("临时文件不存在：" + src.absolutePath)
        dest.parentFile?.mkdirs()
        if (src.renameTo(dest)) return
        val stage = File(dest.parentFile, "." + dest.name + "." + System.nanoTime() + ".part")
        try {
            withContext(Dispatchers.IO) {
                src.inputStream().use { input ->
                    stage.outputStream().use { output ->
                        val buf = ByteArray(1 shl 20)
                        while (true) {
                            coroutineContext.ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            if (n > 0) output.write(buf, 0, n)
                        }
                    }
                }
            }
            if (!stage.renameTo(dest)) throw IOException("无法保存文件：" + dest.absolutePath)
            src.delete()
        } catch (t: Throwable) {
            stage.delete()
            throw t
        }
    }

    /** HLS 续传的稳定 key：只由视频身份、分P与流档位决定；标题/文件名变化不影响已完成分片 */
    private fun stableHlsKey(info: VideoInfo, pageIndex: Int, stream: MediaStream): String {
        val page = info.pages.getOrNull(pageIndex)
        val raw = listOf(
            info.platform.id,
            info.sourceId,
            info.bvid,
            info.aid.toString(),
            page?.stableKey ?: pageIndex.toString(),
            stream.qualityId.toString(),
            stream.codecId.toString(),
            stream.container
        ).joinToString("|")
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }

    /**
     * 启动时清理过期的视频临时文件与 HLS 续传目录：
     * - 普通 temp 文件保留 24 小时，期间同一次会话的失败重试可继续用；
     * - 过期 HLS 工作目录（7 天无写入）连同对应临时 MP4 一起删除，避免长期占空间。
     */
    private suspend fun cleanupStaleDownloadTemps() {
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val temp = LocalStore.temp(ctx)
            temp.listFiles()?.forEach { f ->
                val age = now - f.lastModified()
                if (f.isDirectory && f.name.endsWith(HlsWork.WORK_SUFFIX)) {
                    if (age > HLS_WORK_KEEP_MS) {
                        val dest = File(f.parentFile, f.name.removeSuffix(HlsWork.WORK_SUFFIX))
                        runCatching { HlsDownloader.cleanupWork(dest) }
                        if (age > HLS_WORK_KEEP_MS) dest.delete()
                    }
                } else if (f.isFile && age > TEMP_STALE_MS) {
                    f.delete()
                }
            }
        }
    }

    /** 批量下载选中的分P：开始时固定视频/解析器/清晰度快照，逐个取播放地址再落盘，不写 UI 的 pageIndex/play */
    fun downloadPages(indices: List<Int>) {
        val st0 = _state.value
        val info0 = st0.info ?: return
        val targets = indices.filter { it in info0.pages.indices }.distinct().sorted()
        if (targets.isEmpty()) {
            upd { it.copy(message = errorContext().getString(R.string.vm_msg_select_pages_first)) }
            return
        }
        if (targets.size == 1 && targets[0] == st0.pageIndex) {
            downloadCurrent()
            return
        }
        val pinnedResolved = resolved
        val pinnedPos = candidatePos
        val pinnedInput = lastInput
        val pinnedForced = forcedPlatform
        val pinnedSess = st0.sessdata
        val pinnedQn = st0.selectedQn
        launchTask(errorContext().getString(R.string.vm_task_batch_download, targets.size), TaskKind.DOWNLOAD) {
            val ok = ArrayList<String>()
            val failed = ArrayList<String>()
            targets.forEachIndexed { i, idx ->
                val page = info0.pages[idx]
                upd {
                    it.copy(
                        task = TaskProgress(
                            errorContext().getString(R.string.vm_task_batch_progress, i + 1, targets.size, page.page),
                            -1f,
                            kind = TaskKind.DOWNLOAD
                        )
                    )
                }
                try {
                    val res = resolvePlay(info0, idx, pinnedResolved, pinnedPos, pinnedInput, pinnedForced, pinnedSess)
                    val stream = res.play.streamFor(pinnedQn) ?: res.play.streamFor(res.quality)
                        ?: throw ExtractException(errorContext().getString(R.string.error_notify_no_quality))
                    doDownload(DownloadTarget(res.info, res.pageIndex, stream), quiet = true)
                    ok.add("P" + page.page)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed.add(errorContext().getString(R.string.vm_msg_batch_item_failed, page.page, e.message ?: e.javaClass.simpleName))
                }
            }
            val msg = buildString {
                append(errorContext().getString(R.string.vm_msg_batch_done_ok, ok.size))
                if (failed.isNotEmpty()) {
                    append(
                        errorContext().getString(R.string.vm_msg_batch_done_failed, failed.size, failed.joinToString(errorContext().getString(R.string.vm_sep_items)))
                    )
                }
            }
            upd { it.copy(task = null, taskMinimized = false, message = msg) }
        }
    }

    fun downloadCover() {
        val info = _state.value.info ?: return
        launchTask(errorContext().getString(R.string.vm_task_download_cover), TaskKind.DOWNLOAD) {
            val saved = withContext(Dispatchers.IO) {
                val out = LocalStore.uniqueFile(
                    LocalStore.exports(ctx),
                    LocalStore.safeName(info.title + "_cover", "jpg")
                )
                val tmp = File(LocalStore.temp(ctx), "cover_" + System.nanoTime() + ".part")
                try {
                    val bytes = fetchCoverBytes(info)
                        ?: throw ExtractException(errorContext().getString(R.string.vm_err_cover_download_failed))
                    tmp.outputStream().use { it.write(bytes) }
                    publishTempFile(tmp, out)
                    out
                } finally {
                    tmp.delete()
                }
            }
            refreshFiles()
            upd { it.copy(message = errorContext().getString(R.string.vm_msg_cover_saved, saved.name)) }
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
        upd { it.copy(message = errorContext().getString(R.string.vm_msg_deleted, f.name)) }
    }

    fun saveToGallery(f: LocalFile) {
        viewModelScope.launch(Dispatchers.IO) {
            val uri = MediaStoreSaver.save(ctx, f.file)
            upd { it.copy(message = if (uri != null) errorContext().getString(R.string.vm_msg_saved_to_gallery, f.name) else errorContext().getString(R.string.error_notify_save_failed, f.name)) }
        }
    }

    fun importLocal(uri: Uri) {
        launchTask(errorContext().getString(R.string.vm_task_import_video), TaskKind.IMPORT) {
            val raw = queryName(uri) ?: ("import_" + System.currentTimeMillis() + ".mp4")
            val ext = raw.substringAfterLast('.', "mp4").ifBlank { "mp4" }
            val out = LocalStore.uniqueFile(
                LocalStore.downloads(ctx),
                LocalStore.safeName(raw.substringBeforeLast('.', raw), ext)
            )
            ctx.contentResolver.openInputStream(uri).use { input ->
                requireNotNull(input) { errorContext().getString(R.string.vm_err_cannot_read_file) }
                out.outputStream().use { input.copyTo(it) }
            }
            refreshFiles()
            upd { it.copy(message = errorContext().getString(R.string.vm_msg_imported, out.name)) }
        }
    }

    private fun queryName(uri: Uri): String? = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    // ---------- 剪辑 ----------

    fun exportEdited(src: File, spec: EditSpec, concat: List<File>) {
        launchTask(errorContext().getString(R.string.vm_task_exporting), TaskKind.EXPORT) {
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
            upd { it.copy(message = errorContext().getString(R.string.vm_msg_export_done, out.name)) }
        }
    }

    fun grabFrame(src: File, timeMs: Long) {
        launchTask(errorContext().getString(R.string.vm_task_capture_frame), TaskKind.EXPORT) {
            val out = LocalStore.uniqueFile(
                LocalStore.exports(ctx),
                LocalStore.safeName(src.nameWithoutExtension + "_frame_" + (timeMs / 1000) + "s", "jpg")
            )
            FrameGrabber.grab(src, timeMs, out)
            refreshFiles()
            upd { it.copy(message = errorContext().getString(R.string.vm_msg_frame_captured, out.name)) }
        }
    }

    fun extractAudio(src: File) {
        launchTask(errorContext().getString(R.string.vm_task_extract_audio), TaskKind.EXPORT) {
            val out = LocalStore.uniqueFile(
                LocalStore.exports(ctx),
                LocalStore.safeName(src.nameWithoutExtension + "_audio", "m4a")
            )
            Muxer.extractAudio(src, out) { p -> report(p) }
            refreshFiles()
            upd { it.copy(message = errorContext().getString(R.string.vm_msg_audio_extracted, out.name)) }
        }
    }

    // ---------- 导航 / 历史 / 外观 ----------

    /**
     * 兼容旧调用点（任务 H1）：视频模式原来的 [Tab] 映射到「模式 + 模式内底栏项」。
     * 新代码请直接用 [setModeTab] / [setMode]。
     */
    fun setTab(t: Tab) = setModeTab(AppMode.VIDEO.id, t.modeTabId)

    /**
     * 切换模式（任务 H1）。
     * 同一个模式重复点击直接返回，避免无谓的状态写入与重组。
     * 切换时把底栏角标清零：角标是各模式自己的事，切走就不该再挂着。
     */
    fun setMode(modeId: String) {
        val target = AppMode.fromId(modeId)
        if (AppMode.fromId(state.value.modeId) == target) return
        // 首次进入的模式还没有记录过底栏项，按该模式的第一个底栏项算默认值
        val tabId = state.value.tabIdByMode[target.id] ?: ModeSpecs.of(target).tabs.first().id
        upd {
            it.copy(
                modeId = target.id,
                tabIdByMode = it.tabIdByMode + (target.id to tabId),
                tab = videoTabOf(tabId),
                modeBadge = 0
            )
        }
        // C：记住这次的选择，杀进程重开回到原处（首次进入的新模式也要落盘）
        persistMode(target.id, tabId)
    }

    /**
     * 切换某个模式的底栏项（任务 H1）。
     * 选择按模式分别记在 [UiState.tabIdByMode] 里，切走再切回来能回到原位置。
     */
    fun setModeTab(modeId: String, tabId: String) {
        val mode = AppMode.fromId(modeId)
        upd {
            if (it.modeId == mode.id && it.tabIdByMode[mode.id] == tabId) return@upd it
            it.copy(
                modeId = mode.id,
                tabIdByMode = it.tabIdByMode + (mode.id to tabId),
                tab = if (mode == AppMode.VIDEO) videoTabOf(tabId) else it.tab
            )
        }
        // C：记住这次的选择，杀进程重开回到原处
        persistMode(mode.id, tabId)
    }

    /**
     * C：把当前模式与底栏项写进 SharedPreferences（IO 线程，不阻塞点击）。
     * 存档只是「上次停在哪」，写失败不影响本次使用，所以不回报错误。
     */
    private fun persistMode(modeId: String, tabId: String?) {
        val tab = tabId ?: ModeSpecs.of(AppMode.fromId(modeId)).tabs.firstOrNull()?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            settingsStore.lastMode = modeId
            settingsStore.lastModeTab = tab
        }
    }

    /** 打开「我的」页（v1.8.0 起改由顶栏入口进入，不再是底栏项）；记住来源以决定返回层级 */
    fun openProfile() = upd {
        it.copy(screen = Screen.Profile, profileFromSettings = it.screen is Screen.Settings)
    }

    /** 模式内报底栏角标数；值没变就不写状态，避免宿主在组合里回调时抖动 */
    fun setModeBadge(count: Int) {
        val n = count.coerceAtLeast(0)
        upd { if (it.modeBadge == n) it else it.copy(modeBadge = n) }
    }

    /** 文件模式后台下载数：顶栏角标跨模式可见，由 AppShell 订阅下载队列后上报 */
    fun setFileDownloads(count: Int) {
        val n = count.coerceAtLeast(0)
        upd { if (it.fileDownloads == n) it else it.copy(fileDownloads = n) }
    }

    /** 底栏项 id → 视频模式的旧枚举，找不到就回首页 */
    private fun videoTabOf(tabId: String?): Tab =
        Tab.entries.firstOrNull { it.modeTabId == tabId } ?: Tab.HOME

    fun toggleRail() = upd { it.copy(railCollapsed = !it.railCollapsed) }

    /** 打开个性化配置页 */
    fun openPersonalize() = upd { it.copy(screen = Screen.Personalize) }

    /** 打开账号管理页（v1.9.0：凭证的唯一管理入口） */
    fun openAccount() = upd { it.copy(screen = Screen.Account) }

    /** 进入设置页，并顺手刷新封面缓存占用 */
    fun openSettings() {
        upd { it.copy(screen = Screen.Settings) }
        refreshImageCacheSize()
    }

    /** 首页「最近解析」点一条：切到历史页并定位高亮那一条（不再重新解析） */
    fun openHistoryFromHome(entry: HistoryEntry) = upd {
        it.copy(
            tab = Tab.HISTORY,
            historyFocus = entry.timestamp,
            // 任务 H1：切页时同步模式内 tab 表，否则底栏仍停在上一个 tab
            tabIdByMode = it.tabIdByMode + (AppMode.VIDEO.id to Tab.HISTORY.modeTabId)
        )
    }

    /** 历史页高亮结束后清掉定位标记 */
    fun clearHistoryFocus() = upd { it.copy(historyFocus = 0L) }

    /** 把一条历史记录的输入与平台填回状态并回到首页（不触发解析） */
    private fun applyHistoryEntry(entry: HistoryEntry) {
        upd {
            it.copy(
                input = entry.input.ifBlank { entry.url },
                // 图文历史不能用视频平台强制解析；清掉提示，让图文/视频各自自动识别。
                platformHint = if (entry.isImageText) "" else entry.platform,
                tab = Tab.HOME,
                imagePost = null,
                // 任务 H1：回到首页时同步视频模式的 tab 表
                tabIdByMode = it.tabIdByMode + (AppMode.VIDEO.id to Tab.HOME.modeTabId),
                screen = Screen.Home
            )
        }
    }

    /** 首页「最近解析」/ 历史里点一条：回到首页重新解析，解析成功后让首页聚焦视频详情卡片 */
    fun openRecent(entry: HistoryEntry) {
        applyHistoryEntry(entry)
        launchTask(errorContext().getString(R.string.vm_task_parse), TaskKind.PARSE, true) {
            if (doParse()) upd { it.copy(detailFocus = System.currentTimeMillis()) }
        }
    }

    /** 历史里点「在线预览」：回到首页重新解析，解析成功后直接进播放器 */
    fun previewHistory(entry: HistoryEntry) {
        // 图文没有视频播放器，直接重新打开图文页
        if (entry.isImageText) {
            openRecent(entry)
            return
        }
        applyHistoryEntry(entry)
        launchTask(errorContext().getString(R.string.vm_task_parse), TaskKind.PARSE, true) {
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
            notify(errorContext().getString(R.string.vm_msg_no_copy_link))
            return
        }
        val copied = runCatching {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: throw IllegalStateException("clipboard unavailable")
            cm.setPrimaryClip(ClipData.newPlainText(errorContext().getString(R.string.vm_clip_label_video_link), link))
        }.isSuccess
        notify(if (copied) errorContext().getString(R.string.vm_msg_link_copied) else errorContext().getString(R.string.error_toast_copy_failed))
    }

    /** 关闭报错弹窗 */
    fun dismissError() {
        kernelRetryChecked = false
        upd { it.copy(error = null, kernel = it.kernel.copy(retryAvailable = false, retryBusy = false)) }
    }

    /** 报错弹窗里的「复制群号」：把反馈群号复制到系统剪贴板 */
    fun copyFeedbackGroup() {
        val copied = runCatching {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: throw IllegalStateException("clipboard unavailable")
            cm.setPrimaryClip(ClipData.newPlainText("feedback group", FEEDBACK_QQ))
        }.isSuccess
        notify(errorContext().getString(if (copied) R.string.error_feedback_copied else R.string.error_toast_copy_failed))
    }

    /** 按报错类型把异常整理成给用户看的礼貌说明（标题 / 原因 / 原始报错 / 建议） */
    /** 取跟随应用内语言的 Context，用来解析报错文案 */
    private fun errorContext(): Context = runCatching { LocaleManager.wrap(ctx) }.getOrDefault(ctx)

    /** 把异常交给 ErrorCatalog 归一化成「结论 / 原因 / 建议 / 技术细节」 */
    private fun classifyError(e: Throwable): ErrorInfo =
        ErrorCatalog.fromThrowable(errorContext(), e, ErrorCatalog.SOURCE_PARSE)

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

    /** 从历史里点一条：填回输入、回到首页并重新解析（图文历史同样走自动识别） */
    fun openHistory(entry: HistoryEntry) {
        upd {
            it.copy(
                input = if (entry.isImageText) {
                    entry.url.ifBlank { entry.input }
                } else {
                    entry.url.ifBlank { entry.bvid }.ifBlank { entry.input }
                },
                platformHint = if (entry.isImageText) "" else it.platformHint,
                tab = Tab.HOME,
                imagePost = null,
                // 任务 H1：重新解析回到首页时同步视频模式的 tab 表
                tabIdByMode = it.tabIdByMode + (AppMode.VIDEO.id to Tab.HOME.modeTabId),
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
            notify(errorContext().getString(R.string.vm_msg_subtitle_bili_only))
            return
        }
        upd {
            it.copy(
                subtitleOpen = true,
                subtitleLoading = true,
                subtitleTracks = emptyList(),
                subtitleCues = emptyList(),
                subtitleText = "",
                subtitleTrackId = 0L,
                subtitleTip = null,
                subtitleNotice = null
            )
        }
        viewModelScope.launch {
            try {
                val page = info.pages.getOrNull(_state.value.pageIndex) ?: info.pages.firstOrNull()
                val cid = page?.cid ?: throw ExtractException(errorContext().getString(R.string.vm_err_missing_page_info))
                val token = _state.value.sessdata.ifBlank { null }
                val tracks = SubtitleApi.listTracks(info.bvid, info.aid, cid, token)
                val tip = when {
                    tracks.isNotEmpty() -> null
                    token == null -> errorContext().getString(R.string.vm_msg_subtitle_none_sessdata)
                    else -> errorContext().getString(R.string.vm_msg_subtitle_none)
                }
                upd { it.copy(subtitleTracks = tracks, subtitleLoading = false, subtitleTip = tip) }
                tracks.firstOrNull()?.let { selectSubtitleTrack(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                upd {
                    it.copy(
                        subtitleLoading = false,
                        subtitleTip = errorContext().getString(R.string.error_notify_subtitle_fetch_failed, e.message ?: e.javaClass.simpleName)
                    )
                }
            }
        }
    }

    fun closeSubtitles() = upd { it.copy(subtitleOpen = false) }

    /** 拉取某条字幕轨的正文 */
    fun selectSubtitleTrack(track: SubtitleTrack) {
        upd { it.copy(subtitleLoading = true, subtitleTrackId = track.id, subtitleTip = null) }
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
                        subtitleTip = errorContext().getString(R.string.error_notify_subtitle_download_failed, e.message ?: e.javaClass.simpleName)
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
            notifySubtitle(errorContext().getString(R.string.vm_msg_no_subtitle_to_save))
            return
        }
        launchTask(errorContext().getString(R.string.vm_task_save_subtitle), TaskKind.EXPORT) {
            val title = st.info?.title?.ifBlank { "subtitle" } ?: "subtitle"
            val out = LocalStore.uniqueFile(
                LocalStore.exports(ctx),
                LocalStore.safeName(title + errorContext().getString(R.string.vm_file_subtitle_suffix), "txt")
            )
            out.writeText(text, Charsets.UTF_8)
            refreshFiles()
            notifySubtitle(errorContext().getString(R.string.vm_msg_subtitle_saved, out.name))
        }
    }

    // ---------- 补帧 / 画质增强 ----------

    /** 增强管线全局只持有一份：模型加载与线程配置都在里面，不能每次新建 */
    private val enhancePipeline: EnhancePipeline by lazy { EnhancePipelineImpl(ctx) }

    /** 原生库只有 arm64-v8a 一种 ABI */
    private fun enhanceSupported(): Boolean = Build.SUPPORTED_ABIS.contains("arm64-v8a")

    private fun unsupportedText(): String = errorContext().getString(R.string.error_unsupported_device)

    private fun currentEnhanceFile(): File? = (_state.value.screen as? Screen.Enhance)?.file

    /** 页面已经切走（或换了文件）时不再回写状态，避免串页 */
    private fun sameEnhanceFile(file: File): Boolean =
        currentEnhanceFile()?.absolutePath == file.absolutePath

    private fun msText(ms: Float): String = String.format(Locale.US, "%.1f", ms)

    private fun mbText(bytes: Long): String = String.format(Locale.US, "%.1f MB", bytes / 1048576.0)

    /** 补帧 / 增强失败（含异常）：交给 ErrorCatalog 归一化，页内红色错误卡片用 */
    private fun enhanceFailure(stageRes: Int, e: Throwable): ErrorInfo =
        ErrorCatalog.fromThrowable(
            errorContext(),
            e,
            ErrorCatalog.SOURCE_ENHANCE,
            ErrorCatalog.stageLabel(errorContext(), stageRes)
        )

    /** 补帧 / 增强没跑起来就被拦下（空间不足 / 服务起不来等）：只有原因，没有异常原文 */
    private fun enhanceRejected(kind: ErrorKind, stageRes: Int, raw: String = ""): ErrorInfo =
        ErrorCatalog.fromKind(
            errorContext(),
            kind,
            ErrorCatalog.SOURCE_ENHANCE,
            ErrorCatalog.stageLabel(errorContext(), stageRes),
            raw
        )


    /** 记下补帧 / 增强失败：页内错误卡片 + 冻结最后一次阶段与百分比（不再走全局 Snackbar） */
    private fun setEnhanceError(info: ErrorInfo, freezeTask: Boolean = false) {
        val frozen = if (freezeTask) _state.value.task else null
        upd { it.copy(enhanceError = info, enhanceFailedTask = frozen) }
    }

    /** 用户点「重新开始」或「清除错误」后复位失败态 */
    fun clearEnhanceError() = upd { it.copy(enhanceError = null, enhanceFailedTask = null) }

    /** 补帧页的页内提示：留在补帧页显示；人已离开补帧页时顺带记一条离页通知 */
    private fun setEnhanceTip(text: String) = upd {
        it.copy(enhanceTip = text, enhanceNotice = it.screen !is Screen.Enhance || it.enhanceNotice)
    }

    fun clearEnhanceTip() = upd { it.copy(enhanceTip = null) }

    /** 离开补帧页时，若页内还有未读的失败 / 提示，记一条离页通知 */
    private fun markEnhanceNotice() {
        val s = _state.value
        if (s.screen is Screen.Enhance && (s.enhanceError != null || !s.enhanceTip.isNullOrBlank())) {
            upd { it.copy(enhanceNotice = true) }
        }
    }

    /** 回到最近一次打开的补帧页（离页提示条的入口） */
    fun returnToEnhance() {
        val st = _state.value
        val file = st.enhanceFile ?: return
        if (st.screen is Screen.Enhance) return
        upd { it.copy(screen = Screen.Enhance(file), taskMinimized = false, enhanceNotice = false) }
    }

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
                enhanceFp16Notice = errorContext().getString(R.string.vm_msg_fp16_fallback)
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
            notify(errorContext().getString(R.string.vm_msg_fp16_unsupported))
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
                enhanceFp16Notice = null,
                enhanceTip = null,
                enhanceFile = file,
                enhanceNotice = false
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
                val text = errorContext().getString(R.string.error_notify_probe_failed, e.message ?: e.javaClass.simpleName)
                if (sameEnhanceFile(file)) {
                    upd { it.copy(enhanceProbing = false) }
                    // 失败留在补帧页内显示，不走全局 Snackbar
                    setEnhanceError(enhanceFailure(R.string.error_stage_read_info, e))
                } else {
                    setEnhanceTip(text)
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
            setEnhanceError(
                enhanceRejected(
                    if (reason == EnhanceConcurrency.REJECT_TASK_ACTIVE) ErrorKind.TASK_ACTIVE else ErrorKind.BENCHMARK_FAILED,
                    R.string.error_stage_benchmark,
                    errorContext().getString(reason)
                )
            )
            return
        }
        val file = job.input
        launchTask(errorContext().getString(R.string.vm_task_benchmark), TaskKind.ENHANCE) {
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
                            enhanceRejected(ErrorKind.BENCHMARK_FAILED, R.string.error_stage_benchmark, result.message)
                        )
                    } else {
                        setEnhanceTip(errorContext().getString(R.string.error_notify_benchmark_failed, result.message))
                    }
                    result.backend == EnhanceNative.BACKEND_CPU ->
                        setEnhanceTip(errorContext().getString(R.string.vm_msg_vulkan_fallback))
                    else -> setEnhanceTip(errorContext().getString(R.string.vm_msg_benchmark_done, msText(result.msPerFrame)))
                }
            } catch (e: CancellationException) {
                if (sameEnhanceFile(file)) upd { it.copy(enhanceBenchmarking = false) }
                throw e
            } catch (e: Exception) {
                if (sameEnhanceFile(file)) {
                    upd { it.copy(enhanceBenchmarking = false) }
                    // 失败留在补帧页内：冻结最后一次阶段与百分比 + 红色错误卡片，不走全局 Snackbar
                    setEnhanceError(enhanceFailure(R.string.error_stage_benchmark, e), freezeTask = true)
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
            setEnhanceError(enhanceRejected(ErrorKind.TASK_ACTIVE, R.string.error_stage_enhance))
            return
        }
        val info = st.enhanceInfo
        if (info == null) {
            setEnhanceError(enhanceRejected(ErrorKind.NO_VIDEO_INFO, R.string.error_stage_enhance))
            return
        }
        val output = LocalStore.uniqueFile(
            LocalStore.exports(ctx),
            LocalStore.safeName(job.input.nameWithoutExtension + "_enhance", "mp4")
        )
        if (runCatching { output.canonicalPath == job.input.canonicalPath }.getOrDefault(false)) {
            setEnhanceError(enhanceRejected(ErrorKind.OUTPUT_OVERWRITE, R.string.error_stage_enhance))
            return
        }
        val runJob = job.copy(output = output)
        // 开始前估算体积并检查剩余空间（留 10% 余量）
        val estimate = EnhanceMath.estimate(info, runJob, st.enhanceBenchmark?.msPerFrame ?: 0f, info.videoBitrate)
        val free = freeBytes()
        if (free != null && estimate.estBytes > 0 && free < estimate.estBytes + estimate.estBytes / 10) {
            setEnhanceError(
                enhanceRejected(
                    ErrorKind.DISK_FULL,
                    R.string.error_stage_enhance,
                    errorContext().getString(R.string.error_disk_full_raw, mbText(estimate.estBytes), mbText(free))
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
                    ErrorKind.FOREGROUND_SERVICE,
                    R.string.error_stage_enhance,
                    e.message ?: e.javaClass.simpleName
                )
            )
            return
        }
        launchTask(errorContext().getString(R.string.vm_task_enhance), TaskKind.ENHANCE) {
            upd {
                it.copy(
                    enhanceRunning = true,
                    enhanceOutput = null,
                    enhanceError = null,
                    enhanceFailedTask = null,
                    enhanceBackgroundRisk = false,
                    enhanceTip = null
                )
            }
            // 低电量提示留在补帧页内显示，不走全局 Snackbar
            if (isLowBattery()) setEnhanceTip(errorContext().getString(R.string.vm_msg_low_battery))
            try {
                val out = withContext(Dispatchers.IO) {
                    // C3：推理前把线程 / fp16 选择同步到 native（下次 loadModel 生效）
                    applyEnhanceTuning()
                    val result = enhancePipeline.run(runJob) { p ->
                        report(p)
                        val percent = (p * 100f).toInt().coerceIn(0, 100)
                        EnhanceService.update(ctx, percent, errorContext().getString(R.string.vm_enhance_processing, percent))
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
                upd { it.copy(enhanceOutput = out, enhanceTip = errorContext().getString(R.string.vm_msg_enhance_done, out.absolutePath)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 失败留在补帧页内：进度条停在失败态 + 红色错误卡片，不再走全局 Snackbar
                setEnhanceError(enhanceFailure(R.string.error_stage_enhance, e), freezeTask = true)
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
        return errorContext().getString(R.string.vm_time_hours_minutes, (minutes / 60).toInt(), (minutes % 60).toInt())
    }

    /** 启动时静默检查更新开关（设置页） */
    fun setAutoCheckUpdate(on: Boolean) {
        upd { it.copy(autoCheckUpdate = on) }
        viewModelScope.launch(Dispatchers.IO) { settingsStore.autoCheckUpdate = on }
    }

    /** H4：显示开屏开关；只落盘，界面状态由设置页自己持有（下一次冷启动生效） */
    fun setShowSplash(on: Boolean) {
        viewModelScope.launch(Dispatchers.IO) { settingsStore.showSplash = on }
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
                if (freed > 0L) errorContext().getString(R.string.vm_msg_cache_cleared, LocalVideoInfo.formatSize(freed))
                else errorContext().getString(R.string.vm_msg_cache_nothing)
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
            if (manual) notify(errorContext().getString(R.string.vm_msg_update_cooldown, cooldownWaitText(remaining)))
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
                    if (manual) notify(errorContext().getString(R.string.vm_msg_update_latest, BuildConfig.VERSION_NAME))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                upd { it.copy(update = UpdateState(source = preferred)) }
                // fetchVersionAuto 的消息里已经列出试过的源
                if (manual) notify(errorContext().getString(R.string.vm_msg_update_check_failed, e.message ?: e.javaClass.simpleName))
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
                upd { s -> s.copy(update = s.update.copy(error = errorContext().getString(R.string.vm_msg_install_launch_failed, e.message ?: ""))) }
            }
    }

    fun openUnknownSourceSettings() {
        runCatching { ctx.startActivity(UpdateManager.unknownSourceSettingsIntent(ctx)) }
            .onFailure { e -> notify(errorContext().getString(R.string.vm_msg_open_settings_failed, e.message ?: "")) }
    }

    // ---------- 下载解析内核 ----------

    /** 手动检查并更新下载解析内核。 */
    fun checkKernelUpdate() {
        launchKernelUpdate(manual = true, activateAfter = true, retry = false)
    }

    fun setKernelAutoCheck(on: Boolean) {
        KernelStore(ctx).autoCheck = on
        upd { it.copy(kernel = it.kernel.copy(autoCheck = on)) }
    }

    fun setKernelChannel(channel: KernelChannel) {
        KernelStore(ctx).channel = channel
        upd { it.copy(kernel = it.kernel.copy(channel = channel)) }
    }

    /** 恢复为内置内核：立即生效并删除已下载的更新。 */
    fun resetKernel() {
        upd { it.copy(kernel = it.kernel.copy(retryAvailable = false, error = null)) }
        viewModelScope.launch(Dispatchers.IO) {
            val host = ExtractorKernelHost.resetToBuiltin(ctx)
            val store = KernelStore(ctx)
            upd { s ->
                s.copy(
                    kernel = s.kernel.applyHost(host, ctx).copy(
                        autoCheck = store.autoCheck,
                        channel = store.channel,
                        status = errorContext().getString(R.string.settings_kernel_reset_done),
                        error = null,
                        retryAvailable = false,
                        retryBusy = false
                    )
                )
            }
        }
    }

    /** 失败弹窗的「更新内核后重试」：下载、校验、立即生效，然后重新解析当前输入。 */
    fun updateKernelAndRetry() {
        val k = _state.value.kernel
        if (!k.retryAvailable || k.retryBusy) return
        launchKernelUpdate(manual = true, activateAfter = true, retry = true)
    }

    private fun launchKernelUpdate(manual: Boolean, activateAfter: Boolean, retry: Boolean) {
        if (!kernelUpdateLock.compareAndSet(false, true)) return
        upd {
            it.copy(
                kernel = it.kernel.copy(
                    checking = manual && !retry,
                    downloading = false,
                    progress = 0f,
                    status = null,
                    error = if (retry) it.kernel.error else null,
                    retryBusy = retry
                )
            )
        }
        viewModelScope.launch {
            try {
                val store = KernelStore(ctx)
                val preferred = UpdateManager.preferredSource(ctx)
                val channel = store.channel
                val fetched = KernelUpdater.fetchManifest(preferred, channel)
                val manifest = fetched.manifest
                val host = ExtractorKernelHost.state()
                val check = KernelRules.check(
                    manifest,
                    builtinCode = host.builtinVersionCode,
                    activeCode = host.activeVersionCode,
                    pendingCode = host.pendingVersionCode ?: 0,
                    apiVersion = KernelApi.API_VERSION,
                    appVersionCode = BuildConfig.VERSION_CODE
                )
                if (check is KernelUpdateCheck.Incompatible) throw KernelUpdateException(check.error)
                if (check !is KernelUpdateCheck.Available) {
                    store.lastCheckAt = System.currentTimeMillis()
                    upd {
                        it.copy(
                            kernel = it.kernel.copy(
                                checking = false,
                                downloading = false,
                                progress = 0f,
                                status = if (manual) errorContext().getString(R.string.settings_kernel_latest) else null,
                                retryBusy = false,
                                retryAvailable = if (retry) false else it.kernel.retryAvailable
                            )
                        )
                    }
                    return@launch
                }
                upd { it.copy(kernel = it.kernel.copy(checking = false, downloading = true, progress = 0f)) }
                val incoming = store.incomingFile(manifest.versionCode)
                KernelUpdater.downloadVerified(ctx, manifest, fetched.source, channel, incoming) { p ->
                    upd { it.copy(kernel = it.kernel.copy(progress = p)) }
                }
                withContext(Dispatchers.IO) {
                    store.commitVersion(manifest.versionCode, incoming, fetched.raw)
                    store.pendingCode = manifest.versionCode
                    store.lastCheckAt = System.currentTimeMillis()
                }
                ExtractorKernelHost.refreshState()
                // 手动 / 失败重试：没有任务在跑就立即切换；自动下载留待下次冷启动生效
                val canActivate = activateAfter && (retry || _state.value.task == null)
                var activated = false
                if (canActivate) {
                    val activatedHost = withContext(Dispatchers.IO) { ExtractorKernelHost.activatePending(ctx) }
                    activated = activatedHost != null &&
                        activatedHost.usingUpdated &&
                        activatedHost.activeVersionCode == manifest.versionCode
                    if (!activated) throw KernelUpdateException(KernelError.VERIFY_FAILED, "activate")
                }
                val hostNow = ExtractorKernelHost.state()
                upd { s ->
                    s.copy(
                        kernel = s.kernel.applyHost(hostNow, ctx).copy(
                            checking = false,
                            downloading = false,
                            progress = 0f,
                            error = null,
                            retryBusy = false,
                            status = when {
                                retry -> null
                                activated -> errorContext().getString(R.string.settings_kernel_updated_now, manifest.versionName)
                                manual -> errorContext().getString(R.string.settings_kernel_pending, manifest.versionName)
                                else -> null
                            }
                        ),
                        error = if (retry) null else s.error
                    )
                }
                if (retry) {
                    upd { it.copy(kernel = it.kernel.copy(retryAvailable = false)) }
                    parse()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = kernelErrorText(e)
                upd {
                    it.copy(
                        kernel = it.kernel.copy(
                            checking = false,
                            downloading = false,
                            progress = 0f,
                            retryBusy = false,
                            error = if (manual || retry) msg else it.kernel.error
                        )
                    )
                }
                if (manual || retry) notify(msg)
            } finally {
                kernelUpdateLock.set(false)
            }
        }
    }

    /** 解析失败后节流查一次是否有更新内核；有则让错误弹窗出现「更新内核后重试」。 */
    private fun maybeCheckKernelAfterFailure() {
        if (kernelRetryChecked) return
        kernelRetryChecked = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val store = KernelStore(ctx)
                val fetched = KernelUpdater.fetchManifest(UpdateManager.preferredSource(ctx), store.channel)
                val manifest = fetched.manifest
                val host = ExtractorKernelHost.state()
                val check = KernelRules.check(
                    manifest,
                    builtinCode = host.builtinVersionCode,
                    activeCode = host.activeVersionCode,
                    pendingCode = host.pendingVersionCode ?: 0,
                    apiVersion = KernelApi.API_VERSION,
                    appVersionCode = BuildConfig.VERSION_CODE
                )
                if (check is KernelUpdateCheck.Incompatible) return@launch
                if (check is KernelUpdateCheck.Available) {
                    upd { it.copy(kernel = it.kernel.copy(retryAvailable = true)) }
                }
            } catch (_: Exception) {
                // 失败时的内核检查静默进行，不打扰当前错误提示
            }
        }
    }

    private fun kernelErrorText(e: Throwable): String {
        val c = errorContext()
        return when ((e as? KernelUpdateException)?.error) {
            KernelError.NETWORK -> c.getString(R.string.settings_kernel_error_network)
            KernelError.NO_SOURCE -> c.getString(R.string.settings_kernel_error_no_source)
            KernelError.BAD_MANIFEST -> c.getString(R.string.settings_kernel_error_bad_manifest)
            KernelError.VERIFY_FAILED -> c.getString(R.string.settings_kernel_error_verify)
            KernelError.SIGNATURE_FAILED -> c.getString(R.string.settings_kernel_error_signature)
            KernelError.DISK -> c.getString(R.string.settings_kernel_error_disk)
            KernelError.INCOMPATIBLE_API -> c.getString(R.string.settings_kernel_error_incompatible)
            KernelError.NEEDS_APP_UPGRADE -> c.getString(R.string.settings_kernel_error_needs_app_upgrade)
            else -> c.getString(R.string.settings_kernel_error_unknown)
        }
    }

    private fun KernelUiState.applyHost(host: KernelHostState, context: Context): KernelUiState = copy(
        builtinVersion = host.builtinVersionName,
        builtinCode = host.builtinVersionCode,
        activeVersion = host.activeVersionName,
        activeCode = host.activeVersionCode,
        usingUpdated = host.usingUpdated,
        pendingVersion = host.pendingVersionName,
        pendingCode = host.pendingVersionCode,
        warning = host.warning?.let { context.getString(R.string.settings_kernel_warning_fallback) }
    )

    override fun onCleared() {
        liveOAuthManager.close()
        super.onCleared()
    }

}

/**
 * SESSDATA 只交给 B 站解析器；其它平台（腾讯 / 抖音 / 西瓜 / 小红书 / 快手 / WebView 兜底）一律拿 null。
 * 纯函数，便于单测。
 */
internal fun sessionTokenFor(platform: Platform, sessdata: String): String? =
    if (platform == Platform.BILI) sessdata.ifBlank { null } else null
