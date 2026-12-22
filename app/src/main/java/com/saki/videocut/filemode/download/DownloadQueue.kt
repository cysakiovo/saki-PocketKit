package com.saki.videocut.filemode.download

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.saki.videocut.photo.core.BatchRename
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * H6: 下载队列（进程内单例）。
 *
 * 并发模型（全量修复版，替换原来的「常驻 worker + Semaphore」）：
 * - 调度核心是 [DownloadScheduler]：待跑队列 + running(id -> Job) 映射 + 并发上限（1..5）。
 *   只有 runningCount < limit 才启动下一个；调小并发不会取消运行中的任务，
 *   调大并发也不会去 release 不存在的许可（原来 Semaphore 总许可只有 3，滑块调到 4/5 直接抛异常）。
 * - 每个任务只对应自己的 Job：pause/cancel 只取消目标 id 的 Job，绝不会误杀 worker/其他任务；
 *   排队中的任务直接从待跑队列移除，配合 runTask「只接受 PENDING」，不会再被拉起执行。
 * - 控制面（状态迁移、取消意图、提交完成判定）由 controlLock 串行化，任务结束由调度器回收槽位。
 *
 * 状态与 .part 的关系：
 * - 暂停 = 取消目标任务自己的协程，.part 与续传元数据留着，downloadedBytes 取 .part 实际长度
 * - 取消 = 取消目标任务自己的协程 + 删 .part / 续传元数据 / staging / 自己的临时目录 + 从列表移除
 * - 重试 = 把 FAILED / PAUSED 放回 PENDING，重跑时按严格续传校验从 .part 长度续传
 * - 等待前台服务 onTimeout 时调 [pauseAll]：先把所有 active 任务持久化为 PAUSED 再退出服务
 *
 * 临时文件路径约定（清理只动自己的 filemode_parts，不越界）：
 * - .part 与续传元数据：`<externalCacheDir 或 cacheDir>/filemode_parts/<taskId>.part`
 *   与 `<taskId>.part.meta.json`；提交前 staging：`filemode_parts/staging/<taskId>.part.staging`
 * - filemode 自己的 HLS 工作目录（如后续接入）：`filemode_parts/hls-<taskId>/`
 * - 不触碰 `bilicut/temp`（AppViewModel / media 共用的临时目录，含 HLS 工作目录）
 *   和 `cacheDir/update`（由 UpdateManager.cleanupOldApks 自行清理 .apk/.part）。
 */
object DownloadQueue {

    const val DEFAULT_CONCURRENCY = 3
    const val MIN_CONCURRENCY = 1
    const val MAX_CONCURRENCY = 5
    private const val MAX_PERSISTED_TASKS = 50

