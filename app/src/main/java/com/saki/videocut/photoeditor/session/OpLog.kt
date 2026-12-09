// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 saki-LinkDeck contributors
package com.saki.videocut.photoeditor.session

/**
 * 操作日志：apply / undo / redo 只维护 op 列表，位图由调用方重放得到。
 *
 * [maxSize] 限制历史长度，超出时丢弃最早的 op（撤销无法越过该点）。
 */
class OpLog(private val maxSize: Int = DEFAULT_MAX_SIZE) {

    private val applied = ArrayDeque<PhotoOp>()
    private val undone = ArrayDeque<PhotoOp>()

    val ops: List<PhotoOp> get() = applied.toList()

    val canUndo: Boolean get() = applied.isNotEmpty()

    val canRedo: Boolean get() = undone.isNotEmpty()

    fun apply(op: PhotoOp) {
        applied.addLast(op)
        undone.clear()
        while (applied.size > maxSize) applied.removeFirst()
    }

    fun undo(): PhotoOp? {
        val op = applied.removeLastOrNull() ?: return null
        undone.addLast(op)
        return op
    }

    fun redo(): PhotoOp? {
        val op = undone.removeLastOrNull() ?: return null
        applied.addLast(op)
        return op
    }

    fun clear() {
        applied.clear()
        undone.clear()
    }

    companion object {
        const val DEFAULT_MAX_SIZE = 32
    }
}
