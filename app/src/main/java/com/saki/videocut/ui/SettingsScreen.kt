package com.saki.videocut.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.saki.videocut.AppViewModel
import com.saki.videocut.BuildConfig
import com.saki.videocut.R
import com.saki.videocut.UiState
import com.saki.videocut.data.SettingsStore
import com.saki.videocut.enhance.EnhanceTuning
import com.saki.videocut.media.LocalVideoInfo
import com.saki.videocut.kernelhost.KernelChannel
import com.saki.videocut.update.UpdateSource
import com.saki.videocut.util.DiagnosticsInput
import com.saki.videocut.util.ErrorCatalog
import com.saki.videocut.util.ErrorKind
import com.saki.videocut.util.ErrorRecord
import com.saki.videocut.util.LocaleManager
import com.saki.videocut.util.androidDiagnosticsCollector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 设置页：语言、更新、补帧 / 增强、通知与隐私、存储、诊断。
 * 从「我的」页进入，整页自带顶栏与返回按钮。
 */
@Composable
fun SettingsScreen(state: UiState, vm: AppViewModel) {
    val a = state.appearance
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val hintColor = MaterialTheme.colorScheme.onSurfaceVariant
    val hintStyle = MaterialTheme.typography.bodySmall
    var collecting by remember { mutableStateOf(false) }
    var confirmClearHistory by remember { mutableStateOf(false) }
    var langPickerOpen by remember { mutableStateOf(false) }
    val diagnosticsCollector = remember(context) { androidDiagnosticsCollector(context) }
    val diagActions = rememberDiagnosticsActions(state)

    LaunchedEffect(Unit) { vm.refreshImageCacheSize() }

    val copyDiagnostics: () -> Unit = {
        if (!collecting) {
            collecting = true
            scope.launch {
                try {
                    val input = DiagnosticsInput(
                        appVersion = BuildConfig.VERSION_NAME + "（" + BuildConfig.VERSION_CODE + "）",
                        generatedAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date()),
                        userThreadChoice = state.enhanceThreads,
                        errors = listOfNotNull(
                            state.error?.let {
                                ErrorRecord(context.getString(R.string.app_diag_parse), it.title, it.reason, it.detail, it.advice)
                            },
                            state.enhanceError?.let {
                                ErrorRecord(context.getString(R.string.app_diag_enhance), it.title, it.reason, it.detail, it.advice)
                            }
                        )
                    )
                    val text = withContext(Dispatchers.IO) { diagnosticsCollector.collect(input) }
                    clipboard.setText(AnnotatedString(text))
                    vm.notify(context.getString(R.string.settings_diagnostics_copied))
                } catch (t: Throwable) {
                    vm.notify(
                        context.getString(
                            R.string.settings_diagnostics_failed,
                            t.message ?: t.javaClass.simpleName
                        )
                    )
                } finally {
                    collecting = false
                }
            }
        }
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = {
                    IconButton(onClick = { vm.goHome() }) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.settings_back)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = barSurfaceColor(a.barAlpha),
                    titleContentColor = LocalOnBar.current,
                    navigationIconContentColor = LocalOnBar.current,
                    actionIconContentColor = LocalOnBar.current
                )
            )
        }
    ) { inner ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner),
            contentPadding = PaddingValues(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                SectionCard(stringResource(R.string.settings_language)) {
                    val currentTag = LocaleManager.normalize(state.language)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { langPickerOpen = true }
                            .padding(horizontal = 4.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = languageName(currentTag),
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = hintColor
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.settings_language_hint),
                        style = hintStyle,
                        color = hintColor
                    )
                    if (langPickerOpen) {
                        AlertDialog(
                            onDismissRequest = { langPickerOpen = false },
                            title = { Text(stringResource(R.string.settings_language_select_title)) },
                            text = {
                                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                                    LocaleManager.SUPPORTED.forEach { tag ->
                                        val selected = currentTag == tag
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(10.dp))
                                                .clickable {
                                                    langPickerOpen = false
                                                    if (!selected) {
                                                        vm.setLanguage(tag)
                                                        findActivity(context)?.recreate()
                                                    }
                                                }
                                                .padding(horizontal = 12.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = languageName(tag),
                                                style = MaterialTheme.typography.bodyLarge,
                                                color = if (selected) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.onSurface
                                                },
                                                modifier = Modifier.weight(1f)
                                            )
                                            if (selected) {
                                                Icon(
                                                    imageVector = Icons.Filled.Check,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                        }
                                    }
                                }
                            },
                            confirmButton = {
                                TextButton(onClick = { langPickerOpen = false }) {
                                    Text(stringResource(R.string.common_cancel))
                                }
                            }
                        )
                    }
                }
            }

            // v1.9.0（ROADMAP 第 25 项）：设置页顺序固定为 语言 → 账号 → 个性化 → 其余。
            // 「账号」是全应用凭证的唯一管理入口，不再靠「我的」页里的 SESSDATA 输入框；
            // 「个性化」原本埋在最后一个「更多」分组里，用户要求前置到第 3 位
            item {
                SectionCard("") {
                    SettingsRow(
                        title = stringResource(R.string.settings_account_title),
                        desc = stringResource(R.string.settings_account_desc),
                        onClick = { vm.openAccount() },
                        hintColor = hintColor,
                        hintStyle = hintStyle
                    )
                }
            }
            item {
                SectionCard("") {
                    SettingsRow(
                        title = stringResource(R.string.personalize_title),
                        desc = stringResource(R.string.profile_personalize_desc),
                        onClick = { vm.openPersonalize() },
                        hintColor = hintColor,
                        hintStyle = hintStyle
                    )
                }
            }
            // H4：开屏开关（关闭后冷启动直接进首页，系统 SplashScreen 仍保留一帧同底色）
            item {
                SectionCard(stringResource(R.string.settings_startup)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_show_splash),
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = stringResource(R.string.settings_show_splash_hint),
                                style = hintStyle,
                                color = hintColor
                            )
                        }
                        var showSplash by remember {
                            mutableStateOf(SettingsStore.readShowSplash(context))
                        }
                        Switch(
                            checked = showSplash,
                            onCheckedChange = {
                                showSplash = it
                                vm.setShowSplash(it)
                            }
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    // v2.0.5：工具切换动画先置灰占位（功能随下个大版本落地，避免用户以为失效）
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_tool_switch_anim),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                            )
                            Text(
                                text = stringResource(R.string.settings_tool_switch_anim_hint),
                                style = hintStyle,
                                color = hintColor.copy(alpha = 0.6f)
                            )
                        }
                        Switch(
                            checked = false,
                            onCheckedChange = null,
                            enabled = false
                        )
                    }
                }
            }

            // v2.0.5：合作推广栏位，整块可收起；只提供「打开链接」「复制链接」，界面上不出现链接正文
            item {
                SectionCard("") {
                    var promoCollapsed by rememberSaveable { mutableStateOf(false) }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.promo_title),
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = stringResource(R.string.promo_hint),
                                style = hintStyle,
                                color = hintColor
                            )
                        }
                        Text(
                            text = stringResource(
                                if (promoCollapsed) R.string.promo_expand else R.string.promo_collapse
                            ),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { promoCollapsed = !promoCollapsed }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                    if (!promoCollapsed) {
                        promos.forEach { entry ->
                            Spacer(Modifier.height(14.dp))
                            PromotionCard(entry = entry, hintColor = hintColor, hintStyle = hintStyle)
                        }
                    }
                }
            }

            item {
                SectionCard(stringResource(R.string.settings_update)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_current_version, BuildConfig.VERSION_NAME),
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = stringResource(R.string.settings_version_code, BuildConfig.VERSION_CODE),
                                style = hintStyle,
                                color = hintColor
                            )
                        }
                        Button(onClick = { vm.checkUpdate(manual = true) }) {
                            Text(
                                if (state.update.checking) {
                                    stringResource(R.string.settings_checking)
                                } else {
                                    stringResource(R.string.settings_check_update)
                                }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_auto_check_update),
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = stringResource(R.string.settings_auto_check_update_hint),
                                style = hintStyle,
                                color = hintColor
                            )
                        }
                        Switch(
                            checked = state.autoCheckUpdate,
                            onCheckedChange = { vm.setAutoCheckUpdate(it) }
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.settings_update_source),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        UpdateSource.entries.forEach { src ->
                            FilterChip(
                                selected = state.update.source == src,
                                onClick = { vm.setUpdateSource(src) },
                                label = { Text(stringResource(sourceLabelRes(src))) }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.settings_update_source_hint),
                        style = hintStyle,
                        color = hintColor
                    )
                    state.update.error?.let { err ->
                        Spacer(modifier = Modifier.height(6.dp))
                        val updateInfo = remember(err) {
                            ErrorCatalog.fromKind(
                                context,
                                ErrorKind.UPDATE,
                                ErrorCatalog.SOURCE_UPDATE,
                                ErrorCatalog.stageLabel(context, R.string.error_stage_update),
                                raw = err
                            )
                        }
                        ErrorBar(info = updateInfo)
                    }
                }
            }

            item {
                SectionCard(stringResource(R.string.settings_kernel_section)) {
                    val k = state.kernel
                    Text(
                        text = if (k.usingUpdated) {
                            stringResource(R.string.settings_kernel_using_updated, k.activeVersion, k.builtinVersion)
                        } else {
                            stringResource(R.string.settings_kernel_using_builtin, k.builtinVersion)
                        },
                        style = MaterialTheme.typography.titleSmall
                    )
                    k.pendingVersion?.let { v ->
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.settings_kernel_pending, v),
                            style = hintStyle,
                            color = hintColor
                        )
                    }
                    k.warning?.let { w ->
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = w,
                            style = hintStyle,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    k.status?.let { s ->
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = s,
                            style = hintStyle,
                            color = hintColor
                        )
                    }
                    k.error?.let { e ->
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = e,
                            style = hintStyle,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = { vm.checkKernelUpdate() },
                            enabled = !k.checking && !k.downloading && !k.retryBusy
                        ) {
                            Text(
                                when {
                                    k.checking -> stringResource(R.string.settings_kernel_checking)
                                    k.downloading -> stringResource(
                                        R.string.settings_kernel_downloading,
                                        (k.progress * 100f).toInt().coerceIn(0, 100)
                                    )
                                    else -> stringResource(R.string.settings_kernel_check)
                                }
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_kernel_auto),
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = stringResource(R.string.settings_kernel_auto_hint),
                                style = hintStyle,
                                color = hintColor
                            )
                        }
                        Switch(
                            checked = k.autoCheck,
                            onCheckedChange = { vm.setKernelAutoCheck(it) }
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.settings_kernel_channel),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        KernelChannel.entries.forEach { ch ->
                            FilterChip(
                                selected = k.channel == ch,
                                onClick = { vm.setKernelChannel(ch) },
                                label = { Text(stringResource(channelLabelRes(ch))) }
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.settings_kernel_channel_hint),
                        style = hintStyle,
                        color = hintColor
                    )
                    if (k.usingUpdated || k.pendingVersion != null) {
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { vm.resetKernel() },
                            enabled = !k.checking && !k.downloading && !k.retryBusy
                        ) {
                            Text(stringResource(R.string.settings_kernel_reset))
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.settings_kernel_hint),
                        style = hintStyle,
                        color = hintColor
                    )
                }
            }

            item {
                SectionCard(stringResource(R.string.settings_enhance)) {
                    Text(
                        text = stringResource(R.string.settings_threads),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = state.enhanceThreads == EnhanceTuning.THREADS_AUTO,
                            onClick = { vm.setEnhanceThreads(EnhanceTuning.THREADS_AUTO) },
                            label = { Text(stringResource(R.string.settings_threads_auto)) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = LocalHintColor.current,
                                selectedLabelColor = onAccentColor(LocalHintColor.current)
                            )
                        )
                        EnhanceTuning.threadOptions(state.enhanceDetectedCores).forEach { n ->
                            FilterChip(
                                selected = state.enhanceThreads == n,
                                onClick = { vm.setEnhanceThreads(n) },
                                label = { Text(n.toString()) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = LocalHintColor.current,
                                    selectedLabelColor = onAccentColor(LocalHintColor.current)
                                )
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.settings_threads_hint),
                        style = hintStyle,
                        color = hintColor
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_fp16),
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = stringResource(R.string.settings_fp16_hint),
                                style = hintStyle,
                                color = hintColor
                            )
                        }
                        Switch(
                            checked = state.enhanceFp16,
                            onCheckedChange = { vm.setEnhanceFp16(it) },
                            enabled = state.enhanceFp16Supported
                        )
                    }
                    if (!state.enhanceFp16Supported) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.settings_fp16_unsupported),
                            style = hintStyle,
                            color = hintColor
                        )
                    }
                    state.enhanceFp16Notice?.let { notice ->
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(text = notice, style = hintStyle, color = hintColor)
                        TextButton(onClick = { vm.dismissEnhanceFp16Notice() }) {
                            Text(stringResource(R.string.settings_got_it))
                        }
                    }
                }
            }

            item {
                SectionCard(stringResource(R.string.task_float_title)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.task_float_desc),
                                style = hintStyle,
                                color = hintColor
                            )
                        }
                        Switch(
                            checked = state.taskFloatEnabled,
                            onCheckedChange = { vm.setTaskFloatEnabled(it) }
                        )
                    }
                    if (state.taskFloatEnabled) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.task_float_snap_title),
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text(
                                    text = stringResource(R.string.task_float_snap_desc),
                                    style = hintStyle,
                                    color = hintColor
                                )
                            }
                            Switch(
                                checked = state.taskFloatSnap,
                                onCheckedChange = { vm.setTaskFloatSnap(it) }
                            )
                        }
                    }
                }
            }

            item {
                SectionCard(stringResource(R.string.settings_notice_privacy)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_notice_enabled),
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = stringResource(R.string.settings_notice_enabled_hint),
                                style = hintStyle,
                                color = hintColor
                            )
                        }
                        Switch(
                            checked = state.noticeEnabled,
                            onCheckedChange = { vm.setNoticeEnabled(it) }
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    SettingsRow(
                        title = stringResource(R.string.settings_view_notice),
                        desc = stringResource(R.string.settings_view_notice_desc),
                        onClick = { vm.showNotice() },
                        hintColor = hintColor,
                        hintStyle = hintStyle
                    )
                    SettingsRow(
                        title = stringResource(R.string.settings_view_security),
                        desc = stringResource(R.string.settings_view_security_desc),
                        onClick = { vm.showSecurity() },
                        hintColor = hintColor,
                        hintStyle = hintStyle
                    )
                }
            }

            item {
                SectionCard(stringResource(R.string.settings_storage)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_cover_cache),
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = stringResource(
                                    R.string.settings_cover_cache_size,
                                    LocalVideoInfo.formatSize(state.imageCacheBytes)
                                ),
                                style = hintStyle,
                                color = hintColor
                            )
                        }
                        Button(onClick = { vm.clearImageCache() }) {
                            Text(stringResource(R.string.settings_clear))
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_history),
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = stringResource(R.string.settings_history_hint),
                                style = hintStyle,
                                color = hintColor
                            )
                        }
                        Button(onClick = { confirmClearHistory = true }) {
                            Text(stringResource(R.string.settings_clear_history))
                        }
                    }
                }
            }

            item {
                SectionCard(stringResource(R.string.settings_diagnostics)) {
                    Text(
                        text = stringResource(R.string.settings_diagnostics_hint),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { copyDiagnostics() },
                            enabled = !collecting
                        ) {
                            Text(
                                if (collecting) {
                                    stringResource(R.string.settings_collecting)
                                } else {
                                    stringResource(R.string.settings_copy_diagnostics)
                                }
                            )
                        }
                        TextButton(onClick = { diagActions.download() }) {
                            Text(stringResource(R.string.error_action_download_diagnostics))
                        }
                    }
                }
            }
            item {
                SectionCard(stringResource(R.string.settings_more_title)) {
                    SettingsRow(
                        title = stringResource(R.string.settings_about_title),
                        desc = stringResource(R.string.settings_about_desc),
                        onClick = { vm.openProfile() },
                        hintColor = hintColor,
                        hintStyle = hintStyle
                    )
                }
            }
        }
    }

    if (confirmClearHistory) {
        AlertDialog(
            onDismissRequest = { confirmClearHistory = false },
            title = { Text(stringResource(R.string.settings_clear_history)) },
            text = { Text(stringResource(R.string.settings_clear_history_confirm)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.clearHistory()
                        confirmClearHistory = false
                    }
                ) {
                    Text(stringResource(R.string.settings_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearHistory = false }) {
                    Text(stringResource(R.string.settings_cancel))
                }
            }
        )
    }
}

