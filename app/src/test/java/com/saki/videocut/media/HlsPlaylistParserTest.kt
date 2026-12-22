package com.saki.videocut.media

import com.saki.videocut.extract.ExtractException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * HLS master / media 播放列表解析单测（纯 JVM，不联网）。
 * 重点覆盖：独立音轨解析与默认轨选择、AES-128 密钥 / IV、fMP4 init、属性里带逗号的 URI。
 */
class HlsPlaylistParserTest {

    private val base = "https://example.com/hls/master.m3u8"

    private val masterWithAudio = """
        #EXTM3U
        #EXT-X-VERSION:6
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="English",LANGUAGE="en",DEFAULT=YES,AUTOSELECT=YES,CHANNELS="2",URI="audio/en.m3u8"
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Japanese",LANGUAGE="ja",DEFAULT=NO,AUTOSELECT=YES,URI="audio/ja.m3u8"
        #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360,CODECS="avc1.4d401e,mp4a.40.2",AUDIO="aud"
        video/360p.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1920x1080,CODECS="avc1.640028,mp4a.40.2",AUDIO="aud"
        video/1080p.m3u8
    """.trimIndent()

    @Test
    fun masterWithSeparateAudioSelectsDefaultTrack() {
        val master = HlsPlaylistParser.parseMaster(masterWithAudio, base)
        assertEquals(2, master.variants.size)
        assertEquals(2, master.audioRenditions.size)

        val best = master.variants.maxByOrNull { it.bandwidth }!!
        assertEquals("https://example.com/hls/video/1080p.m3u8", best.url)
        // RESOLUTION=1920x1080：HlsVariant.height 是垂直分辨率 1080，不是宽度
        assertEquals(1080, best.height)
        assertEquals("aud", best.audioGroupId)

        val audio = best.audio
        assertNotNull(audio)
        // DEFAULT=YES 的 English 被选中，而不是 AUTOSELECT=YES 的 Japanese 或第一条
        assertEquals("https://example.com/hls/audio/en.m3u8", audio?.uri)
        assertEquals("en", audio?.language)
        assertEquals("English", audio?.name)
        assertTrue(audio?.isDefault == true)
        assertEquals("2", audio?.channels)
    }

    @Test
    fun masterWithoutExternalAudioHasNullAudio() {
        val text = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=1280x720,CODECS="avc1.4d401e,mp4a.40.2"
            video/muxed.m3u8
        """.trimIndent()
        val master = HlsPlaylistParser.parseMaster(text, base)
        assertEquals(1, master.variants.size)
        assertTrue(master.audioRenditions.isEmpty())
        assertNull(master.variants.first().audio)
        assertEquals("https://example.com/hls/video/muxed.m3u8", master.variants.first().url)
    }

    @Test
    fun separateAudioGroupsAreMatchedByStreamInfAudioAttribute() {
        val text = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="one",NAME="One",LANGUAGE="en",DEFAULT=YES,AUTOSELECT=YES,URI="audio/one.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="two",NAME="Two",LANGUAGE="ja",DEFAULT=NO,AUTOSELECT=YES,URI="audio/two.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=1280x720,AUDIO="one"
            video/one.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1920x1080,AUDIO="two"
            video/two.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=3000000,RESOLUTION=2560x1440
            video/no-audio.m3u8
        """.trimIndent()
        val master = HlsPlaylistParser.parseMaster(text, base)
        assertEquals(3, master.variants.size)
        val one = master.variants.first { it.url.endsWith("video/one.m3u8") }
        val two = master.variants.first { it.url.endsWith("video/two.m3u8") }
        val none = master.variants.first { it.url.endsWith("video/no-audio.m3u8") }
        assertEquals("https://example.com/hls/audio/one.m3u8", one.audio?.uri)
        assertEquals("https://example.com/hls/audio/two.m3u8", two.audio?.uri)
        // 有多个音轨组但没声明 AUDIO 属性：不猜，返回 null（不把其他组音轨硬塞进来）
        assertNull(none.audio)
    }

