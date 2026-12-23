package me.rerere.highlight

import android.content.Context
import com.whl.quickjs.android.QuickJSLoader
import com.whl.quickjs.wrapper.QuickJSContext
import com.whl.quickjs.wrapper.QuickJSObject
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.highlight.HighlightToken.Token.StringContent
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class Highlighter(ctx: Context) {
    private val executor = Executors.newSingleThreadExecutor()

    // 高亮结果缓存：消息滚出屏幕再滚回来时（组合被销毁重建）直接复用，
    // 避免重新走 JS 引擎 + JSON 解析。按代码长度计权，总量封顶防止无界增长。
    private val resultCache = object : android.util.LruCache<String, List<HighlightToken>>(256 * 1024) {
        override fun sizeOf(key: String, value: List<HighlightToken>): Int = key.length.coerceAtLeast(1)
    }

    init {
        executor.submit {
            QuickJSLoader.init()

            context // init context
        }
    }

    private val script: String by lazy {
        ctx.resources.openRawResource(R.raw.prism).use {
            it.bufferedReader().readText()
        }
    }

    private val context: QuickJSContext by lazy {
        QuickJSContext.create().also {
            it.evaluate(script)
            it.evaluate(HIGHLIGHT_JSON_WRAPPER)
        }
    }

    private val highlightFn by lazy {
        context.globalObject.getJSFunction("highlightJson")
    }

    // 移除已知为流式中间态的缓存条目（键不存在时为空操作）
    fun evictCached(code: String, language: String) {
        resultCache.remove(cacheKey(code, language))
    }

    // 语言名用长度前缀编码，保证 (language, code) 到键的映射无歧义
    private fun cacheKey(code: String, language: String): String =
        "${language.length}:$language$code"

    /**
     * @param cacheable 编辑器逐键高亮等一次性场景传 false，避免把大量瞬时文本挤进缓存
     */
    suspend fun highlight(code: String, language: String, cacheable: Boolean = true): List<HighlightToken> {
        if (code.isEmpty()) {
            return emptyList()
        }
        val cacheKey = cacheKey(code, language)
        if (cacheable) {
            resultCache.get(cacheKey)?.let { return it }
        }
        return suspendCancellableCoroutine { continuation ->
            executor.submit {
                runCatching {
                    val result = highlightFn.call(code, language)
                    if (result !is String) {
                        if (result is QuickJSObject) {
                            result.release()
                        }
                        throw IllegalArgumentException("highlight result must be a JSON string")
                    }
                    val tokens = decodeHighlightTokens(result)
                    if (cacheable) {
                        resultCache.put(cacheKey, tokens)
                    }
                    if (continuation.isActive) {
                        continuation.resume(tokens)
                    }
                }.onFailure {
                    it.printStackTrace()
                    if (continuation.isActive) {
                        continuation.resumeWithException(it)
                    }
                }
            }
        }
    }

    fun destroy() {
        context.destroy()
    }
}

private const val HIGHLIGHT_JSON_WRAPPER = """
function highlightJson(code, lang) {
  const tokens = highlight(code, lang);
  if (!Array.isArray(tokens)) {
    throw new Error("highlight result must be an array");
  }
  return JSON.stringify(tokens);
}
"""

private val format by lazy {
    Json {
        ignoreUnknownKeys = true
    }
}

internal fun decodeHighlightTokens(json: String): List<HighlightToken> =
    HighlightTokenJsonParser(json).parseTopLevelArray()

private class HighlightTokenJsonParser(private val json: String) {
    private val len = json.length
    private var pos = 0
    private val stringBuffer = StringBuilder()

    fun parseTopLevelArray(): List<HighlightToken> {
        skipWhitespace()
        expectChar('[')
        skipWhitespace()
        if (pos < len && json[pos] == ']') {
            pos++
            skipWhitespace()
            ensureEnd()
            return emptyList()
        }

        val tokens = ArrayList<HighlightToken>()
        while (true) {
            skipWhitespace()
            when (peekChar()) {
                '"' -> tokens.add(HighlightToken.Plain(content = parseString()))
                '{' -> tokens.add(parseTokenObject(depth = 1))
                else -> fail("Unexpected token element at index $pos")
            }
            skipWhitespace()
            when (peekChar()) {
                ',' -> pos++
                ']' -> {
                    pos++
                    break
                }
                else -> fail("Expected ',' or ']' at index $pos")
            }
        }
        skipWhitespace()
        ensureEnd()
        return tokens
    }