@Composable
private fun SettingsRow(
    title: String,
    desc: String,
    onClick: () -> Unit,
    hintColor: Color,
    hintStyle: TextStyle
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable { onClick() }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(desc, style = hintStyle, color = hintColor)
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = hintColor
        )
    }
}

private fun channelLabelRes(ch: KernelChannel): Int = when (ch) {
    KernelChannel.STABLE -> R.string.settings_kernel_channel_stable
    KernelChannel.PREVIEW -> R.string.settings_kernel_channel_preview
}

private fun sourceLabelRes(src: UpdateSource): Int = when (src) {
    UpdateSource.MIRROR -> R.string.settings_source_mirror
    UpdateSource.DIRECT -> R.string.settings_source_direct
    UpdateSource.OSS -> R.string.settings_source_oss
}

/** 语言选项显示名：各语言用固定写法（简体中文 / 繁體中文 / English / 日本語），不随当前语言变化。 */
@Composable
private fun languageName(tag: String): String = when (tag) {
    LocaleManager.SYSTEM -> stringResource(R.string.settings_language_system)
    "zh-CN" -> stringResource(R.string.settings_language_name_zh_cn)
    "zh-TW" -> stringResource(R.string.settings_language_name_zh_tw)
    "en" -> stringResource(R.string.settings_language_name_en)
    else -> stringResource(R.string.settings_language_name_ja)
}

