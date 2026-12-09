// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 saki-LinkDeck contributors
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import com.saki.videocut.R
import com.saki.videocut.mode.AppMode
import com.saki.videocut.mode.ModeEnv
import com.saki.videocut.mode.ModePlaceholder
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

    // 图库 -> 修图 的图传手：只存 Uri 字符串，可被 rememberSaveable 安全保存
    var selectedUri by rememberSaveable { mutableStateOf<String?>(null) }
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
                    onPick = { uri ->
                        selectedUri = uri.toString()
                        env.vm.setModeTab(AppMode.PHOTO.id, PhotoTab.EDIT.id)
                    },
                    modifier = Modifier.padding(env.innerPadding),
                    emptyIconRes = env.spec.iconOutline
                )

                PhotoTab.EDIT -> PhotoEditTab(
                    env = env,
                    incomingUri = selectedUri,
                    onUriHandled = { selectedUri = null }
                )

                PhotoTab.BATCH -> {
                    // H3 接入 BatchScreen
                    ModePlaceholder(
                        titleRes = env.spec.title,
                        modifier = Modifier.padding(env.innerPadding),
                        hintRes = R.string.photo_batch_hint
                    )
                }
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
    incomingUri: String?,
    onUriHandled: () -> Unit
) {
    val context = LocalContext.current
    val editorViewModel: PhotoViewModel = viewModel()

    LaunchedEffect(incomingUri) {
        val raw = incomingUri ?: return@LaunchedEffect
        val uri: Uri = Uri.parse(raw)
        editorViewModel.onPicked(context, listOf(uri))
        onUriHandled()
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
