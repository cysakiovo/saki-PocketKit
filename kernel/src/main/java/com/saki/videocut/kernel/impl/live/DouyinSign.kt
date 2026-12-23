// SPDX-License-Identifier: AGPL-3.0-only
// Adapted from pure_live (https://github.com/liuchuancong/pure_live), AGPL-3.0.
package com.saki.videocut.kernel.impl.live

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Random
import java.util.concurrent.ThreadLocalRandom

/**
 * 抖音直播请求签名：a_bogus、X-Bogus 与 msToken。
 *
 * Ported from pure_live @ 21a333f (AGPL-3.0):
 *  - lib/shared/platforms/douyin/abogus.dart（SM3 + CryptoUtility + ABogus）
 *  - lib/shared/platforms/douyin/douyin_utils.dart（buildRequestUrl / getMSToken）
 *  - lib/shared/platforms/douyin/douyin_xbogus.dart（X-Bogus）
 *  - lib/shared/platforms/douyin/douyin_request_params.dart（UA / aid 常量）
 *
 * 纯 Kotlin，无 Android 依赖。SM3 按 GB/T 32905 实现（不依赖平台 Provider，Android 上
 * MessageDigest("SM3") 不保证存在）。签名算法逐段对齐 Dart 参考，包括其中
 * `(value & 0xFFFFFFFF) >>> 32` 这种 Dart 特有的恒为 0 的移位语义（[jsShiftRight]）。
 *
 * 实测（2026-12-23）：等价逻辑签出的
 * https://live.douyin.com/webcast/room/web/enter/ 在只带匿名 ttwid cookie 时返回 status_code=0。
 * X-Bogus 参考里只用于弹幕 WebSocket 握手，本平台的房间 / 线路解析不调用它，保留仅为对齐参考。
 */
object DouyinSign {

    /** DouyinRequestParams.kDefaultUserAgent */
    const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

    /** DouyinRequestParams.aidValue */
    const val AID: Long = 6383L

    private const val AID_INT = 6383
    private const val SALT = "cus"
    private const val CHARACTER = "Dkdpgh2ZmsQB80/MfvV36XI1R45-WUAlEixNLwoqYTOPuzKFjJnry79HbGcaStCe"
    private const val CHARACTER2 = "ckdp1h4ZKsUB80/Mfvw36XIgR25+WQAlEi7NLboqYTOPuzmFjJnryx9HVGDaStCe"
    private val CHARACTERS = arrayOf(CHARACTER, CHARACTER2)

    private const val MS_TOKEN_BASE =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789="

    /**
     * 生成一次签名所需的随机 / 环境输入。生产代码用默认值；单测传入固定值以便得到稳定向量。
     */
    class Options(
        val browserFp: String = DouyinSign.browserFingerprint(),
        val nowMs: Long = System.currentTimeMillis(),
        /** 参考里签名结束时间单独再取一次；测试可固定。为 null 时取当前时间。 */
        val endMs: Long? = null,
        val random: Random = ThreadLocalRandom.current()
    )

    /* ------------------------------------------------------------ 入口 */

    /**
     * 等价于参考 DouyinUtils.buildRequestUrl：合并查询参数 → 补公共参数（aid/compress/
     * device_platform/browser_* / msToken）→ 拼 query → 末尾追加 a_bogus。
     *
     * @param msToken 显式 msToken（测试用）；为 null 时优先用 [params] 里的 msToken，否则随机生成
     */
    fun buildRequestUrl(
        baseUrl: String,
        params: Map<String, String>,
        userAgent: String = USER_AGENT,
        msToken: String? = null,
        options: Options = Options()
    ): String {
        val ex = LinkedHashMap<String, String>()
        val query = baseUrl.substringAfter('?', "")
        if (query.isNotEmpty()) {
            for (part in query.split('&')) {
                val idx = part.indexOf('=')
                if (idx <= 0) continue
                ex[decodeQuery(part.substring(0, idx))] = decodeQuery(part.substring(idx + 1))
            }
        }
        ex.putAll(params)
        ex["aid"] = AID.toString()
        ex["compress"] = "gzip"
        ex["device_platform"] = "web"
        ex["browser_language"] = "zh-CN"
        ex["browser_platform"] = "Win32"
        ex["browser_name"] = "Edge"
        ex["browser_version"] = "125.0.0.0"
        if ("msToken" !in ex) {
            ex["msToken"] = msToken ?: newMsToken(options.random)
        }
        val base = baseUrl.substringBefore('?')
        val queryString = ex.entries.joinToString("&") { (k, v) -> encodeUrl(k) + "=" + encodeUrl(v) }
        return base + "?" + abogus(queryString, userAgent, "", options)
    }