    private const val SPEED_WINDOW_MS = 400L
    private const val TAG = "DownloadQueue"

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .build()
    }

    private val downloader: HttpDownloader by lazy { HttpDownloader(client) }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks: StateFlow<List<DownloadTask>> = _tasks.asStateFlow()

    /**
     * 控制面锁：任务状态检查/迁移、硬取消意图、提交完成判定都在这把锁内串行化。
     * 只做非挂起操作；文件 IO 放到 scope/IO 里，避免 onTimeout 等主线程调用被磁盘拖住。
     */
    private val controlLock = Any()

    /** 运行中任务收到的硬取消（cancel）意图：提交不可中断，提交结束后据此撤回成品 */
    private val hardCancels = HashSet<String>()

    /** 显式调度核心：启动器只创建 LAZY Job，登记到 running 后才由调度器启动 */
    private val scheduler = DownloadScheduler(DEFAULT_CONCURRENCY) { id ->
        scope.launch(start = CoroutineStart.LAZY) { runTask(id) }
    }

    @Volatile
    private var appContext: Context? = null

    // ---------------- 生命周期 ----------------

    /**
     * 幂等初始化。宿主 composable 与服务都会调用。
     * 首次调用会把上次进程留下的未完成任务恢复成 PAUSED，字节数取 .part 真实长度；
     * 随后清理不属于当前任务的 .part / 续传元数据、残留 staging、无主或过期的 HLS 工作目录与过期临时文件。
     */
    fun init(context: Context) {
        val app = context.applicationContext
        if (appContext != null) return
        synchronized(controlLock) {
            if (appContext != null) return
            val target = DownloadStore.concurrency(app).coerceIn(MIN_CONCURRENCY, MAX_CONCURRENCY)
            val restored = DownloadStore.loadTasks(app).mapNotNull { snapshot ->
                if (snapshot.state == DownloadState.DONE) return@mapNotNull null
                snapshot.copy(
                    state = DownloadState.PAUSED,
                    downloadedBytes = partFile(app, snapshot.id).length(),
                    speedBytesPerSec = 0L,
                    errorKind = null,
                    errorCode = 0
                )
            }.sortedBy { it.createdAt }
            _tasks.value = restored
            scheduler.setLimit(target)
            cleanupOrphanTemp(app, restored.map { it.id }.toSet())
            appContext = app
        }
        persist()
    }

    fun activeCount(): Int = _tasks.value.count { it.isActive }

    // ---------------- 探测 ----------------

    suspend fun probe(url: String): ProbeResult = Probe.probe(client, url)

    // ---------------- 入队 ----------------

    fun enqueue(
        context: Context,
        url: String,
        fileName: String,
        mimeType: String = "",
        totalBytes: Long = -1L,
        supportsResume: Boolean = true
    ): DownloadTask {
        init(context)
        val task = DownloadTask(
            id = UUID.randomUUID().toString(),
            url = url,
            fileName = uniqueTaskName(fileName, mimeType),
            mimeType = mimeType,
            totalBytes = totalBytes,
            state = DownloadState.PENDING,
            supportsResume = supportsResume
        )
        synchronized(controlLock) {
            _tasks.update { it + task }
        }
        persist()
        startService(context.applicationContext)
        scheduler.submit(task.id)
        return task
    }

    // ---------------- 用户操作 ----------------

    /** 暂停：取消目标任务自己的请求，保留 .part 与续传元数据；字节数改成磁盘上的真实长度 */
    fun pause(id: String) {
        var job: Job? = null
        var queued = false
        synchronized(controlLock) {
            val task = _tasks.value.firstOrNull { it.id == id } ?: return
            if (task.state != DownloadState.PENDING && task.state != DownloadState.RUNNING) return
            // 只取消目标 id 自己的 Job；排队中的任务会直接从待跑队列移除
            job = scheduler.cancel(id)
            if (job == null) {
                // 没在跑（排队中或尚未启动）：立即落 PAUSED；runTask 只接受 PENDING，不会再启动它
                queued = true
                update(id) { cur ->
                    if (cur.state == DownloadState.PENDING || cur.state == DownloadState.RUNNING) {
                        cur.copy(state = DownloadState.PAUSED, speedBytesPerSec = 0L)
                    } else {
                        cur
                    }
                }
            }
        }
        if (queued) {
            persist()
            return
        }
        val targetJob = job ?: return
        // 运行中：等目标任务自己的 Job 退出后再按 .part 真实长度落 PAUSED；
        // 若期间提交已完成、状态已变成 DONE，则保持 DONE（暂停在提交完成后自然变成完成）
        scope.launch {
            targetJob.cancelAndJoin()
            val ctx = appContext ?: return@launch
            val len = partFile(ctx, id).length()
            synchronized(controlLock) {
                update(id) { cur ->
                    if (cur.state == DownloadState.RUNNING || cur.state == DownloadState.PENDING) {
                        cur.copy(
                            state = DownloadState.PAUSED,
                            downloadedBytes = if (len > 0L) len else cur.downloadedBytes,
                            speedBytesPerSec = 0L
                        )
                    } else {
                        cur
                    }
                }
            }
            persist()
        }
    }

    /** 继续 / 重试：都从 .part 现有长度做严格续传校验后再请求 206 */
    fun resume(id: String) {
        synchronized(controlLock) {
            val task = _tasks.value.firstOrNull { it.id == id } ?: return
            if (task.state != DownloadState.PAUSED && task.state != DownloadState.FAILED) return
            // 取消进行中（硬取消意图还没收尾）：不允许同一任务被瞬间恢复成并发下载
            if (hardCancels.contains(id)) return
            update(id) {
                it.copy(state = DownloadState.PENDING, errorKind = null, errorCode = 0, speedBytesPerSec = 0L)
            }
            // 在锁内提交，避免「刚改 PENDING 就被 cancel」的空窗：cancel 只能看到完整的一轮状态
            scheduler.submit(id)
        }
        persist()
        appContext?.let { startService(it) }
    }

    fun retry(id: String) = resume(id)

    /**
     * 取消：只取消该任务自己的 Job（不波及其他任务/调度器），删 .part、续传元数据、staging 与自己的临时目录，
     * 再从列表移除。已完成（DONE）任务的取消只移除卡片，不删已保存成品与历史。
     */
    fun cancel(id: String) {
        var job: Job? = null
        synchronized(controlLock) {
            val task = _tasks.value.firstOrNull { it.id == id } ?: return
            // 未完成任务登记取消意图：既阻止并发 resume 抢跑，也让提交期间到达的取消在提交完成后撤回成品；
            // 已完成（DONE）任务的取消只移除卡片，不删已保存成品与历史
            if (task.state != DownloadState.DONE) {
                hardCancels.add(id)
            }
            job = scheduler.cancel(id)
        }
        val targetJob = job
        scope.launch {
            // 只等目标任务自己的 Job 退出（pause/cancel 都不会波及其他任务）
            targetJob?.cancelAndJoin()
            val ctx = appContext
            if (ctx != null) cleanupTaskTemp(ctx, id)
            synchronized(controlLock) {
                hardCancels.remove(id)
                _tasks.update { list -> list.filterNot { it.id == id } }
            }
            persist()
        }
    }

    /**
     * 把所有 active 任务持久化为 PAUSED（前台服务 onTimeout 时调用）。
     *
     * 同步部分只做状态迁移 + 取消目标任务自己的 Job + 写快照，不阻塞主线程；
     * .part 真实长度在目标 Job 退出后异步对齐并再次持久化。
     * 若某任务的提交已经完成，它会自然落成 DONE，不会被覆盖成 PAUSED。
     */
    fun pauseAll() {
        val jobs = ArrayList<Job>()
        synchronized(controlLock) {
            val active = _tasks.value.filter {
                it.state == DownloadState.PENDING || it.state == DownloadState.RUNNING
            }
            if (active.isEmpty()) return
            active.forEach { task ->
                scheduler.cancel(task.id)?.let { jobs.add(it) }
            }
            _tasks.update { list ->
                list.map { task ->
                    if (task.state == DownloadState.PENDING || task.state == DownloadState.RUNNING) {
                        task.copy(state = DownloadState.PAUSED, speedBytesPerSec = 0L)
                    } else {
                        task
                    }
                }
            }
        }
        persist()
        if (jobs.isEmpty()) return
        scope.launch {
            jobs.forEach { job -> runCatching { job.join() } }
            val ctx = appContext ?: return@launch
            var changed = false
            synchronized(controlLock) {
                for (task in _tasks.value) {
                    if (task.state != DownloadState.PAUSED) continue
                    val len = partFile(ctx, task.id).length()
                    if (len > 0L && len != task.downloadedBytes) {
                        update(task.id) { it.copy(downloadedBytes = len) }
                        changed = true
                    }
                }
            }
            if (changed) persist()
        }
    }

    /** 清掉已完成的任务卡片（历史里仍保留记录） */
    fun clearFinished() {
        _tasks.update { list -> list.filter { it.state != DownloadState.DONE } }
        persist()
    }

    /** 返回实际生效的并发数（会被夹在 1..5）；调小不取消运行中的任务 */
    fun setConcurrency(value: Int): Int {
        val target = value.coerceIn(MIN_CONCURRENCY, MAX_CONCURRENCY)
        scheduler.setLimit(target)
        appContext?.let { DownloadStore.saveConcurrency(it, target) }
        return target
    }

    fun concurrency(): Int = scheduler.limit()

    // ---------------- 内部：任务执行 ----------------

    private suspend fun runTask(id: String) {
        val ctx = appContext ?: return
        currentCoroutineContext().ensureActive()
        val part = partFile(ctx, id)
        val task: DownloadTask = synchronized(controlLock) {
            val current = _tasks.value.firstOrNull { it.id == id } ?: return
            // 只接受 PENDING：排队中被暂停/取消的任务（已从待跑队列移除）绝不会再开跑
            if (current.state != DownloadState.PENDING) return
            update(id) {
                it.copy(
                    state = DownloadState.RUNNING,
                    speedBytesPerSec = 0L,
                    errorKind = null,
                    errorCode = 0,
                    downloadedBytes = part.length()
                )
            }
            _tasks.value.firstOrNull { it.id == id } ?: return
        }
        persist()
        var lastBytes = part.length()
        var lastAt = SystemClock.elapsedRealtime()
        try {
            downloader.download(task.url, part) { done, total ->
                val now = SystemClock.elapsedRealtime()
                var speed = -1L
                if (now - lastAt >= SPEED_WINDOW_MS) {
                    speed = ((done - lastBytes) * 1000L) / (now - lastAt)
                    lastBytes = done
                    lastAt = now
                }
                update(id) { current ->
                    current.copy(
                        downloadedBytes = done,
                        totalBytes = if (total > 0L) total else current.totalBytes,
                        speedBytesPerSec = if (speed >= 0L) speed else current.speedBytesPerSec
                    )
                }
            }
            finishTask(ctx, id)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            // 暂停/取消导致的连接中断等异常不要落成 FAILED；协程已取消时按取消向上抛
            currentCoroutineContext().ensureActive()
            synchronized(controlLock) {
                if (!hardCancels.contains(id)) {
                    update(id) {
                        it.copy(
                            state = DownloadState.FAILED,
                            speedBytesPerSec = 0L,
                            downloadedBytes = part.length(),
                            errorKind = ErrorMapper.kindOf(t).name,
                            errorCode = (t as? HttpDownloader.HttpStatusException)?.code ?: 0
                        )
                    }
                }
            }
            persist()
        } finally {
            synchronized(controlLock) { hardCancels.remove(id) }
        }
    }

    /**
     * 保存阶段：
     * - DownloadSink.save 先可取消地写 staging（取消则中止并保留 .part），再在 NonCancellable + IO 中提交；
     * - 提交完成后才置 DONE / 写历史；
     * - 若 cancel 在提交期间到达：提交已不可中断地完成，这里删除最终文件（MediaStore uri 或 path）、
     *   不留历史，并从列表移除；若只是 pause，则停留在这条完成路径，自然变成 DONE。
     */
    private suspend fun finishTask(ctx: Context, id: String) {
        val task = _tasks.value.firstOrNull { it.id == id } ?: return
        val part = partFile(ctx, id)
        // 可取消的 staging + 不可中断的提交；staging 期间被暂停/取消会抛 CancellationException，.part 保留。
        // 提交是否已落定以 onCommitted 回调为准：取消可能在 NonCancellable 块的返回边界生效并抛 CancellationException，
        // 此时成品其实已经发布，必须收回 saved 走「提交完成」分支，不能当成 staging 取消。
        val committed = arrayOfNulls<SavedFile>(1)
        var returned: SavedFile? = null
        try {
            returned = DownloadSink.save(ctx, part, task.fileName, task.mimeType) { committed[0] = it }
        } catch (ce: CancellationException) {
            if (committed[0] == null) throw ce
        }
        val saved: SavedFile = returned ?: committed[0] ?: return
        var cancelledDuringCommit = false
        synchronized(controlLock) {
            cancelledDuringCommit = hardCancels.remove(id)
            if (!cancelledDuringCommit) {
                update(id) { cur ->
                    cur.copy(
                        state = DownloadState.DONE,
                        downloadedBytes = saved.sizeBytes,
                        totalBytes = if (saved.sizeBytes > 0L) saved.sizeBytes else cur.totalBytes,
                        speedBytesPerSec = 0L,
                        savedUri = saved.uri,
                        savedPath = saved.path,
                        errorKind = null,
                        errorCode = 0
                    )
                }
                DownloadStore.addRecord(
                    ctx,
                    DownloadRecord(
                        id = id,
                        url = task.url,
                        fileName = saved.displayName,
                        sizeBytes = saved.sizeBytes,
                        finishedAt = System.currentTimeMillis() / 1000L,
                        status = "done",
                        mimeType = task.mimeType,
                        localUri = saved.uri,
                        localPath = saved.path
                    )
                )
            }
        }
        if (cancelledDuringCommit) {
            // 提交期间到达的取消：撤回刚发布的成品并移除历史（正常情况下历史尚未写入，removeRecord 兜底），不留文件
            withContext(NonCancellable + Dispatchers.IO) { DownloadSink.deleteSaved(ctx, saved) }
            DownloadStore.removeRecord(ctx, id)
            synchronized(controlLock) {
                _tasks.update { list -> list.filterNot { it.id == id } }
            }
        }
        cleanupTaskTemp(ctx, id)
        persist()
    }

    private fun update(id: String, transform: (DownloadTask) -> DownloadTask) {
        _tasks.update { list -> list.map { if (it.id == id) transform(it) else it } }
    }

    private fun persist() {
        val ctx = appContext ?: return
        DownloadStore.saveTasks(ctx, _tasks.value.take(MAX_PERSISTED_TASKS))
    }

    private fun cleanupOrphanTemp(context: Context, ownedIds: Set<String>) {
        val root = partDir(context)
        val stale = DownloadTempCleanup.collectStale(root, ownedIds, System.currentTimeMillis())
        val removed = DownloadTempCleanup.delete(stale)
        if (removed > 0) {
            android.util.Log.i(TAG, "cleaned stale download temp entries: " + removed)
        }
    }

    /** 删除某个任务自己的临时数据：.part、续传元数据、staging、filemode HLS 工作目录 */
    private fun cleanupTaskTemp(context: Context, id: String) {
        val part = partFile(context, id)
        runCatching { if (part.exists()) part.delete() }
        ResumePolicy.deleteMeta(ResumePolicy.metaFileFor(part))
        runCatching { SaveTransaction.stagingFileFor(part).delete() }
        val dir = part.parentFile
        if (dir != null) {
            runCatching { DownloadTempCleanup.hlsWorkDir(dir, id).deleteRecursively() }
        }
    }

    private fun uniqueTaskName(rawName: String, mimeType: String): String {
        val withExt = FileNames.ensureExtension(rawName, mimeType)
        val sanitized = BatchRename.sanitize(withExt, 120)
        val taken = _tasks.value.map { it.fileName.lowercase() }.toMutableSet()
        return FileNames.unique(sanitized, taken)
    }

    private fun startService(context: Context) {
        val intent = Intent(context, DownloadService::class.java)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ContextCompat.startForegroundService(context, intent)
            } else {
                context.startService(intent)
            }
        } catch (t: Throwable) {
            android.util.Log.w(TAG, "start DownloadService failed", t)
        }
    }

    /** .part 统一放应用缓存目录，绝不落在下载目录里 */
    fun partFile(context: Context, id: String): File = File(partDir(context), id + ".part")

    private fun partDir(context: Context): File {
        val base = context.externalCacheDir ?: context.cacheDir
        val dir = File(base, "filemode_parts")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }
}

