package me.rerere.rikkahub.ui.components.richtext

import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint as AndroidPaint
import android.graphics.Rect
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.takeOrElse
import org.scilab.forge.jlatexmath.TeXConstants
import org.scilab.forge.jlatexmath.TeXFormula
import org.scilab.forge.jlatexmath.TeXIcon
import ru.noties.jlatexmath.awt.AndroidGraphics2D
import ru.noties.jlatexmath.awt.Color as AwColor
import ru.noties.jlatexmath.awt.Font as AwFont
import ru.noties.jlatexmath.awt.Insets
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

enum class LatexDisplayMode {
    INLINE,
    BLOCK,
}

@Immutable
data class LatexMetrics(
    val widthPx: Float,
    val ascentPx: Float,
    val descentPx: Float,
) {
    val heightPx: Float
        get() = ascentPx + descentPx
}

@Immutable
data class InlineLatexLayout(
    val placeholderWidthPx: Float,
    val placeholderHeightPx: Float,
    val horizontalPaddingPx: Float,
    val drawTopOffsetPx: Float,
)

// Computer Modern 数学字体的 x-height 偏小，适当放大以匹配现代无衬线中文字体
internal const val INLINE_MATH_FONT_SCALE = 1.12f

// 独立块级公式放大比例，贴近 ChatGPT 手机端的阅读层级并兼顾长公式左右余量
internal const val BLOCK_MATH_FONT_SCALE = 1.26f

// 轻量光学字重补偿：抵消 Computer Modern 在高分屏上相对中文黑体发细发灰的观感
private const val REGULAR_GLYPH_STROKE_RATIO = 0.018f
private const val BOLD_GLYPH_STROKE_RATIO = 0.008f

private const val DEFAULT_TEXT_CENTER_ABOVE_BASELINE_RATIO = 0.34f
private const val INLINE_HORIZONTAL_PADDING_RATIO = 0.085f
private const val VERTICAL_BLEED_RATIO = 0.025f
private const val BLOCK_HORIZONTAL_BLEED_RATIO = 0.04f

// 尺寸完全由「公式文本 + 模式 + 字重 + 字号」决定；缓存测量结果，避免流式输出时重复排版。
// 只缓存成功的测量——瞬时失败不能被永久记住，否则该公式会一直回退。
private val latexMetricsCache = LruCache<String, LatexMetrics>(512)

internal fun computeTextCenterOffsetAboveBaseline(
    fontSizePx: Float,
    ascentPx: Float? = null,
    descentPx: Float? = null,
): Float {
    if (ascentPx != null && descentPx != null && descentPx > ascentPx) {
        return -(ascentPx + descentPx) / 2f
    }
    return fontSizePx * DEFAULT_TEXT_CENTER_ABOVE_BASELINE_RATIO
}

/**
 * 计算与 Compose `PlaceholderVerticalAlign.TextCenter` 配合的行内公式占位盒与绘制偏移。
 *
 * Compose 会把占位盒的垂直中心对齐到 `baseline - textCenterAboveBaselinePx`，
 * 因此让占位盒围绕 `y = -textCenterAboveBaselinePx` 对称展开，即可把 TeX 基线精确落在文字基线上，
 * 同时完整包住上下标与分式，不发生裁切或上下行重叠。
 */
internal fun computeInlineLatexLayout(
    metrics: LatexMetrics,
    bodyFontSizePx: Float,
    textCenterAboveBaselinePx: Float,
): InlineLatexLayout {
    val safeFontSizePx = bodyFontSizePx.coerceAtLeast(1f)
    val horizontalPaddingPx = max(safeFontSizePx * INLINE_HORIZONTAL_PADDING_RATIO, 1.5f)
    val verticalBleedPx = max(safeFontSizePx * VERTICAL_BLEED_RATIO, 1.5f)

    val paddedAscent = metrics.ascentPx.coerceAtLeast(0f) + verticalBleedPx
    val paddedDescent = metrics.descentPx.coerceAtLeast(0f) + verticalBleedPx
    val halfHeight = max(
        paddedAscent - textCenterAboveBaselinePx,
        paddedDescent + textCenterAboveBaselinePx,
    ).coerceAtLeast(verticalBleedPx)

    val placeholderWidthPx = ceil(metrics.widthPx.coerceAtLeast(0f) + horizontalPaddingPx * 2f)
    val placeholderHeightPx = ceil(halfHeight * 2f)
    val actualHalfHeight = placeholderHeightPx / 2f
    val baselineYInCanvas = actualHalfHeight + textCenterAboveBaselinePx
    val drawTopOffsetPx = baselineYInCanvas - metrics.ascentPx.coerceAtLeast(0f)

    return InlineLatexLayout(
        placeholderWidthPx = placeholderWidthPx,
        placeholderHeightPx = placeholderHeightPx,
        horizontalPaddingPx = horizontalPaddingPx,
        drawTopOffsetPx = drawTopOffsetPx,
    )
}

