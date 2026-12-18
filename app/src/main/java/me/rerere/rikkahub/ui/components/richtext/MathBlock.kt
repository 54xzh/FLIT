package me.rerere.rikkahub.ui.components.richtext

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.takeOrElse

@Composable
fun MathInline(
    latex: String,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = TextUnit.Unspecified,
    color: Color = Color.Unspecified,
    bold: Boolean? = null,
    inlineLayout: InlineLatexLayout? = null,
) {
    val textStyle = LocalTextStyle.current
    val resolvedColor = color
        .takeOrElse { textStyle.color }
        .takeOrElse { LocalContentColor.current }
    val resolvedFontSize = fontSize
        .takeOrElse { textStyle.fontSize }
        .takeOrElse { MaterialTheme.typography.bodyLarge.fontSize }

    LatexText(
        latex = latex,
        color = resolvedColor,
        fontSize = resolvedFontSize,
        style = textStyle,
        displayMode = LatexDisplayMode.INLINE,
        bold = bold,
        inlineLayout = inlineLayout,
        modifier = modifier,
    )
}

@Composable
fun MathBlock(
    latex: String,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = TextUnit.Unspecified,
    color: Color = Color.Unspecified,
) {
    val textStyle = LocalTextStyle.current
    val resolvedColor = color
        .takeOrElse { textStyle.color }
        .takeOrElse { LocalContentColor.current }
    val resolvedFontSize = fontSize
        .takeOrElse { textStyle.fontSize }
        .takeOrElse { MaterialTheme.typography.bodyLarge.fontSize }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 12.dp, bottom = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            LatexText(
                latex = latex,
                color = resolvedColor,
                fontSize = resolvedFontSize,
                style = textStyle,
                displayMode = LatexDisplayMode.BLOCK,
                bold = false,
            )
        }
    }
}
