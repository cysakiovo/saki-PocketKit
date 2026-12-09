// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 saki-LinkDeck contributors
package com.saki.videocut.photoeditor.decode

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.InputStream

/** 图片原始像素尺寸（只探测，不分配像素内存）。 */
data class ImageSize(val width: Int, val height: Int) {
    val pixels: Long get() = width.toLong() * height.toLong()
}

/** 尺寸探测：inJustDecodeBounds，绝不把整图解码进内存。 */
object ImageSizeProbe {

    fun probe(context: Context, uri: Uri): ImageSize? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val stream = openStream(context, uri) ?: return null
        stream.use { BitmapFactory.decodeStream(it, null, options) }
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        return ImageSize(options.outWidth, options.outHeight)
    }

    fun openStream(context: Context, uri: Uri): InputStream? =
        runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
}
