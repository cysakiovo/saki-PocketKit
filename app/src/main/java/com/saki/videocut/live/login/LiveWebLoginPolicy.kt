package com.saki.videocut.live.login

import com.saki.videocut.data.LiveCredentialStore
import com.saki.videocut.live.LiveHttp
import java.net.URI
import java.net.URLDecoder

/**
 * 一个平台的「官方网页登录」配置。
 *
 * App 不实现平台的短信/密码接口：只打开平台自己的登录页，由官方页面完成验证，
 * 登录后只读取本平台域名下的登录 Cookie（按 [cookieNames] 白名单）并加密保存。
 * [allowedHosts] 是顶层导航白名单（根域名，匹配自身与子域），[cookieHosts] 是读取
 * Cookie 的站点（按优先级排列，前面的同名 Cookie 优先）。
 */
internal data class LiveWebLoginConfig(
    val platform: String,
    val pageUrl: String,
    val allowedHosts: Set<String>,
    val cookieHosts: List<String>,
    val cookieNames: Set<String>,
    val signalCookies: Set<String>,
    /** 桌面站点：WebView 按 1280dp 宽排版后缩放到屏幕，解决登录按钮移出屏幕的问题。 */
    val desktop: Boolean = false,
    /** 登录入口在页面右上角，需要用户自己点一下「登录」。 */
    val tapSignIn: Boolean = false,
    /** B 站只保存 SESSDATA，沿用现有加密链路。 */
    val biliSessdata: Boolean = false
) {
    init {
        require(platform.isNotBlank()) { "platform must not be blank" }
        require(pageUrl.startsWith("https://")) { "login page must be https" }
        require(allowedHosts.isNotEmpty()) { "at least one allowed host is required" }
        require(cookieHosts.isNotEmpty()) { "at least one cookie host is required" }
        require(cookieNames.isNotEmpty()) { "at least one cookie name is required" }
        require(signalCookies.isNotEmpty() && cookieNames.containsAll(signalCookies)) {
            "signal cookies must be a subset of saved cookie names"
        }
    }
}

/**
 * 国内直播平台的官方网页登录配置（2026-12-24 核对参考实现与官方入口）。
 *
 * - 斗鱼：手机版登录页，页面内提供手机号+密码、短信等；手机自己可完成，不需要扫码。
 * - 虎牙：手机网页只引导下载 App，用电脑版首页；点右上角「登录」有扫码/密码/短信。
 * - 抖音：用 live.douyin.com 电脑版；点登录后有验证码/密码（脚本点击会被平台忽略，需手指点）。
 * - 快手：passport 电脑版登录页，页面直接显示验证码/密码。
 * - YY：www.yy.com 拒绝内嵌浏览器，走 aq.yy.com 安全中心（账号密码）。
 * - B 站：passport 登录页；扫码仍有原生入口，网页登录补充密码/短信验证码。
 */
internal object LiveWebLoginPolicy {

    const val BILI = LiveHttp.PLATFORM_BILIBILI
    const val DOUYU = LiveHttp.PLATFORM_DOUYU
    const val HUYA = LiveHttp.PLATFORM_HUYA
    const val DOUYIN = LiveHttp.PLATFORM_DOUYIN
    const val KUAISHOU = LiveHttp.PLATFORM_KUAISHOU
    const val YY = LiveHttp.PLATFORM_YY

    /** 「其它直播平台」里显示官方网页登录入口的顺序。 */
    val otherLoginKeys: List<String> = listOf(DOUYU, HUYA, DOUYIN, KUAISHOU, YY)

