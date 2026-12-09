package com.saki.videocut.filemode.download

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson

/**
 * 一条下载历史。finishedAt 是 Unix 秒（直接喂给 ui/CommonComponents.formatDateTime）。
 */
data class DownloadRecord(
    val id: String = "",
    val url: String = "",
    val fileName: String = "",
    val sizeBytes: Long = 0L,
    val finishedAt: Long = 0L,
    val status: String = "done",
    val mimeType: String = "",
    val localUri: String? = null,
    val localPath: String? = null
)

/**
 * H6: 下载历史与任务快照的本地存储（SharedPreferences + Gson JSON）。
 *
 * 两个 key 分开存：
 * - history：已完成记录，供「历史」页展示 / 重新下载 / 打开
 * - tasks：未完成任务的快照，供进程被杀后恢复到「已暂停」列表（配合 .part 续传）
 *
 * 不引入 Room / DataStore，避免新增依赖。
 */
object DownloadStore {

    private const val PREF_NAME = "filemode_download"
    private const val KEY_HISTORY = "history_json"
    private const val KEY_TASKS = "tasks_json"
    private const val KEY_CONCURRENCY = "concurrency"

    private const val MAX_HISTORY = 200
    private const val MAX_TASKS = 50

    private val gson = Gson()
    private val lock = Any()

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    // ---- 历史 ----

    fun history(context: Context): List<DownloadRecord> {
        val json = prefs(context).getString(KEY_HISTORY, null) ?: return emptyList()
        return parseRecords(json)
    }

    fun addRecord(context: Context, record: DownloadRecord): List<DownloadRecord> {
        synchronized(lock) {
            val current = history(context).toMutableList()
            current.removeAll { it.id == record.id }
            current.add(0, record)
            val trimmed = current.take(MAX_HISTORY)
            saveRecords(context, trimmed)
            return trimmed
        }
    }

    fun removeRecord(context: Context, recordId: String): List<DownloadRecord> {
        synchronized(lock) {
            val next = history(context).filterNot { it.id == recordId }
            saveRecords(context, next)
            return next
        }
    }

    fun clearHistory(context: Context) {
        synchronized(lock) {
            saveRecords(context, emptyList())
        }
    }

    private fun saveRecords(context: Context, records: List<DownloadRecord>) {
        prefs(context).edit().putString(KEY_HISTORY, gson.toJson(records)).apply()
    }

    // ---- 未完成任务快照 ----

    /** 只存未完成的任务，避免历史与队列重复占用存储 */
    fun saveTasks(context: Context, tasks: List<DownloadTask>) {
        val snapshot = tasks
            .filter { it.state != DownloadState.DONE }
            .take(MAX_TASKS)
        synchronized(lock) {
            prefs(context).edit().putString(KEY_TASKS, gson.toJson(snapshot)).apply()
        }
    }

    fun loadTasks(context: Context): List<DownloadTask> {
        val json = prefs(context).getString(KEY_TASKS, null) ?: return emptyList()
        return parseTasks(json)
    }

    // ---- 并发数设置 ----

    fun concurrency(context: Context): Int =
        prefs(context).getInt(KEY_CONCURRENCY, DownloadQueue.DEFAULT_CONCURRENCY)

    fun saveConcurrency(context: Context, value: Int) {
        prefs(context).edit().putInt(KEY_CONCURRENCY, value).apply()
    }

    // ---- JSON ----

    private fun parseRecords(json: String): List<DownloadRecord> =
        try {
            gson.fromJson(json, Array<DownloadRecord>::class.java)?.toList() ?: emptyList()
        } catch (t: Throwable) {
            // 数据损坏（手改 / 升级迁移失败）时退回空列表，不要因为历史坏了就崩
            emptyList()
        }

    private fun parseTasks(json: String): List<DownloadTask> =
        try {
            gson.fromJson(json, Array<DownloadTask>::class.java)?.toList() ?: emptyList()
        } catch (t: Throwable) {
            emptyList()
        }
}
