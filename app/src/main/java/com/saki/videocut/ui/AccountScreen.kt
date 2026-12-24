package com.saki.videocut.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.saki.videocut.AppViewModel
import com.saki.videocut.R
import com.saki.videocut.UiState
import com.saki.videocut.data.LiveCredentialStore
import com.saki.videocut.data.SessdataIssue
import com.saki.videocut.data.SettingsStore
import com.saki.videocut.live.LiveCapability
import com.saki.videocut.live.LiveHttp
import com.saki.videocut.live.LiveRegistry
import com.saki.videocut.live.login.BiliQrLoginDialog
import com.saki.videocut.live.source.LiveSourceRegistry

/**
 * 账号管理页：全应用唯一的凭证管理入口。
 *
 * - B 站：扫码登录或手动粘贴 SESSDATA（高清晰度、直播登录态）；
 * - 其它直播平台：粘贴浏览器 Cookie 添加登录，推荐 / 搜索会使用该账号的个性化结果。
 *
 * 所有凭证都只保存在本机（Android Keystore 加密），可一键移除；移除不影响平台账号。
 */
@Composable
fun AccountScreen(state: UiState, vm: AppViewModel) {
    val context = LocalContext.current
    val hintColor = MaterialTheme.colorScheme.onSurfaceVariant
    val hintStyle = MaterialTheme.typography.bodySmall

    // 与「我的」页共用同一份加密存储：Keystore 异常要能在这里立刻提示重填
    val settingsStore = remember(context) { SettingsStore(context) }
    var credentialIssue by remember { mutableStateOf(settingsStore.sessdataStatus()) }
    var showSess by remember { mutableStateOf(false) }
    var showQrLogin by remember { mutableStateOf(false) }
    var cookieTarget by remember { mutableStateOf<String?>(null) }
    var removeTarget by remember { mutableStateOf<String?>(null) }

    // 只列出内核声明了 LOGIN 能力的平台，未接入的实现不会出现在账号页
    val liveLoginKeys = remember {
        LIVE_LOGIN_KEYS.filter { key ->
            LiveRegistry.platformFor(key)?.capabilities?.contains(LiveCapability.LOGIN) == true
        }
    }
    val authorized = buildList {
        if (state.sessdata.isNotBlank()) add(LiveHttp.PLATFORM_BILIBILI)
        liveLoginKeys.forEach { key ->
            if (!state.liveCookies[key].isNullOrBlank()) add(key)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.account_title)) },
                navigationIcon = {
                    IconButton(onClick = { vm.openSettings() }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.account_back)
                        )
                    }
                }
            )
        }
    ) { innerPad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPad),
            contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                SectionCard(stringResource(R.string.account_authorized_section)) {
                    if (authorized.isEmpty()) {
                        Text(
                            text = stringResource(R.string.account_empty_hint),
                            style = hintStyle,
                            color = hintColor
                        )
                    } else {
                        authorized.forEachIndexed { index, key ->
                            if (index > 0) {
                                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = livePlatformName(key),
                                        style = MaterialTheme.typography.bodyLarge
                                    )
                                    Text(
                                        text = stringResource(R.string.account_status_logged_in),
                                        style = hintStyle,
                                        color = hintColor
                                    )
                                }
                                TextButton(onClick = { removeTarget = key }) {
                                    Text(stringResource(R.string.account_action_remove))
                                }
                            }
                        }
                    }
                }
            }

            item {
                SectionCard(stringResource(R.string.account_bili_section)) {
                    // 扫码入口放在最上面，手动粘贴 SESSDATA 的路径保留在下方
                    Button(
                        onClick = { showQrLogin = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.account_qr_open))
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.account_qr_open_desc),
                        style = hintStyle,
                        color = hintColor
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    HorizontalDivider()
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = state.sessdata,
                        onValueChange = {
                            vm.setSessdata(it)
                            credentialIssue = settingsStore.sessdataStatus()
                        },
                        label = { Text(stringResource(R.string.profile_sessdata_label)) },
                        placeholder = { Text(stringResource(R.string.profile_sessdata_placeholder)) },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        visualTransformation = if (showSess) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            IconButton(onClick = { showSess = !showSess }) {
                                Icon(
                                    imageVector = if (showSess) {
                                        Icons.Outlined.VisibilityOff
                                    } else {
                                        Icons.Outlined.Visibility
                                    },
                                    contentDescription = if (showSess) {
                                        stringResource(R.string.profile_sessdata_cd_hide)
                                    } else {
                                        stringResource(R.string.profile_sessdata_cd_show)
                                    }
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (credentialIssue != SessdataIssue.NONE) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = if (credentialIssue == SessdataIssue.READ_FAILED) {
                                stringResource(R.string.profile_sessdata_issue_read_failed)
                            } else {
                                stringResource(R.string.profile_sessdata_issue_save_failed)
                            },
                            style = hintStyle,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.profile_sessdata_hint),
                        style = hintStyle,
                        color = hintColor
                    )
                }
            }

            if (liveLoginKeys.isNotEmpty()) {
                item {
                    SectionCard(stringResource(R.string.account_live_section)) {
                        Text(
                            text = stringResource(R.string.account_live_desc),
                            style = hintStyle,
                            color = hintColor
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        liveLoginKeys.forEachIndexed { index, key ->
                            if (index > 0) {
                                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                            }
                            val logged = !state.liveCookies[key].isNullOrBlank()
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = livePlatformName(key),
                                        style = MaterialTheme.typography.bodyLarge
                                    )
                                    Text(
                                        text = stringResource(
                                            if (logged) R.string.account_status_logged_in
                                            else R.string.account_status_not_logged_in
                                        ),
                                        style = hintStyle,
                                        color = hintColor
                                    )
                                    if (key == LiveHttp.PLATFORM_YOUTUBE) {
                                        Text(
                                            text = stringResource(R.string.account_cookie_experimental),
                                            style = hintStyle,
                                            color = hintColor
                                        )
                                    }
                                }
                                TextButton(onClick = { cookieTarget = key }) {
                                    Text(
                                        stringResource(
                                            if (logged) R.string.account_cookie_update
                                            else R.string.account_cookie_open
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item {
                SectionCard(stringResource(R.string.account_storage_section)) {
                    Text(
                        text = stringResource(R.string.account_storage_body),
                        style = hintStyle,
                        color = hintColor
                    )
                }
            }
        }
    }

    if (showQrLogin) {
        BiliQrLoginDialog(
            onDismiss = { showQrLogin = false },
            onLoggedIn = { sessdata ->
                // 走现成的 setSessdata 落库（只收裸值），弹窗内部不再碰存储
                vm.setSessdata(sessdata)
                credentialIssue = settingsStore.sessdataStatus()
                showQrLogin = false
                Toast.makeText(context, R.string.account_qr_success, Toast.LENGTH_SHORT).show()
            }
        )
    }

    val cookieKey = cookieTarget
    if (cookieKey != null) {
        val platformName = livePlatformName(cookieKey)
        CookieLoginDialog(
            platformName = platformName,
            onDismiss = { cookieTarget = null },
            onSave = { raw ->
                if (!vm.setLiveCookie(cookieKey, raw)) {
                    false
                } else {
                    Toast.makeText(
                        context,
                        context.getString(R.string.account_cookie_saved, platformName),
                        Toast.LENGTH_SHORT
                    ).show()
                    cookieTarget = null
                    true
                }
            }
        )
    }

    val removeKey = removeTarget
    if (removeKey != null) {
        val platformName = livePlatformName(removeKey)
        AlertDialog(
            onDismissRequest = { removeTarget = null },
            title = { Text(stringResource(R.string.account_remove_confirm_title)) },
            text = { Text(stringResource(R.string.account_remove_confirm_body, platformName)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (removeKey == LiveHttp.PLATFORM_BILIBILI) {
                            vm.setSessdata("")
                            credentialIssue = settingsStore.sessdataStatus()
                        } else {
                            vm.removeLiveCookie(removeKey)
                        }
                        Toast.makeText(
                            context,
                            context.getString(R.string.account_cookie_removed, platformName),
                            Toast.LENGTH_SHORT
                        ).show()
                        removeTarget = null
                    }
                ) {
                    Text(stringResource(R.string.account_action_remove))
                }
            },
            dismissButton = {
                TextButton(onClick = { removeTarget = null }) {
                    Text(stringResource(R.string.account_remove_cancel))
                }
            }
        )
    }
}

/** 可通过浏览器 Cookie 添加登录态的直播平台（B 站另走 SESSDATA 加密链路）。 */
private val LIVE_LOGIN_KEYS = listOf(
    LiveHttp.PLATFORM_DOUYU,
    LiveHttp.PLATFORM_HUYA,
    LiveHttp.PLATFORM_DOUYIN,
    LiveHttp.PLATFORM_KUAISHOU,
    LiveHttp.PLATFORM_YY,
    LiveHttp.PLATFORM_SOOP,
    LiveHttp.PLATFORM_TWITCH,
    LiveHttp.PLATFORM_YOUTUBE
)

@Composable
private fun livePlatformName(key: String): String =
    stringResource(LiveSourceRegistry.byKey(key)?.nameRes ?: R.string.live_platform_unknown)

/**
 * 粘贴 Cookie 登录弹窗。
 *
 * 不回显已保存的 Cookie（避免在界面上再次暴露），每次都需要重新粘贴；
 * 校验失败或写入失败时留在弹窗内提示。
 */
@Composable
private fun CookieLoginDialog(
    platformName: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Boolean
) {
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var visible by remember { mutableStateOf(false) }
    val invalid = stringResource(R.string.account_cookie_invalid)
    val empty = stringResource(R.string.account_cookie_empty)
    val failed = stringResource(R.string.account_cookie_save_failed)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.account_cookie_title, platformName)) },
        text = {
            Column {
                Text(
                    text = stringResource(R.string.account_cookie_body, platformName),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        error = null
                    },
                    label = { Text(stringResource(R.string.account_cookie_label)) },
                    placeholder = { Text(stringResource(R.string.account_cookie_placeholder)) },
                    minLines = 2,
                    maxLines = 5,
                    shape = RoundedCornerShape(14.dp),
                    visualTransformation = if (visible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(onClick = { visible = !visible }) {
                            Icon(
                                imageVector = if (visible) {
                                    Icons.Outlined.VisibilityOff
                                } else {
                                    Icons.Outlined.Visibility
                                },
                                contentDescription = if (visible) {
                                    stringResource(R.string.profile_sessdata_cd_hide)
                                } else {
                                    stringResource(R.string.profile_sessdata_cd_show)
                                }
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                if (error != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = error.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    error = when {
                        text.isBlank() -> empty
                        LiveCredentialStore.normalize(text) == null -> invalid
                        !onSave(text) -> failed
                        else -> null
                    }
                }
            ) {
                Text(stringResource(R.string.account_cookie_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.account_cookie_cancel))
            }
        }
    )
}