    private val configs: Map<String, LiveWebLoginConfig> = listOf(
        LiveWebLoginConfig(
            platform = BILI,
            pageUrl = "https://passport.bilibili.com/login",
            allowedHosts = setOf("bilibili.com"),
            cookieHosts = listOf(
                "passport.bilibili.com",
                "www.bilibili.com",
                "live.bilibili.com",
                "account.bilibili.com"
            ),
            cookieNames = setOf("SESSDATA"),
            signalCookies = setOf("SESSDATA"),
            biliSessdata = true
        ),
        LiveWebLoginConfig(
            platform = DOUYU,
            pageUrl = "https://passport.douyu.com/h5/loginActivity",
            allowedHosts = setOf("douyu.com"),
            cookieHosts = listOf("passport.douyu.com", "www.douyu.com", "m.douyu.com"),
            cookieNames = setOf(
                "acf_auth", "dy_auth", "acf_uid", "acf_stk", "acf_ltkid", "acf_username",
                "acf_biz", "acf_tt", "LTP0", "dy_did"
            ),
            signalCookies = setOf("acf_auth", "dy_auth")
        ),
        LiveWebLoginConfig(
            platform = HUYA,
            pageUrl = "https://www.huya.com/",
            allowedHosts = setOf("huya.com"),
            cookieHosts = listOf("www.huya.com", "udblgn.huya.com"),
            cookieNames = setOf(
                "udb_biztoken", "yyuid", "udb_uid", "udb_token", "udb_nonce", "udb_ltkid",
                "udb_username", "udb_email", "udb_token_expire"
            ),
            signalCookies = setOf("udb_biztoken", "yyuid"),
            desktop = true,
            tapSignIn = true
        ),
        LiveWebLoginConfig(
            platform = DOUYIN,
            pageUrl = "https://live.douyin.com/",
            allowedHosts = setOf("douyin.com"),
            cookieHosts = listOf("live.douyin.com", "www.douyin.com"),
            cookieNames = setOf(
                "sessionid", "sessionid_ss", "sid_tt", "uid_tt", "uid_tt_ss", "sid_guard",
                "ttwid", "odin_tt", "passport_csrf_token", "passport_csrf_token_default", "msToken"
            ),
            signalCookies = setOf("sessionid", "sessionid_ss"),
            desktop = true,
            tapSignIn = true
        ),
        LiveWebLoginConfig(
            platform = KUAISHOU,
            pageUrl = "https://passport.kuaishou.com/pc/account/login/?sid=kuaishou.live.web" +
                "&callback=https%3A%2F%2Flive.kuaishou.com%2F",
            allowedHosts = setOf("kuaishou.com"),
            cookieHosts = listOf("live.kuaishou.com", "passport.kuaishou.com", "id.kuaishou.com"),
            cookieNames = setOf(
                "kuaishou.live.web_st", "kuaishou.live.web_ph", "kuaishou.live.web_ha",
                "kuaishou.live.web_ss", "userId", "passToken", "did", "kpf", "clientid"
            ),
            signalCookies = setOf("kuaishou.live.web_st", "userId"),
            desktop = true
        ),
        LiveWebLoginConfig(
            platform = YY,
            pageUrl = "https://aq.yy.com/",
            allowedHosts = setOf("yy.com"),
            cookieHosts = listOf("aq.yy.com", "www.yy.com"),
            cookieNames = setOf(
                "udb_biztoken", "yyuid", "udb_uid", "udb_token", "udb_nonce", "udb_ltkid",
                "udb_username"
            ),
            signalCookies = setOf("udb_biztoken", "yyuid")
        )
    ).associateBy { it.platform }

    fun configFor(platform: String): LiveWebLoginConfig? = configs[platform]

    /** 是否允许当前顶层导航。只允许 https、443 端口、白名单根域名，且拒绝带用户信息/控制字符的地址。 */
    fun isAllowedNavigation(url: String, config: LiveWebLoginConfig): Boolean {
        if (url.isEmpty() || url.length > 8192) return false
        if (url.any { it.code < 0x20 || it.code > 0x7e }) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        if (uri.userInfo != null) return false
        val port = uri.port
        if (port != -1 && port != 443) return false
        val host = uri.host?.lowercase() ?: return false
        return hostAllowed(host, config.allowedHosts)
    }

    private fun hostAllowed(host: String, roots: Set<String>): Boolean {
        val h = host.trimEnd('.')
        if (h.isEmpty()) return false
        return roots.any { root ->
            val r = root.lowercase().trimEnd('.')
            h == r || h.endsWith(".$r")
        }
    }