    private fun parseTokenObject(depth: Int): HighlightToken.Token {
        checkDepth(depth)
        expectChar('{')
        skipWhitespace()

        var type: String? = null
        var length: Int? = null
        var stringContent: String? = null
        var nestedParts: ArrayList<Any>? = null

        if (pos < len && json[pos] == '}') {
            pos++
        } else {
            while (true) {
                skipWhitespace()
                val key = parseString()
                skipWhitespace()
                expectChar(':')
                skipWhitespace()

                when (key) {
                    "type" -> type = parseString()
                    "length" -> length = parseInt()
                    "content" -> {
                        when (peekChar()) {
                            '"' -> {
                                stringContent = parseString()
                                nestedParts = null
                            }
                            '[' -> {
                                nestedParts = parseNestedContentArray(depth + 1)
                                stringContent = null
                            }
                            else -> fail("Unknown content type at index $pos")
                        }
                    }
                    else -> skipValue(depth + 1)
                }

                skipWhitespace()
                when (peekChar()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        break
                    }
                    else -> fail("Expected ',' or '}' at index $pos")
                }
            }
        }

        val resolvedType = type ?: error("Missing type field in HighlightToken.Token")
        val resolvedLength = length ?: error("Missing length field in HighlightToken.Token")

        stringContent?.let {
            return HighlightToken.Token.StringContent(
                content = it,
                type = resolvedType,
                length = resolvedLength,
            )
        }