    @Test
    fun singleAudioGroupIsUsedWhenStreamInfOmitsAudioAttribute() {
        // 部分站点的 master 带了独立音轨组却漏写 AUDIO 属性，容错选唯一音轨组的默认轨，避免无声视频
        val text = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Main",LANGUAGE="zh",DEFAULT=YES,AUTOSELECT=YES,URI="audio/main.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=1280x720
            video/main.m3u8
        """.trimIndent()
        val master = HlsPlaylistParser.parseMaster(text, base)
        assertEquals("https://example.com/hls/audio/main.m3u8", master.variants.single().audio?.uri)
    }

    @Test
    fun audioSelectionPrefersDefaultThenAutoSelectThenFirstExternal() {
        val auto = HlsAudioRendition("g", "Auto", "en", "https://e/auto.m3u8", isDefault = false, autoSelect = true)
        val default = HlsAudioRendition("g", "Default", "zh", "https://e/default.m3u8", isDefault = true, autoSelect = true)
        val first = HlsAudioRendition("g", "First", "ja", "https://e/first.m3u8", isDefault = false, autoSelect = false)

        assertEquals("https://e/default.m3u8", HlsPlaylistParser.pickAudio(listOf(auto, first, default), "g")?.uri)
        assertEquals("https://e/auto.m3u8", HlsPlaylistParser.pickAudio(listOf(first, auto), "g")?.uri)
        // 既不是 DEFAULT 也不是 AUTOSELECT：为不出现无声视频，兜底取第一条有 URI 的音轨
        assertEquals("https://e/first.m3u8", HlsPlaylistParser.pickAudio(listOf(first), "g")?.uri)
        // 只有内嵌音轨（URI 为空）时不需要单独下载
        val inBand = HlsAudioRendition("g", "InBand", "en", null, isDefault = true, autoSelect = true)
        assertNull(HlsPlaylistParser.pickAudio(listOf(inBand), "g"))
        // 组 ID 对不上时不乱选
        assertNull(HlsPlaylistParser.pickAudio(listOf(default), "other"))
        assertNull(HlsPlaylistParser.pickAudio(emptyList(), "g"))
    }

    @Test
    fun mediaPlaylistParsesKeyRotationIvMapAndSequence() {
        val text = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-TARGETDURATION:6
            #EXT-X-MEDIA-SEQUENCE:42
            #EXT-X-MAP:URI="init.mp4"
            #EXT-X-KEY:METHOD=AES-128,URI="key.bin?x=1,IV=dead",IV=0x0000000000000000000000000000ABCD
            #EXTINF:4.0,
            seg0.m4s
            #EXTINF:3.5,
            seg1.m4s
            #EXT-X-KEY:METHOD=NONE
            #EXTINF:2.0,
            seg2.m4s
            #EXT-X-ENDLIST
        """.trimIndent()
        val media = HlsPlaylistParser.parseMedia(text, base)
        assertEquals(3, media.segments.size)
        assertEquals("https://example.com/hls/init.mp4", media.initUrl)
        assertEquals(9, media.durationSec)
        assertFalse(media.isLive)

        assertEquals(42L, media.segments[0].seq)
        assertEquals(43L, media.segments[1].seq)
        assertEquals(44L, media.segments[2].seq)
        assertEquals("https://example.com/hls/seg0.m4s", media.segments[0].url)

        // URI 带逗号且带 "IV=" 子串时，属性解析不能被 indexOf("IV=") 截断
        assertEquals("https://example.com/hls/key.bin?x=1,IV=dead", media.segments[0].keyUrl)
        assertEquals("https://example.com/hls/key.bin?x=1,IV=dead", media.segments[1].keyUrl)
        val iv = media.segments[0].iv
        assertNotNull(iv)
        assertEquals(16, iv!!.size)
        assertEquals(0xAB, iv[14].toInt() and 0xFF)
        assertEquals(0xCD, iv[15].toInt() and 0xFF)

        // KEY:METHOD=NONE 之后不再加密
        assertNull(media.segments[2].keyUrl)
        assertNull(media.segments[2].iv)
    }

