package me.rerere.rikkahub.ui.components.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.ui.hooks.HapticPattern
import me.rerere.rikkahub.ui.hooks.rememberPremiumHaptics
import me.rerere.rikkahub.ui.theme.AppShapes

internal val ListSelectableItemContentPadding = 8.dp

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ListSelectableItem(
    isSelected: Boolean,
    onSelectChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit
) {
    // 非多选且未选中态（聊天页日常浏览）跳过交互监听与两套弹簧动画状态，减少每条消息的组合开销
    if (!enabled && !isSelected) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .padding(
                    horizontal = ListSelectableItemContentPadding,
                    vertical = ListSelectableItemContentPadding,
                ),
        ) {
            content()
        }
        return
    }

    val haptics = rememberPremiumHaptics()
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    // Physics: Standard spring for scale (Golden Standard)
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.95f else 1f,
        animationSpec = spring(
            dampingRatio = 0.5f,
            stiffness = 400f
        ),
        label = "item_scale"
    )

    // Physics: Background color animation
    val backgroundColor by animateColorAsState(
        targetValue = if (isSelected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
        } else {
            Color.Transparent
        },
        animationSpec = spring(
            dampingRatio = 0.5f,
            stiffness = 400f
        ),
        label = "item_bg_color"
    )

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .combinedClickable(
                interactionSource = interactionSource,
                indication = null, // Custom scale indication used instead
                enabled = enabled,
                onClick = {
                    haptics.perform(HapticPattern.Pop)
                    onSelectChange(!isSelected)
                }
            ),
        shape = AppShapes.ListItem,
        color = backgroundColor,
    ) {
        Row(
            modifier = Modifier
                .padding(
                    horizontal = ListSelectableItemContentPadding,
                    vertical = ListSelectableItemContentPadding,
                )
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically // Center vertically
        ) {
            if (enabled) {
                Checkbox(
                    checked = isSelected,
                    onCheckedChange = null, // Handled by parent container
                    colors = CheckboxDefaults.colors(
                        checkedColor = MaterialTheme.colorScheme.primary,
                        uncheckedColor = MaterialTheme.colorScheme.outline
                    )
                )
            }
            Box(
                modifier = Modifier.weight(1f)
            ) {
                content()
            }
        }
    }
}