    /**
     * 生成 `params&a_bogus=...`（参考 ABogus.generateAbogus(...).first）。
     * [params] 必须是最终发出去的 query string（不含 a_bogus）。
     */
    fun abogus(
        params: String,
        userAgent: String = USER_AGENT,
        body: String = "",
        options: Options = Options()
    ): String = params + "&a_bogus=" + abogusValue(params, userAgent, body, options)

    /** 只返回 a_bogus 的值（参考 generateAbogus(...).second）。 */
    fun abogusValue(
        params: String,
        userAgent: String = USER_AGENT,
        body: String = "",
        options: Options = Options()
    ): String {
        val cu = CryptoUtility()
        val fp = options.browserFp
        val start = options.nowMs

        // 参考：
        // array1 = paramsToArray(paramsToArray(params))  → 内层 sm3(params+"cus")，外层再 sm3
        // array2 = paramsToArray(paramsToArray(body))
        // array3 = paramsToArray(base64(rc4([0,1,14], userAgent), alphabet 1), addSalt: false)
        val array1 = sm3(digestBytes(sm3((params + SALT).toByteArray(Charsets.UTF_8))))
        val array2 = sm3(digestBytes(sm3((body + SALT).toByteArray(Charsets.UTF_8))))
        val uaPlain = IntArray(userAgent.length) { userAgent[it].code }
        val uaCipher = CryptoUtility().rc4(intArrayOf(0, 1, 14), uaPlain)
        val uaBase64 = cu.base64Encode(uaCipher, 1)
        val array3 = sm3(uaBase64.toByteArray(Charsets.UTF_8))

        val end = options.endMs ?: System.currentTimeMillis()

        val abDir = HashMap<Int, Int>()
        abDir[8] = 3
        abDir[18] = 44
        // 19 是参考里的 [1,0,1,0,1]，不参与 sortIndex / sortIndex2，保持缺省 0。
        abDir[66] = 0
        abDir[69] = 0
        abDir[70] = 0
        abDir[71] = 0

        abDir[20] = ((start shr 24) and 0xFFL).toInt()
        abDir[21] = ((start shr 16) and 0xFFL).toInt()
        abDir[22] = ((start shr 8) and 0xFFL).toInt()
        abDir[23] = (start and 0xFFL).toInt()
        abDir[24] = jsShiftRight(start, 32)
        abDir[25] = jsShiftRight(start, 40)

        val optionsArr = intArrayOf(0, 1, 14)
        abDir[26] = (optionsArr[0] shr 24) and 255
        abDir[27] = (optionsArr[0] shr 16) and 255
        abDir[28] = (optionsArr[0] shr 8) and 255
        abDir[29] = optionsArr[0] and 255
        abDir[30] = (optionsArr[1] / 256) and 255
        abDir[31] = optionsArr[1] % 256
        abDir[32] = (optionsArr[1] shr 24) and 255
        abDir[33] = (optionsArr[1] shr 16) and 255
        abDir[34] = (optionsArr[2] shr 24) and 255
        abDir[35] = (optionsArr[2] shr 16) and 255
        abDir[36] = (optionsArr[2] shr 8) and 255
        abDir[37] = optionsArr[2] and 255

        abDir[38] = array1[21]
        abDir[39] = array1[22]
        abDir[40] = array2[21]
        abDir[41] = array2[22]
        abDir[42] = array3[23]
        abDir[43] = array3[24]

        abDir[44] = ((end shr 24) and 0xFFL).toInt()
        abDir[45] = ((end shr 16) and 0xFFL).toInt()
        abDir[46] = ((end shr 8) and 0xFFL).toInt()
        abDir[47] = (end and 0xFFL).toInt()
        abDir[48] = abDir[8] ?: 0
        abDir[49] = jsShiftRight(end, 32)
        abDir[50] = jsShiftRight(end, 40)

        val pageId = 0
        abDir[51] = (pageId shr 24) and 255
        abDir[52] = (pageId shr 16) and 255
        abDir[53] = (pageId shr 8) and 255
        abDir[54] = pageId and 255
        abDir[55] = pageId
        abDir[56] = AID_INT
        abDir[57] = AID_INT and 255
        abDir[58] = (AID_INT shr 8) and 255
        abDir[59] = (AID_INT shr 16) and 255
        abDir[60] = (AID_INT shr 24) and 255

        abDir[64] = fp.length
        abDir[65] = fp.length

        val fpUnits = IntArray(fp.length) { fp[it].code }
        val sortedValues = IntArray(SORT_INDEX.size + fpUnits.size + 1)
        for (i in SORT_INDEX.indices) sortedValues[i] = abDir[SORT_INDEX[i]] ?: 0
        System.arraycopy(fpUnits, 0, sortedValues, SORT_INDEX.size, fpUnits.size)

        var abXor = 0
        for (i in SORT_INDEX2.indices) {
            if (i == 0) {
                abXor = abDir[SORT_INDEX2[i]] ?: 0
            } else {
                abXor = abXor xor (abDir[SORT_INDEX2[i]] ?: 0)
            }
        }
        sortedValues[sortedValues.size - 1] = abXor

        val randomBytes = generateRandomBytes(3, options.random)
        val transformed = cu.transformBytes(sortedValues)
        val abogusBytes = IntArray(randomBytes.size + transformed.size)
        System.arraycopy(randomBytes, 0, abogusBytes, 0, randomBytes.size)
        System.arraycopy(transformed, 0, abogusBytes, randomBytes.size, transformed.size)
        return cu.abogusEncode(abogusBytes, 0)
    }

