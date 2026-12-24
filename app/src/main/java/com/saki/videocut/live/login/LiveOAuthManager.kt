package com.saki.videocut.live.login

import android.content.Context
import com.saki.videocut.LiveOAuthAccount
import com.saki.videocut.data.LiveCredentialStore
import com.saki.videocut.data.LiveOAuthCredential
import com.saki.videocut.live.LiveHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/** OAuth 登录时展示给用户的设备授权信息（不含 device_code，也不含任何 token）。 */
data class DeviceLoginStart(
    val userCode: String,
    val verificationUrl: String,
    val intervalSec: Int,
    val expiresInSec: Int
)

/** OAuth 设备流单次轮询结果；成功与否都通过 [LiveOAuthManager.accounts] 取显示状态。 */
enum class OAuthLoginResult { Pending, SlowDown, Denied, Expired, Failure, Success }

/**
 * OAuth 账号与 token 管理器（App 侧）。
 *
 * - 加密存储由 [LiveCredentialStore] 负责；token 只存在这里的内存 map 和加密文件里；
 * - [tokens] 只暴露 access token 给 LiveModeHost 构造 LiveAuth，绝不进入 UiState；
 * - [accounts] 只含显示名/是否需要重连，供账号页展示；
 * - 设备码与 user code 轮询不打印日志；token 刷新串行执行，Twitch 的一次性 refresh token 轮换后
 *   先落盘再发布；网络失败保留 refresh token 稍后重试，只有 invalid_grant/denied 才要求重新登录。
 */
class LiveOAuthManager(context: Context) {

    private val appContext = context.applicationContext
    private val store = LiveCredentialStore(appContext)
    private val api = LiveOAuthClient()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val credentials = LinkedHashMap<String, LiveOAuthCredential>()
    private val pendingDeviceCodes = ConcurrentHashMap<String, String>()
    private val refreshMutex = Mutex()

    private val _tokens = MutableStateFlow<Map<String, String>>(emptyMap())
    val tokens: StateFlow<Map<String, String>> = _tokens.asStateFlow()

    private val _accounts = MutableStateFlow<Map<String, LiveOAuthAccount>>(emptyMap())
    val accounts: StateFlow<Map<String, LiveOAuthAccount>> = _accounts.asStateFlow()

    init {
        scope.launch {
            loadFromStore()
            refreshLoop()
        }
    }

    fun isConfigured(platform: String): Boolean = LiveOAuthConfig.isConfigured(platform)

    /** 申请设备码；返回给 UI 展示 user code 与浏览器地址，device_code 只在管理器内保存。 */
    suspend fun beginDeviceLogin(platform: String): DeviceLoginStart? {
        if (!LiveOAuthConfig.isConfigured(platform)) return null
        val outcome = api.startDevice(platform)
        val auth = (outcome as? OAuthStartOutcome.Success)?.authorization ?: return null
        pendingDeviceCodes[platform] = auth.deviceCode
        return DeviceLoginStart(
            userCode = auth.userCode,
            verificationUrl = auth.verificationUrl,
            intervalSec = auth.intervalSec,
            expiresInSec = auth.expiresInSec
        )
    }

    suspend fun pollDeviceLogin(platform: String): OAuthLoginResult = withContext(Dispatchers.IO) {
        val deviceCode = pendingDeviceCodes[platform] ?: return@withContext OAuthLoginResult.Expired
        if (!LiveOAuthConfig.isConfigured(platform)) return@withContext OAuthLoginResult.Failure
        when (val outcome = api.pollDevice(platform, deviceCode)) {
            is OAuthTokenOutcome.Success -> {
                pendingDeviceCodes.remove(platform)
                completeDeviceLogin(platform, outcome.tokens)
            }
            OAuthTokenOutcome.Pending -> OAuthLoginResult.Pending
            OAuthTokenOutcome.SlowDown -> OAuthLoginResult.SlowDown
            OAuthTokenOutcome.Denied -> {
                pendingDeviceCodes.remove(platform)
                OAuthLoginResult.Denied
            }
            OAuthTokenOutcome.Expired, OAuthTokenOutcome.InvalidGrant -> {
                pendingDeviceCodes.remove(platform)
                OAuthLoginResult.Expired
            }
            OAuthTokenOutcome.Failure -> OAuthLoginResult.Failure
        }
    }

