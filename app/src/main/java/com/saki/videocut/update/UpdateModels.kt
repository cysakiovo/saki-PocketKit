package com.saki.videocut.update

data class UpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val sha256: String,
    val size: Long,
    val changelog: String,
    val force: Boolean
)

class UpdateException(message: String, val code: Int = -1) : Exception(message)