        val rawParts = nestedParts ?: error("Missing content field in HighlightToken.Token")
        val nestedContent = ArrayList<HighlightToken.Token>(rawParts.size)
        for (i in 0 until rawParts.size) {
            when (val part = rawParts[i]) {
                is String -> nestedContent.add(
                    HighlightToken.Token.StringContent(
                        content = part,
                        type = resolvedType,
                        length = resolvedLength,
                    )
                )
                is HighlightToken.Token -> nestedContent.add(part)
            }
        }
        return HighlightToken.Token.Nested(
            content = nestedContent,
            type = resolvedType,
            length = resolvedLength,
        )
    }

    private fun parseNestedContentArray(depth: Int): ArrayList<Any> {
        checkDepth(depth)
        expectChar('[')
        skipWhitespace()

        val parts = ArrayList<Any>()
        if (pos < len && json[pos] == ']') {
            pos++
            return parts
        }

        while (true) {
            skipWhitespace()
            when (peekChar()) {
                '"' -> parts.add(parseString())
                '{' -> parts.add(parseTokenObject(depth + 1))
                else -> fail("Unknown content part type at index $pos")
            }
            skipWhitespace()
            when (peekChar()) {
                ',' -> pos++
                ']' -> {
                    pos++
                    break
                }
                else -> fail("Expected ',' or ']' at index $pos")
            }
        }
        return parts
    }

    private fun parseString(): String {
        expectChar('"')
        val start = pos
        while (pos < len) {
            val c = json[pos]
            if (c == '"') {
                val result = json.substring(start, pos)
                pos++
                return result
            }
            if (c == '\\') {
                break
            }
            if (c < '\u0020') {
                fail("Unescaped control character in string at index $pos")
            }
            pos++
        }
        if (pos >= len) {
            fail("Unterminated string")
        }

        stringBuffer.setLength(0)
        stringBuffer.append(json, start, pos)
        while (pos < len) {
            val c = json[pos++]
            when (c) {
                '"' -> return stringBuffer.toString()
                '\\' -> {
                    if (pos >= len) {
                        fail("Unterminated escape sequence")
                    }
                    when (val esc = json[pos++]) {
                        '"', '\\', '/' -> stringBuffer.append(esc)
                        'b' -> stringBuffer.append('\b')
                        'f' -> stringBuffer.append('\u000C')
                        'n' -> stringBuffer.append('\n')
                        'r' -> stringBuffer.append('\r')
                        't' -> stringBuffer.append('\t')
                        'u' -> stringBuffer.append(parseUnicodeEscape())
                        else -> fail("Invalid escape character '\\$esc' at index ${pos - 1}")
                    }
                }
                else -> {
                    if (c < '\u0020') {
                        fail("Unescaped control character in string at index ${pos - 1}")
                    }
                    stringBuffer.append(c)
                }
            }
        }
        fail("Unterminated string")
    }

    private fun parseUnicodeEscape(): Char {
        if (pos + 4 > len) {
            fail("Truncated unicode escape at index $pos")
        }
        var code = 0
        for (i in 0 until 4) {
            val digit = hexDigitValue(json[pos++])
            if (digit < 0) {
                fail("Invalid hex digit in unicode escape at index ${pos - 1}")
            }
            code = (code shl 4) or digit
        }
        return code.toChar()
    }

    private fun parseInt(): Int {
        if (pos >= len) {
            fail("Unexpected end of JSON while reading integer")
        }
        val negative = json[pos] == '-'
        if (negative) {
            pos++
        }
        if (pos >= len || json[pos] !in '0'..'9') {
            fail("Expected integer at index $pos")
        }
        if (json[pos] == '0' && pos + 1 < len && json[pos + 1] in '0'..'9') {
            fail("Leading zeros are not allowed in JSON numbers at index $pos")
        }
        var value = 0L
        while (pos < len && json[pos] in '0'..'9') {
            value = value * 10 + (json[pos] - '0')
            if ((!negative && value > Int.MAX_VALUE) || (negative && -value < Int.MIN_VALUE)) {
                fail("Integer overflow at index $pos")
            }
            pos++
        }
        if (pos < len && (json[pos] == '.' || json[pos] == 'e' || json[pos] == 'E')) {
            fail("Expected integer, found floating-point number at index $pos")
        }
        return if (negative) (-value).toInt() else value.toInt()
    }

    private fun skipValue(depth: Int) {
        checkDepth(depth)
        skipWhitespace()
        when (peekChar()) {
            '"' -> skipString()
            '{' -> skipObject(depth + 1)
            '[' -> skipArray(depth + 1)
            't' -> expectLiteral("true")
            'f' -> expectLiteral("false")
            'n' -> expectLiteral("null")
            '-', in '0'..'9' -> skipNumber()
            else -> fail("Unexpected JSON value at index $pos")
        }
    }

    private fun skipString() {
        expectChar('"')
        while (pos < len) {
            val c = json[pos++]
            when (c) {
                '"' -> return
                '\\' -> {
                    if (pos >= len) {
                        fail("Unterminated escape sequence")
                    }
                    when (val esc = json[pos++]) {
                        '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> Unit
                        'u' -> parseUnicodeEscape()
                        else -> fail("Invalid escape character '\\$esc' at index ${pos - 1}")
                    }
                }
                else -> {
                    if (c < '\u0020') {
                        fail("Unescaped control character in string at index ${pos - 1}")
                    }
                }
            }
        }
        fail("Unterminated string")
    }

    private fun skipObject(depth: Int) {
        checkDepth(depth)
        expectChar('{')
        skipWhitespace()
        if (pos < len && json[pos] == '}') {
            pos++
            return
        }
        while (true) {
            skipWhitespace()
            skipString()
            skipWhitespace()
            expectChar(':')
            skipValue(depth + 1)
            skipWhitespace()
            when (peekChar()) {
                ',' -> pos++
                '}' -> {
                    pos++
                    return
                }
                else -> fail("Expected ',' or '}' at index $pos")
            }
        }
    }

    private fun skipArray(depth: Int) {
        checkDepth(depth)
        expectChar('[')
        skipWhitespace()
        if (pos < len && json[pos] == ']') {
            pos++
            return
        }
        while (true) {
            skipValue(depth + 1)
            skipWhitespace()
            when (peekChar()) {
                ',' -> pos++
                ']' -> {
                    pos++
                    return
                }
                else -> fail("Expected ',' or ']' at index $pos")
            }
        }
    }

    private fun skipNumber() {
        if (pos < len && json[pos] == '-') {
            pos++
        }
        if (pos >= len || json[pos] !in '0'..'9') {
            fail("Invalid number at index $pos")
        }
        if (json[pos] == '0') {
            pos++
            if (pos < len && json[pos] in '0'..'9') {
                fail("Leading zeros are not allowed in JSON numbers at index $pos")
            }
        } else {
            while (pos < len && json[pos] in '0'..'9') {
                pos++
            }
        }
        if (pos < len && json[pos] == '.') {
            pos++
            if (pos >= len || json[pos] !in '0'..'9') {
                fail("Expected digit after decimal point at index $pos")
            }
            while (pos < len && json[pos] in '0'..'9') {
                pos++
            }
        }
        if (pos < len && (json[pos] == 'e' || json[pos] == 'E')) {
            pos++
            if (pos < len && (json[pos] == '+' || json[pos] == '-')) {
                pos++
            }
            if (pos >= len || json[pos] !in '0'..'9') {
                fail("Expected digit in exponent at index $pos")
            }
            while (pos < len && json[pos] in '0'..'9') {
                pos++
            }
        }
    }

    private fun expectLiteral(literal: String) {
        if (!json.regionMatches(pos, literal, 0, literal.length)) {
            fail("Expected '$literal' at index $pos")
        }
        pos += literal.length
    }

    private fun skipWhitespace() {
        while (pos < len) {
            when (json[pos]) {
                ' ', '\t', '\n', '\r' -> pos++
                else -> return
            }
        }
    }

    private fun peekChar(): Char {
        if (pos >= len) {
            fail("Unexpected end of JSON")
        }
        return json[pos]
    }

    private fun expectChar(expected: Char) {
        if (pos >= len || json[pos] != expected) {
            fail("Expected '$expected' at index $pos")
        }
        pos++
    }

    private fun ensureEnd() {
        if (pos != len) {
            fail("Unexpected trailing character '${json[pos]}' at index $pos")
        }
    }

    private fun checkDepth(depth: Int) {
        if (depth > MAX_DEPTH) {
            fail("Maximum JSON nesting depth ($MAX_DEPTH) exceeded")
        }
    }

    private fun hexDigitValue(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }

    private fun fail(message: String): Nothing {
        throw IllegalArgumentException(message)
    }

    private companion object {
        const val MAX_DEPTH = 256
    }
}

