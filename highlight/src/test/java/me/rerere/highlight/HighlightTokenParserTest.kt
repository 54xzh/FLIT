package me.rerere.highlight

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HighlightTokenParserTest {

    private val legacyJson = Json {
        ignoreUnknownKeys = true
    }

    private fun decodeWithLegacySerializer(json: String): List<HighlightToken> {
        val root = legacyJson.parseToJsonElement(json) as JsonArray
        return root.map { element ->
            when (element) {
                is JsonPrimitive -> {
                    require(element.isString) { "Expected string primitive" }
                    HighlightToken.Plain(content = element.content)
                }
                is JsonObject -> legacyJson.decodeFromJsonElement(HighlightTokenSerializer, element)
                else -> error("Unexpected element: $element")
            }
        }
    }

    @Test
    fun emptyArray_returnsEmptyList() {
        assertEquals(emptyList<HighlightToken>(), decodeHighlightTokens("[]"))
        assertEquals(emptyList<HighlightToken>(), decodeHighlightTokens("  [ \n\t ]  "))
    }

    @Test
    fun plainStrings_areDecodedAsPlainTokens() {
        val json = """["hello", " ", "world\n"]"""
        val expected = listOf(
            HighlightToken.Plain("hello"),
            HighlightToken.Plain(" "),
            HighlightToken.Plain("world\n"),
        )
        assertEquals(expected, decodeHighlightTokens(json))
        assertEquals(decodeWithLegacySerializer(json), decodeHighlightTokens(json))
    }

    @Test
    fun flatTokens_areDecodedAsStringContent() {
        val json = """[
            {"type":"keyword","content":"val","length":3},
            " x = ",
            {"type":"number","content":"42","length":2}
        ]"""
        val expected = listOf(
            HighlightToken.Token.StringContent(content = "val", type = "keyword", length = 3),
            HighlightToken.Plain(" x = "),
            HighlightToken.Token.StringContent(content = "42", type = "number", length = 2),
        )
        assertEquals(expected, decodeHighlightTokens(json))
        assertEquals(decodeWithLegacySerializer(json), decodeHighlightTokens(json))
    }

    @Test
    fun nestedTokens_inheritParentTypeAndLengthForStringParts() {
        val json = """[
            {
                "type": "string-literal",
                "content": [
                    {"type": "string", "content": "\"Hello, ", "length": 8},
                    "plain-part",
                    {
                        "type": "interpolation",
                        "content": [
                            {"type": "interpolation-punctuation", "content": "${'$'}", "alias": "punctuation", "length": 1},
                            {"type": "expression", "content": ["name"], "length": 4}
                        ],
                        "length": 5
                    }
                ],
                "alias": "singleline",
                "length": 27
            }
        ]"""
        val expected = listOf(
            HighlightToken.Token.Nested(
                content = listOf(
                    HighlightToken.Token.StringContent(content = "\"Hello, ", type = "string", length = 8),
                    HighlightToken.Token.StringContent(content = "plain-part", type = "string-literal", length = 27),
                    HighlightToken.Token.Nested(
                        content = listOf(
                            HighlightToken.Token.StringContent(
                                content = "$",
                                type = "interpolation-punctuation",
                                length = 1,
                            ),
                            HighlightToken.Token.Nested(
                                content = listOf(
                                    HighlightToken.Token.StringContent(
                                        content = "name",
                                        type = "expression",
                                        length = 4,
                                    )
                                ),
                                type = "expression",
                                length = 4,
                            ),
                        ),
                        type = "interpolation",
                        length = 5,
                    ),
                ),
                type = "string-literal",
                length = 27,
            )
        )
        assertEquals(expected, decodeHighlightTokens(json))
        assertEquals(decodeWithLegacySerializer(json), decodeHighlightTokens(json))
    }

    @Test
    fun jsonEscapes_areUnescapedCorrectly() {
        val json = """[
            "quote:\" backslash:\\ slash:\/ backspace:\b formfeed:\f newline:\n cr:\r tab:\t unicode:\u0041\u4E2D\uD83D\uDE00",
            {"type":"string","content":"line1\n\t\"quoted\"\\end\u0021","length":20}
        ]"""
        val tokens = decodeHighlightTokens(json)
        assertEquals(
            HighlightToken.Plain("quote:\" backslash:\\ slash:/ backspace:\b formfeed:\u000C newline:\n cr:\r tab:\t unicode:A中😀"),
            tokens[0],
        )
        assertEquals(
            HighlightToken.Token.StringContent(
                content = "line1\n\t\"quoted\"\\end!",
                type = "string",
                length = 20,
            ),
            tokens[1],
        )
        assertEquals(decodeWithLegacySerializer(json), tokens)
    }

    @Test
    fun unknownFields_areSkippedAcrossAllJsonTypes() {
        val json = """[
            {
                "alias": ["class-name", "maybe-class-name"],
                "greedy": true,
                "nestedMeta": {"flag": false, "empty": null, "score": -12.34e+2, "arr": [1, "a", {}]},
                "type": "keyword",
                "content": "class",
                "length": 5,
                "trailing": null
            }
        ]"""
        val expected = listOf(
            HighlightToken.Token.StringContent(content = "class", type = "keyword", length = 5)
        )
        assertEquals(expected, decodeHighlightTokens(json))
        assertEquals(decodeWithLegacySerializer(json), decodeHighlightTokens(json))
    }

    @Test
    fun reorderedObjectKeys_preserveParentTypeAndLengthOnNestedStrings() {
        val json = """[
            {
                "content": [
                    "before",
                    {"length": 1, "content": "!", "type": "punctuation"},
                    "after"
                ],
                "length": 13,
                "type": "template-string"
            }
        ]"""
        val expected = listOf(
            HighlightToken.Token.Nested(
                content = listOf(
                    HighlightToken.Token.StringContent(content = "before", type = "template-string", length = 13),
                    HighlightToken.Token.StringContent(content = "!", type = "punctuation", length = 1),
                    HighlightToken.Token.StringContent(content = "after", type = "template-string", length = 13),
                ),
                type = "template-string",
                length = 13,
            )
        )
        assertEquals(expected, decodeHighlightTokens(json))
        assertEquals(decodeWithLegacySerializer(json), decodeHighlightTokens(json))
    }

    @Test
    fun representativePrismOutputs_matchHighlightTokenSerializerExactly() {
        val samples = listOf(
            // Real Prism Kotlin output
            """[{"type":"keyword","content":"package","length":7}," demo\n",{"type":"keyword","content":"fun","length":3}," ",{"type":"function","content":"greet","length":5},{"type":"punctuation","content":"(","length":1},"name",{"type":"operator","content":":","length":1}," String",{"type":"punctuation","content":")","length":1},{"type":"operator","content":":","length":1}," String ",{"type":"punctuation","content":"{","length":1},"\n    ",{"type":"comment","content":"// Say hello","length":12},"\n    ",{"type":"keyword","content":"val","length":3}," msg ",{"type":"operator","content":"=","length":1}," ",{"type":"string-literal","content":[{"type":"string","content":"\"Hello, ","length":8},{"type":"interpolation","content":[{"type":"interpolation-punctuation","content":"${'$'}","alias":"punctuation","length":1},{"type":"expression","content":["name"],"length":4}],"length":5},{"type":"string","content":"!\\n\"","length":4}],"alias":"singleline","length":17},"\n    ",{"type":"keyword","content":"return","length":6}," msg\n",{"type":"punctuation","content":"}","length":1}]""",
            // Real Prism HTML/markup output
            """[{"type":"tag","content":[{"type":"tag","content":[{"type":"punctuation","content":"<","length":1},"div"],"length":4}," ",{"type":"attr-name","content":["class"],"length":5},{"type":"attr-value","content":[{"type":"punctuation","content":"=","alias":"attr-equals","length":1},{"type":"punctuation","content":"\"","length":1},"card",{"type":"punctuation","content":"\"","length":1}],"length":7}," ",{"type":"attr-name","content":["data-id"],"length":7},{"type":"attr-value","content":[{"type":"punctuation","content":"=","alias":"attr-equals","length":1},{"type":"punctuation","content":"\"","length":1},"42",{"type":"punctuation","content":"\"","length":1}],"length":5},{"type":"punctuation","content":">","length":1}],"length":31},{"type":"comment","content":"<!-- comment -->","length":16},{"type":"tag","content":[{"type":"tag","content":[{"type":"punctuation","content":"<","length":1},"span"],"length":5},{"type":"punctuation","content":">","length":1}],"length":6},"Hello ",{"type":"entity","content":"&amp;","alias":"named-entity","length":5}," world",{"type":"tag","content":[{"type":"tag","content":[{"type":"punctuation","content":"</","length":2},"span"],"length":6},{"type":"punctuation","content":">","length":1}],"length":7},{"type":"tag","content":[{"type":"tag","content":[{"type":"punctuation","content":"</","length":2},"div"],"length":5},{"type":"punctuation","content":">","length":1}],"length":6}]""",
            // Real Prism JavaScript output
            """[{"type":"keyword","content":"const","length":5}," ",{"type":"function-variable","content":["greet"],"alias":"function","length":5}," ",{"type":"operator","content":"=","length":1}," ",{"type":"punctuation","content":"(","length":1},{"type":"parameter","content":["name"],"length":4},{"type":"punctuation","content":")","length":1}," ",{"type":"arrow","content":"=>","alias":"operator","length":2}," ",{"type":"template-string","content":[{"type":"template-punctuation","content":"`","alias":"string","length":1},{"type":"string","content":"Hello, ","length":7},{"type":"interpolation","content":[{"type":"interpolation-punctuation","content":"${'$'}{","alias":"punctuation","length":2},"name",{"type":"interpolation-punctuation","content":"}","alias":"punctuation","length":1}],"length":7},{"type":"string","content":"!","length":1},{"type":"template-punctuation","content":"`","alias":"string","length":1}],"length":17},{"type":"punctuation","content":";","length":1}," ",{"type":"comment","content":"// ok","length":5},"\n",{"type":"keyword","content":"export","alias":"module","length":6}," ",{"type":"keyword","content":"default","alias":"module","length":7}," greet",{"type":"punctuation","content":";","length":1}]""",
        )

        samples.forEach { sample ->
            val actual = decodeHighlightTokens(sample)
            val expected = decodeWithLegacySerializer(sample)
            assertEquals(expected, actual)
            assertTrue(actual.isNotEmpty())
        }
    }

    @Test
    fun malformedPayloads_throwException() {
        val invalidPayloads = listOf(
            "",
            "{}",
            """"not-an-array"""",
            "123",
            "[123]",
            "[null]",
            "[true]",
            "[[]]",
            """["a",]""",
            """[] trailing""",
            """["unterminated""",
            """["bad\escape"]""",
            """["bad\u123Z"]""",
            """[{"content":"x","length":1}]""", // missing type
            """[{"type":"keyword","content":"x"}]""", // missing length
            """[{"type":"keyword","length":1}]""", // missing content
            """[{"type":"keyword","content":"x","length":"1"}]""", // non-int length
            """[{"type":"keyword","content":"x","length":1.5}]""", // float length
            """[{"type":"keyword","content":123,"length":1}]""", // non-string/array content
            """[{"type":"keyword","content":[123],"length":1}]""", // invalid nested part
            """[{"type":123,"content":"x","length":1}]""", // non-string type
            """[{"type":"keyword","content":"x","length":1,} ]""", // trailing comma in object
        )

        invalidPayloads.forEach { payload ->
            assertThrows("Expected exception for payload: $payload", Exception::class.java) {
                decodeHighlightTokens(payload)
            }
        }
    }
}
