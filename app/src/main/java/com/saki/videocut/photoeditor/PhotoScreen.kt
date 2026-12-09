// Modified by saki-LinkDeck, 2026-12-08: 新增模块；接入修图编辑器
// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 saki-LinkDeck contributors
package com.saki.videocut.photoeditor

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import com.saki.videocut.photoeditor.ui.PhotoEditor

@Composable
fun PhotoScreen(bottomInnerPadding: Dp) {
    PhotoEditor(bottomInnerPadding = bottomInnerPadding)
}
