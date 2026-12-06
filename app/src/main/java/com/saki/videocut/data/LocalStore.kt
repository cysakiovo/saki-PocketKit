package com.saki.videocut.data

import android.content.Context
import com.saki.videocut.FileKind
import com.saki.videocut.LocalFile
import com.saki.videocut.media.MediaIntegrity
import java.io.File

object LocalStore {
    fun root(context: Context): File =
        (context.getExternalFilesDir(null) ?: context.filesDir).resolve("bilicut").apply { mkdirs() }

    fun dir(context: Context, name: String): File = root(context).resolve(name).apply { mkdirs() }

    fun downloads(context: Context): File = dir(context, "downloads")
    fun exports(context: Context): File = dir(context, "exports")
    fun temp(context: Context): File = dir(context, "temp")

    fun kindOf(file: File): FileKind = when (file.extension.lowercase()) {
        "mp4", "mkv", "webm", "mov", "m4v" -> FileKind.VIDEO
        "m4a", "mp3", "aac", "wav", "flac" -> FileKind.AUDIO
        "jpg", "jpeg", "png", "webp" -> FileKind.IMAGE
        else -> FileKind.VIDEO
    }

    fun list(context: Context): List<LocalFile> {
        val all = ArrayList<File>()
        downloads(context).listFiles()?.let { all.addAll(it) }
        exports(context).listFiles()?.let { all.addAll(it) }
        return all.asSequence()
            .filter { it.isFile && it.length() > 0 }
            .map { LocalFile(it, kindOf(it), it.length(), it.lastModified(), incomplete = MediaIntegrity.isIncomplete(it)) }
            .sortedByDescending { it.lastModified }
            .toList()
    }

    /** 去掉路径分隔符等非法字符，保留中日韩文字 */
    fun safeName(raw: String, ext: String): String {
        val cleaned = raw.replace(Regex("""[^\p{L}\p{N}._\- ]"""), "_").trim().take(60)
        val base = cleaned.ifBlank { "bilicut_" + System.currentTimeMillis() }
        return base + "." + ext
    }

    fun uniqueFile(dir: File, name: String): File {
        var f = dir.resolve(name)
        if (!f.exists()) return f
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "")
        var i = 1
        while (f.exists()) {
            f = dir.resolve(base + "_" + i + if (ext.isEmpty()) "" else "." + ext)
            i++
        }
        return f
    }
}