    /**
     * 从 WebView 返回的多段 Cookie 文本里取允许保存的登录 Cookie。
     * 同名只留第一次出现的值（按 [cookieHosts] 的优先级）；值只接受可见 ASCII。
     */
    fun collectCookies(rawCookieLists: List<String>, config: LiveWebLoginConfig): List<CookiePair> {
        val byName = LinkedHashMap<String, String>()
        for (raw in rawCookieLists) {
            for (pair in parseCookieHeader(raw)) {
                if (pair.name !in config.cookieNames) continue
                if (pair.name in byName) continue
                byName[pair.name] = pair.value
            }
        }
        return byName.map { CookiePair(it.key, it.value) }
    }

    /** 是否已出现至少一个登录标志 Cookie。 */
    fun hasLoginSignal(cookies: List<CookiePair>, config: LiveWebLoginConfig): Boolean =
        cookies.any { it.name in config.signalCookies && it.value.isNotEmpty() }

    /** 拼成可保存的 Cookie 请求头；没有可用 Cookie 或超过长度上限时返回 null。 */
    fun buildCookieHeader(cookies: List<CookiePair>, config: LiveWebLoginConfig): String? {
        val selected = cookies.filter { it.name in config.cookieNames && it.name.isNotEmpty() }
        if (selected.isEmpty()) return null
        val header = selected.joinToString("; ") { "${it.name}=${it.value}" }
        val clean = LiveCredentialStore.normalize(header) ?: return null
        return clean.takeIf { it.isNotEmpty() && it.length <= LiveCredentialStore.MAX_COOKIE_LENGTH }
    }

    /** 解析单个平台的 Cookie 列表并判断是否已登录；返回 null 表示还没检测到。 */
    fun captureCookie(rawCookieLists: List<String>, config: LiveWebLoginConfig): String? {
        val cookies = collectCookies(rawCookieLists, config)
        if (!hasLoginSignal(cookies, config)) return null
        return buildCookieHeader(cookies, config)
    }

    /**
     * B 站网页登录：只取 SESSDATA，并兼容 Set-Cookie 里的百分号编码（不解码 `+`）。
     * @return 裸 SESSDATA；没有登录 Cookie 时返回 null。
     */
    fun captureSessdata(rawCookieLists: List<String>): String? {
        val config = configs[BILI] ?: return null
        val cookies = collectCookies(rawCookieLists, config)
        if (!hasLoginSignal(cookies, config)) return null
        val raw = cookies.firstOrNull { it.name == "SESSDATA" }?.value ?: return null
        // B 站二维码轮询返回的 url 参数也是百分号编码，现有链路按 URL 参数解码后存裸值；
        // 这里保持一致，但用 replace("+", "%2B") 避免 URLDecoder 把值里的加号当空格。
        val decoded = runCatching {
            URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
        }.getOrDefault(raw)
        val header = LiveCredentialStore.normalize("SESSDATA=$decoded") ?: return null
        val safe = header.removePrefix("SESSDATA=").trim()
        return safe.takeIf { it.isNotEmpty() && it.length <= 8192 }
    }

    /**
     * 解析 `CookieManager.getCookie()` 返回的 `name=value; name2=value2`。
     * 只接受可见 ASCII 的值；空值、`deleted`、非法名称/值直接丢弃，避免头注入。
     */
    fun parseCookieHeader(raw: String): List<CookiePair> {
        if (raw.isEmpty() || raw.length > 64_000) return emptyList()
        val out = ArrayList<CookiePair>()
        for (part in raw.split(';')) {
            val item = part.trim()
            if (item.isEmpty()) continue
            val idx = item.indexOf('=')
            if (idx <= 0) continue
            val name = item.substring(0, idx).trim()
            val value = item.substring(idx + 1).trim()
            if (!isValidName(name) || !isValidValue(value)) continue
            if (value.equals("deleted", ignoreCase = true)) continue
            out.add(CookiePair(name, value))
        }
        return out
    }

    private fun isValidName(name: String): Boolean {
        if (name.isEmpty() || name.length > 128) return false
        return name.all { it.code in 0x21..0x7e && it !in "\";,=" }
    }

    private fun isValidValue(value: String): Boolean {
        if (value.isEmpty() || value.length > 8192) return false
        return value.all { it.code in 0x21..0x7e }
    }
}

/** 一条 Cookie 名值对（不打印值）。 */
internal data class CookiePair(val name: String, val value: String) {
    override fun toString(): String = "CookiePair($name=<redacted>)"
}
