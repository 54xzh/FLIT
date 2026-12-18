package me.rerere.rikkahub.ui.components.richtext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LatexLayoutTest {

    @Test
    fun processLatexStripsSupportedDelimiters() {
        assertEquals("x^2 + y^2", processLatex("\$x^2 + y^2\$"))
        assertEquals("\\frac{1}{x}", processLatex("\$\$ \\frac{1}{x} \$\$"))
        assertEquals("y = ux", processLatex("\\( y = ux \\)"))
        assertEquals("y' = u + xu'", processLatex("\\[\ny' = u + xu'\n\\]"))
        assertEquals("u'", processLatex("  u'  "))
    }

    @Test
    fun textCenterOffsetUsesExactFontMetricsWhenAvailable() {
        val centerOffset = computeTextCenterOffsetAboveBaseline(
            fontSizePx = 48f,
            ascentPx = -44f,
            descentPx = 12f,
        )
        assertEquals(16f, centerOffset, 0.001f)
    }

    @Test
    fun textCenterOffsetFallsBackGracefullyWhenMetricsUnavailable() {
        val centerOffset = computeTextCenterOffsetAboveBaseline(
            fontSizePx = 50f,
            ascentPx = null,
            descentPx = null,
        )
        assertEquals(17f, centerOffset, 0.001f)
    }

    @Test
    fun inlineLayoutAlignsTexBaselineWithComposeTextCenterAcrossFormulaShapes() {
        val bodyFontSizePx = 48f
        val textAscentPx = -44f
        val textDescentPx = 12f
        val centerAboveBaseline = computeTextCenterOffsetAboveBaseline(
            fontSizePx = bodyFontSizePx,
            ascentPx = textAscentPx,
            descentPx = textDescentPx,
        )
        val samples = listOf(
            // x（纯基线上方）
            LatexMetrics(widthPx = 28f, ascentPx = 22f, descentPx = 0f),
            // x^2（带上标）
            LatexMetrics(widthPx = 46f, ascentPx = 41f, descentPx = 0f),
            // y^2（同时带上标与下伸部）
            LatexMetrics(widthPx = 46f, ascentPx = 41f, descentPx = 11f),
            // \frac{y}{x}（较高行内分式）
            LatexMetrics(widthPx = 36f, ascentPx = 48f, descentPx = 28f),
            // -（极矮符号）
            LatexMetrics(widthPx = 24f, ascentPx = 10f, descentPx = 0f),
        )

        samples.forEach { metrics ->
            val layout = computeInlineLatexLayout(
                metrics = metrics,
                bodyFontSizePx = bodyFontSizePx,
                textCenterAboveBaselinePx = centerAboveBaseline,
            )

            // Compose PlaceholderVerticalAlign.TextCenter 把占位盒顶部放在：
            // top = baseline + (textAscent + textDescent - placeholderHeight) / 2
            //     = baseline - centerAboveBaseline - placeholderHeight / 2
            val baseline = 100f
            val placeholderTop = baseline - centerAboveBaseline - layout.placeholderHeightPx / 2f
            val texBaselineInLine = placeholderTop + layout.drawTopOffsetPx + metrics.ascentPx

            assertEquals(baseline, texBaselineInLine, 0.001f)
            assertTrue("Top ink should stay inside placeholder", layout.drawTopOffsetPx > 0f)
            assertTrue(
                "Bottom ink should stay inside placeholder",
                layout.drawTopOffsetPx + metrics.heightPx < layout.placeholderHeightPx,
            )
            assertTrue(
                "Horizontal padding should stay tight (< 0.12 * bodyFontSize)",
                layout.horizontalPaddingPx < bodyFontSizePx * 0.12f,
            )
            assertTrue(
                "Placeholder width should include left & right padding",
                layout.placeholderWidthPx >= metrics.widthPx + layout.horizontalPaddingPx * 2f,
            )
        }
    }
}
