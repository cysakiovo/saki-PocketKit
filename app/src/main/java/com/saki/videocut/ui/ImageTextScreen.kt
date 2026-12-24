package com.saki.videocut.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.saki.videocut.R
import com.saki.videocut.imagetext.ImageTextSaver
import com.saki.videocut.live.LiveImageLoader
import com.saki.videocut.model.ImageTextImage
import com.saki.videocut.model.ImageTextPost
import com.saki.videocut.model.Platform
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 独立图文页（全屏 Dialog）。
 *
 * 展示作者 / 标题 / 正文 / 全部图片；可复制文案、逐张或全部保存到系统相册。
 * 图片显示复用 LiveImageLoader（https → 无 Referer → http 兜底，只带 Referer/UA）；
 * 保存由 ImageTextSaver 下载并校验魔数后写入 Pictures/saki-PocketKit。旧系统首次保存会申请存储权限。
 */
@Composable
fun ImageTextScreen(post: ImageTextPost, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var done by remember { mutableIntStateOf(0) }
    var total by remember { mutableIntStateOf(0) }
    var pendingSave by remember { mutableStateOf<Pair<Boolean, Int>?>(null) }
    val copiedHint = stringResource(R.string.image_text_copied)
    val permissionDenied = stringResource(R.string.image_text_permission_denied)
    val platformLabel = if (post.platform == Platform.GENERIC) {
        stringResource(R.string.image_text_platform_web)
    } else {
        post.platform.displayName()
    }

    val performSave: suspend (Boolean, Int) -> Unit = { all, index ->
        if (!saving) {
            val indices = if (all) post.images.indices.toList() else listOf(index)
            if (indices.isNotEmpty()) {
                saving = true
                done = 0
                total = indices.size
                var saved = 0
                for (i in indices) {
                    if (ImageTextSaver.saveOne(context.applicationContext, post, i)) saved++
                    done++
                }
                saving = false
                val failed = indices.size - saved
                val text = if (failed == 0) {
                    context.getString(R.string.image_text_saved, saved)
                } else {
                    context.getString(R.string.image_text_saved_partial, saved, failed)
                }
                Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val request = pendingSave
        pendingSave = null
        if (granted) {
            request?.let { (all, index) -> scope.launch { performSave(all, index) } }
        } else {
            Toast.makeText(context, permissionDenied, Toast.LENGTH_SHORT).show()
        }
    }

    val requestSave: (Boolean, Int) -> Unit = { all, index ->
        if (saving) {
            // 正在保存，忽略重复点击
        } else if (
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            pendingSave = all to index
            permissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            scope.launch { performSave(all, index) }
        }
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 4.dp, end = 8.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onClose) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.image_text_close)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.image_text_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(
                                R.string.image_text_header_meta,
                                platformLabel,
                                post.images.size
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    TextButton(
                        onClick = {
                            copyImageText(context, post)
                            Toast.makeText(context, copiedHint, Toast.LENGTH_SHORT).show()
                        }
                    ) {
                        Text(stringResource(R.string.image_text_copy))
                    }
                }

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 4.dp,
                        bottom = 16.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item(key = "header") {
                        Column {
                            Text(
                                text = post.title.ifBlank { stringResource(R.string.image_text_title) },
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            val author = post.author.ifBlank {
                                stringResource(R.string.image_text_unknown_author)
                            }
                            val date = if (post.publishedAt > 0L) {
                                remember(post.publishedAt) {
                                    SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
                                        .format(Date(post.publishedAt * 1000L))
                                }
                            } else {
                                ""
                            }
                            Text(
                                text = if (date.isEmpty()) author else "$author · $date",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (post.content.isNotBlank()) {
                        item(key = "content") {
                            SelectionContainer {
                                Text(
                                    text = post.content,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                    itemsIndexed(
                        items = post.images,
                        key = { index, image -> "$index:${image.url}" }
                    ) { index, image ->
                        PostImageCard(
                            post = post,
                            image = image,
                            index = index,
                            saving = saving,
                            onSave = { requestSave(false, index) }
                        )
                    }
                }

                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 3.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                        if (saving) {
                            Text(
                                text = stringResource(R.string.image_text_saving, done, total),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                        }
                        Button(
                            onClick = { requestSave(true, 0) },
                            enabled = !saving,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (saving) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(modifier = Modifier.size(8.dp))
                            }
                            Text(
                                text = if (saving) {
                                    stringResource(R.string.image_text_saving, done, total)
                                } else {
                                    stringResource(R.string.image_text_save_all, post.images.size)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PostImageCard(
    post: ImageTextPost,
    image: ImageTextImage,
    index: Int,
    saving: Boolean,
    onSave: () -> Unit
) {
    val referer = remember(post.headers) {
        post.headers.entries.firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value
    }
    var bitmap by remember(image.url, referer) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(image.url, referer) { mutableStateOf(false) }
    LaunchedEffect(image.url, referer) {
        bitmap = null
        failed = false
        val loaded = runCatching {
            LiveImageLoader.load(image.url, targetPx = 1080, lowMemory = false, referer = referer)
        }.getOrNull()
        if (loaded == null) {
            failed = true
        } else {
            bitmap = loaded.asImageBitmap()
        }
    }
    val ratio = when {
        image.width > 0 && image.height > 0 -> image.width.toFloat() / image.height
        bitmap != null -> (bitmap?.width ?: 1).toFloat() / (bitmap?.height ?: 1).coerceAtLeast(1)
        else -> 3f / 4f
    }.coerceIn(0.45f, 2.4f)

    Column(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(ratio)
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)),
            contentAlignment = Alignment.Center
        ) {
            when {
                bitmap != null -> Image(
                    bitmap = bitmap!!,
                    contentDescription = stringResource(R.string.image_text_image_desc, index + 1),
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit
                )
                failed -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = Icons.Outlined.Image,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier.size(36.dp)
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.image_text_image_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                else -> CircularProgressIndicator(strokeWidth = 2.dp)
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 36.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.image_text_image_index, index + 1, post.images.size),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                onClick = onSave,
                enabled = !saving,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                modifier = Modifier.height(34.dp)
            ) {
                Text(
                    text = stringResource(R.string.image_text_save_one),
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }
    }
}

private fun copyImageText(context: Context, post: ImageTextPost) {
    val body = buildString {
        if (post.title.isNotBlank()) {
            append(post.title)
            append("\n\n")
        }
        append(post.content)
        if (post.sourceUrl.isNotBlank()) {
            append("\n\n")
            append(post.sourceUrl)
        }
    }.trim()
    if (body.isEmpty()) return
    runCatching {
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        manager.setPrimaryClip(ClipData.newPlainText("image-text", body))
    }
}
