package com.saki.videocut.media

import com.saki.videocut.extract.ExtractException
import java.math.BigInteger
import java.net.URI

/**
 * HLS 的纯数据模型与纯 Kotlin 解析逻辑（不依赖 Android / 网络，方便 JVM 单测）。
 *
 * 独立音轨：master 里的 `#EXT-X-MEDIA:TYPE=AUDIO` 描述一条音轨，
 * `#EXT-X-STREAM-INF` 的 `AUDIO` 属性指向对应的 GROUP-ID。
 */
data class HlsAudioRendition(
    val groupId: String,
    val name: String,
    val language: String,
    /** 音轨 media playlist 的绝对地址；为 null 表示音轨内嵌在视频流里（不需要单独下载） */
    val uri: String?,
    val isDefault: Boolean,
    val autoSelect: Boolean,
    val channels: String = ""
)

/** master 列表里的一档清晰度 */
data class HlsVariant(
    val url: String,
    val bandwidth: Long,
    val height: Int,
    val codecs: String,
    /** #EXT-X-STREAM-INF 的 AUDIO 属性（音轨组 ID） */
    val audioGroupId: String? = null,
    /** 按 DEFAULT / AUTOSELECT 规则选出的独立音轨；null 表示没有独立音轨（音频内嵌或不在 master 里声明） */
    val audio: HlsAudioRendition? = null
)

/** 播放列表概况，供解析器填时长 / 判断直播 */
data class HlsMeta(val variants: List<HlsVariant>, val durationSec: Int, val isLive: Boolean)

/** media 列表里的一个分片 */
data class HlsSegment(
    val url: String,
    val keyUrl: String?,
    val iv: ByteArray?,
    val seq: Long
) {
    // data class 默认按引用比较 ByteArray，这里按内容比较，避免测试 / 集合里判断失真
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HlsSegment) return false
        return url == other.url &&
            keyUrl == other.keyUrl &&
            seq == other.seq &&
            (iv?.contentEquals(other.iv) ?: (other.iv == null))
    }

    override fun hashCode(): Int {
        var result = url.hashCode()
        result = 31 * result + (keyUrl?.hashCode() ?: 0)
        result = 31 * result + (iv?.contentHashCode() ?: 0)
        result = 31 * result + seq.hashCode()
        return result
    }
}

/** 解析后的 media playlist */
data class HlsMediaPlaylist(
    val segments: List<HlsSegment>,
    val initUrl: String?,
    val durationSec: Int,
    val isLive: Boolean
)

/** 解析后的 master playlist：清晰度列表 + 所有独立音轨条目 */
data class HlsMaster(
    val variants: List<HlsVariant>,
    val audioRenditions: List<HlsAudioRendition>
)

object HlsPlaylistParser {

    /** master 列表包含 #EXT-X-STREAM-INF；media 列表不含 */
    fun isMaster(text: String): Boolean = text.contains("#EXT-X-STREAM-INF")