fun measureLatexMetrics(
    latex: String,
    fontSizePx: Float,
    displayMode: LatexDisplayMode = LatexDisplayMode.INLINE,
    bold: Boolean = false,
): LatexMetrics? {
    if (fontSizePx <= 0f) return null
    val processedLatex = processLatex(latex)
    if (processedLatex.isEmpty()) return null
    val effectiveSizePx = effectiveLatexSizePx(fontSizePx, displayMode)
    val quantizedSizeKey = (effectiveSizePx * 10f).roundToInt()
    val cacheKey = "${displayMode.ordinal}:$bold:$quantizedSizeKey:$processedLatex"
    latexMetricsCache.get(cacheKey)?.let { return it }

    val icon = buildLatexIcon(
        processedLatex = processedLatex,
        texSizePx = effectiveSizePx,
        displayMode = displayMode,
        bold = bold,
        colorArgb = android.graphics.Color.BLACK,
    ) ?: return null

    val metrics = extractLatexMetrics(icon, effectiveSizePx)
    if (metrics.widthPx <= 0f || metrics.heightPx <= 0f) return null
    latexMetricsCache.put(cacheKey, metrics)
    return metrics
}

fun assumeLatexSize(
    latex: String,
    fontSize: Float,
    displayMode: LatexDisplayMode = LatexDisplayMode.INLINE,
    bold: Boolean = false,
): Rect {
    val metrics = measureLatexMetrics(
        latex = latex,
        fontSizePx = fontSize,
        displayMode = displayMode,
        bold = bold,
    ) ?: return Rect(0, 0, 0, 0)
    return Rect(0, 0, ceil(metrics.widthPx).toInt(), ceil(metrics.heightPx).toInt())
}

