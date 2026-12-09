package com.saki.videocut.mode

/**
 * S0 契约：应用级模式。四个模式各自有独立标题、底栏与内容宿主。
 * id 用于 rememberSaveable / 设置持久化，改名等于破坏已存状态，不要再动。
 */
enum class AppMode(val id: String) {
    VIDEO("video"),
    FILE("file"),
    LIVE("live"),
    PHOTO("photo");

    companion object {
        /** 容错解析：未知或空值一律回落到视频模式，避免升级后首帧崩溃。 */
        fun fromId(id: String?): AppMode = entries.firstOrNull { it.id == id } ?: VIDEO
    }
}
