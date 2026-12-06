package com.saki.videocut.update

import com.saki.videocut.BuildConfig

object UpdateConfig {
    const val PLACEHOLDER_HOST = "update.example.invalid"

    /** 更新主机：自建 nginx 地址，或 <bucket>.<region>.aliyuncs.com（对象存储） */
    val host: String get() = BuildConfig.UPDATE_HOST

    /** 协议：http 或 https；对象存储用 https（gradle.properties 的 update.scheme） */
    val scheme: String get() = BuildConfig.UPDATE_SCHEME.ifBlank { "http" }

    val baseUrl: String get() = "$scheme://$host/update/"
    val versionUrl: String get() = baseUrl + "version.json"
    val isConfigured: Boolean get() = host.isNotBlank() && host != PLACEHOLDER_HOST
}
