package com.saki.videocut.live

/** 平台解析器契约：一个链接进来，一组可播放流出去。 */
interface LiveResolver {

    /** 解析播放地址。失败必须抛 [LiveException]，不允许返回空列表当成功 */
    suspend fun resolve(url: String): List<LiveStream>

    /** 是否由本解析器处理该链接（只看域名 / 后缀，不发网络请求） */
    fun canHandle(url: String): Boolean
}

/** 顺带能拿到房间信息的解析器；resolve() 等价于 loadSession().streams。 */
interface LiveSessionResolver : LiveResolver {

    suspend fun loadSession(url: String): LiveSession
}
