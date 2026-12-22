package com.saki.videocut.filemode.download

import kotlinx.coroutines.Job

/**
 * 显式下载调度核心（纯 Kotlin，无 Android 依赖，便于单测）。
 *
 * 设计目标（对齐测评报告与修复计划）：
 * - 用「待跑队列 + 运行中 Job 映射 + 并发上限」替代常驻 worker + Semaphore：
 *   只有 running.size < limit 才启动下一个任务；调小 limit 只影响后续调度，绝不取消运行中的任务。
 * - 每个任务只对应自己的 Job：pause/cancel 只取消目标 id 的 Job；排队中的任务直接从待跑队列移除，
 *   不会在之后被 worker 顺手捞起来执行（DownloadQueue.runTask 也只接受 PENDING）。
 * - 线程安全：调度状态都在同一把锁内维护。启动器在锁内只负责「创建尚未运行的 Job」，
 *   登记到 running 之后才在锁外调用 Job.start()，因此不存在「已从 pending 取出但 running 还看不到」
 *   的空窗，也不会因为任务同步完成而在持锁时回调重入死锁。
 *
 * [launcher] 约定：按 id 创建一个「尚未开始执行」的任务 Job（例如 CoroutineStart.LAZY），
 * 任务结束（正常完成 / 异常 / 取消）由 Job 的完成回调统一回收并发槽位并触发下一次调度。
 * 单测可注入返回 Job() 的启动器，手动 complete()/cancel() 模拟任务结束。
 */
internal class DownloadScheduler(
    initialLimit: Int = 3,
    private val launcher: (String) -> Job
) {

    private val lock = Any()
    private val pending = ArrayDeque<String>()
    private val running = HashMap<String, Job>()

    /** 旧 Job 还没退出时又提交了同一 id（例如 pauseAll 后立刻恢复）：等旧 Job 结束再补跑 */
    private val restartAfterFinish = HashSet<String>()

    private var limit: Int = initialLimit.coerceIn(1, 5)
    private var dispatching = false

    fun limit(): Int = synchronized(lock) { limit }

    /** 调整并发上限（夹到 1..5）；只影响之后还能启动几个，不会取消任何运行中任务 */
    fun setLimit(value: Int) {
        val clamped = value.coerceIn(1, 5)
        synchronized(lock) { limit = clamped }
        dispatch()
    }

    /**
     * 提交任务到待跑队列；有空闲并发位时立即启动。
     *
     * - 同 id 已在待跑队列：返回 false。
     * - 同 id 仍有旧 Job 在收尾（runTask 已完成但 Job 还没结束）：记入 restartAfterFinish，
     *   旧 Job 结束后自动重新入队，避免同一任务同时出现两个 Job。
     */
    fun submit(id: String): Boolean {
        var accepted = true
        var needDispatch = false
        synchronized(lock) {
            when {
                pending.contains(id) -> accepted = false
                restartAfterFinish.contains(id) -> accepted = false
                running.containsKey(id) -> restartAfterFinish.add(id)
                else -> {
                    pending.addLast(id)
                    needDispatch = true
                }
            }
        }
        if (needDispatch) dispatch()
        return accepted
    }

    /**
     * 取消目标任务：从待跑队列移除（排队中的任务不会再启动），并只取消该 id 自己的 Job。
     * 返回被取消的运行中 Job（没有运行中 Job 时返回 null），供调用方 cancelAndJoin 等待退出。
     */
    fun cancel(id: String): Job? {
        var job: Job? = null
        synchronized(lock) {
            pending.remove(id)
            restartAfterFinish.remove(id)
            job = running[id]
        }
        job?.cancel()
        return job
    }

    fun isRunning(id: String): Boolean = synchronized(lock) { running.containsKey(id) }

    fun isPending(id: String): Boolean = synchronized(lock) { pending.contains(id) }

    fun runningCount(): Int = synchronized(lock) { running.size }

    fun pendingCount(): Int = synchronized(lock) { pending.size }

    /** 按 id 取当前运行中的 Job（只取目标任务自己的，不影响其他任务） */
    fun jobOf(id: String): Job? = synchronized(lock) { running[id] }

    private fun dispatch() {
        synchronized(lock) {
            if (dispatching) return
            dispatching = true
        }
        while (true) {
            var taskId: String? = null
            var taskJob: Job? = null
            synchronized(lock) {
                if (running.size >= limit || pending.isEmpty()) {
                    dispatching = false
                    return
                }
                val next = pending.removeFirst()
                if (running.containsKey(next)) {
                    // submit 已经挡住重复；兜底放进补跑集合，绝不并发跑同一 id 两次
                    restartAfterFinish.add(next)
                } else {
                    val launched = try {
                        launcher(next)
                    } catch (t: Throwable) {
                        // 启动器异常不能卡死调度器：丢弃该 id，继续调度后面的待跑任务
                        null
                    }
                    if (launched != null) {
                        running[next] = launched
                        taskId = next
                        taskJob = launched
                    }
                }
            }
            val id = taskId
            val job = taskJob
            if (id == null || job == null) continue
            // 锁外注册结束回调并启动：Job 可能同步完成或已被取消，invokeOnCompletion 会立即回调
            job.invokeOnCompletion { onTaskFinished(id, job) }
            try {
                job.start()
            } catch (t: Throwable) {
                // Job.start() 正常不抛；兜底立刻回收槽位，避免并发位泄漏
                onTaskFinished(id, job)
            }
        }
    }

    private fun onTaskFinished(id: String, job: Job) {
        var needDispatch = false
        synchronized(lock) {
            // 只有「当前登记的就是这个 Job」才回收：旧 Job 迟到的回调不能误删同 id 的新 Job
            if (running[id] === job) {
                running.remove(id)
                if (restartAfterFinish.remove(id)) pending.addLast(id)
                needDispatch = true
            }
        }
        if (needDispatch) dispatch()
    }

}