/**
 * H6: 落盘（Android 实现）。
 *
 * 优先 MediaStore.Downloads（Android 10+，路径 Download/FileGet），
 * 失败回退 getExternalFilesDir(DIRECTORY_DOWNLOADS)；Android 9 及以下先试公共下载目录 + MediaScanner。
 * 真正的两段式 staging / 不可中断提交 / 提交后撤回逻辑在 [SaveTransaction]（纯 Kotlin，可单测，fake target 覆盖）。
 * 只有提交成功返回后，调用方才删除 .part；取消在提交期间到达时用 [deleteSaved] 删除成品（uri 或 path）。
 */
internal object DownloadSink {

    private const val BUFFER_SIZE = 64 * 1024
    private const val RELATIVE_FOLDER = "FileGet"

    suspend fun save(
        context: Context,
        part: File,
        name: String,
        mimeType: String,
        onCommitted: (SavedFile) -> Unit = {}
    ): SavedFile {
        if (!part.isFile || part.length() <= 0L) {
            throw IOException("part file is empty: " + part.absolutePath)
        }
        return SaveTransaction.save(
            part = part,
            name = name,
            mimeType = mimeType,
            target = AndroidSaveTarget(context),
            staging = SaveTransaction.stagingFileFor(part),
            onCommitted = onCommitted
        )
    }