    /** 参考 getMSToken：184 位 [A-Za-z0-9=] 随机串。 */
    fun newMsToken(random: Random = SecureRandom()): String {
        val sb = StringBuilder(184)
        repeat(184) { sb.append(MS_TOKEN_BASE[random.nextInt(MS_TOKEN_BASE.length)]) }
        return sb.toString()
    }

    /* ------------------------------------------------------------ a_bogus 内部 */

    /** 参考 StringProcessor.jsShiftRight：`(val & 0xFFFFFFFF) >>> n`（n 为 32/40 时恒为 0）。 */
    private fun jsShiftRight(value: Long, n: Int): Int = ((value and 0xFFFFFFFFL) ushr n).toInt()

    /** 参考 BrowserFingerprintGenerator.generateEdgeFingerprint（platform = Win32）。 */
    fun browserFingerprint(random: Random = ThreadLocalRandom.current()): String {
        val innerWidth = 1024 + random.nextInt(1920 - 1024 + 1)
        val innerHeight = 768 + random.nextInt(1080 - 768 + 1)
        val outerWidth = innerWidth + (24 + random.nextInt(32 - 24 + 1))
        val outerHeight = innerHeight + (75 + random.nextInt(90 - 75 + 1))
        val screenX = 0
        val screenY = intArrayOf(0, 30)[random.nextInt(2)]
        val sizeWidth = 1024 + random.nextInt(1920 - 1024 + 1)
        val sizeHeight = 768 + random.nextInt(1080 - 768 + 1)
        val availWidth = 1280 + random.nextInt(1920 - 1280 + 1)
        val availHeight = 800 + random.nextInt(1080 - 800 + 1)
        return listOf(
            innerWidth, innerHeight, outerWidth, outerHeight,
            screenX, screenY, 0, 0, sizeWidth, sizeHeight,
            availWidth, availHeight, innerWidth, innerHeight, 24, 24
        ).joinToString("|") + "|Win32"
    }

