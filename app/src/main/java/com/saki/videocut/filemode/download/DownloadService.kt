package com.saki.videocut.filemode.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.saki.videocut.MainActivity
import com.saki.videocut.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * H6: 下载队列的前台服务。
 *
 * 职责只有两个：保活 + 通知栏总进度。真正的下载跑在 DownloadQueue 的进程级协程里，
 * 所以这个服务被系统掐掉不会丢任务（服务只是不再常驻）。
 *
 * 前台服务类型：清单里声明 dataSync；API 29 以下用无类型的 startForeground。
 * 与 enhance/EnhanceService 保持一致的做法——类型不匹配时 targetSdk 35 会抛 SecurityException。
 */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watcher: Job? = null
    private var foreground = false

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
        DownloadQueue.init(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // startForegroundService 之后必须 5 秒内 startForeground，否则系统直接杀进程
        DownloadQueue.init(this)
        enterForeground()
        startWatching()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        watcher?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    /** Android 15 起前台服务跑满系统时限会回调：先把所有 active 任务持久化为 PAUSED，再摘通知停服务 */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "front service timed out, fgsType=" + fgsType)
        // 前台服务超时后进程随时可能被回收：同步取消目标任务、写 PAUSED 快照（.part 保留），再退出服务
        DownloadQueue.pauseAll()
        try {
            stopForeground(STOP_FOREGROUND_DETACH)
        } catch (ignored: Throwable) {
        }
        stopSelf()
    }

    private fun enterForeground() {
        if (foreground) return
        val notification = buildNotification(this, DownloadQueue.tasks.value)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID, notification)
            }
            foreground = true
        } catch (t: Throwable) {
            Log.w(TAG, "startForeground failed: " + (t.message ?: t.javaClass.simpleName), t)
            // 降级：普通通知 + 立刻 stopSelf，满足 5 秒契约；下载本体不依赖本服务常驻
            try {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIF_ID, notification)
            } catch (ignored: Throwable) {
            }
            stopSelf()
        }
    }

    private fun startWatching() {
        if (watcher?.isActive == true) return
        watcher = scope.launch {
            DownloadQueue.tasks.collect { tasks ->
                val active = tasks.count { it.isActive }
                if (active == 0) {
                    if (foreground) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        foreground = false
                    }
                    stopSelf()
                } else {
                    notifyProgress(buildNotification(this@DownloadService, tasks))
                }
            }
        }
    }

    private fun notifyProgress(notification: Notification) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, notification)
        } catch (t: Throwable) {
            Log.w(TAG, "notify failed", t)
        }
    }

    companion object {
        private const val TAG = "DownloadService"
        const val CHANNEL_ID = "filemode_download"
        const val NOTIF_ID = 2101

        /** 供 UI 在队列变化时刷新通知（服务没起来时是空操作） */
        fun refresh(context: Context, tasks: List<DownloadTask>) {
            try {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (nm.activeNotifications.isEmpty()) return
                nm.notify(NOTIF_ID, buildNotification(context, tasks))
            } catch (ignored: Throwable) {
            }
        }

        fun buildNotification(context: Context, tasks: List<DownloadTask>): Notification {
            val active = tasks.filter { it.isActive }
            val count = active.size
            var totalBytes = 0L
            var doneBytes = 0L
            active.forEach {
                if (it.totalBytes > 0L) totalBytes += it.totalBytes
                doneBytes += it.downloadedBytes
            }
            val percent = if (totalBytes > 0L) {
                ((doneBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
            } else {
                0
            }
            val text = if (count == 0) {
                context.getString(R.string.filemode_service_text_empty)
            } else {
                context.getString(R.string.filemode_service_text, count, percent)
            }
            val intent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            val pending = PendingIntent.getActivity(
                context,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(context.getString(R.string.filemode_service_title))
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setProgress(100, percent, percent <= 0)
                .setContentIntent(pending)
                .build()
        }

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.filemode_service_channel),
                NotificationManager.IMPORTANCE_LOW
            )
            channel.description = context.getString(R.string.filemode_service_channel_desc)
            channel.setShowBadge(false)
            nm.createNotificationChannel(channel)
        }
    }
}
