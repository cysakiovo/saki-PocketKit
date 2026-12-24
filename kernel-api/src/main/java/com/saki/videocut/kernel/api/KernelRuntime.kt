package com.saki.videocut.kernel.api

import android.content.Context
import com.saki.videocut.extract.ExtractException

/** 内核运行时依赖的 App 环境（WebView 兜底需要 Application Context）。由 App 在启动时注入。 */
object KernelRuntime {
    @Volatile
    private var appContext: Context? = null

    fun attach(context: Context) {
        appContext = context.applicationContext
    }

    fun contextOrNull(): Context? = appContext

    fun requireContext(): Context =
        appContext ?: throw ExtractException("WebView 兜底未初始化")
}

object KernelApi {
    /**
     * 内核 API 版本；kernel-api 的接口不兼容变更时 +1，旧内核会被拒绝。
     * 2：增加 LivePlatform；3：LiveAuth cookies；4：LiveAuth tokens、LivePage.noteCode、RATE_LIMITED。
     */
    const val API_VERSION: Int = 4
}
