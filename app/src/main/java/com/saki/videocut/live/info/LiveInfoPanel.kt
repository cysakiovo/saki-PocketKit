package com.saki.videocut.live.info

import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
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
 * 直播播放页下半部信息区（用户需求 1）。
 *
 * 四行结构（对齐视频在线预览页的信息区）：
 * 1. 标题：最多两行，超出省略；
 * 2. 主播行：32dp 圆形头像 + 主播名 + 平台文字标识；
 * 3. 数据行：观看人数 + 分区 + 当前清晰度 + 开播状态（横向可滚动，窄屏不换行挤压）；
 * 4. 动作行：收藏 / 加入历史 / 复制分享链接 / 刷新。
 *
 * 约束：
 * - 取不到的字段统一显示 "--"（R.string.live_info_value_missing），不编造数字；
 * - 面板本身在 [verticalScroll] 里，播放器高度由外面的固定比例容器决定，两者互不挤压；
 * - 拉取失败只降级显示，不抛异常、不阻断播放。
 */
@Composable
fun LiveInfoPanel(
    room: LiveRoom,
    streams: List<LiveStream>,
    selectedIndex: Int,
    modifier: Modifier = Modifier,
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (loading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            // 1. 标题
            Text(
                text = valueOrMissing(info.title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            // 2. 主播行：圆形头像 + 主播名 + 平台文字标识
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                RemoteImage(
                    url = info.avatarUrl,
                    contentDescription = valueOrMissing(info.anchor),
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape),
                    targetPx = 96,
                    referer = platformReferer(info.platform)
                )
                Text(
                    text = valueOrMissing(info.anchor),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                PlatformTag(platform = info.platform)
            }

            // 3. 数据行：观看人数 / 分区 / 清晰度 / 状态；信息多时可横向滚，不换行
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MetaText(
                    stringResource(R.string.live_info_online_value, formatCount(info.online))
                )
                MetaText(
                    stringResource(R.string.live_info_area_value, valueOrMissing(info.area))
                )
                MetaText(
                    stringResource(R.string.live_info_quality_value, valueOrMissing(info.quality))
                )
                MetaText(
                    stringResource(R.string.live_info_status_value, statusText(info.isLiving))
                )
            }

            // 4. 动作行
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = {
                        val now = runCatching {
                            if (favorited) {
                                LiveStore.removeFavorite(room.sourceUrl)
                                false
                            } else {
                                LiveStore.toggleFavorite(LiveStore.entryOf(room, quality))
                            }
                        }.getOrDefault(favorited)
                        favorited = now
                        toast(if (now) R.string.live_toast_favorited else R.string.live_toast_unfavorited)
                    }
                ) {
                    Icon(
                        imageVector = if (favorited) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = stringResource(
                            if (favorited) R.string.live_action_unfavorite else R.string.live_action_favorite
                        )
                    )
                }
                TextButton(
                    onClick = {
                        runCatching { LiveStore.recordHistory(LiveStore.entryOf(room, quality)) }
                        toast(R.string.live_info_toast_history_added)
                    }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.History,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(text = stringResource(R.string.live_info_action_history))
                }
                TextButton(
                    onClick = {
                        val link = room.sourceUrl.takeUnless { it.isBlank() }
                        if (link == null) {
                            toast(R.string.live_info_toast_link_missing)
                        } else {
                            clipboard.setText(AnnotatedString(link))
                            toast(R.string.live_info_toast_link_copied)
                        }
                    }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(text = stringResource(R.string.live_info_action_share))
                }
                TextButton(
                    onClick = {
                        refreshToken += 1
                        onRefreshRequested()
                    }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(text = stringResource(R.string.live_info_action_refresh))
                }
            }
        }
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
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

/** 数据行单项文字。 */
@Composable
private fun MetaText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1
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
 * 有值时用当前语言的分组格式，例如中文 "12,345"、英文 "12,345"，不编造量级单位。
 */
@Composable
private fun formatCount(value: Long?): String {
    val count = value?.takeIf { it >= 0 } ?: return stringResource(R.string.live_info_value_missing)
    return NumberFormat.getIntegerInstance().format(count)
}
