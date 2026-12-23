package me.rerere.highlight

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM before/after decode benchmark on a ~4 KB Prism JSON token payload.
 * Compares the legacy per-token `HighlightTokenSerializer` (with `prettyPrint = true` and
 * intermediate `JsonObject` DOM materialization) against the single-pass streaming
 * `decodeHighlightTokens` parser.
 */
class HighlightTokenDecodeBenchmarkTest {

    private val legacyFormat = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
    }

    private fun build4KbPrismJsonPayload(): String {
        val unitElements = listOf(
            """{"type":"keyword","content":"fun","length":3}""",
            """" """",
            """{"type":"function","content":"process","length":7}""",
            """{"type":"punctuation","content":"(","length":1}""",
            """"input"""",
            """{"type":"operator","content":":","length":1}""",
            """" String"""",
            """{"type":"punctuation","content":")","length":1}""",
            """" {"""",
            """{"type":"comment","content":"// tokenize & decode","length":20}""",
            """"\n    """",
            """{"type":"keyword","content":"val","length":3}""",
            """" msg = """",
            """{"type":"string-literal","content":[{"type":"string","content":"\"Hello, ","length":8},{"type":"interpolation","content":[{"type":"interpolation-punctuation","content":"${'$'}","alias":"punctuation","length":1},{"type":"expression","content":["input"],"length":5}],"length":6},{"type":"string","content":"!\\n\"","length":4}],"alias":"singleline","length":18}""",
            """"\n    """",
            """{"type":"keyword","content":"return","length":6}""",
            """" msg\n"""",
            """{"type":"punctuation","content":"}","length":1}""",
            """"\n"""",
        )

        val sb = StringBuilder(4600)
        sb.append('[')
        var first = true
        while (sb.length < 4096) {
            for (elem in unitElements) {
                if (!first) sb.append(',')
                first = false
                sb.append(elem)
            }
        }
        sb.append(']')
        return sb.toString()
    }

    private fun decodeLegacyPerToken(perElementRaw: List<Any>): List<HighlightToken> {
        val tokens = ArrayList<HighlightToken>(perElementRaw.size)
        for (element in perElementRaw) {
            when (element) {
                is String -> tokens.add(HighlightToken.Plain(content = element))
                is Pair<*, *> -> {
                    val tokenJson = element.second as String
                    tokens.add(
                        legacyFormat.decodeFromString(HighlightTokenSerializer, tokenJson)
                    )
                }
            }
        }
        return tokens
    }

    @Test
    fun benchmark4KbPayload_streamingParserIsFasterAndMatchesLegacy() {
        val payload = build4KbPrismJsonPayload()
        assertTrue("Expected ~4 KB JSON payload, got ${payload.length} bytes", payload.length >= 4096)

        // Pre-split into per-element strings to mirror the old loop's JSON decoding cost
        // (excluding QuickJS JNI stringify overhead, which is also eliminated).
        val rootArray = legacyFormat.parseToJsonElement(payload) as JsonArray
        val perElementRaw: List<Any> = rootArray.map { elem ->
            when (elem) {
                is JsonPrimitive -> elem.content
                is JsonObject -> "token" to elem.toString()
                else -> error("Unexpected element: $elem")
            }
        }

        val expected = decodeLegacyPerToken(perElementRaw)
        val actual = decodeHighlightTokens(payload)
        assertEquals(expected, actual)

        // Warmup
        repeat(200) {
            decodeLegacyPerToken(perElementRaw)
            decodeHighlightTokens(payload)
        }

        val iterations = 1000
        val legacyStartNs = System.nanoTime()
        var legacyCount = 0
        repeat(iterations) {
            legacyCount += decodeLegacyPerToken(perElementRaw).size
        }
        val legacyElapsedNs = System.nanoTime() - legacyStartNs

        val streamingStartNs = System.nanoTime()
        var streamingCount = 0
        repeat(iterations) {
            streamingCount += decodeHighlightTokens(payload).size
        }
        val streamingElapsedNs = System.nanoTime() - streamingStartNs

        assertEquals(legacyCount, streamingCount)

        val legacyUs = legacyElapsedNs / 1000.0 / iterations
        val streamingUs = streamingElapsedNs / 1000.0 / iterations
        val speedup = legacyUs / streamingUs
        println(
            "HighlightTokenDecodeBenchmark (payload=${payload.length} bytes, tokens=${actual.size}, iters=$iterations): " +
                "legacy=%.2f us/op, streaming=%.2f us/op, speedup=%.2fx".format(legacyUs, streamingUs, speedup)
        )
        assertTrue(
            "Expected streaming parser ($streamingUs us/op) to be faster than legacy ($legacyUs us/op)",
            streamingElapsedNs < legacyElapsedNs,
        )
    }
}
