package com.huangguo.drama.data.remote

import com.huangguo.drama.comic.ComicExporter
import com.huangguo.drama.comic.ComicRegionMaskCompositor
import com.huangguo.drama.media.moveFileAtomically
import kotlinx.serialization.json.JsonObject
import okhttp3.ResponseBody
import okio.Buffer
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.UUID

// Only image responses get this allowance. Non-image metadata stays small even on chunked transfers.
private const val MAX_METADATA = 2L * 1024 * 1024
private const val MAX_ENVELOPE = IMAGE_LIMIT * 4 / 3 + MAX_METADATA

/**
 * The endpoint requests one picture. Stream its Base64 string into a private staging file and
 * retain the JSON envelope for the normal parser. Only a marker at data[0].b64_json or
 * data[0].url can authorize publishing that file, never an arbitrary nested field.
 */
class ImageResponseReader(private val staged: File) {
    private val marker = UUID.randomUUID().toString()

    fun read(body: ResponseBody): String {
        if (body.contentLength() > MAX_ENVELOPE) throw ResponseTooLargeException("生图响应超过上限")
        val input = body.source()
        val json = Buffer()
        var count = 0L
        fun next(): Int {
            if (++count > MAX_ENVELOPE) throw ResponseTooLargeException("生图响应超过上限")
            return input.readByte().toInt() and 255
        }
        var lastString = ""
        var afterColon = false
        var extracted = false
        val containerStack = ArrayDeque<JsonFrame>()
        while (!input.exhausted()) {
            if (json.size >= MAX_METADATA) throw ResponseTooLargeException("生图响应元数据超过上限")
            val c = next()
            json.writeByte(c)
            if (c != '"'.code) {
                updateJsonFrames(containerStack, c, lastString, afterColon)
                if (!c.toChar().isWhitespace()) afterColon = c == ':'.code
                if (c == ','.code || c == ']'.code || c == '}'.code) lastString = ""
                continue
            }
            val atData0Field = isData0ImageField(containerStack, lastString)
            val inline = afterColon && !extracted && atData0Field && (lastString == "b64_json" ||
                (lastString == "url" && input.request(5) && input.peek().readUtf8(5).equals("data:", true)))
            afterColon = false
            if (inline && input.request(1) && input.buffer[0].toInt() != '"'.code) {
                decodeString(::next)
                extracted = true
                json.writeUtf8(marker).writeByte('"'.code)
                lastString = ""
                continue
            }
            val token = Buffer()
            while (true) {
                val ch = next()
                if (ch == '"'.code) break
                token.writeByte(ch)
                if (ch == '\\'.code) token.writeByte(next())
                if (token.size + json.size >= MAX_METADATA) throw ResponseTooLargeException("生图响应元数据超过上限")
            }
            lastString = if (token.size <= 10) token.clone().readUtf8() else ""
            json.writeAll(token)
            json.writeByte('"'.code)
        }
        return json.readUtf8()
    }

    private data class JsonFrame(val isArray: Boolean, var arrayIndex: Int = 0, val keyName: String = "")

    private fun updateJsonFrames(stack: ArrayDeque<JsonFrame>, c: Int, lastString: String, afterColon: Boolean) {
        when (c) {
            '{'.code -> stack.addLast(JsonFrame(isArray = false, keyName = if (afterColon) lastString else ""))
            '['.code -> stack.addLast(JsonFrame(isArray = true, arrayIndex = 0, keyName = if (afterColon) lastString else ""))
            '}'.code, ']'.code -> if (stack.isNotEmpty()) stack.removeLast()
            ','.code -> stack.lastOrNull()?.let { if (it.isArray) it.arrayIndex++ }
        }
    }