    /** 参考 StringProcessor.generateRandomBytes(length: 3) → 12 个字节值。 */
    private fun generateRandomBytes(length: Int, random: Random): IntArray {
        val out = IntArray(length * 4)
        var o = 0
        repeat(length) {
            val rd = random.nextInt(10000)
            val high = jsShiftRight(rd.toLong(), 8)
            out[o++] = ((rd and 255) and 170) or 1
            out[o++] = ((rd and 255) and 85) or 2
            out[o++] = (high and 170) or 5
            out[o++] = (high and 85) or 40
        }
        return out
    }

    private fun decodeQuery(value: String): String =
        runCatching { java.net.URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)

    /** 参考 CryptoUtility：256 字节查表变换 + 自定义字母表 base64 + RC4。 */
    private class CryptoUtility {
        private val big = BIG_ARRAY.copyOf()

        fun transformBytes(data: IntArray): IntArray {
            val out = IntArray(data.size)
            var indexB = big[1]
            var initialValue = 0
            var valueE = 0
            for (index in data.indices) {
                var sumInitial: Int
                if (index == 0) {
                    initialValue = big[indexB]
                    sumInitial = indexB + initialValue
                    big[1] = initialValue
                    big[indexB] = indexB
                } else {
                    sumInitial = initialValue + valueE
                }
                sumInitial %= big.size
                val valueF = big[sumInitial]
                out[index] = data[index] xor valueF
                valueE = big[(index + 2) % big.size]
                sumInitial = (indexB + valueE) % big.size
                initialValue = big[sumInitial]
                big[sumInitial] = big[(index + 2) % big.size]
                big[(index + 2) % big.size] = initialValue
                indexB = sumInitial
            }
            return out
        }

        /** 参考 CryptoUtility.base64Encode(inputString, selectedAlphabet)。输入是字节值 0..255。 */
        fun base64Encode(data: IntArray, selectedAlphabet: Int = 0): String {
            val alphabet = CHARACTERS[selectedAlphabet]
            val bits = StringBuilder(data.size * 8)
            for (b in data) {
                val v = b and 0xFF
                for (shift in 7 downTo 0) bits.append(if (((v shr shift) and 1) == 1) '1' else '0')
            }
            val paddingLength = (6 - bits.length % 6) % 6
            repeat(paddingLength) { bits.append('0') }
            val sb = StringBuilder(bits.length / 6 + 2)
            var i = 0
            while (i < bits.length) {
                val idx = bits.substring(i, i + 6).toInt(2)
                sb.append(alphabet[idx])
                i += 6
            }
            repeat(paddingLength / 2) { sb.append('=') }
            return sb.toString()
        }

        /** 参考 CryptoUtility.abogusEncode。 */
        fun abogusEncode(data: IntArray, alphabetIndex: Int): String {
            val alphabet = CHARACTERS[alphabetIndex]
            val shifts = intArrayOf(18, 12, 6, 0)
            val masks = intArrayOf(0xFC0000, 0x03F000, 0x0FC0, 0x3F)
            val sb = StringBuilder(data.size / 3 * 4 + 4)
            var i = 0
            while (i < data.size) {
                val n: Int = when {
                    i + 2 < data.size -> (data[i] shl 16) or (data[i + 1] shl 8) or data[i + 2]
                    i + 1 < data.size -> (data[i] shl 16) or (data[i + 1] shl 8)
                    else -> data[i] shl 16
                }
                for (j in 0 until 4) {
                    if (shifts[j] == 6 && i + 1 >= data.size) break
                    if (shifts[j] == 0 && i + 2 >= data.size) break
                    sb.append(alphabet[(n and masks[j]) shr shifts[j]])
                }
                i += 3
            }
            repeat((4 - sb.length % 4) % 4) { sb.append('=') }
            return sb.toString()
        }