@Composable
fun LatexText(
    latex: String,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = TextUnit.Unspecified,
    color: Color = Color.Unspecified,
    style: TextStyle = LocalTextStyle.current,
    displayMode: LatexDisplayMode = LatexDisplayMode.BLOCK,
    bold: Boolean? = null,
    inlineLayout: InlineLatexLayout? = null,
) {
    val mergedStyle = style.merge(
        fontSize = fontSize,
        color = color,
    )
    val resolvedFontSize = mergedStyle.fontSize.takeOrElse { 16.sp }
    val resolvedColor = mergedStyle.color.takeOrElse { LocalContentColor.current }
    val resolvedBold = bold ?: ((mergedStyle.fontWeight ?: FontWeight.Normal) >= FontWeight.SemiBold)
    val density = LocalDensity.current

    val processedLatex = remember(latex) { processLatex(latex) }
    val bodyFontSizePx = with(density) { resolvedFontSize.toPx() }
    val effectiveSizePx = effectiveLatexSizePx(bodyFontSizePx, displayMode)
    // 半透明颜色通过 graphicsLayer 统一施加透明度，避免 FILL_AND_STROKE 填充与描边叠加导致透明度发暗
    val opaqueColorArgb = resolvedColor.copy(alpha = 1f).toArgb()
    val alpha = resolvedColor.alpha

    val rendered = remember(processedLatex, effectiveSizePx, displayMode, resolvedBold, opaqueColorArgb) {
        if (processedLatex.isEmpty() || effectiveSizePx <= 0f) {
            null
        } else {
            val icon = buildLatexIcon(
                processedLatex = processedLatex,
                texSizePx = effectiveSizePx,
                displayMode = displayMode,
                bold = resolvedBold,
                colorArgb = opaqueColorArgb,
            )
            if (icon != null) {
                val metrics = extractLatexMetrics(icon, effectiveSizePx)
                if (metrics.widthPx > 0f && metrics.heightPx > 0f) {
                    RenderedLatexIcon(
                        icon = icon,
                        metrics = metrics,
                        graphics2D = WeightedLatexGraphics2D(
                            glyphStrokeRatio = if (resolvedBold) {
                                BOLD_GLYPH_STROKE_RATIO
                            } else {
                                REGULAR_GLYPH_STROKE_RATIO
                            }
                        ),
                    )
                } else {
                    null
                }
            } else {
                null
            }
        }
    }

    if (rendered != null) {
        val horizontalBleedPx = inlineLayout?.horizontalPaddingPx
            ?: max(
                bodyFontSizePx * if (displayMode == LatexDisplayMode.BLOCK) {
                    BLOCK_HORIZONTAL_BLEED_RATIO
                } else {
                    INLINE_HORIZONTAL_PADDING_RATIO
                },
                1.5f,
            )
        val verticalBleedPx = max(bodyFontSizePx * VERTICAL_BLEED_RATIO, 1.5f)
        val canvasWidthPx = inlineLayout?.placeholderWidthPx
            ?: ceil(rendered.metrics.widthPx + horizontalBleedPx * 2f)
        val canvasHeightPx = inlineLayout?.placeholderHeightPx
            ?: ceil(rendered.metrics.heightPx + verticalBleedPx * 2f)
        val drawLeftPx = horizontalBleedPx
        val drawTopPx = inlineLayout?.drawTopOffsetPx ?: verticalBleedPx
        val backgroundColor = mergedStyle.background

        val alphaModifier = if (alpha < 0.999f) {
            Modifier.graphicsLayer { this.alpha = alpha }
        } else {
            Modifier
        }

        with(density) {
            Canvas(
                modifier = modifier
                    .then(alphaModifier)
                    .size(
                        width = canvasWidthPx.toDp(),
                        height = canvasHeightPx.toDp(),
                    )
            ) {
                if (backgroundColor != Color.Unspecified && backgroundColor != Color.Transparent) {
                    drawRect(color = backgroundColor)
                }
                val nativeCanvas = drawContext.canvas.nativeCanvas
                val saveCount = nativeCanvas.save()
                try {
                    nativeCanvas.translate(drawLeftPx, drawTopPx)
                    rendered.graphics2D.setCanvas(nativeCanvas)
                    rendered.icon.paintIcon(null, rendered.graphics2D, 0, 0)
                } finally {
                    nativeCanvas.restoreToCount(saveCount)
                }
            }
        }
    } else {
        Text(
            text = latex,
            style = mergedStyle.copy(color = resolvedColor),
            modifier = modifier,
        )
    }
}

private data class RenderedLatexIcon(
    val icon: TeXIcon,
    val metrics: LatexMetrics,
    val graphics2D: WeightedLatexGraphics2D,
)

private fun effectiveLatexSizePx(fontSizePx: Float, displayMode: LatexDisplayMode): Float {
    val scale = when (displayMode) {
        LatexDisplayMode.INLINE -> INLINE_MATH_FONT_SCALE
        LatexDisplayMode.BLOCK -> BLOCK_MATH_FONT_SCALE
    }
    return fontSizePx * scale
}

private fun buildLatexIcon(
    processedLatex: String,
    texSizePx: Float,
    displayMode: LatexDisplayMode,
    bold: Boolean,
    colorArgb: Int,
): TeXIcon? {
    return runCatching {
        val texStyle = when (displayMode) {
            LatexDisplayMode.INLINE -> TeXConstants.STYLE_TEXT
            LatexDisplayMode.BLOCK -> TeXConstants.STYLE_DISPLAY
        }
        val formula = TeXFormula(processedLatex)
        val builder = formula.TeXIconBuilder()
            .setStyle(texStyle)
            .setSize(texSizePx)
            .setTrueValues(true)
            .setFGColor(AwColor(colorArgb))
        if (bold) {
            builder.setType(TeXFormula.BOLD)
        }
        builder.build().apply {
            // 明确关闭 TeXIcon 默认强加的 0.18 * size 四周留白，由外层精确控制边距与基线
            setInsets(Insets(0, 0, 0, 0), true)
        }
    }.getOrNull()
}

