package com.saki.videocut.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.saki.videocut.AppViewModel
import com.saki.videocut.R
import com.saki.videocut.UiState

// 文案一律走 strings_tools.xml（values / values-en / values-ja），在 @Composable 里用
// stringResource 解析；name 是服务商品牌名，不做翻译，保持字面量。
private data class ToolItem(
    val name: String,
    val taglineRes: Int,
    val descRes: Int,
    val chipRes: List<Int>,
    val url: String,
    val coverRes: Int,
    val accent: Color,
    val accentEnd: Color
)

private val RECOMMENDED_TOOLS = listOf(
    ToolItem(
        name = "GINKA API",
        taglineRes = R.string.tools_ginka_tagline,
        descRes = R.string.tools_ginka_desc,
        // 主线路 api.ginka.cloud + 亚太 CDN api.ginka.asia，有海外渠道
        chipRes = listOf(
            R.string.tools_chip_overseas,
            R.string.tools_ginka_chip_models,
            R.string.tools_ginka_chip_rate,
            R.string.tools_ginka_chip_pool
        ),
        url = "https://api.ginka.asia/sign-up?aff=pyus",
        coverRes = R.drawable.tool_cover_ginka,
        accent = Color(0xFF4F7BFF),
        accentEnd = Color(0xFF9B5CFF)
    ),
    ToolItem(
        name = "瑶瑶领先",
        taglineRes = R.string.tools_yyssr_tagline,
        descRes = R.string.tools_yyssr_desc,
        // 只有国内线路，没有海外渠道
        chipRes = listOf(
            R.string.tools_chip_mainland_only,
            R.string.tools_yyssr_chip_price,
            R.string.tools_yyssr_chip_devices,
            R.string.tools_yyssr_chip_usage
        ),
        url = "https://lpmc20.yyssr.net/auth/register?code=41b889d221",
        coverRes = R.drawable.tool_cover_yyssr,
        accent = Color(0xFF12B886),
        accentEnd = Color(0xFF4FD1C5)
    ),
    ToolItem(
        name = "柚子兔网络",
        taglineRes = R.string.tools_yzt_tagline,
        descRes = R.string.tools_yzt_desc,
        // 有海外渠道
        chipRes = listOf(
            R.string.tools_chip_overseas,
            R.string.tools_yzt_chip_price,
            R.string.tools_yzt_chip_nodes,
            R.string.tools_yzt_chip_stable
        ),
        url = "https://yzt.moe/register?code=L7kXLRTb",
        coverRes = R.drawable.tool_cover_yzt,
        accent = Color(0xFFFF8A3D),
        accentEnd = Color(0xFFFFC24B)
    )
)

@Composable
fun ToolsScreen(state: UiState, vm: AppViewModel, pad: PaddingValues) {
    val context = LocalContext.current
    Box(Modifier.fillMaxSize().padding(pad)) {
        LazyColumn(
            state = rememberLazyListState(),
            contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            item { ToolsHeader() }
            items(RECOMMENDED_TOOLS) { tool -> ToolCard(tool, context) }
            item { ToolsFooter() }
        }
    }
}

@Composable
private fun ToolsHeader() {
    SectionCard(title = stringResource(R.string.tools_header_title)) {
        Text(
            stringResource(R.string.tools_header_intro),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
        )
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.tools_header_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ToolsFooter() {
    Text(
        stringResource(R.string.tools_footer_disclaimer),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)
    )
}

@Composable
private fun ToolCard(tool: ToolItem, context: Context) {
    SectionCard(title = "") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ToolCover(tool)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    tool.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    stringResource(tool.taglineRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            stringResource(tool.descRes),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
        )
        Spacer(Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for (chipRes in tool.chipRes) {
                ToolChip(stringResource(chipRes), tool.accent)
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(
                onClick = { openToolLink(context, tool.url) },
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.tools_action_open))
            }
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = { copyToolLink(context, tool.url) }) {
                Icon(
                    Icons.Outlined.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.tools_action_copy))
            }
        }
    }
}

@Composable
private fun ToolCover(tool: ToolItem) {
    Box(
        modifier = Modifier
            .size(64.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Brush.linearGradient(listOf(tool.accent, tool.accentEnd))),
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = painterResource(tool.coverRes),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .padding(2.dp)
                .clip(RoundedCornerShape(16.dp))
        )
    }
}

@Composable
private fun ToolChip(text: String, accent: Color) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(accent))
        Spacer(Modifier.width(6.dp))
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun openToolLink(context: Context, url: String) {
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }.onFailure {
        Toast.makeText(context, context.getString(R.string.tools_toast_open_failed), Toast.LENGTH_SHORT).show()
    }
}

private fun copyToolLink(context: Context, url: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    if (cm == null) {
        Toast.makeText(context, context.getString(R.string.tools_toast_copy_failed), Toast.LENGTH_SHORT).show()
        return
    }
    cm.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.tools_clip_label), url))
    Toast.makeText(context, context.getString(R.string.tools_toast_copied), Toast.LENGTH_SHORT).show()
}