        /** 参考 CryptoUtility.rc4Encrypt(Uint8List key, String plaintext) → 字节值列表。 */
        fun rc4(key: IntArray, plain: IntArray): IntArray {
            val s = IntArray(256) { it }
            var j = 0
            for (i in 0 until 256) {
                j = (j + s[i] + key[i % key.size]) % 256
                val temp = s[i]
                s[i] = s[j]
                s[j] = temp
            }
            var i = 0
            j = 0
            val out = IntArray(plain.size)
            for (k in plain.indices) {
                i = (i + 1) % 256
                j = (j + s[i]) % 256
                val temp = s[i]
                s[i] = s[j]
                s[j] = temp
                out[k] = plain[k] xor s[(s[i] + s[j]) % 256]
            }
            return out
        }
    }

    /* ------------------------------------------------------------ SM3（GB/T 32905-2016） */

    private val SM3_IV = intArrayOf(
        0x7380166f, 0x4914b2b9, 0x172442d7, 0xda8a0600.toInt(),
        0xa96f30bc.toInt(), 0x163138aa, 0xe38dee4d.toInt(), 0xb0fb0e4e.toInt()
    )

    private fun digestBytes(digest: IntArray): ByteArray = ByteArray(digest.size) { digest[it].toByte() }

    /** 返回 32 字节摘要（IntArray，元素 0..255）。 */
    fun sm3(input: ByteArray): IntArray {
        val bitLen = input.size.toLong() * 8
        val padLen = (56 - (input.size + 1) % 64 + 64) % 64
        val total = input.size + 1 + padLen + 8
        val msg = ByteArray(total)
        System.arraycopy(input, 0, msg, 0, input.size)
        msg[input.size] = 0x80.toByte()
        for (i in 0 until 8) {
            msg[total - 1 - i] = ((bitLen ushr (8 * i)) and 0xFFL).toByte()
        }
        val v = SM3_IV.copyOf()
        val w = IntArray(68)
        val w1 = IntArray(64)
        var off = 0
        while (off < total) {
            for (i in 0 until 16) {
                val p = off + i * 4
                w[i] = ((msg[p].toInt() and 0xFF) shl 24) or
                    ((msg[p + 1].toInt() and 0xFF) shl 16) or
                    ((msg[p + 2].toInt() and 0xFF) shl 8) or
                    (msg[p + 3].toInt() and 0xFF)
            }
            for (j in 16 until 68) {
                w[j] = p1(w[j - 16] xor w[j - 9] xor Integer.rotateLeft(w[j - 3], 15)) xor
                    Integer.rotateLeft(w[j - 13], 7) xor w[j - 6]
            }
            for (j in 0 until 64) w1[j] = w[j] xor w[j + 4]
            var a = v[0]
            var b = v[1]
            var c = v[2]
            var d = v[3]
            var e = v[4]
            var f = v[5]
            var g = v[6]
            var h = v[7]
            for (j in 0 until 64) {
                val t = if (j < 16) 0x79cc4519 else 0x7a879d8a
                val ss1 = Integer.rotateLeft(
                    Integer.rotateLeft(a, 12) + e + Integer.rotateLeft(t, j), 7
                )
                val ss2 = ss1 xor Integer.rotateLeft(a, 12)
                val tt1 = ff(j, a, b, c) + d + ss2 + w1[j]
                val tt2 = gg(j, e, f, g) + h + ss1 + w[j]
                d = c
                c = Integer.rotateLeft(b, 9)
                b = a
                a = tt1
                h = g
                g = Integer.rotateLeft(f, 19)
                f = e
                e = p0(tt2)
            }
            v[0] = v[0] xor a
            v[1] = v[1] xor b
            v[2] = v[2] xor c
            v[3] = v[3] xor d
            v[4] = v[4] xor e
            v[5] = v[5] xor f
            v[6] = v[6] xor g
            v[7] = v[7] xor h
            off += 64
        }
        val out = IntArray(32)
        for (i in 0 until 8) {
            out[i * 4] = (v[i] ushr 24) and 0xFF
            out[i * 4 + 1] = (v[i] ushr 16) and 0xFF
            out[i * 4 + 2] = (v[i] ushr 8) and 0xFF
            out[i * 4 + 3] = v[i] and 0xFF
        }
        return out
    }

