// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 saki-LinkDeck contributors
package com.saki.videocut.photoeditor.save

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 保存与分享。
 *
 * 临时文件只写应用私有目录（context.cacheDir/photo_export），
 * 复用 app manifest 里已有的 FileProvider（authority = packageName + ".fileprovider"）。
 */
object MediaSaver {

    private const val EXPORT_DIR = "photo_export"
    // 导出照片落在系统相册的 Pictures/<这个目录>。以前沿用源项目名 LinkDeck，
    // 用户可见路径和本应用对不上，也不该把源项目名带进交付物。
    private const val GALLERY_SUBDIR = "saki-PocketKit"

    fun exportDir(context: Context): File = File(context.cacheDir, EXPORT_DIR).apply { mkdirs() }

    fun tempFile(context: Context, name: String): File = File(exportDir(context), name)

    fun defaultName(base: String, extension: String): String =
        base + "_" + timestamp() + "." + extension

    fun saveToGallery(context: Context, file: File, displayName: String, mimeType: String): Uri? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, mimeType)
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + GALLERY_SUBDIR)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val target = runCatching {
            resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        }.getOrNull() ?: return null
        val copied = runCatching {
            val out = resolver.openOutputStream(target) ?: error("openOutputStream failed")
            out.use { stream -> file.inputStream().use { it.copyTo(stream) } }
        }.isSuccess
        if (!copied) {
            runCatching { resolver.delete(target, null, null) }
            return null
        }
        val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
        runCatching { resolver.update(target, done, null, null) }
        return target
    }

    /** SAF：写到用户通过 CreateDocument 选定的 Uri。 */
    fun writeToUri(context: Context, target: Uri, file: File): Boolean = runCatching {
        val out = context.contentResolver.openOutputStream(target) ?: return false
        out.use { stream -> file.inputStream().use { it.copyTo(stream) } }
        true
    }.getOrDefault(false)

    fun shareIntent(context: Context, file: File, mimeType: String): Intent? = runCatching {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }.getOrNull()

    private fun timestamp(): String =
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
}