sealed class HighlightToken {
    data class Plain(
        val content: String,
    ) : HighlightToken()

    @Serializable
    sealed class Token() : HighlightToken() {
        @Serializable
        data class StringContent(
            val content: String,
            val type: String,
            val length: Int,
        ) : Token()

        @Serializable
        data class StringListContent(
            val content: List<String>,
            val type: String,
            val length: Int,
        ) : Token()

        @Serializable
        data class Nested(
            val content: List<Token>,
            val type: String,
            val length: Int,
        ) : Token()
    }
}

object HighlightTokenSerializer : KSerializer<HighlightToken.Token> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("HighlightToken.Token")

    override fun serialize(
        encoder: Encoder,
        value: HighlightToken.Token
    ) {
        // not used
    }

    override fun deserialize(decoder: Decoder): HighlightToken.Token {
        val jsonDecoder = decoder as JsonDecoder
        val jsonObject = jsonDecoder.decodeJsonElement().jsonObject
        val type = jsonObject["type"]?.jsonPrimitive?.content
            ?: error("Missing type field in HighlightToken.Token")
        val length = jsonObject["length"]?.jsonPrimitive?.int
            ?: error("Missing length field in HighlightToken.Token")
        val content = jsonObject["content"]
            ?: error("Missing content field in HighlightToken.Token")

        return when (content) {
            is JsonArray -> {
                val nestedContent = arrayListOf<HighlightToken.Token>()

                content.forEach { part ->
                    if (part is JsonPrimitive) {
                        nestedContent += StringContent(
                            content = part.content,
                            type = type,
                            length = length,
                        )
                    } else if (part is JsonObject) {
                        nestedContent += format.decodeFromJsonElement(
                            HighlightTokenSerializer,
                            part
                        )
                    } else {
                        error("unknown content part type: $content / $part")
                    }
                }

                HighlightToken.Token.Nested(
                    content = nestedContent,
                    type = type,
                    length = length,
                )
            }

            is JsonPrimitive -> {
                val stringContent = content.content
                HighlightToken.Token.StringContent(
                    content = stringContent,
                    type = type,
                    length = length,
                )
            }

            else -> error("Unknown content type: ${content::class.java.name}")
        }
    }
}