    fun cancelDeviceLogin(platform: String) {
        pendingDeviceCodes.remove(platform)
    }

    private suspend fun completeDeviceLogin(platform: String, tokenSet: OAuthTokenSet): OAuthLoginResult {
        val credential = LiveOAuthCredential(
            accessToken = tokenSet.accessToken,
            refreshToken = tokenSet.refreshToken,
            expiresAtMs = System.currentTimeMillis() + tokenSet.expiresInSec * 1000L,
            scopes = tokenSet.scopes,
            accountName = "",
            needsReconnect = false
        )
        if (!store.setOAuth(platform, credential)) {
            // 没有成功落盘就不把 token 交给内核；尽力撤销刚拿到的授权，避免留下悬空授权。
            scope.launch { runCatching { api.revoke(platform, credential.refreshToken.ifBlank { credential.accessToken }) } }
            return OAuthLoginResult.Failure
        }
        synchronized(lock) { credentials[platform] = credential }
        publish()
        // 显示名异步补全，不阻塞登录；回来时确认仍是同一个 token，避免旧请求覆盖新登录。
        scope.launch {
            val name = api.fetchAccountName(platform, tokenSet.accessToken)
            if (name.isNotEmpty()) updateAccountName(platform, tokenSet.accessToken, name)
        }
        return OAuthLoginResult.Success
    }

    private fun updateAccountName(platform: String, accessToken: String, name: String) {
        val updated = synchronized(lock) {
            val current = credentials[platform] ?: return@synchronized null
            if (current.accessToken != accessToken) return@synchronized null
            current.copy(accountName = name).also { credentials[platform] = it }
        } ?: return
        // 名字只是显示信息，落盘失败不改变登录态。
        store.setOAuth(platform, updated)
        publish()
    }

    /** 只移除本地凭据；尽力在平台侧撤销授权。网络失败也已完成本地移除。 */
    fun logout(platform: String) {
        val removed = synchronized(lock) { credentials.remove(platform) }
        pendingDeviceCodes.remove(platform)
        store.removeOAuth(platform)
        publish()
        if (removed != null) {
            val token = when (platform) {
                LiveHttp.PLATFORM_YOUTUBE -> removed.refreshToken.ifBlank { removed.accessToken }
                else -> removed.accessToken.ifBlank { removed.refreshToken }
            }
            if (token.isNotBlank() && LiveOAuthConfig.isConfigured(platform)) {
                scope.launch { runCatching { api.revoke(platform, token) } }
            }
        }
    }

    fun close() {
        scope.cancel()
    }

    private suspend fun loadFromStore() {
        val loaded = runCatching { store.readOAuthAll() }.getOrDefault(emptyMap())
        synchronized(lock) {
            credentials.clear()
            credentials.putAll(loaded)
        }
        publish()
        // 老数据/上次显示名请求失败时，后台补一次显示名；失败不影响登录。
        for ((platform, credential) in loaded) {
            if (credential.accountName.isBlank() && credential.accessToken.isNotBlank() &&
                LiveOAuthConfig.isConfigured(platform)
            ) {
                scope.launch {
                    val name = api.fetchAccountName(platform, credential.accessToken)
                    if (name.isNotEmpty()) updateAccountName(platform, credential.accessToken, name)
                }
            }
        }
    }

    private suspend fun refreshLoop() {
        while (currentCoroutineContext().isActive) {
            try {
                refreshDue()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // 网络/解析异常都留到下一轮；不要把 token 或异常正文写日志。
            }
            delay(REFRESH_CHECK_INTERVAL_MS)
        }
    }

