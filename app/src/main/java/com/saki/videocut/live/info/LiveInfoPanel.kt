package com.saki.videocut.live.info

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.saki.videocut.R
import com.saki.videocut.live.LiveRoom
import com.saki.videocut.live.LiveStore
import com.saki.videocut.live.LiveStream
import com.saki.videocut.live.RemoteImage
import java.text.NumberFormat
import kotlinx.coroutines.CancellationException

/**
 * 直播播放页下半部信息区。
 *
 * 2026-12-09 改版（用户反馈「画面被遮挡、找不到横屏、内容被截断」）：
 * 1. 不再纵向滚动：信息区固定 5 行，整页一屏显示完；
 * 2. 线路/清晰度 chip 从播放器画面上挪到这里（原来那排 chip 盖住了直播画面）；
 * 3. 数据行四格均分，不横向滚动，窄屏也不会把「分享链接」挤出屏幕；
 * 4. 刷新从动作行挪到主播行右侧，动作行只留 收藏 / 历史 / 分享 三等分。
 *
 * 约束：
 * - 取不到的字段统一显示 "--"（R.string.live_info_value_missing），不编造数字；
 * - 拉取失败只降级显示，不抛异常、不阻断播放。
 */
@Composable
fun LiveInfoPanel(
    room: LiveRoom,
    streams: List<LiveStream>,
    selectedIndex: Int,
    modifier: Modifier = Modifier,
    onSelectStream: (Int) -> Unit = {},
    onRefreshRequested: () -> Unit = {}
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    val quality = streams.getOrNull(selectedIndex)?.quality.orEmpty()
    var info by remember(room.sourceUrl, quality) { mutableStateOf(LiveRoomInfo.fromRoom(room, quality)) }
    var loading by remember(room.sourceUrl, quality) { mutableStateOf(false) }
    var refreshToken by remember(room.sourceUrl) { mutableIntStateOf(0) }
    var favorited by remember(room.sourceUrl) {
        mutableStateOf(runCatching { LiveStore.isFavorite(room.sourceUrl) }.getOrDefault(false))
    }

    fun toast(resId: Int) {
        Toast.makeText(context, context.getString(resId), Toast.LENGTH_SHORT).show()
    }

    LaunchedEffect(room.sourceUrl, quality, refreshToken) {
        loading = true
        try {
            info = LiveRoomInfoLoader.load(room, quality)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 拉取失败：保留本地已知信息，缺失字段由 UI 显示 "--"
        } finally {
            loading = false
        }
    }

    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (loading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            // 1. 标题：单行、超长省略（两行会把信息区撑高，一屏放不下）
            Text(
                text = valueOrMissing(info.title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            // 2. 主播行：28dp 圆形头像 + 主播名 + 平台标识 + 刷新
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                RemoteImage(
                    url = info.avatarUrl,
                    contentDescription = valueOrMissing(info.anchor),
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape),
                    targetPx = 96,
                    referer = platformReferer(info.platform)
                )
                Text(
                    text = valueOrMissing(info.anchor),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                PlatformTag(platform = info.platform)
                IconButton(onClick = { refreshToken += 1; onRefreshRequested() }, modifier = Modifier.size(30.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = stringResource(R.string.live_info_action_refresh),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // 3. 数据行：四格均分，单行显示完，不横向滚动
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MetaText(
                    text = stringResource(R.string.live_info_online_value, formatCount(info.online)),
                    modifier = Modifier.weight(1f)
                )
                MetaText(
                    text = stringResource(R.string.live_info_area_value, valueOrMissing(info.area)),
                    modifier = Modifier.weight(1f)
                )
                MetaText(
                    text = stringResource(R.string.live_info_quality_value, valueOrMissing(info.quality)),
                    modifier = Modifier.weight(1f)
                )
                MetaText(
                    text = stringResource(R.string.live_info_status_value, statusText(info.isLiving)),
                    modifier = Modifier.weight(1f)
                )
            }

            // 4. 线路 / 清晰度：单行 chip，选中高亮（原先盖在播放器画面上）
            if (streams.size > 1) {
                val autoLabel = stringResource(R.string.live_quality_auto)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    streams.forEachIndexed { i, stream ->
                        QualityPill(
                            text = if (stream.quality.isBlank()) autoLabel else stream.quality,
                            selected = i == selectedIndex,
                            onClick = { onSelectStream(i) }
                        )
                    }
                }
            }

            // 5. 动作行：三等分，保证一屏放得下（原来横向滚动导致「分享链接」被截断）
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ActionItem(
                    icon = if (favorited) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    label = stringResource(
                        if (favorited) R.string.live_action_unfavorite else R.string.live_action_favorite
                    ),
                    onClick = {
                        val now = runCatching {
                            if (favorited) {
                                LiveStore.removeFavorite(room.sourceUrl)
                                false
                            } else {
                                LiveStore.toggleFavorite(LiveStore.entryOf(room, quality, info.avatarUrl))
                            }
                        }.getOrDefault(favorited)
                        favorited = now
                        toast(if (now) R.string.live_toast_favorited else R.string.live_toast_unfavorited)
                    },
                    modifier = Modifier.weight(1f)
                )
                ActionItem(
                    icon = Icons.Rounded.History,
                    label = stringResource(R.string.live_info_action_history),
                    onClick = {
                        runCatching { LiveStore.recordHistory(LiveStore.entryOf(room, quality, info.avatarUrl)) }
                        toast(R.string.live_info_toast_history_added)
                    },
                    modifier = Modifier.weight(1f)
                )
                ActionItem(
                    icon = Icons.Rounded.Share,
                    label = stringResource(R.string.live_info_action_share),
                    onClick = {
                        val link = room.sourceUrl.takeUnless { it.isBlank() }
                        if (link == null) {
                            toast(R.string.live_info_toast_link_missing)
                        } else {
                            clipboard.setText(AnnotatedString(link))
                            toast(R.string.live_info_toast_link_copied)
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

/** 线路 / 清晰度胶囊：单行、可点，选中态用主色。 */
@Composable
private fun QualityPill(text: String, selected: Boolean, onClick: () -> Unit) {
    val background = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val foreground = if (selected) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = foreground,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(background)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 5.dp)
    )
}

/** 动作行单项：图标 + 文字，等分宽度，文字超长省略。 */
@Composable
private fun ActionItem(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    TextButton(onClick = onClick, modifier = modifier) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(3.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** 平台文字标识（只用文字，不用图标，避免各平台 logo 资源问题）。 */
@Composable
private fun PlatformTag(platform: String) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.secondaryContainer
    ) {
        Text(
            text = stringResource(platformLabelRes(platform)),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            maxLines = 1
        )
    }
}

/** 数据行单项文字：单行、超出省略，四格均分时不会互相挤爆。 */
@Composable
private fun MetaText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
    )
}

/** 取不到就 "--"，绝不留空白。 */
@Composable
private fun valueOrMissing(value: String?): String =
    value?.takeUnless { it.isBlank() } ?: stringResource(R.string.live_info_value_missing)

@Composable
private fun statusText(isLiving: Boolean?): String = when (isLiving) {
    true -> stringResource(R.string.live_status_living)
    false -> stringResource(R.string.live_status_offline)
    null -> stringResource(R.string.live_info_value_missing)
}

/**
 * 观看人数：null（或负数，接口异常值）显示 "--"；
 * 有值时用当前语言的分组格式，例如中文 "12,345"，不编造量级单位。
 */
@Composable
private fun formatCount(value: Long?): String {
    val count = value?.takeIf { it >= 0 } ?: return stringResource(R.string.live_info_value_missing)
    return NumberFormat.getIntegerInstance().format(count)
}
