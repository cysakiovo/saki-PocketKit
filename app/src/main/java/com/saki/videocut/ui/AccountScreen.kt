package com.saki.videocut.ui

import android.app.Activity
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.OutlinedButton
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
import com.saki.videocut.live.login.LiveOAuthConfig
import com.saki.videocut.live.login.LiveOAuthDialog
import com.saki.videocut.live.login.LiveWebLoginActivity
import com.saki.videocut.live.login.LiveWebLoginPolicy
import com.saki.videocut.live.login.oauthProviderNameRes
import com.saki.videocut.live.login.oauthShortLabelRes
import com.saki.videocut.live.login.BiliQrLoginDialog
import com.saki.videocut.live.source.LiveSourceRegistry

/**
 * 账号管理页：全应用唯一的凭证管理入口。
 *
 * - B 站：原生扫码、官方网页登录（密码/短信）、手动粘贴 SESSDATA；
 * - 斗鱼/虎牙/抖音/快手/YY：官方网页登录（页面内提供的扫码/验证码/密码）或粘贴 Cookie；
 * - YouTube：Google OAuth（配置后显示）或粘贴 Cookie；Twitch：Twitch OAuth 或粘贴 Cookie；
 * - 所有凭据只保存在本机（Android Keystore 加密），可一键移除；移除不影响平台账号。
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
    var webLoginPlatform by remember { mutableStateOf<String?>(null) }
    var webLoginName by remember { mutableStateOf("") }
    var oauthPlatform by remember { mutableStateOf<String?>(null) }

    val webLoginLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val platform = result.data?.getStringExtra(LiveWebLoginActivity.EXTRA_PLATFORM)
            ?: webLoginPlatform
        webLoginPlatform = null
        if (platform == null) return@rememberLauncherForActivityResult
        if (result.resultCode == Activity.RESULT_OK) {
            credentialIssue = settingsStore.sessdataStatus()
            vm.reloadLiveCredentials()
            Toast.makeText(
                context,
                context.getString(R.string.account_web_login_saved, webLoginName),
                Toast.LENGTH_SHORT
            ).show()
        } else if (result.resultCode == LiveWebLoginActivity.RESULT_FALLBACK) {
            // 网页被平台拦截时退回粘贴 Cookie；B 站的手动 SESSDATA 输入框就在本页上方。
            if (platform != LiveHttp.PLATFORM_BILIBILI) cookieTarget = platform
        }
    }

    fun openWebLogin(platform: String) {
        webLoginPlatform = platform
        webLoginName = context.getString(
            LiveSourceRegistry.byKey(platform)?.nameRes ?: R.string.live_platform_unknown
        )
        webLoginLauncher.launch(
            Intent(context, LiveWebLoginActivity::class.java)
                .putExtra(LiveWebLoginActivity.EXTRA_PLATFORM, platform)
        )
    }

    // 只列出内核声明了 LOGIN 能力的平台，未接入的实现不会出现在账号页
    val liveLoginKeys = remember {
        LIVE_LOGIN_KEYS.filter { key ->
            LiveRegistry.platformFor(key)?.capabilities?.contains(LiveCapability.LOGIN) == true
        }
    }
    val authorized = buildList {
        if (state.sessdata.isNotBlank()) add(LiveHttp.PLATFORM_BILIBILI)
        liveLoginKeys.forEach { key ->
            if (!state.liveCookies[key].isNullOrBlank() || state.liveOAuthAccounts[key] != null) add(key)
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
                            val oauth = state.liveOAuthAccounts[key]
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
                                        text = authorizedStatusText(oauth),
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
                    // 扫码入口保持最上面；密码/短信验证码走官方网页登录。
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
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = { openWebLogin(LiveHttp.PLATFORM_BILIBILI) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.account_web_login_open_bili))
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.account_web_login_bili_desc),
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
                            val oauth = state.liveOAuthAccounts[key]
                            val cookieLogged = !state.liveCookies[key].isNullOrBlank()
                            val logged = cookieLogged || oauth != null
                            val webConfig = LiveWebLoginPolicy.configFor(key)
                            val oauthConfigured = LiveOAuthConfig.isConfigured(key)
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = livePlatformName(key),
                                    style = MaterialTheme.typography.bodyLarge
                                )
                                Text(
                                    text = signInStatusText(oauth, cookieLogged),
                                    style = hintStyle,
                                    color = if (oauth?.needsReconnect == true) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        hintColor
                                    }
                                )
                                if (key == LiveHttp.PLATFORM_YOUTUBE || key == LiveHttp.PLATFORM_TWITCH) {
                                    Text(
                                        text = stringResource(R.string.account_cookie_experimental),
                                        style = hintStyle,
                                        color = hintColor
                                    )
                                }
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    if (webConfig != null) {
                                        TextButton(onClick = { openWebLogin(key) }) {
                                            Text(stringResource(R.string.account_web_login_open))
                                        }
                                    }
                                    if (oauthConfigured) {
                                        TextButton(onClick = { oauthPlatform = key }) {
                                            Text(stringResource(oauthShortLabelRes(key)))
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

    val oauthKey = oauthPlatform
    if (oauthKey != null) {
        LiveOAuthDialog(
            platform = oauthKey,
            vm = vm,
            onDismiss = { oauthPlatform = null },
            onLoggedIn = {
                val provider = context.getString(oauthProviderNameRes(oauthKey))
                Toast.makeText(
                    context,
                    context.getString(R.string.account_oauth_saved, provider),
                    Toast.LENGTH_SHORT
                ).show()
                oauthPlatform = null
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
                        vm.removeLiveAccount(removeKey)
                        credentialIssue = settingsStore.sessdataStatus()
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

/** 已授权列表里的状态：OAuth 显示账号名；失效时提示重连。 */
@Composable
private fun authorizedStatusText(oauth: com.saki.videocut.LiveOAuthAccount?): String {
    return when {
        oauth?.needsReconnect == true -> stringResource(R.string.account_oauth_reauth)
        oauth != null && oauth.displayName.isNotBlank() ->
            stringResource(R.string.account_status_logged_in_named, oauth.displayName)
        else -> stringResource(R.string.account_status_logged_in)
    }
}

/** 平台行里的状态：OAuth 账号名、失效提示或普通的已登录/未登录。 */
@Composable
private fun signInStatusText(
    oauth: com.saki.videocut.LiveOAuthAccount?,
    cookieLogged: Boolean
): String {
    return when {
        oauth?.needsReconnect == true -> stringResource(R.string.account_oauth_reauth)
        oauth != null && oauth.displayName.isNotBlank() ->
            stringResource(R.string.account_status_logged_in_named, oauth.displayName)
        oauth != null -> stringResource(R.string.account_status_logged_in)
        cookieLogged -> stringResource(R.string.account_status_logged_in)
        else -> stringResource(R.string.account_status_not_logged_in)
    }
}

/** 可通过浏览器 Cookie 添加登录态的直播平台（B 站另走 SESSDATA / 网页登录）。 */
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
