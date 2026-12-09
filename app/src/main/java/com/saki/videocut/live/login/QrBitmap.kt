package com.saki.videocut.live.login

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * 把一段文本编码成二维码位图。
 *
 * 只用 zxing core（com.google.zxing:core:3.5.3）手动生成 BitMatrix，
 * 不引入 zxing-android-embedded，也不申请相机权限——这里只负责「画出来」，
 * 扫码发生在手机相机/哔哩哔哩 App 那侧。
 */
internal object QrBitmap {

    /** 生成的位图边长（像素）。屏幕上是 232dp 左右，这里取大一档，缩放时不糊。 */
    private const val DEFAULT_SIZE_PX = 640

    /** 静区（quiet zone）按模块数算，zxing 自己会加到四周；1 个模块足够截图识别。 */
    private const val QUIET_ZONE_MODULES = 1

    /**
     * @param text 二维码内容（这里是 B 站返回的登录 url，整段带 qrcode_key 的地址）
     * @return 黑白 ARGB_8888 位图；文本过长或编码失败时抛异常，由调用方兜底
     */
    fun encode(text: String, sizePx: Int = DEFAULT_SIZE_PX): Bitmap {
        val hints: Map<EncodeHintType, Any> = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            // M 级容错：截图、缩放、轻微反光都还能扫出来，容量也够放这条 url
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to QUIET_ZONE_MODULES
        )
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val width = matrix.width
        val height = matrix.height
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                pixels[rowOffset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            }
        }
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, width, 0, 0, width, height)
        }
    }
}
