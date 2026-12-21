package com.saki.videocut.kernelhost

import android.content.Context
import java.io.File

/** 下载解析内核的版本文件与偏好存储。版本目录只增不改，避免删改正在加载的 APK。 */
class KernelStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(KernelConfig.PREF_FILE, Context.MODE_PRIVATE)
    private val baseDir = File(appContext.filesDir, "download-kernel")
    private val versionsDir = File(baseDir, "versions")

    fun versionDir(code: Int): File = File(versionsDir, code.toString())
    fun apkFile(code: Int): File = File(versionDir(code), "kernel.apk")
    fun metaFile(code: Int): File = File(versionDir(code), "kernel.json")

    fun readManifest(code: Int): KernelManifest? = runCatching {
        metaFile(code).takeIf { it.isFile }?.readText()?.let { KernelManifestParser.parse(it) }
    }.getOrNull()

    /** 把已校验过的临时 APK 与 manifest 固定成不可变版本目录。 */
    fun commitVersion(code: Int, downloadedApk: File, manifestJson: String) {
        val dir = versionDir(code)
        if (dir.exists()) dir.deleteRecursively()
        if (!dir.mkdirs()) throw KernelUpdateException(KernelError.DISK, "mkdir")
        val target = File(dir, "kernel.apk")
        if (!downloadedApk.renameTo(target)) {
            try {
                downloadedApk.copyTo(target, overwrite = true)
            } catch (e: Exception) {
                throw KernelUpdateException(KernelError.DISK, e.message ?: "copy")
            }
            downloadedApk.delete()
        }
        target.setReadOnly()
        File(dir, "kernel.json").writeText(manifestJson)
    }

    fun deleteVersion(code: Int) {
        if (code > 0) versionDir(code).deleteRecursively()
    }

    fun cleanupExcept(vararg keepCodes: Int) {
        val keep = keepCodes.filter { it > 0 }.toSet()
        versionsDir.listFiles()?.forEach { f ->
            val code = f.name.toIntOrNull()
            if (code == null || code !in keep) f.deleteRecursively()
        }
        baseDir.listFiles()?.forEach { f ->
            if (f.name.endsWith(".part") || f.name.startsWith("download-")) f.delete()
        }
    }

    fun incomingFile(code: Int): File = File(baseDir, "download-$code.apk.part")

    var autoCheck: Boolean
        get() = prefs.getBoolean(KernelConfig.KEY_AUTO_CHECK, true)
        set(value) { prefs.edit().putBoolean(KernelConfig.KEY_AUTO_CHECK, value).apply() }

    var channel: KernelChannel
        get() = KernelChannel.fromId(prefs.getString(KernelConfig.KEY_CHANNEL, null))
        set(value) { prefs.edit().putString(KernelConfig.KEY_CHANNEL, value.id).apply() }

    var lastCheckAt: Long
        get() = prefs.getLong(KernelConfig.KEY_LAST_CHECK_AT, 0L)
        set(value) { prefs.edit().putLong(KernelConfig.KEY_LAST_CHECK_AT, value).apply() }

    var activeCode: Int
        get() = prefs.getInt(KernelConfig.KEY_ACTIVE_CODE, 0)
        set(value) { prefs.edit().putInt(KernelConfig.KEY_ACTIVE_CODE, value).apply() }

    var pendingCode: Int
        get() = prefs.getInt(KernelConfig.KEY_PENDING_CODE, 0)
        set(value) { prefs.edit().putInt(KernelConfig.KEY_PENDING_CODE, value).apply() }

    var badCode: Int
        get() = prefs.getInt(KernelConfig.KEY_BAD_CODE, 0)
        set(value) { prefs.edit().putInt(KernelConfig.KEY_BAD_CODE, value).apply() }
}