/**
 * 一条合作推广的静态数据。
 * 文案在 res/values/strings_promotion.xml（含 en / ja / zh-rTW），封面在 res/drawable-nodpi/promo_*.webp。
 * url 只用于「打开链接」「复制链接」，任何地方都不直接显示正文。
 */
private class PromoEntry(
    val nameRes: Int,
    val descRes: Int,
    val coverRes: Int,
    val url: String
)

/** 三条合作推广（与旧版 saki-VideoCut 工具页一致：GINKA API / 瑶瑶领先 / 柚子兔网络）。 */
private val promos = listOf(
    PromoEntry(
        nameRes = R.string.promo_ginka_name,
        descRes = R.string.promo_ginka_desc,
        coverRes = R.drawable.promo_ginka,
        url = "https://api.ginka.asia/sign-up?aff=pyus"
    ),
    PromoEntry(
        nameRes = R.string.promo_yyssr_name,
        descRes = R.string.promo_yyssr_desc,
        coverRes = R.drawable.promo_yyssr,
        url = "https://lpmc20.yyssr.net/auth/register?code=41b889d221"
    ),
    PromoEntry(
        nameRes = R.string.promo_yzt_name,
        descRes = R.string.promo_yzt_desc,
        coverRes = R.drawable.promo_yzt,
        url = "https://yzt.moe/register?code=L7kXLRTb"
    )
)