private fun extractLatexMetrics(icon: TeXIcon, texSizePx: Float): LatexMetrics {
    val box = icon.box
    return LatexMetrics(
        widthPx = (box.width * texSizePx).coerceAtLeast(0f),
        ascentPx = (box.height * texSizePx).coerceAtLeast(0f),
        descentPx = (box.depth * texSizePx).coerceAtLeast(0f),
    )
}

/**
 * 复用 AndroidGraphics2D 的几何/变换实现，只增强字形绘制：
 * 开启亚像素抗锯齿并附加微弱圆角描边，使较细的 Computer Modern 数学字体在手机屏幕上与中文黑体视觉协调。
 */
private class WeightedLatexGraphics2D(
    private val glyphStrokeRatio: Float,
) : AndroidGraphics2D() {
    private var activeCanvas: AndroidCanvas? = null
    private var activeFont: AwFont? = null
    private val textPaint = AndroidPaint(
        AndroidPaint.ANTI_ALIAS_FLAG or AndroidPaint.SUBPIXEL_TEXT_FLAG
    ).apply {
        color = android.graphics.Color.BLACK
        strokeCap = AndroidPaint.Cap.ROUND
        strokeJoin = AndroidPaint.Join.ROUND
    }

    override fun setCanvas(canvas: AndroidCanvas) {
        activeCanvas = canvas
        super.setCanvas(canvas)
    }

    override fun setColor(color: AwColor?) {
        if (color != null) {
            textPaint.color = color.colorInt
            super.setColor(color)
        }
    }

    override fun setFont(font: AwFont?) {
        activeFont = font
        super.setFont(font)
    }

    override fun drawChars(data: CharArray, offset: Int, length: Int, x: Int, y: Int) {
        val canvas = activeCanvas ?: return
        val font = activeFont
        if (font != null) {
            textPaint.typeface = font.typeface()
            textPaint.textSize = font.size()
        }
        val strokeWidth = if (glyphStrokeRatio > 0f) textPaint.textSize * glyphStrokeRatio else 0f
        if (strokeWidth > 0f) {
            textPaint.style = AndroidPaint.Style.FILL_AND_STROKE
            textPaint.strokeWidth = strokeWidth
        } else {
            textPaint.style = AndroidPaint.Style.FILL
        }
        canvas.drawText(data, offset, length, x.toFloat(), y.toFloat(), textPaint)
    }
}

private val inlineDollarRegex = Regex("""^\$(.*?)\$""", RegexOption.DOT_MATCHES_ALL)
private val displayDollarRegex = Regex("""^\$\$(.*?)\$\$""", RegexOption.DOT_MATCHES_ALL)
private val inlineParenRegex = Regex("""^\\\((.*?)\\\)""", RegexOption.DOT_MATCHES_ALL)
private val displayBracketRegex = Regex("""^\\\[(.*?)\\\]""", RegexOption.DOT_MATCHES_ALL)

internal fun processLatex(latex: String): String {
    val trimmed = latex.trim()
    return when {
        displayDollarRegex.matches(trimmed) ->
            displayDollarRegex.find(trimmed)?.groupValues?.get(1)?.trim() ?: trimmed

        inlineDollarRegex.matches(trimmed) ->
            inlineDollarRegex.find(trimmed)?.groupValues?.get(1)?.trim() ?: trimmed

        displayBracketRegex.matches(trimmed) ->
            displayBracketRegex.find(trimmed)?.groupValues?.get(1)?.trim() ?: trimmed

        inlineParenRegex.matches(trimmed) ->
            inlineParenRegex.find(trimmed)?.groupValues?.get(1)?.trim() ?: trimmed

        else -> trimmed
    }
}