    private fun p0(x: Int): Int = x xor Integer.rotateLeft(x, 9) xor Integer.rotateLeft(x, 17)

    private fun p1(x: Int): Int = x xor Integer.rotateLeft(x, 15) xor Integer.rotateLeft(x, 23)

    private fun ff(j: Int, x: Int, y: Int, z: Int): Int =
        if (j < 16) x xor y xor z else (x and y) or (x and z) or (y and z)

    private fun gg(j: Int, x: Int, y: Int, z: Int): Int =
        if (j < 16) x xor y xor z else (x and y) or (x.inv() and z)

    /* ------------------------------------------------------------ X-Bogus（参考 douyin_xbogus.dart） */

    private const val XBOGUS_ALPHABET = "Dkdpgh4ZKsQB80/Mfvw36XI1R25+WUAlEi7NLboqYTOPuzmFjJnryx9HVGcaStCe"
    private const val STANDARD_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private val EMPTY_MD5_BYTES = intArrayOf(0x45, 0x3f)
    private val XBOGUS_LOOKUP = IntArray(128).also { table ->
        for (i in 0 until 64) {
            table[STANDARD_ALPHABET[i].code] = XBOGUS_ALPHABET[i].code
        }
    }

    /**
     * 参考 generateXBogus(msStub, counter)：msStub 为 32 位 md5 hex。
     * 注：Dart 参考里 XBogus 只用于弹幕连接，本平台解析路径不使用。
     */
    fun generateXBogus(msStub: String, counter: Int, random: Random = ThreadLocalRandom.current()): String {
        require(msStub.length == 32) { "msStub must be 32-char md5 hex string" }
        val random1 = random.nextInt(256)
        val random2 = random.nextInt(255)
        val header = 0x40 or (random1 and 0x1F)
        val md5Bytes = md5Last2(msStub)
        val payload = intArrayOf(
            counter and 0x3F,
            0,
            1,
            0x0e,
            EMPTY_MD5_BYTES[0],
            EMPTY_MD5_BYTES[1],
            md5Bytes[0],
            md5Bytes[1],
            random2,
            0
        )
        var checksum = 0
        for (i in 0 until 9) checksum = checksum xor payload[i]
        payload[9] = checksum
        rc4WithKeyByte(random2, payload)
        val finalData = IntArray(12)
        finalData[0] = header
        finalData[1] = random2
        for (i in 0 until 10) finalData[i + 2] = payload[i]
        return xbogusBase64(finalData)
    }

    private fun md5Last2(hex: String): IntArray {
        val bytes = ByteArray(16) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        val digest = MessageDigest.getInstance("MD5").digest(bytes)
        return intArrayOf(digest[14].toInt() and 0xFF, digest[15].toInt() and 0xFF)
    }

    /** 参考 rc4Encrypt(int key, List<int> data)：单字节 key 直接与 s[i] 相加。 */
    private fun rc4WithKeyByte(key: Int, data: IntArray) {
        val s = IntArray(256) { it }
        var j = 0
        for (i in 0 until 256) {
            j = (j + s[i] + key) and 0xFF
            val tmp = s[i]
            s[i] = s[j]
            s[j] = tmp
        }
        var ii = 0
        j = 0
        for (k in data.indices) {
            ii = (ii + 1) and 0xFF
            j = (j + s[ii]) and 0xFF
            val tmp = s[ii]
            s[ii] = s[j]
            s[j] = tmp
            data[k] = data[k] xor s[(s[ii] + s[j]) and 0xFF]
        }
    }

