package com.saki.videocut.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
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
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Shield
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.saki.videocut.AppViewModel
import com.saki.videocut.UiState

private data class ToolItem(
    val name: String,
    val tagline: String,
    val desc: String,
    val chips: List<String>,
    val url: String,
    val coverUrl: String?,
    val icon: ImageVector,
    val accent: Color,
    val accentEnd: Color
)

private val RECOMMENDED_TOOLS = listOf(
    ToolItem(
        name = "GINKA API",
        tagline = "开发者同款 AI 中转站 · 极低倍率",
        desc = "开发者自己在用的 AI 中转站，倍率极低、支持超多模型：聚合 7 家厂商 27 个模型，GPT 特惠分组低至 0.08 倍率，MiniMax 分组为官方价 2 折。兼容 OpenAI / Anthropic / Gemini 端点，累计充值满 30 元后还能每天参与瓜分 50 亿 token。",
        chips = listOf("极低倍率", "27 个模型 / 7 家厂商", "充 30 元后每日瓜分 50 亿 token", "兼容 OpenAI / Claude / Gemini"),
        url = "https://api.ginka.asia/sign-up?aff=pyus",
        coverUrl = "https://doc.ginka.cloud/images/ginka-logo.png",
        icon = Icons.Outlined.Cloud,
        accent = Color(0xFF4F7BFF),
        accentEnd = Color(0xFF9B5CFF)
    ),
    ToolItem(
        name = "瑶瑶领先",
        tagline = "入门级梯子 · 9.9 元 / 380G 每月",
        desc = "入门首选，低至 9.9 元即可用 380G 流量每月。IP 纯净度欠佳，适合用来访问外网视频软件（YouTube、Instagram 等）；电脑、安卓、苹果、鸿蒙全平台支持。分时段倍率计费，凌晨低至 0.1 倍率，Clash / V2ray / Shadowrocket 一键导入。",
        chips = listOf("9.9 元 380G/月", "电脑 / 安卓 / 苹果 / 鸿蒙", "适合看外网视频", "分时段倍率 · 凌晨 0.1x"),
        url = "https://lpmc20.yyssr.net/auth/register?code=41b889d221",
        coverUrl = "https://lpmc20.yyssr.net/images/yyssr_96x96.png",
        icon = Icons.Outlined.Public,
        accent = Color(0xFF12B886),
        accentEnd = Color(0xFF4FD1C5)
    ),
    ToolItem(
        name = "柚子兔网络",
        tagline = "进阶级梯子 · 16 元 / 100G 每月",
        desc = "IP 纯净度极高，包含家宽节点，低至 16 元 100G/月。流量比上面那家少，但日常也够用；不管任何账号（包括 Claude）都能稳定防封。全 IEPL 专线网络，官方 Windows 客户端 PopCat，另含订阅转换、Emby、Netflix 共享。",
        chips = listOf("16 元 100G/月", "IP 纯净 · 含家宽节点", "全 IEPL 专线", "任何账号稳定防封"),
        url = "https://yzt.moe/register?code=L7kXLRTb",
        coverUrl = "https://yzt.moe/icons/icon-192x192.png",
        icon = Icons.Outlined.Shield,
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
    SectionCard(title = "推荐工具") {
        Text(
            "都是开发者自己在用的，按需取用就好。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "「前往」会用系统浏览器打开注册页，也可以先复制链接。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ToolsFooter() {
    Text(
        "以上均为第三方服务，与本应用无隶属关系；是否使用请自行判断。",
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
                    tool.tagline,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            tool.desc,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
        )
        Spacer(Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            tool.chips.forEach { ToolChip(it, tool.accent) }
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
                Text("前往")
            }
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = { copyToolLink(context, tool.url) }) {
                Icon(
                    Icons.Outlined.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text("复制链接")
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
        val cover = tool.coverUrl
        if (cover != null) {
            RemoteImage(
                url = cover,
                modifier = Modifier.fillMaxSize(),
                placeholder = tool.icon,
                contentScale = ContentScale.Fit,
                maxWidth = 256
            )
        } else {
            Icon(
                tool.icon,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(30.dp)
            )
        }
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
        Toast.makeText(context, "无法打开浏览器", Toast.LENGTH_SHORT).show()
    }
}

private fun copyToolLink(context: Context, url: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    if (cm == null) {
        Toast.makeText(context, "复制失败", Toast.LENGTH_SHORT).show()
        return
    }
    cm.setPrimaryClip(ClipData.newPlainText("推荐链接", url))
    Toast.makeText(context, "链接已复制", Toast.LENGTH_SHORT).show()
}
