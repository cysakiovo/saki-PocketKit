// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 cysakiovo
package com.saki.videocut.photo

import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import com.saki.videocut.mode.AppMode
import com.saki.videocut.mode.ModeEnv
import com.saki.videocut.photo.batch.BatchScreen
import com.saki.videocut.photo.gallery.GalleryScreen
import com.saki.videocut.photo.gallery.GalleryState
import com.saki.videocut.photo.gallery.GalleryStateSaver
import com.saki.videocut.photoeditor.PhotoViewModel
import com.saki.videocut.photoeditor.ui.PhotoEditor

/**
 * 图片模式宿主（H2a / task-6）。
 *
 * 三个 tab：图库 / 修图 / 批量。
 * - 图库：系统 Photo Picker 选图，缩略图走 SafeBitmapDecoder；
 * - 修图：直接复用 photoeditor 的 [PhotoEditor]，不改其布局与逻辑，
 *   外面套一层 Surface(color = surface) 兜住背景，避免透出宿主深色底；
 * - 批量：H3 还没做，先占位。
 *
 * 每个 tab 的状态用 rememberSaveableStateHolder 隔离，切 tab 不丢滚动位置。
 */
@Composable
fun PhotoModeHost(env: ModeEnv) {
    val tab = PhotoTab.of(env.tab.id)
    val holder = rememberSaveableStateHolder()

    // 图库 -> 修图 的图传手：一批 Uri 用换行拼成字符串，rememberSaveable 可安全保存。
    // 用字符串而不是 List<Uri>，是因为 Uri 不是 Bundle 原生类型，List 在进程重建时会丢。
    var pendingUris by rememberSaveable { mutableStateOf("") }
    val pendingList: List<Uri> = remember(pendingUris) {
        if (pendingUris.isBlank()) emptyList()
        else pendingUris.split('\n').filter { it.isNotBlank() }.map { Uri.parse(it) }
    }
    val galleryState = rememberSaveable(saver = GalleryStateSaver) { GalleryState() }

    // 图片模式是 Bitmap 大户：整个宿主离开组合（切走模式）时释放缩略图缓存。
    // 放在宿主层而不是图库页：切到修图 tab 再切回来不该重新解码全部缩略图。
    DisposableEffect(Unit) {
        onDispose { galleryState.trim() }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        holder.SaveableStateProvider(tab.id) {
            when (tab) {
                PhotoTab.GALLERY -> GalleryScreen(
                    state = galleryState,
                    onPick = { uris ->
                        if (uris.isNotEmpty()) {
                            pendingUris = uris.joinToString("\n") { it.toString() }
                            env.vm.setModeTab(AppMode.PHOTO.id, PhotoTab.EDIT.id)
                        }
                    },
                    modifier = Modifier.padding(env.innerPadding),
                    emptyIconRes = env.spec.iconOutline
                )

                PhotoTab.EDIT -> PhotoEditTab(
                    env = env,
                    incoming = pendingList,
                    onHandled = { pendingUris = "" }
                )

                PhotoTab.BATCH -> BatchScreen(
                    innerPadding = env.innerPadding
                )
            }
        }
    }
}

/**
 * 修图 tab：把图库选中的图交给 photoeditor 自己的 ViewModel，再画它现成的编辑器。
 *
 * [PhotoEditor] 内部用 viewModel() 拿 PhotoViewModel，这里用同样的方式取到同一实例
 * （同一个 ViewModelStoreOwner + 默认 key），所以不用改它的签名也能把初始图塞进去。
 */
@Composable
private fun PhotoEditTab(
    env: ModeEnv,
    incoming: List<Uri>,
    onHandled: () -> Unit
) {
    val context = LocalContext.current
    val editorViewModel: PhotoViewModel = viewModel()

    // key 用「条数 + 首个 Uri」：同一批只喂一次，重复组合不会把用户的编辑清掉
    val incomingKey = incoming.size.toString() + "@" + (incoming.firstOrNull()?.toString() ?: "")
    LaunchedEffect(incomingKey) {
        if (incoming.isEmpty()) return@LaunchedEffect
        editorViewModel.onPicked(context, incoming)
        onHandled()
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surface
    ) {
        PhotoEditor(
            bottomInnerPadding = env.innerPadding.calculateBottomPadding(),
            modifier = Modifier.fillMaxSize()
        )
    }
}

/**
 * tab id 归一化：S0 契约里 id 是 "gallery"/"edit"/"batch"，
 * 这里同时容忍 "tab_photo_gallery" 这类带前缀写法，避免契约微调就整页白屏。
 */
internal enum class PhotoTab(val id: String) {
    GALLERY("gallery"),
    EDIT("edit"),
    BATCH("batch");

    companion object {
        fun of(rawId: String?): PhotoTab {
            val normalized = rawId.orEmpty()
                .removePrefix("tab_photo_")
                .substringAfterLast('_')
                .lowercase()
            return PhotoTab.entries.firstOrNull { it.id == normalized } ?: GALLERY
        }
    }
}
