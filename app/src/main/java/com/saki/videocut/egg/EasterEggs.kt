package com.saki.videocut.egg

import android.content.Context

/**
 * S3：彩蛋取词的 Android 适配层，本文件是唯一需要 Context 的地方。
 *
 * 组装阶段按 [EggScene] 调用；v1.8.0 只提供 API，不在任何界面里接线。
 */
fun eggText(context: Context, scene: EggScene): String = context.getString(EggLines.textRes(scene))

/** 两行文案：第一行梗，第二行真实原因。错误类场景必须走这里。 */
fun withReason(egg: String, reason: String): String = EggLines.withReason(egg, reason)