    /** 参考 encodeBase64：标准 base64 索引 → xbogusAlphabet。输入长度需为 3 的倍数。 */
    private fun xbogusBase64(data: IntArray): String {
        val out = StringBuilder(data.size / 3 * 4)
        var i = 0
        while (i + 2 < data.size) {
            val b0 = data[i]
            val b1 = data[i + 1]
            val b2 = data[i + 2]
            out.append(XBOGUS_LOOKUP[STANDARD_ALPHABET[(b0 shr 2) and 0x3F].code].toChar())
            out.append(XBOGUS_LOOKUP[STANDARD_ALPHABET[((b0 shl 4) or (b1 shr 4)) and 0x3F].code].toChar())
            out.append(XBOGUS_LOOKUP[STANDARD_ALPHABET[((b1 shl 2) or (b2 shr 6)) and 0x3F].code].toChar())
            out.append(XBOGUS_LOOKUP[STANDARD_ALPHABET[b2 and 0x3F].code].toChar())
            i += 3
        }
        return out.toString()
    }

    /* ------------------------------------------------------------ 常量表（来自 abogus.dart） */

    private val BIG_ARRAY = intArrayOf(
        121, 243, 55, 234, 103, 36, 47, 228, 30, 231, 106, 6, 115, 95, 78, 101, 250, 207, 198, 50,
        139, 227, 220, 105, 97, 143, 34, 28, 194, 215, 18, 100, 159, 160, 43, 8, 169, 217, 180, 120,
        247, 45, 90, 11, 27, 197, 46, 3, 84, 72, 5, 68, 62, 56, 221, 75, 144, 79, 73, 161,
        178, 81, 64, 187, 134, 117, 186, 118, 16, 241, 130, 71, 89, 147, 122, 129, 65, 40, 88, 150,
        110, 219, 199, 255, 181, 254, 48, 4, 195, 248, 208, 32, 116, 167, 69, 201, 17, 124, 125, 104,
        96, 83, 80, 127, 236, 108, 154, 126, 204, 15, 20, 135, 112, 158, 13, 1, 188, 164, 210, 237,
        222, 98, 212, 77, 253, 42, 170, 202, 26, 22, 29, 182, 251, 10, 173, 152, 58, 138, 54, 141,
        185, 33, 157, 31, 252, 132, 233, 235, 102, 196, 191, 223, 240, 148, 39, 123, 92, 82, 128, 109,
        57, 24, 38, 113, 209, 245, 2, 119, 153, 229, 189, 214, 230, 174, 232, 63, 52, 205, 86, 140,
        66, 175, 111, 171, 246, 133, 238, 193, 99, 60, 74, 91, 225, 51, 76, 37, 145, 211, 166, 151,
        213, 206, 0, 200, 244, 176, 218, 44, 184, 172, 49, 216, 93, 168, 53, 21, 183, 41, 67, 85,
        224, 155, 226, 242, 87, 177, 146, 70, 190, 12, 162, 19, 137, 114, 25, 165, 163, 192, 23, 59,
        9, 94, 179, 107, 35, 7, 142, 131, 239, 203, 149, 136, 61, 249, 14, 156
    )

    private val SORT_INDEX = intArrayOf(
        18, 20, 52, 26, 30, 34, 58, 38, 40, 53, 42, 21, 27, 54, 55, 31, 35, 57, 39, 41, 43, 22, 28, 32, 60,
        36, 23, 29, 33, 37, 44, 45, 59, 46, 47, 48, 49, 50, 24, 25, 65, 66, 70, 71
    )

    private val SORT_INDEX2 = intArrayOf(
        18, 20, 26, 30, 34, 38, 40, 42, 21, 27, 31, 35, 39, 41, 43, 22, 28, 32, 36, 23, 29, 33, 37, 44, 45,
        46, 47, 48, 49, 50, 24, 25, 52, 53, 54, 55, 57, 58, 59, 60, 65, 66, 70, 71
    )
}
