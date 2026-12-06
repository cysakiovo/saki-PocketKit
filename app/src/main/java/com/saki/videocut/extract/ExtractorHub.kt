package com.saki.videocut.extract

/** 解析器总入口：按注册顺序匹配，最后由通用嗅探兜底。 */
object ExtractorHub {

    val extractors: List<Extractor> get() = Registry.SPECIFIC + Registry.GENERIC

    fun detect(text: String): Extractor? = extractors.firstOrNull { it.matches(text) }

    suspend fun resolve(text: String): Resolved {
        val extractor = detect(text)
            ?: throw ExtractException("没认出来这是哪个平台的链接，检查一下是不是复制全了")
        return Resolved(extractor, extractor.resolve(text))
    }
}
