package com.saki.videocut.data

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import androidx.annotation.RequiresApi

/** 把 App 私有目录里的成品文件复制到系统相册 / 音乐库 */
object MediaStoreSaver {

    private fun mimeOf(file: File): String = when (file.extension.lowercase()) {
        "mp4", "m4v" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "m4a" -> "audio/mp4"
        "mp3" -> "audio/mpeg"
        "aac" -> "audio/aac"
        "wav" -> "audio/wav"
        "flac" -> "audio/flac"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "bmp" -> "image/bmp"
        else -> "application/octet-stream"
    }

    private fun isVideo(mime: String) = mime.startsWith("video/")
    private fun isImage(mime: String) = mime.startsWith("image/")
    private fun isAudio(mime: String) = mime.startsWith("audio/")

    fun save(context: Context, src: File): Uri? {
        val mime = mimeOf(src)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveQ(context, src, mime)
        } else {
            saveLegacy(context, src, mime)
        }
    }

    // 仅在 SDK >= 29 时调用，调用方已做版本判断（lint NewApi）
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun saveQ(context: Context, src: File, mime: String): Uri? {
        val collection = when {
            isVideo(mime) -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            isImage(mime) -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            isAudio(mime) -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            else -> {
                // Downloads 集合自 API 29 起可用；显式守护兼容 minSdk 24，并兜底回落。
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    return saveLegacy(context, src, mime)
                }
                MediaStore.Downloads.EXTERNAL_CONTENT_URI
            }
        }
        val relDir = when {
            isVideo(mime) -> Environment.DIRECTORY_MOVIES
            isImage(mime) -> Environment.DIRECTORY_PICTURES
            isAudio(mime) -> Environment.DIRECTORY_MUSIC
            else -> Environment.DIRECTORY_DOWNLOADS
        } + "/saki-PocketKit"

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, src.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relDir)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(collection, values) ?: return null
        resolver.openOutputStream(uri).use { out ->
            if (out == null) return null
            src.inputStream().use { it.copyTo(out) }
        }
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return uri
    }

    @Suppress("DEPRECATION")
    private fun saveLegacy(context: Context, src: File, mime: String): Uri? {
        if (context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }
        val dirType = when {
            isVideo(mime) -> Environment.DIRECTORY_MOVIES
            isImage(mime) -> Environment.DIRECTORY_PICTURES
            isAudio(mime) -> Environment.DIRECTORY_MUSIC
            else -> Environment.DIRECTORY_DOWNLOADS
        }
        val dir = Environment.getExternalStoragePublicDirectory(dirType).resolve("saki-PocketKit")
        if (!dir.exists() && !dir.mkdirs()) return null
        val dst = dir.resolve(src.name)
        src.inputStream().use { input -> dst.outputStream().use { input.copyTo(it) } }
        MediaScannerConnection.scanFile(context, arrayOf(dst.absolutePath), arrayOf(mime), null)
        return Uri.fromFile(dst)
    }
}
