package com.saki.videocut.filemode.download

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.ContextCompat
import com.saki.videocut.photo.core.BatchRename
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import androidx.annotation.RequiresApi

/**
 * H6: 下载队列（进程内单例）。
 *
 * 并发模型：
 * - Channel 只管「谁待跑」，真正限流靠 Semaphore（默认 3，可在 1..5 之间调）
 * - 启动 MAX_CONCURRENCY 个常驻 worker 消费 channel，每个任务取一个 permit
 * - 调小并发时 worker 会被 acquire 挂起，已在跑的不受影响
 *
 * 状态与 .part 的关系：
 * - 暂停 = 取消协程，.part 留着，downloadedBytes 取 .part 实际长度（准确，不信内存）
 * - 取消 = 取消协程 + 删 .part + 从列表移除
 * - 重试 = 把 FAILED / PAUSED 放回 PENDING，重跑时从 .part 长度续传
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

    private val channel = Channel<String>(Channel.UNLIMITED)
    private val permits = Semaphore(DEFAULT_CONCURRENCY)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val queuedIds = ConcurrentHashMap.newKeySet<String>()

    private val lock = Any()
    @Volatile
    private var slots = DEFAULT_CONCURRENCY
    private var workersStarted = false
    private var appContext: Context? = null

    // ---------------- 生命周期 ----------------

    /**
     * 幂等初始化。宿主 composable 与服务都会调用。
     * 首次调用会把上次进程留下的未完成任务恢复成 PAUSED，字节数取 .part 真实长度。
     */
    fun init(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            if (appContext != null) return
            appContext = app
        }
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
        }
        _tasks.value = restored.sortedBy { it.createdAt }
        applyConcurrency(target)
        ensureWorkers()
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
        _tasks.update { it + task }
        persist()
        startService(context.applicationContext)
        dispatch()
        return task
    }

    // ---------------- 用户操作 ----------------

    /** 暂停：取消请求，保留 .part；字节数改成磁盘上的真实长度 */
    fun pause(id: String) {
        scope.launch {
            jobs[id]?.cancelAndJoin()
            jobs.remove(id)
            queuedIds.remove(id)
            val ctx = appContext ?: return@launch
            val length = partFile(ctx, id).length()
            update(id) { task ->
                if (task.state == DownloadState.RUNNING || task.state == DownloadState.PENDING) {
                    task.copy(
                        state = DownloadState.PAUSED,
                        downloadedBytes = if (length > 0L) length else task.downloadedBytes,
                        speedBytesPerSec = 0L
                    )
                } else {
                    task
                }
            }
            persist()
        }
    }

    /** 继续 / 重试：都从 .part 现有长度往后请求 206 */
    fun resume(id: String) {
        val task = _tasks.value.firstOrNull { it.id == id } ?: return
        if (task.state != DownloadState.PAUSED && task.state != DownloadState.FAILED) return
        update(id) {
            it.copy(state = DownloadState.PENDING, errorKind = null, errorCode = 0, speedBytesPerSec = 0L)
        }
        persist()
        appContext?.let { startService(it) }
        dispatch()
    }

    fun retry(id: String) = resume(id)

    /** 取消：取消请求 + 删 .part + 从列表移除 */
    fun cancel(id: String) {
        scope.launch {
            jobs[id]?.cancelAndJoin()
            jobs.remove(id)
            queuedIds.remove(id)
            appContext?.let { partFile(it, id).delete() }
            _tasks.update { list -> list.filterNot { it.id == id } }
            persist()
        }
    }

    /** 清掉已完成的任务卡片（历史里仍保留记录） */
    fun clearFinished() {
        _tasks.update { list -> list.filter { it.state != DownloadState.DONE } }
        persist()
    }

    /** 返回实际生效的并发数（会被夹在 1..5） */
    fun setConcurrency(value: Int): Int {
        val target = value.coerceIn(MIN_CONCURRENCY, MAX_CONCURRENCY)
        applyConcurrency(target)
        appContext?.let { DownloadStore.saveConcurrency(it, target) }
        return target
    }

    fun concurrency(): Int = slots

    // ---------------- 内部：调度 ----------------

    private fun applyConcurrency(target: Int) {
        val previous = slots
        slots = target
        val delta = target - previous
        if (delta > 0) {
            repeat(delta) { permits.release() }
        } else if (delta < 0) {
            scope.launch { repeat(-delta) { permits.acquire() } }
        }
    }

    private fun ensureWorkers() {
        synchronized(lock) {
            if (workersStarted) return
            workersStarted = true
        }
        repeat(MAX_CONCURRENCY) {
            scope.launch {
                for (id in channel) {
                    permits.withPermit { runTask(id) }
                }
            }
        }
    }

    private fun dispatch() {
        ensureWorkers()
        _tasks.value.forEach { task ->
            if (task.state == DownloadState.PENDING && queuedIds.add(task.id)) {
                channel.trySend(task.id)
            }
        }
    }

    private suspend fun runTask(id: String) {
        queuedIds.remove(id)
        val ctx = appContext ?: return
        val task = _tasks.value.firstOrNull { it.id == id } ?: return
        if (task.state != DownloadState.PENDING && task.state != DownloadState.PAUSED) return
        update(id) {
            it.copy(state = DownloadState.RUNNING, speedBytesPerSec = 0L, errorKind = null, errorCode = 0)
        }
        persist()
        val part = partFile(ctx, id)
        coroutineContext[Job]?.let { jobs[id] = it }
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
            update(id) {
                it.copy(
                    state = DownloadState.FAILED,
                    speedBytesPerSec = 0L,
                    downloadedBytes = part.length(),
                    errorKind = ErrorMapper.kindOf(t).name,
                    errorCode = (t as? HttpDownloader.HttpStatusException)?.code ?: 0
                )
            }
            persist()
        } finally {
            jobs.remove(id)
        }
    }

    private suspend fun finishTask(ctx: Context, id: String) {
        val task = _tasks.value.firstOrNull { it.id == id } ?: return
        val part = partFile(ctx, id)
        val saved = withContext(Dispatchers.IO) {
            DownloadSink.save(ctx, part, task.fileName, task.mimeType)
        }
        update(id) {
            it.copy(
                state = DownloadState.DONE,
                downloadedBytes = saved.sizeBytes,
                totalBytes = if (saved.sizeBytes > 0L) saved.sizeBytes else it.totalBytes,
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
        persist()
    }

    private fun update(id: String, transform: (DownloadTask) -> DownloadTask) {
        _tasks.update { list -> list.map { if (it.id == id) transform(it) else it } }
    }

    private fun persist() {
        val ctx = appContext ?: return
        DownloadStore.saveTasks(ctx, _tasks.value.take(MAX_PERSISTED_TASKS))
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
 * H6: 落盘。
 *
 * 优先 MediaStore.Downloads（Android 10+，路径 Download/FileGet），
 * 失败回退 getExternalFilesDir(DIRECTORY_DOWNLOADS)；Android 9 及以下先试公共下载目录 + MediaScanner。
 * 只有这里成功后才删除 .part，避免「文件没了、临时文件也没了」。
 */
internal object DownloadSink {

    data class Saved(val displayName: String, val sizeBytes: Long, val uri: String?, val path: String?)

    private const val BUFFER_SIZE = 64 * 1024
    private const val RELATIVE_FOLDER = "FileGet"

    fun save(context: Context, part: File, name: String, mimeType: String): Saved {
        if (!part.isFile || part.length() <= 0L) throw IOException("part file is empty: " + part.absolutePath)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val saved = runCatching { saveToMediaStore(context, part, name, mimeType) }.getOrNull()
            if (saved != null) {
                part.delete()
                return saved
            }
        } else {
            val saved = runCatching { saveToPublicDownloads(context, part, name, mimeType) }.getOrNull()
            if (saved != null) {
                part.delete()
                return saved
            }
        }
        return saveToAppDir(context, part, name)
    }

    // 仅在 SDK >= 29 时调用，调用方已做版本判断（lint NewApi）
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun saveToMediaStore(context: Context, part: File, name: String, mimeType: String): Saved {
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
                part.inputStream().use { input -> input.copyTo(os, BUFFER_SIZE) }
            }
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
        return Saved(displayName, part.length(), uri.toString(), null)
    }

    @Suppress("DEPRECATION")
    private fun saveToPublicDownloads(context: Context, part: File, name: String, mimeType: String): Saved {
        val granted = ContextCompat.checkSelfPermission(context, android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        if (granted != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            throw IOException("WRITE_EXTERNAL_STORAGE not granted")
        }
        val base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val dir = File(base, RELATIVE_FOLDER)
        if (!dir.exists() && !dir.mkdirs()) throw IOException("cannot create " + dir.absolutePath)
        val target = uniqueFileIn(dir, name)
        moveFile(part, target)
        MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mimeOf(target.name, mimeType)), null)
        return Saved(target.name, target.length(), null, target.absolutePath)
    }

    private fun saveToAppDir(context: Context, part: File, name: String): Saved {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: File(context.filesDir, "downloads")
        if (!base.exists() && !base.mkdirs()) throw IOException("cannot create " + base.absolutePath)
        val target = uniqueFileIn(base, name)
        moveFile(part, target)
        return Saved(target.name, target.length(), null, target.absolutePath)
    }

    private fun moveFile(source: File, target: File) {
        if (source.renameTo(target)) return
        // 跨卷（内部存储 -> 外部存储）rename 会失败，退回复制
        source.inputStream().use { input -> target.outputStream().use { output -> input.copyTo(output, BUFFER_SIZE) } }
        source.delete()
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
