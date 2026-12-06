package com.saki.videocut.enhance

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

/**
 * 补帧 / 画质增强的前台服务。
 *
 * 管线本身由 AppViewModel 驱动，这里只做两件事：保活与通知。
 * ViewModel 通过 [update] 刷新进度、通过 [stop] 结束服务。
 */
class EnhanceService : Service() {

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // startForegroundService 之后必须在 5 秒内调用 startForeground，否则系统会直接杀掉进程
        val progress = intent?.getIntExtra(EXTRA_PROGRESS, -1) ?: -1
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: DEFAULT_TEXT
        try {
            val notification = build(this, progress, text)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                // Android 15 起才有 mediaProcessing 类型；更早的系统按清单声明的类型处理
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (t: Throwable) {
            // 后台启动前台服务会抛 IllegalStateException；targetSdk 35 下类型不匹配抛 SecurityException。
            // 这两种都是直接崩进程的异常，所以这里降级：记日志 + 发一条普通通知 + 立刻 stopSelf
            // （满足 startForegroundService 的 5 秒契约），管线本身跑在 ViewModel 协程里，不依赖本服务。
            Log.w(TAG, "startForeground 失败，降级为后台任务：" + (t.message ?: t.javaClass.simpleName), t)
            try {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIF_ID, build(this, progress, text))
            } catch (ignored: Throwable) {
                // 通知也发不出去就算了，不能再崩一次
            }
            try {
                stopSelf()
            } catch (ignored: Throwable) {
            }
        }
        // 进程被杀后不自动重启：管线在 ViewModel 里，进程没了任务也就没了
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "EnhanceService"
        private const val CHANNEL_ID = "enhance"
        private const val NOTIF_ID = 17742
        private const val EXTRA_PROGRESS = "progress"
        private const val EXTRA_TEXT = "text"
        private const val DEFAULT_TEXT = "正在处理"

        /** 服务实例；未运行时为 null，用来判断 update 是否需要生效 */
        @Volatile
        private var instance: EnhanceService? = null

        @Volatile
        private var lastPercent: Int = -2

        @Volatile
        private var lastAt: Long = 0L

        /**
         * 刷新通知进度。progress 取 0..100，负数表示进度未知。
         * 可从任意线程调用；服务未运行时直接忽略，不会把服务重新拉起来。
         */
        fun update(context: Context, progress: Int, text: String) {
            if (instance == null) return
            val p = if (progress < 0) -1 else progress.coerceIn(0, 100)
            val now = System.currentTimeMillis()
            // 进度回调可能每帧触发，这里节流：百分比变化或间隔满 500ms 才真正刷新
            if (p == lastPercent && now - lastAt < 500L) return
            lastPercent = p
            lastAt = now
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            try {
                nm.notify(NOTIF_ID, build(context, p, text))
            } catch (_: Exception) {
                // 通知栏不可用时不影响管线本身
            }
        }

        /** 结束服务（会一并移除通知） */
        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, EnhanceService::class.java))
            } catch (_: Exception) {
                // 忽略
            }
        }

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "视频补帧与画质增强",
                NotificationManager.IMPORTANCE_LOW
            )
            channel.description = "显示补帧 / 画质增强的处理进度"
            channel.setShowBadge(false)
            nm.createNotificationChannel(channel)
        }

        private fun contentIntent(context: Context): PendingIntent {
            val intent = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            return PendingIntent.getActivity(
                context,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun build(context: Context, progress: Int, text: String): Notification {
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle("视频补帧与画质增强")
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setProgress(100, if (progress < 0) 0 else progress, progress < 0)
                .setContentIntent(contentIntent(context))
                .build()
        }
    }
}
