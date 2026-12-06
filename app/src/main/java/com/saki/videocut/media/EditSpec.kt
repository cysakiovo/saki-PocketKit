package com.saki.videocut.media

/**
 * 剪辑参数。全部字段保持默认值时，导出可以走不重编码的转封装快速路径。
 */
data class EditSpec(
    val startMs: Long = -1L,        // 剪辑起点，-1 表示从头
    val endMs: Long = -1L,          // 剪辑终点，-1 表示到结尾
    val cropAspect: Float = 0f,     // 目标宽高比，0 表示保持原样（如 16f/9f、9f/16f、1f、4f/3f）
    val rotateDegrees: Int = 0,     // 0 / 90 / 180 / 270
    val flipHorizontal: Boolean = false,
    val targetHeight: Int = 0,      // 输出高度，0 表示保持原始分辨率
    val brightness: Float = 0f,     // -1..1
    val contrast: Float = 1f,       // 0..2
    val saturation: Float = 1f,     // 0..2
    val speed: Float = 1f,          // 0.25..4
    val volume: Float = 1f,         // 0..2
    val mute: Boolean = false,
    val watermarkText: String = ""  // 空串表示不加水印
) {
    /** 所有效果都不需要时为 true：导出直接转封装，不重编码。 */
    val isPassthrough: Boolean
        get() = startMs < 0L &&
            endMs < 0L &&
            cropAspect <= 0f &&
            ((rotateDegrees % 360) + 360) % 360 == 0 &&
            !flipHorizontal &&
            targetHeight <= 0 &&
            brightness == 0f &&
            contrast == 1f &&
            saturation == 1f &&
            speed == 1f &&
            volume == 1f &&
            !mute &&
            watermarkText.isEmpty()
}
