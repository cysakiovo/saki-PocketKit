package com.saki.videocut.live.m3u

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.saki.videocut.R
import com.saki.videocut.extract.ExtractHttp
import com.saki.videocut.live.LiveAuth
import com.saki.videocut.live.LiveException
import com.saki.videocut.live.LiveHttp
import com.saki.videocut.live.LiveRegistry
import com.saki.videocut.live.LiveSession
import com.saki.videocut.live.RemoteImage
import com.saki.videocut.live.autoStartIndex
import com.saki.videocut.live.noteRes
import com.saki.videocut.live.reasonRes
import java.net.URI
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * M3U / M3U8 订阅页（直播模式内界面，不是新底栏 tab）：
 * - 网络链接导入 / 系统文件选择器导入；
 * - 解析分组、台标、频道名，支持 UA / Referer 头；
 * - 搜索 + 分组筛选；
 * - 点频道走 LiveRegistry 解析播放，直链频道带上订阅里的 UA / Referer。
 */
@Composable
fun LiveM3uScreen(
    auth: LiveAuth,
    onPlay: (LiveSession, Int) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    remember(context) {
        M3uStore.init(context.applicationContext)
        true
    }
    var playlists by remember { mutableStateOf(M3uStore.playlists()) }
    val allChannels = remember(playlists) { playlists.flatMap { it.channels } }
    var selectedGroup by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var addOpen by remember { mutableStateOf(playlists.isEmpty()) }
    var importing by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var openingKey by remember { mutableStateOf<String?>(null) }

    var url by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var ua by remember { mutableStateOf("") }
    var referer by remember { mutableStateOf("") }

    val groups = remember(allChannels) {
        allChannels.map { it.group }.filter { it.isNotBlank() }.distinct().sorted()
    }
    val hasUngrouped = remember(allChannels) { allChannels.any { it.group.isBlank() } }
    val filtered = remember(allChannels, selectedGroup, query) {
        val q = query.trim()
        allChannels.filter { ch ->
            val groupOk = when (val g = selectedGroup) {
                null -> true
                "" -> ch.group.isBlank()
                else -> ch.group == g
            }
            val queryOk = q.isEmpty() ||
                ch.name.contains(q, ignoreCase = true) ||
                ch.group.contains(q, ignoreCase = true) ||
                ch.url.contains(q, ignoreCase = true)
            groupOk && queryOk
        }
    }

    fun failedMessage(e: Throwable): String {
        val base = context.getString(R.string.live_m3u_import_failed)
        val detail = e.message?.take(120)?.trim()
        return if (detail.isNullOrEmpty()) base else "$base：$detail"
    }

    fun saveParsed(
        source: String,
        sourceName: String,
        text: String,
        uaValue: String?,
        refValue: String?
    ) {
        val channels = M3uParser.parse(text, uaValue, refValue)
        val playlist = M3uPlaylist(
            id = UUID.randomUUID().toString(),
            name = sourceName.ifBlank { hostOf(source).ifBlank { stringResourceNameFallback() } },
            source = source,
            userAgent = uaValue,
            referer = refValue,
            channels = channels,
            createdAt = System.currentTimeMillis()
        )
        M3uStore.save(playlist)
        playlists = M3uStore.playlists()
        selectedGroup = null
        addOpen = false
        url = ""
        name = ""
        errorText = null
    }

    fun importRemote() {
        if (importing) return
        val target = url.trim()
        if (target.isBlank()) {
            errorText = context.getString(R.string.live_m3u_url_hint)
            return
        }
        val uaValue = ua.trim().takeIf { it.isNotEmpty() }
        val refValue = referer.trim().takeIf { it.isNotEmpty() }
        val displayName = name.trim()
        importing = true
        errorText = null
        scope.launch {
            try {
                val headers = ExtractHttp.headers(
                    referer = refValue,
                    ua = uaValue ?: ExtractHttp.BROWSER_UA
                )
                val text = ExtractHttp.getText(target, headers)
                saveParsed(target, displayName, text, uaValue, refValue)
            } catch (e: CancellationException) {
                throw e
            } catch (e: M3uParseException) {
                errorText = context.getString(R.string.live_m3u_parse_empty)
            } catch (e: Exception) {
                errorText = failedMessage(e)
            } finally {
                importing = false
            }
        }
    }

    fun importLocal(uri: Uri) {
        if (importing) return
        val uaValue = ua.trim().takeIf { it.isNotEmpty() }
        val refValue = referer.trim().takeIf { it.isNotEmpty() }
        val displayName = name.trim()
        importing = true
        errorText = null
        scope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        ?: ""
                }
                saveParsed(uri.toString(), displayName, text, uaValue, refValue)
            } catch (e: CancellationException) {
                throw e
            } catch (e: M3uParseException) {
                errorText = context.getString(R.string.live_m3u_parse_empty)
            } catch (e: Exception) {
                errorText = failedMessage(e)
            } finally {
                importing = false
            }
        }
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importLocal(uri)
    }

    fun openChannel(channel: M3uChannel) {
        if (openingKey != null) return
        openingKey = channel.url
        scope.launch {
            try {
                var session = LiveRegistry.load(channel.url, auth)
                if (session.streams.isEmpty()) {
                    Toast.makeText(
                        context,
                        context.getString(session.noteRes ?: R.string.live_error_empty),
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    if (session.room.platform == LiveHttp.PLATFORM_DIRECT) {
                        val extra = buildMap {
                            channel.userAgent?.takeIf { it.isNotBlank() }?.let { put("User-Agent", it) }
                            channel.referer?.takeIf { it.isNotBlank() }?.let { put("Referer", it) }
                        }
                        if (extra.isNotEmpty()) {
                            session = session.copy(
                                streams = session.streams.map { stream ->
                                    stream.copy(headers = stream.headers + extra)
                                }
                            )
                        }
                    }
                    onPlay(session, session.autoStartIndex())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: LiveException) {
                Toast.makeText(context, context.getString(e.reasonRes), Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(context, context.getString(R.string.live_m3u_open_failed), Toast.LENGTH_SHORT).show()
            } finally {
                openingKey = null
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 12.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.live_player_back),
                    tint = MaterialTheme.colorScheme.onSurface
                )
            }
            Text(
                text = stringResource(R.string.live_m3u_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = { addOpen = !addOpen }) {
                Text(
                    text = stringResource(
                        if (addOpen) R.string.live_m3u_close_form else R.string.live_m3u_add
                    )
                )
            }
        }

        if (addOpen) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(stringResource(R.string.live_m3u_url_hint)) }
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text(stringResource(R.string.live_m3u_name_hint)) }
                    )
                    OutlinedTextField(
                        value = ua,
                        onValueChange = { ua = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text(stringResource(R.string.live_m3u_ua_hint)) }
                    )
                }
                OutlinedTextField(
                    value = referer,
                    onValueChange = { referer = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(stringResource(R.string.live_m3u_referer_hint)) }
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(onClick = { importRemote() }, enabled = !importing && url.isNotBlank()) {
                        Text(stringResource(R.string.live_m3u_import_url))
                    }
                    OutlinedButton(
                        onClick = { filePicker.launch(arrayOf("*/*")) },
                        enabled = !importing
                    ) {
                        Text(stringResource(R.string.live_m3u_import_local))
                    }
                    if (importing) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(
                            text = stringResource(R.string.live_m3u_importing),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                errorText?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        if (playlists.isNotEmpty()) {
            Text(
                text = stringResource(
                    R.string.live_m3u_source_count,
                    playlists.size,
                    allChannels.size
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                singleLine = true,
                label = { Text(stringResource(R.string.live_m3u_search_hint)) }
            )
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                item {
                    FilterChip(
                        selected = selectedGroup == null,
                        onClick = { selectedGroup = null },
                        label = { Text(stringResource(R.string.live_m3u_group_all)) }
                    )
                }
                items(groups) { group ->
                    FilterChip(
                        selected = selectedGroup == group,
                        onClick = { selectedGroup = group },
                        label = { Text(group, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                }
                if (hasUngrouped) {
                    item {
                        FilterChip(
                            selected = selectedGroup == "",
                            onClick = { selectedGroup = "" },
                            label = { Text(stringResource(R.string.live_m3u_group_unknown)) }
                        )
                    }
                }
            }
        }

        Box(modifier = Modifier.fillMaxSize()) {
            when {
                playlists.isEmpty() -> Text(
                    text = stringResource(R.string.live_m3u_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 32.dp)
                )

                filtered.isEmpty() -> Text(
                    text = stringResource(R.string.live_m3u_no_match),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Center)
                )

                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = 12.dp,
                        end = 12.dp,
                        top = 6.dp,
                        bottom = 16.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(filtered, key = { it.url + "|" + it.name }) { channel ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(enabled = openingKey == null) { openChannel(channel) }
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RemoteImage(
                                url = channel.logo,
                                contentDescription = null,
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(8.dp)),
                                targetPx = 96,
                                referer = channel.referer
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = channel.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val groupText = channel.group.ifBlank {
                                    stringResource(R.string.live_m3u_group_unknown)
                                }
                                Text(
                                    text = groupText + " · " + hostOf(channel.url),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (openingKey == channel.url) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun hostOf(url: String): String =
    runCatching { URI(url).host?.removePrefix("www.").orEmpty() }.getOrDefault("")

private fun stringResourceNameFallback(): String = "M3U"