    @Test
    fun mediaPlaylistWithoutEndlistIsLive() {
        val text = """
            #EXTM3U
            #EXT-X-TARGETDURATION:4
            #EXTINF:4.0,
            live0.ts
        """.trimIndent()
        val media = HlsPlaylistParser.parseMedia(text, base)
        assertTrue(media.isLive)
        assertEquals(1, media.segments.size)
    }

    @Test
    fun mediaPlaylistRejectsUnsupportedEncryptionAndByteRange() {
        val sampleAes = """
            #EXTM3U
            #EXT-X-KEY:METHOD=SAMPLE-AES,URI="key.bin"
            #EXTINF:4.0,
            seg0.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val e1 = assertThrows(ExtractException::class.java) {
            HlsPlaylistParser.parseMedia(sampleAes, base)
        }
        assertTrue(e1.message.orEmpty().contains("SAMPLE-AES"))

        val byteRange = """
            #EXTM3U
            #EXT-X-BYTERANGE:1000@0
            #EXTINF:4.0,
            seg0.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val e2 = assertThrows(ExtractException::class.java) {
            HlsPlaylistParser.parseMedia(byteRange, base)
        }
        assertTrue(e2.message.orEmpty().contains("BYTERANGE"))
    }

    @Test
    fun mediaPlaylistRejectsInvalidIv() {
        val text = """
            #EXTM3U
            #EXT-X-KEY:METHOD=AES-128,URI="key.bin",IV=0xZZZZ
            #EXTINF:4.0,
            seg0.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val e = assertThrows(ExtractException::class.java) {
            HlsPlaylistParser.parseMedia(text, base)
        }
        assertTrue(e.message.orEmpty().contains("IV"))
    }

    @Test
    fun attributeParserHandlesQuotedCommasAndEquals() {
        val attrs = HlsPlaylistParser.parseAttributes(
            "#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1920x1080,CODECS=\"avc1.640028,mp4a.40.2\",AUDIO=\"aud\""
        )
        assertEquals("2500000", attrs["BANDWIDTH"])
        assertEquals("1920x1080", attrs["RESOLUTION"])
        assertEquals("avc1.640028,mp4a.40.2", attrs["CODECS"])
        assertEquals("aud", attrs["AUDIO"])

        val key = HlsPlaylistParser.parseAttributes(
            "#EXT-X-KEY:METHOD=AES-128,URI=\"https://e/key?a=1,b=2\",IV=0x01"
        )
        assertEquals("AES-128", key["METHOD"])
        assertEquals("https://e/key?a=1,b=2", key["URI"])
        assertEquals("0x01", key["IV"])
    }

    @Test
    fun ivAndSequenceHelpersProduce16ByteBigEndian() {
        val fromHex = HlsPlaylistParser.hexIv("0xABCD")
        assertNotNull(fromHex)
        assertEquals(16, fromHex!!.size)
        assertEquals(0xAB, fromHex[14].toInt() and 0xFF)
        assertEquals(0xCD, fromHex[15].toInt() and 0xFF)

        val fromSeq = HlsPlaylistParser.seqIv(258)
        assertEquals(16, fromSeq.size)
        assertEquals(0x01, fromSeq[14].toInt() and 0xFF)
        assertEquals(0x02, fromSeq[15].toInt() and 0xFF)
    }

    @Test
    fun picksVariantByBandwidthWithinMaxHeight() {
        val master = HlsPlaylistParser.parseMaster(masterWithAudio, base)
        val limited = HlsPlaylistParser.pickVariant(master.variants, 720)
        assertEquals(360, limited.height)
        val unrestricted = HlsPlaylistParser.pickVariant(master.variants, 0)
        assertEquals(1080, unrestricted.height)
        // 限制高度没有可用档时回退到全部清晰度
        val fallback = HlsPlaylistParser.pickVariant(master.variants, 240)
        assertEquals(1080, fallback.height)
    }
}
