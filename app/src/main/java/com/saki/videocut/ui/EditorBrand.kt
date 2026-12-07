package com.saki.videocut.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.saki.videocut.R

/**
 * 自有品牌标识：自绘猫耳徽标 + 本应用名称。
 *
 * 剪辑界面参考了主流剪辑应用的通用交互习惯，但图标、配色、字体与名称全部使用本应用自有资源，
 * 不包含任何第三方应用的名称、图形或素材。
 */

/** 自绘猫耳徽标。 */
@Composable
private fun BrandMark(markSize: Dp, background: Color, foreground: Color) {
    Canvas(modifier = Modifier.size(markSize)) {
        val w = this.size.width
        val h = this.size.height
        val radius = w * 0.28f
        drawRoundRect(color = background, cornerRadius = CornerRadius(radius, radius))
        val leftEar = Path().apply {
            moveTo(w * 0.16f, h * 0.46f)
            lineTo(w * 0.24f, h * 0.14f)
            lineTo(w * 0.46f, h * 0.36f)
            close()
        }
        val rightEar = Path().apply {
            moveTo(w * 0.84f, h * 0.46f)
            lineTo(w * 0.76f, h * 0.14f)
            lineTo(w * 0.54f, h * 0.36f)
            close()
        }
        drawPath(leftEar, foreground)
        drawPath(rightEar, foreground)
        drawCircle(color = foreground, radius = w * 0.27f, center = Offset(w * 0.5f, h * 0.60f))
        drawCircle(color = background, radius = w * 0.045f, center = Offset(w * 0.41f, h * 0.57f))
        drawCircle(color = background, radius = w * 0.045f, center = Offset(w * 0.59f, h * 0.57f))
    }
}

/** 顶栏品牌胶囊。 */
@Composable
fun EditorBrandBadge(modifier: Modifier = Modifier) {
    val accent = LocalHintColor.current
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(accent.copy(alpha = 0.16f))
            .padding(horizontal = 6.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        BrandMark(14.dp, accent, onAccentColor(accent))
        Text(
            text = stringResource(R.string.editor_brand_badge),
            style = MaterialTheme.typography.labelSmall,
            color = accent,
            maxLines = 1
        )
    }
}

/** 预览区角标。 */
@Composable
fun EditorBrandWatermark(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color.Black.copy(alpha = 0.35f))
            .padding(horizontal = 6.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        BrandMark(12.dp, Color.White, Color.Black.copy(alpha = 0.55f))
        Text(
            text = stringResource(R.string.editor_brand_watermark),
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.85f),
            maxLines = 1
        )
    }
}