/** 打开推广链接：没有可处理的应用时给出提示，不让页面崩掉。 */
private fun openPromoLink(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val opened = runCatching { context.startActivity(intent) }.isSuccess
    if (!opened) {
        Toast.makeText(context, context.getString(R.string.promo_open_failed), Toast.LENGTH_SHORT).show()
    }
}

/** 单条推广：封面 + 名称 + 推广词 + 打开 / 复制两个按钮。 */
@Composable
private fun PromotionCard(entry: PromoEntry, hintColor: Color, hintStyle: TextStyle) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val copiedText = stringResource(R.string.promo_copied)
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Image(
            painter = painterResource(entry.coverRes),
            contentDescription = null,
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(12.dp)),
            contentScale = ContentScale.Crop
        )
        Spacer(Modifier.size(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(entry.nameRes),
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                text = stringResource(entry.descRes),
                style = hintStyle,
                color = hintColor
            )
            Spacer(Modifier.height(8.dp))
            Row {
                Button(
                    onClick = { openPromoLink(context, entry.url) },
                    modifier = Modifier.height(34.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp)
                ) {
                    Text(
                        text = stringResource(R.string.promo_action_open),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
                Spacer(Modifier.size(8.dp))
                OutlinedButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(entry.url))
                        Toast.makeText(context, copiedText, Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.height(34.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp)
                ) {
                    Text(
                        text = stringResource(R.string.promo_action_copy),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }
    }
}

/** 向上找到宿主 Activity，语言切换后需要 recreate 才会重新加载资源。 */
private fun findActivity(context: Context): Activity? {
    var ctx: Context? = context
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}