    /** 提交完成后撤回成品（MediaStore uri 或文件 path）；用于提交期间到达的取消 */
    suspend fun deleteSaved(context: Context, saved: SavedFile) {
        withContext(NonCancellable + Dispatchers.IO) {
            AndroidSaveTarget(context).delete(saved)
        }
    }

    private class AndroidSaveTarget(private val context: Context) : SaveTarget {

        override fun commit(staged: File, name: String, mimeType: String): SavedFile {
            if (!staged.isFile || staged.length() <= 0L) {
                throw IOException("staged file is empty: " + staged.absolutePath)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val saved = runCatching { DownloadSink.saveToMediaStore(context, staged, name, mimeType) }.getOrNull()
                if (saved != null) return saved
            } else {
                val saved = runCatching { DownloadSink.saveToPublicDownloads(context, staged, name, mimeType) }.getOrNull()
                if (saved != null) return saved
            }
            return DownloadSink.saveToAppDir(context, staged, name)
        }

        override fun delete(saved: SavedFile) {
            val uri = saved.uri
            if (!uri.isNullOrBlank()) {
                runCatching { context.contentResolver.delete(Uri.parse(uri), null, null) }
            }
            val path = saved.path
            if (!path.isNullOrBlank()) {
                runCatching { File(path).delete() }
            }
        }
    }