    private fun isData0ImageField(stack: ArrayDeque<JsonFrame>, fieldKey: String): Boolean {
        if (fieldKey != "b64_json" && fieldKey != "url") return false
        if (stack.size != 3) return false
        val root = stack[0]
        val dataArr = stack[1]
        val itemObj = stack[2]
        return !root.isArray && dataArr.isArray && dataArr.keyName == "data" && !itemObj.isArray && dataArr.arrayIndex == 0
    }

    private inline fun decodeString(next: () -> Int) {
        val encoded = ByteArray(16 * 1024)
        val decoded = ByteArray(encoded.size / 4 * 3)
        val decoder = Base64.getDecoder()
        var used = 0
        var bytes = 0L
        var padded = false
        staged.outputStream().use { output ->
            while (true) {
                var ch = next()
                if (ch == '\\'.code) {
                    ch = when (val escaped = next()) {
                        '/'.code -> '/'.code
                        'n'.code, 'r'.code, 't'.code -> continue
                        'u'.code -> {
                            var code = 0
                            repeat(4) { code = code * 16 + (next().toChar().digitToIntOrNull(16) ?: throw IOException("无效的图片转义")) }
                            code
                        }
                        else -> throw IOException("无效的图片转义：$escaped")
                    }
                } else if (ch == '"'.code) {
                    if (used == 0) break
                    val tail = try { decoder.decode(encoded.copyOf(used)) } catch (_: IllegalArgumentException) {
                        throw IOException("Base64 图片解码失败")
                    }
                    if (bytes + tail.size > IMAGE_LIMIT) throw ResponseTooLargeException("图片超过 32 MiB 上限")
                    output.write(tail)
                    break
                }
                if (ch == ' '.code) continue
                if (ch == '-'.code) ch = '+'.code
                if (ch == '_'.code) ch = '/'.code
                if (ch !in 0..127 || padded) throw IOException("Base64 图片格式无效")
                if (ch == ','.code && bytes == 0L && used in 12..256) {
                    val prefix = String(encoded, 0, used, Charsets.US_ASCII)
                    if (prefix.startsWith("data:", true) && prefix.endsWith(";base64", true)) {
                        used = 0
                        continue
                    }
                }
                encoded[used++] = ch.toByte()
                if (used == encoded.size) {
                    val length = try { decoder.decode(encoded, decoded) } catch (_: IllegalArgumentException) {
                        throw IOException("Base64 图片解码失败")
                    }
                    padded = length < decoded.size
                    bytes += length
                    if (bytes > IMAGE_LIMIT) throw ResponseTooLargeException("图片超过 32 MiB 上限")
                    output.write(decoded, 0, length)
                    used = 0
                }
            }
        }
    }

    /** Return a CDN URL only when the response did not already contain the image. */
    fun resolve(response: HttpCallResult, output: File): String {
        val json = response.parsedJson as? JsonObject ?: throw AdapterException(response.code, "生图接口未返回 JSON 对象")
        fun field(path: String) = JsonPathExtractor.extractString(json, path).trim()
        for (path in listOf("data[0].error", "error")) {
            val reason = listOf(field("$path.code"), field("$path.message")).filter(String::isNotBlank).distinct()
            if (reason.isNotEmpty()) throw AdapterException(response.code, "生图失败：${reason.joinToString("：").take(512)}")
        }
        val url = field("data[0].url")
        if (url == marker || field("data[0].b64_json") == marker) {
            publishImage(staged, output)
            return ""
        }
        if (url.isBlank()) throw AdapterException(response.code, "生图响应缺少 data[0].url 或 data[0].b64_json")
        return url
    }
}

internal fun publishImage(staged: File, output: File) {
    if (!ComicExporter.isDecodableImage(staged)) throw AdapterException(200, "生图结果不是可解码的图片，未覆盖原图")
    if (output.extension.equals("png", true) && ComicExporter.imageExtension(staged) != "png") {
        if (!ComicRegionMaskCompositor.convertToPng(staged, output)) throw AdapterException(200, "生图结果无法转换为 PNG")
    } else moveFileAtomically(staged, output)
}
