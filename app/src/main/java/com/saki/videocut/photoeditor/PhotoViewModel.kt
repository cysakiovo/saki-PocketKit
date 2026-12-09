// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 saki-LinkDeck contributors
package com.saki.videocut.photoeditor

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.saki.videocut.R
import com.saki.videocut.photoeditor.decode.ImageSize
import com.saki.videocut.photoeditor.decode.MemoryBudget
import com.saki.videocut.photoeditor.decode.SafeBitmapDecoder
import com.saki.videocut.photoeditor.exif.ExifEntry
import com.saki.videocut.photoeditor.exif.ExifPolicy
import com.saki.videocut.photoeditor.exif.ExifTools
import com.saki.videocut.photoeditor.export.ExportPipeline
import com.saki.videocut.photoeditor.export.ExportRequest
import com.saki.videocut.photoeditor.export.ExportResult
import com.saki.videocut.photoeditor.ops.BitmapOps
import com.saki.videocut.photoeditor.ops.OutputFormat
import com.saki.videocut.photoeditor.save.MediaSaver
import com.saki.videocut.photoeditor.session.OpLog
import com.saki.videocut.photoeditor.session.PhotoOp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

data class PhotoUiState(
    val titleRes: Int = R.string.app_tab_home,
    val queue: List<Uri> = emptyList(),
    val index: Int = 0,
    val busy: Boolean = false,
    val progress: Float = 0f,
    val progressLabel: String = "",
    val message: String? = null,
    val sourceSize: ImageSize? = null,
    val resultSize: ImageSize? = null,
    val downsampled: Boolean = false,
    val result: ImageBitmap? = null,
    val ops: List<PhotoOp> = emptyList(),
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val exif: List<ExifEntry> = emptyList(),
    val hasGps: Boolean = false,
    val format: OutputFormat = OutputFormat.JPEG,
    val quality: Int = 90,
    val targetKb: Int = 0,
    val exifPolicy: ExifPolicy = ExifPolicy.Keep,
    val exifOverrides: Map<String, String?> = emptyMap(),
    val exifRemoved: Set<String> = emptySet(),
    val lastExport: ExportResult? = null
)

/**
 * 修图会话。
 *
 * - 源图只解码一次（[SafeBitmapDecoder.decodeForPreview]，<= 2 MP），永不整图进内存；
 * - 编辑 = 操作日志（[OpLog]）+ 重放（[BitmapOps.applyAll]），不做全量位图快照；
 * - 导出走 [ExportPipeline]（<= 48 MP，临时文件只写 context.cacheDir）；
 * - 长任务可取消（[cancel]），进度回调写进 uiState。
 *
 * 预览位图不主动 recycle：Compose 可能仍在绘制上一帧，主动回收会崩，交给 GC。
 */
class PhotoViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(PhotoUiState())
    val uiState: StateFlow<PhotoUiState> = _uiState.asStateFlow()

    private val log = OpLog()
    private var sourceBitmap: Bitmap? = null
    private var job: Job? = null
    private var generation = 0

    private val currentUri: Uri?
        get() = _uiState.value.queue.getOrNull(_uiState.value.index)

    // ---------- 选图 / 批量 ----------

    fun onPicked(context: Context, uris: List<Uri>) {
        if (uris.isEmpty()) return
        load(context, uris, 0)
    }

    fun select(context: Context, index: Int) {
        val queue = _uiState.value.queue
        if (index !in queue.indices) return
        load(context, queue, index)
    }

    private fun load(context: Context, queue: List<Uri>, index: Int) {
        val app = context.applicationContext
        launchBusy {
            val uri = queue[index]
            val decoded = withContext(Dispatchers.IO) { SafeBitmapDecoder.decodeForPreview(app, uri) }
            val exif = withContext(Dispatchers.IO) { ExifTools.read(app, uri) }
            val gps = withContext(Dispatchers.IO) { ExifTools.hasGps(app, uri) }
            sourceBitmap = decoded.bitmap
            log.clear()
            val note = when {
                decoded.downsampled && MemoryBudget.isLowRamDevice(app) -> "低内存设备：已降采样预览"
                decoded.downsampled -> "大图：预览已降采样，导出仍按原图分辨率"
                else -> null
            }
            _uiState.value = _uiState.value.copy(
                queue = queue,
                index = index,
                sourceSize = decoded.sourceSize,
                resultSize = ImageSize(decoded.bitmap.width, decoded.bitmap.height),
                downsampled = decoded.downsampled,
                result = decoded.bitmap.asImageBitmap(),
                ops = emptyList(),
                canUndo = false,
                canRedo = false,
                exif = exif,
                hasGps = gps,
                exifPolicy = ExifPolicy.Keep,
                exifOverrides = emptyMap(),
                exifRemoved = emptySet(),
                lastExport = null,
                message = note
            )
        }
    }

    // ---------- 编辑（操作日志 + 重放） ----------

    fun applyOp(context: Context, op: PhotoOp) {
        val source = sourceBitmap ?: return
        launchBusy {
            log.apply(op)
            rebuild(source)
        }
    }

    fun undo(context: Context) {
        val source = sourceBitmap ?: return
        if (!log.canUndo) return
        launchBusy {
            log.undo()
            rebuild(source)
        }
    }

    fun redo(context: Context) {
        val source = sourceBitmap ?: return
        if (!log.canRedo) return
        launchBusy {
            log.redo()
            rebuild(source)
        }
    }

    fun resetOps(context: Context) {
        val source = sourceBitmap ?: return
        if (log.ops.isEmpty()) return
        launchBusy {
            log.clear()
            rebuild(source)
        }
    }

    private suspend fun rebuild(source: Bitmap) {
        val ops = log.ops
        val out = if (ops.isEmpty()) source else withContext(Dispatchers.Default) { BitmapOps.applyAll(source, ops) }
        _uiState.value = _uiState.value.copy(
            result = out.asImageBitmap(),
            resultSize = ImageSize(out.width, out.height),
            ops = ops,
            canUndo = log.canUndo,
            canRedo = log.canRedo
        )
    }

    // ---------- 输出参数 ----------

    fun setFormat(format: OutputFormat) {
        _uiState.value = _uiState.value.copy(format = format)
    }

    fun setQuality(quality: Int) {
        _uiState.value = _uiState.value.copy(quality = quality.coerceIn(1, 100))
    }

    fun setTargetKb(kb: Int) {
        _uiState.value = _uiState.value.copy(targetKb = kb.coerceIn(0, 102400))
    }

    fun setExifPolicy(policy: ExifPolicy) {
        _uiState.value = _uiState.value.copy(exifPolicy = policy)
    }

    fun setExifOverride(tag: String, value: String?) {
        val map = _uiState.value.exifOverrides.toMutableMap()
        if (value == null) map.remove(tag) else map[tag] = value
        val removed = _uiState.value.exifRemoved.toMutableSet()
        removed.remove(tag)
        _uiState.value = _uiState.value.copy(exifOverrides = map, exifRemoved = removed)
    }

    fun markExifRemoved(tag: String) {
        val removed = _uiState.value.exifRemoved.toMutableSet()
        removed.add(tag)
        val map = _uiState.value.exifOverrides.toMutableMap()
        map.remove(tag)
        _uiState.value = _uiState.value.copy(exifOverrides = map, exifRemoved = removed)
    }

    fun restoreExif(tag: String) {
        val removed = _uiState.value.exifRemoved.toMutableSet()
        removed.remove(tag)
        _uiState.value = _uiState.value.copy(exifRemoved = removed)
    }

    // ---------- 导出 / 保存 / 分享 ----------

    fun suggestedName(context: Context): String {
        val uri = currentUri ?: return MediaSaver.defaultName("LinkDeck", _uiState.value.format.extension)
        return MediaSaver.defaultName(baseName(context, uri), _uiState.value.format.extension)
    }

    fun exportToGallery(context: Context) {
        val uri = currentUri ?: return
        val app = context.applicationContext
        launchBusy {
            val request = buildRequest(app, uri)
            val result = export(app, request)
            val name = MediaSaver.defaultName(request.baseName, request.format.extension)
            val saved = withContext(Dispatchers.IO) {
                MediaSaver.saveToGallery(app, result.file, name, request.format.mimeType)
            }
            _uiState.value = _uiState.value.copy(
                lastExport = result,
                message = if (saved != null) {
                    "已保存到相册：" + name + "（" + sizeText(result.bytes) + "）"
                } else {
                    "导出完成，但写入相册失败"
                }
            )
        }
    }

    fun exportToUri(context: Context, target: Uri) {
        val uri = currentUri ?: return
        val app = context.applicationContext
        launchBusy {
            val request = buildRequest(app, uri)
            val result = export(app, request)
            val ok = withContext(Dispatchers.IO) { MediaSaver.writeToUri(app, target, result.file) }
            _uiState.value = _uiState.value.copy(
                lastExport = result,
                message = if (ok) "已另存（" + sizeText(result.bytes) + "）" else "写入所选位置失败"
            )
        }
    }

    fun share(context: Context, onIntent: (Intent) -> Unit) {
        val uri = currentUri ?: return
        val app = context.applicationContext
        launchBusy {
            val request = buildRequest(app, uri)
            val result = export(app, request)
            _uiState.value = _uiState.value.copy(lastExport = result)
            val intent = MediaSaver.shareIntent(app, result.file, request.format.mimeType)
            if (intent == null) {
                _uiState.value = _uiState.value.copy(message = "无法生成分享链接")
            } else {
                onIntent(intent)
            }
        }
    }

    private suspend fun export(context: Context, request: ExportRequest): ExportResult =
        withContext(Dispatchers.IO) {
            ExportPipeline.export(context, request) { value, label -> progress(value, label) }
        }

    private fun buildRequest(context: Context, uri: Uri): ExportRequest {
        val state = _uiState.value
        val overrides = HashMap<String, String?>(state.exifOverrides)
        state.exifRemoved.forEach { overrides[it] = null }
        return ExportRequest(
            sourceUri = uri,
            ops = log.ops,
            format = state.format,
            quality = state.quality,
            targetBytes = if (state.targetKb > 0) state.targetKb.toLong() * 1024L else null,
            exifPolicy = state.exifPolicy,
            exifOverrides = overrides,
            baseName = baseName(context, uri)
        )
    }

    // ---------- 杂项 ----------

    fun cancel() {
        job?.cancel()
    }

    fun clearMessage() {
        _uiState.value = _uiState.value.copy(message = null)
    }

    private fun progress(value: Float, label: String) {
        _uiState.value = _uiState.value.copy(progress = value, progressLabel = label)
    }

    private fun launchBusy(block: suspend () -> Unit) {
        job?.cancel()
        val token = ++generation
        job = viewModelScope.launch {
            _uiState.value = _uiState.value.copy(busy = true, progress = 0f, progressLabel = "")
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _uiState.value = _uiState.value.copy(
                    message = "失败：" + (e.message ?: e.javaClass.simpleName)
                )
            } finally {
                if (generation == token) {
                    _uiState.value = _uiState.value.copy(busy = false)
                }
            }
        }
    }

    private fun baseName(context: Context, uri: Uri): String {
        val raw = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
        val stem = raw?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: "LinkDeck"
        val cleaned = stem.filter { it.isLetterOrDigit() || it == '_' || it == '-' }.take(40)
        return cleaned.ifBlank { "LinkDeck" }
    }

    private fun sizeText(bytes: Long): String =
        if (bytes >= 1024L * 1024L) {
            String.format(Locale.US, "%.2f MB", bytes / 1024.0 / 1024.0)
        } else {
            (bytes / 1024L).toString() + " KB"
        }
}