    // 仅在 SDK >= 29 时调用，调用方已做版本判断（lint NewApi）
    @RequiresApi(Build.VERSION_CODES.Q)
    internal fun saveToMediaStore(context: Context, staged: File, name: String, mimeType: String): SavedFile {
        val resolver = context.contentResolver
        val relative = Environment.DIRECTORY_DOWNLOADS + "/" + RELATIVE_FOLDER
        val displayName = uniqueNameInMediaStore(context, name, relative)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeOf(displayName, mimeType))
            put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("MediaStore insert returned null")
        try {
            val output = resolver.openOutputStream(uri) ?: throw IOException("openOutputStream failed")
            output.use { os ->
                staged.inputStream().use { input -> input.copyTo(os, BUFFER_SIZE) }
            }
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
        return SavedFile(displayName, staged.length(), uri.toString(), null)
    }

    @Suppress("DEPRECATION")
    internal fun saveToPublicDownloads(context: Context, staged: File, name: String, mimeType: String): SavedFile {
        val granted = ContextCompat.checkSelfPermission(context, android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        if (granted != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            throw IOException("WRITE_EXTERNAL_STORAGE not granted")
        }
        val base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val dir = File(base, RELATIVE_FOLDER)
        if (!dir.exists() && !dir.mkdirs()) throw IOException("cannot create " + dir.absolutePath)
        val target = uniqueFileIn(dir, name)
        moveFile(staged, target)
        MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mimeOf(target.name, mimeType)), null)
        return SavedFile(target.name, target.length(), null, target.absolutePath)
    }

    internal fun saveToAppDir(context: Context, staged: File, name: String): SavedFile {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: File(context.filesDir, "downloads")
        if (!base.exists() && !base.mkdirs()) throw IOException("cannot create " + base.absolutePath)
        val target = uniqueFileIn(base, name)
        moveFile(staged, target)
        return SavedFile(target.name, target.length(), null, target.absolutePath)
    }

    private fun moveFile(source: File, target: File) {
        if (source.renameTo(target)) return
        // 跨卷（内部存储 -> 外部存储）rename 会失败，退回复制；复制失败要清掉半截目标，避免留下坏成品
        try {
            source.inputStream().use { input -> target.outputStream().use { output -> input.copyTo(output, BUFFER_SIZE) } }
            source.delete()
        } catch (t: Throwable) {
            runCatching { if (target.exists()) target.delete() }
            throw t
        }
    }

    private fun uniqueFileIn(dir: File, name: String): File {
        var candidate = File(dir, name)
        var index = 1
        while (candidate.exists() && index <= 999) {
            candidate = File(dir, FileNames.withIndex(name, index))
            index++
        }
        return candidate
    }

    // 仅在 SDK >= 29 时调用（saveToMediaStore 已做版本判断与同注解）
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun uniqueNameInMediaStore(context: Context, name: String, relativePath: String): String {
        val resolver = context.contentResolver
        var candidate = name
        var index = 1
        while (index <= 999) {
            val exists = runCatching {
                resolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.MediaColumns._ID),
                    MediaStore.MediaColumns.DISPLAY_NAME + " = ? AND " + MediaStore.MediaColumns.RELATIVE_PATH + " = ?",
                    arrayOf(candidate, relativePath),
                    null
                )?.use { it.moveToFirst() } ?: false
            }.getOrDefault(false)
            if (!exists) return candidate
            candidate = FileNames.withIndex(name, index)
            index++
        }
        return candidate
    }

    private fun mimeOf(displayName: String, mimeType: String): String {
        if (mimeType.isNotBlank() && mimeType != "application/octet-stream") return mimeType
        val ext = displayName.substringAfterLast('.', "").lowercase()
        if (ext.isBlank()) return "application/octet-stream"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }
}