    private suspend fun refreshDue() {
        val now = System.currentTimeMillis()
        val due = synchronized(lock) {
            credentials.mapNotNull { (platform, credential) ->
                val expiring = credential.accessToken.isBlank() ||
                    credential.expiresAtMs - now <= REFRESH_MARGIN_MS
                if (credential.refreshToken.isNotBlank() && expiring) platform to credential else null
            }
        }
        for ((platform, snapshot) in due) {
            if (!LiveOAuthConfig.isConfigured(platform)) continue
            refreshMutex.withLock {
                val current = synchronized(lock) { credentials[platform] } ?: return@withLock
                // 排队期间可能已被重新登录或移除；refresh token 变了就不再刷新旧凭据。
                if (current.refreshToken != snapshot.refreshToken) return@withLock
                when (val outcome = api.refresh(platform, current.refreshToken)) {
                    is OAuthTokenOutcome.Success -> {
                        val tokens = outcome.tokens
                        val newRefresh = when {
                            tokens.refreshToken.isNotBlank() -> tokens.refreshToken
                            // Twitch 的 refresh token 一次性使用：服务端未给新的就不能继续用旧的。
                            platform == LiveHttp.PLATFORM_TWITCH -> ""
                            else -> current.refreshToken
                        }
                        if (platform == LiveHttp.PLATFORM_TWITCH && newRefresh.isBlank()) {
                            markNeedsReconnect(platform, current)
                            return@withLock
                        }
                        val updated = current.copy(
                            accessToken = tokens.accessToken,
                            refreshToken = newRefresh,
                            expiresAtMs = System.currentTimeMillis() + tokens.expiresInSec * 1000L,
                            scopes = tokens.scopes.ifBlank { current.scopes },
                            needsReconnect = false
                        )
                        // 先落盘再发布；落盘失败时 Twitch 旧 refresh 可能已失效，下一轮 invalid_grant 会要求重连。
                        if (store.setOAuth(platform, updated)) {
                            synchronized(lock) { credentials[platform] = updated }
                            publish()
                        }
                    }
                    OAuthTokenOutcome.InvalidGrant,
                    OAuthTokenOutcome.Denied,
                    OAuthTokenOutcome.Expired -> markNeedsReconnect(platform, current)
                    // 网络/服务端暂时异常：保留 refresh token，下一轮继续试。
                    OAuthTokenOutcome.Failure,
                    OAuthTokenOutcome.Pending,
                    OAuthTokenOutcome.SlowDown -> Unit
                }
            }
        }
    }

    private fun markNeedsReconnect(platform: String, current: LiveOAuthCredential) {
        val dead = current.copy(
            accessToken = "",
            refreshToken = "",
            needsReconnect = true
        )
        store.setOAuth(platform, dead)
        synchronized(lock) {
            if (credentials[platform] == current) credentials[platform] = dead
        }
        publish()
    }

    private fun publish() {
        val now = System.currentTimeMillis()
        val (tokenMap, accountMap) = synchronized(lock) {
            val tokens = LinkedHashMap<String, String>()
            val accounts = LinkedHashMap<String, LiveOAuthAccount>()
            for ((platform, credential) in credentials) {
                if (credential.accessToken.isNotBlank() && credential.expiresAtMs > now) {
                    tokens[platform] = credential.accessToken
                }
                val expired = credential.expiresAtMs <= now
                val dead = credential.needsReconnect ||
                    (credential.accessToken.isBlank() && credential.refreshToken.isBlank()) ||
                    (expired && credential.refreshToken.isBlank())
                accounts[platform] = LiveOAuthAccount(
                    displayName = credential.accountName,
                    needsReconnect = dead
                )
            }
            tokens to accounts
        }
        _tokens.value = tokenMap
        _accounts.value = accountMap
    }

    private companion object {
        const val REFRESH_MARGIN_MS = 5 * 60 * 1000L
        const val REFRESH_CHECK_INTERVAL_MS = 60 * 1000L
    }
}
