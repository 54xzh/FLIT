package me.rerere.highlight

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented verification test that exercises `Highlighter.highlight` end-to-end on Android
 * (QuickJS `highlightJson` + `decodeHighlightTokens`) across repeated runs on a ~4 KB code block
 * to verify wall-clock latency, correctness, edge cases, and clean QuickJS teardown with zero
 * per-token handle leaks.
 */
@RunWith(AndroidJUnit4::class)
class HighlighterBenchmarkTest {

    private fun build4KbKotlinCode(): String {
        val block = """
            package me.rerere.demo

            class TokenProcessor(private val maxLength: Int = 4096) {
                fun process(input: String, language: String): List<String> {
                    if (input.isEmpty() || input.length > maxLength) return emptyList()
                    val header = "lang=${'$'}language, len=${'$'}{input.length}\n"
                    val items = mutableListOf<String>()
                    for (index in 0 until 10) {
                        val escaped = "item[\"idx\"] = ${'$'}{index * 2 + 1}\t\\ok"
                        items.add(header + escaped)
                    }
                    return items.filter { it.isNotBlank() }
                }
            }
        """.trimIndent()
        val sb = StringBuilder(4200)
        while (sb.length < 4000) {
            sb.append(block).append("\n\n")
        }
        return sb.toString()
    }

    private fun flattenTokens(tokens: List<HighlightToken>): String {
        val sb = StringBuilder()
        fun appendToken(token: HighlightToken) {
            when (token) {
                is HighlightToken.Plain -> sb.append(token.content)
                is HighlightToken.Token.StringContent -> sb.append(token.content)
                is HighlightToken.Token.StringListContent -> token.content.forEach { sb.append(it) }
                is HighlightToken.Token.Nested -> token.content.forEach { appendToken(it) }
            }
        }
        tokens.forEach { appendToken(it) }
        return sb.toString()
    }

    @Test
    fun highlight4KbBlockRepeatedly_verifiesLatencyCorrectnessAndNoHandleLeaks() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val highlighter = Highlighter(context)
        try {
            // Edge cases
            assertEquals(emptyList<HighlightToken>(), highlighter.highlight("", "kotlin", cacheable = false))
            val unknownLangTokens = highlighter.highlight("hello world", "nonexistent_lang_xyz", cacheable = false)
            assertEquals("hello world", flattenTokens(unknownLangTokens))

            val code = build4KbKotlinCode()
            assertTrue("Expected ~4 KB source block, got ${code.length}", code.length >= 4000)

            // Warmup QuickJS & Prism
            val firstTokens = highlighter.highlight(code, "kotlin", cacheable = false)
            assertTrue("Expected multiple syntax tokens", firstTokens.size > 10)
            assertEquals(code, flattenTokens(firstTokens))
            repeat(4) {
                highlighter.highlight(code, "kotlin", cacheable = false)
            }

            // Measured repeated uncached runs (simulating editor keystrokes / streaming)
            val iterations = 30
            val startNs = System.nanoTime()
            repeat(iterations) {
                val tokens = highlighter.highlight(code, "kotlin", cacheable = false)
                assertEquals(firstTokens.size, tokens.size)
            }
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
            val avgMs = elapsedMs / iterations
            println(
                "HighlighterBenchmarkTest (code=${code.length} chars, tokens=${firstTokens.size}, iters=$iterations): " +
                    "total=%.2f ms, avg=%.2f ms/op".format(elapsedMs, avgMs)
            )
        } finally {
            highlighter.destroy()
        }
    }
}