    /**
     * 解析 master playlist。
     * 除了清晰度，还会解析所有 `#EXT-X-MEDIA:TYPE=AUDIO`，并按
     * 「DEFAULT=YES → AUTOSELECT=YES → 第一条有 URI 的音轨」的优先级为每档清晰度选出音轨。
     */
    fun parseMaster(text: String, baseUrl: String): HlsMaster {
        val audioRenditions = ArrayList<HlsAudioRendition>()
        val rawVariants = ArrayList<HlsVariant>()
        val lines = text.lines()
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            when {
                line.startsWith("#EXT-X-MEDIA") -> {
                    val attrs = parseAttributes(line)
                    if (attrs["TYPE"].equals("AUDIO", ignoreCase = true)) {
                        val groupId = attrs["GROUP-ID"].orEmpty()
                        if (groupId.isNotBlank()) {
                            audioRenditions.add(
                                HlsAudioRendition(
                                    groupId = groupId,
                                    name = attrs["NAME"].orEmpty(),
                                    language = attrs["LANGUAGE"].orEmpty(),
                                    uri = attrs["URI"]?.takeIf { it.isNotBlank() }?.let { resolve(baseUrl, it) },
                                    isDefault = attrs["DEFAULT"].equals("YES", ignoreCase = true),
                                    autoSelect = attrs["AUTOSELECT"].equals("YES", ignoreCase = true),
                                    channels = attrs["CHANNELS"].orEmpty()
                                )
                            )
                        }
                    }
                }
                line.startsWith("#EXT-X-STREAM-INF") -> {
                    val attrs = parseAttributes(line)
                    val bandwidth = attrs["BANDWIDTH"]?.toLongOrNull() ?: 0L
                    val resolution = attrs["RESOLUTION"]
                    val height = resolution?.substringAfter('x', "")?.toIntOrNull() ?: 0
                    val codecs = attrs["CODECS"].orEmpty()
                    val audioGroupId = attrs["AUDIO"]?.takeIf { it.isNotBlank() }
                    // STREAM-INF 的地址在下一行非注释行
                    var j = i + 1
                    while (j < lines.size && (lines[j].isBlank() || lines[j].trim().startsWith("#"))) j++
                    if (j < lines.size) {
                        rawVariants.add(
                            HlsVariant(
                                url = resolve(baseUrl, lines[j].trim()),
                                bandwidth = bandwidth,
                                height = height,
                                codecs = codecs,
                                audioGroupId = audioGroupId
                            )
                        )
                        i = j
                    }
                }
            }
            i++
        }
        val variants = rawVariants.map { variant ->
            variant.copy(audio = pickAudio(audioRenditions, variant.audioGroupId))
        }
        return HlsMaster(variants, audioRenditions)
    }

    /**
     * 选出某档清晰度要用的独立音轨。
     *
     * @param groupId 清晰度的 AUDIO 属性；为 null 时（部分写法不规范的 master）若全片只有一个音轨组则容错使用它，
     * 避免明明带了音轨却下载成无声视频；有多个音轨组且未声明 AUDIO 时返回 null。
     */
    fun pickAudio(audioRenditions: List<HlsAudioRendition>, groupId: String?): HlsAudioRendition? {
        if (audioRenditions.isEmpty()) return null
        val targetGroup = groupId ?: audioRenditions.map { it.groupId }.distinct().singleOrNull() ?: return null
        // 只有带 URI 的条目才需要单独下载；URI 为空的音轨是内嵌在视频流里的
        val external = audioRenditions.filter { it.groupId == targetGroup && !it.uri.isNullOrBlank() }
        if (external.isEmpty()) return null
        return external.firstOrNull { it.isDefault }
            ?: external.firstOrNull { it.autoSelect }
            ?: external.first()
    }

    /** 解析 media playlist：分片、密钥轮换、IV、EXT-X-MAP、直播标记 */
    fun parseMedia(text: String, baseUrl: String): HlsMediaPlaylist {
        val segments = ArrayList<HlsSegment>()
        var initUrl: String? = null
        var keyUrl: String? = null
        var keyIv: ByteArray? = null
        var seq = 0L
        var duration = 0.0
        var isLive = true
        val lines = text.lines()
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE") ->
                    seq = line.substringAfter(':').trim().toLongOrNull() ?: 0L
                line.startsWith("#EXT-X-MAP") -> {
                    val uri = parseAttributes(line)["URI"]
                    if (uri != null) initUrl = resolve(baseUrl, uri)
                }
                line.startsWith("#EXT-X-KEY") -> {
                    val attrs = parseAttributes(line)
                    val method = attrs["METHOD"].orEmpty()
                    val keyFormat = attrs["KEYFORMAT"]
                    if (!keyFormat.isNullOrBlank() && !keyFormat.equals("identity", ignoreCase = true)) {
                        throw ExtractException("这个流用了非 identity 的密钥格式（" + keyFormat + "），暂时解不开")
                    }
                    when {
                        method.equals("NONE", ignoreCase = true) -> {
                            keyUrl = null
                            keyIv = null
                        }
                        method.equals("AES-128", ignoreCase = true) -> {
                            val uri = attrs["URI"]
                            if (uri.isNullOrBlank()) {
                                throw ExtractException("AES-128 加密声明缺少 URI，无法解密分片")
                            }
                            keyUrl = resolve(baseUrl, uri)
                            val ivText = attrs["IV"]
                            if (ivText != null) {
                                keyIv = hexIv(ivText)
                                    ?: throw ExtractException("EXT-X-KEY 的 IV 不合法：" + ivText)
                            } else {
                                keyIv = null
                            }
                        }
                        else -> throw ExtractException("这个流用了 " + method + " 加密，暂时解不开")
                    }
                }
                line.startsWith("#EXT-X-BYTERANGE") ->
                    throw ExtractException("分片用了 EXT-X-BYTERANGE，暂时不支持")
                line.startsWith("#EXTINF") ->
                    duration += line.substringAfter(':').substringBefore(',').toDoubleOrNull() ?: 0.0
                line == "#EXT-X-ENDLIST" -> isLive = false
                line.isNotEmpty() && !line.startsWith("#") -> {
                    segments.add(HlsSegment(resolve(baseUrl, line), keyUrl, keyIv, seq))
                    seq++
                }
            }
            i++
        }
        return HlsMediaPlaylist(segments, initUrl, duration.toInt(), isLive)
    }

    /**
     * 按码率选清晰度（maxHeight>0 时优先限制高度，池子里没有则回退全部）。
     * 带宽未知时用高度兜底，保证不返回比可选更差的档。
     */
    fun pickVariant(variants: List<HlsVariant>, maxHeight: Int): HlsVariant {
        val pool = if (maxHeight > 0) variants.filter { it.height in 1..maxHeight } else variants
        val list = pool.ifEmpty { variants }
        return list.maxByOrNull { if (it.bandwidth > 0) it.bandwidth else it.height.toLong() } ?: variants.first()
    }

    /**
     * 解析 HLS 属性列表：`KEY=VALUE,KEY="带逗号,的值"`。
     * 不能用 `indexOf("IV=")` 之类做子串匹配 —— 带查询参数的 URI 里可能正好包含 `IV=`。
     * 这里按逗号切分并识别引号，引号内的逗号不切。
     */
    fun parseAttributes(line: String): Map<String, String> {
        val colon = line.indexOf(':')
        if (colon < 0) return emptyMap()
        val body = line.substring(colon + 1)
        val out = LinkedHashMap<String, String>()
        var i = 0
        while (i < body.length) {
            while (i < body.length && (body[i] == ',' || body[i].isWhitespace())) i++
            if (i >= body.length) break
            val keyStart = i
            while (i < body.length && body[i] != '=' && body[i] != ',') i++
            if (i >= body.length || body[i] != '=') {
                // 非法片段：跳到下一个逗号重新同步
                while (i < body.length && body[i] != ',') i++
                continue
            }
            val key = body.substring(keyStart, i).trim()
            i++ // 跳过 '='
            while (i < body.length && body[i].isWhitespace()) i++
            val value: String
            if (i < body.length && body[i] == '"') {
                i++
                val valueStart = i
                while (i < body.length && body[i] != '"') i++
                value = body.substring(valueStart, i)
                if (i < body.length) i++ // 跳过右引号
                while (i < body.length && body[i] != ',') i++
            } else {
                val valueStart = i
                while (i < body.length && body[i] != ',') i++
                value = body.substring(valueStart, i).trim()
            }
            if (key.isNotEmpty()) out[key] = value
        }
        return out
    }

    fun resolve(baseUrl: String, ref: String): String = try {
        URI(baseUrl).resolve(ref).toString()
    } catch (e: Exception) {
        ref
    }

    /** 十六进制 IV（0x 前缀可选）转 16 字节；非法返回 null */
    fun hexIv(text: String): ByteArray? {
        val hex = text.trim().removePrefix("0x").removePrefix("0X")
        if (hex.isEmpty() || hex.length > 32) return null
        if (hex.any { it !in "0123456789abcdefABCDEF" }) return null
        return try {
            pad16(BigInteger(hex, 16).toByteArray())
        } catch (e: Exception) {
            null
        }
    }

    /** 没有显式 IV 时按 HLS 规范用分片序号（128 位大端）当 IV */
    fun seqIv(seq: Long): ByteArray = pad16(BigInteger.valueOf(seq).toByteArray())

    fun pad16(src: ByteArray): ByteArray {
        if (src.size == 16) return src
        val out = ByteArray(16)
        if (src.size > 16) {
            System.arraycopy(src, src.size - 16, out, 0, 16)
        } else {
            System.arraycopy(src, 0, out, 16 - src.size, src.size)
        }
        return out
    }
}
