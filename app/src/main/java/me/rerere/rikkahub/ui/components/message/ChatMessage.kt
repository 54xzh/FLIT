package me.rerere.rikkahub.ui.components.message

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import me.rerere.rikkahub.ui.components.interactive.LocalInteractiveContentContext
import me.rerere.rikkahub.ui.components.interactive.InteractiveHeightMotionState
import me.rerere.rikkahub.ui.components.interactive.LocalInteractiveHeightMotion
import me.rerere.rikkahub.data.interactive.interactiveFences
import me.rerere.rikkahub.data.interactive.transformAroundInteractiveFences
import me.rerere.rikkahub.service.ChatService
import org.koin.compose.koinInject

import android.content.Intent
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.rememberSelectionState
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.util.fastForEach
import androidx.compose.ui.util.fastForEachIndexed
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import androidx.core.net.toFile
import androidx.core.net.toUri
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Videocam
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessageAnnotation
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.isEmptyUIMessage
import me.rerere.ai.ui.stripInterruptedAppContextForDisplay
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.FontConfig
import me.rerere.rikkahub.data.datastore.FontSource
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.AssistantAffectScope
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.SessionMemory
import me.rerere.rikkahub.data.model.WorkspaceFileReferenceContext
import me.rerere.rikkahub.data.model.replaceRegexes
import me.rerere.rikkahub.data.model.workspaceFileReferenceContextOrNull
import me.rerere.rikkahub.ui.components.richtext.MarkdownBlock
import me.rerere.rikkahub.ui.components.richtext.ZoomableAsyncImage
import me.rerere.rikkahub.ui.components.richtext.buildMarkdownPreviewHtml
import me.rerere.rikkahub.ui.components.ui.Favicon
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.hooks.truncateQuotedFollowUp
import me.rerere.rikkahub.ui.theme.extendColors
import me.rerere.rikkahub.utils.base64Encode
import me.rerere.rikkahub.utils.writeClipboardText
import me.rerere.rikkahub.utils.formatNumber
import me.rerere.rikkahub.utils.openUrl
import me.rerere.rikkahub.utils.urlDecode
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlin.uuid.Uuid

private const val LimitedTextGrowthMinChars = 2_500
private val LimitedTextGrowthMaxAnimatedDelta = 48.dp
private val LimitedTextGrowthAnimationSpec = spring<Float>(
    dampingRatio = 0.7f,
    stiffness = 300f,
)

private class LimitedTextGrowthAnimationState {
    var lastMeasuredHeightPx: Int = -1
    var initialAnimationHeightPx: Int = 0
}

private fun Modifier.limitedTextGrowthAnimation(contentLength: Int): Modifier = composed {
    val density = LocalDensity.current
    val state = remember { LimitedTextGrowthAnimationState() }
    val animatedHeight = remember { Animatable(0f) }
    // 测量块里只写不读，避免形成"写状态→布局失效→再测量"的自激循环
    val targetHeightPx = remember { mutableIntStateOf(0) }
    var animationActivated by remember { mutableStateOf(false) }
    val maxAnimatedDeltaPx = with(density) {
        LimitedTextGrowthMaxAnimatedDelta.toPx()
    }
    val latestContentLength by rememberUpdatedState(contentLength)
    val latestMaxAnimatedDeltaPx by rememberUpdatedState(maxAnimatedDeltaPx)

    // 静态历史消息只会测量一次高度，不启动常驻协程；只有高度真正发生二次变化（如流式增长、
    // 正文编辑等）才激活单一常驻弹簧协程，保持原有丝滑过渡同时消除静态条目协程开销。
    LaunchedEffect(animationActivated) {
        if (!animationActivated) return@LaunchedEffect
        if (state.initialAnimationHeightPx > 0 && animatedHeight.value <= 0f) {
            animatedHeight.snapTo(state.initialAnimationHeightPx.toFloat())
        }
        snapshotFlow { targetHeightPx.intValue }
            .collectLatest { target ->
                if (target <= 0) {
                    // 高度归零时动画值同步归零，避免内容清空后再增长时残留旧高度
                    if (animatedHeight.value > 0f) {
                        animatedHeight.snapTo(0f)
                    }
                    return@collectLatest
                }
                if (animatedHeight.value <= 0f) {
                    animatedHeight.snapTo(target.toFloat())
                    return@collectLatest
                }
                val shouldLimitGrowth = latestContentLength >= LimitedTextGrowthMinChars &&
                    target > animatedHeight.value &&
                    target - animatedHeight.value > latestMaxAnimatedDeltaPx

                if (shouldLimitGrowth) {
                    animatedHeight.snapTo(target - latestMaxAnimatedDeltaPx)
                }
                animatedHeight.animateTo(
                    targetValue = target.toFloat(),
                    animationSpec = LimitedTextGrowthAnimationSpec,
                )
            }
    }

    this
        .clipToBounds()
        .layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            val measuredHeight = placeable.height

            if (state.lastMeasuredHeightPx < 0) {
                state.lastMeasuredHeightPx = measuredHeight
            } else if (measuredHeight != state.lastMeasuredHeightPx) {
                if (!animationActivated) {
                    state.initialAnimationHeightPx = state.lastMeasuredHeightPx
                    animationActivated = true
                }
                state.lastMeasuredHeightPx = measuredHeight
                targetHeightPx.intValue = measuredHeight
            }

            // 未激活或协程尚未首发时直接回退到实测高度，静态历史消息不订阅动画状态且首帧不闪旧值
            val displayedHeight = when {
                measuredHeight <= 0 -> 0
                !animationActivated -> measuredHeight
                animatedHeight.value <= 0f -> measuredHeight
                else -> animatedHeight.value.roundToInt().coerceAtLeast(0)
            }

            layout(placeable.width, displayedHeight) {
                placeable.placeRelative(0, 0)
            }
        }
}

private fun hasGlyphInConfiguredFont(context: android.content.Context, config: FontConfig, sample: String): Boolean? {
    val typeface = runCatching {
        when (config.fontSource) {
            FontSource.System -> ResourcesCompat.getFont(context, R.font.google_sans_flex)
            FontSource.SystemCode -> ResourcesCompat.getFont(context, R.font.google_sans_code)
            FontSource.Custom -> config.customFontPath
                ?.let { path -> kotlin.runCatching { Typeface.createFromFile(path) }.getOrNull() }
        }
    }.getOrNull() ?: return null

    val paint = Paint().apply { this.typeface = typeface }
    return runCatching { paint.hasGlyph(sample) }.getOrNull()
}

private data class StreamingMessageDisplayInput(
    val message: UIMessage,
    val leadingProcessParts: List<List<UIMessagePart>>,
    val trailingProcessParts: List<List<UIMessagePart>>,
)

internal fun hasVisibleMessageContent(
    parts: List<UIMessagePart>,
    renderBlocks: List<MessageRenderBlock>,
    hiddenToolCallIds: Set<String> = emptySet(),
): Boolean {
    if (!parts.isEmptyUIMessage()) return true
    return renderBlocks.any { block ->
        when (block) {
            is MessageRenderBlock.ProcessGroup -> {
                val toolApprovalIds = block.parts
                    .filterIsInstance<UIMessagePart.ToolApproval>()
                    .mapTo(hashSetOf()) { it.toolCallId }
                val resolvedToolCallIds = hiddenToolCallIds + block.parts
                    .filterIsInstance<UIMessagePart.ToolResult>()
                    .mapNotNull { it.toolCallId.takeIf(String::isNotBlank) }
                block.parts.any { part ->
                    when (part) {
                        is UIMessagePart.ToolCall -> !(
                            part.toolCallId.isNotBlank() &&
                                part.toolCallId in resolvedToolCallIds &&
                                part.toolCallId !in toolApprovalIds
                            )
                        else -> part.isProcessDisplayPart()
                    }
                }
            }

            is MessageRenderBlock.TextBlock ->
                block.part.text.stripInterruptedAppContextForDisplay().isNotBlank()

            is MessageRenderBlock.ImageGroup -> block.parts.any { it.url.isNotBlank() }
            is MessageRenderBlock.VideoGroup -> block.parts.any { it.url.isNotBlank() }
            is MessageRenderBlock.AudioGroup -> block.parts.any { it.url.isNotBlank() }
            is MessageRenderBlock.DocumentGroup -> block.parts.any { it.url.isNotBlank() }
            is MessageRenderBlock.QuotedFollowUpBlock -> block.part.text.isNotBlank()
            is MessageRenderBlock.WorkspaceFileReferenceGroup -> false
        }
    }
}

@Composable
private fun MarkdownFontDebugInfo(role: MessageRole) {
    val context = LocalContext.current
    val settings = LocalSettings.current
    if (!settings.developerMode || !settings.showMarkdownFontDebugInfo) return

    val contentConfig = settings.displaySetting.fontSettings.contentFont
    val style = LocalTextStyle.current
    val styleWeight = style.fontWeight?.weight
    val configuredWeight = contentConfig.weight.roundToInt()
    val styleFamily = style.fontFamily?.toString() ?: "null"
    val glyphZh = remember(contentConfig, context) { hasGlyphInConfiguredFont(context, contentConfig, "测试") }

    Text(
        text = "字体诊断 role=${role.name} 设备=${Build.MANUFACTURER} src=${contentConfig.fontSource.name} cfgW=$configuredWeight styleW=${styleWeight ?: "null"} zhGlyph=${glyphZh ?: "unknown"} family=$styleFamily",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = 4.dp)
    )
}

@Composable
internal fun ChatMessage(
    node: MessageNode,
    previousRole: MessageRole?,
    isLast: Boolean,
    showAssistantHeader: Boolean = true,
    showInlineTokenUsage: Boolean = true,
    hiddenToolCallIds: Set<String> = emptySet(),
    leadingProcessParts: List<List<UIMessagePart>> = emptyList(),
    trailingProcessParts: List<List<UIMessagePart>> = emptyList(),
    reasoningBodyStates: SnapshotStateMap<String, ReasoningBodyState>? = null,
    onOpenToolPreview: (toolCallId: String, toolName: String, hasResult: Boolean) -> Unit = { _, _, _ -> },
    conversationId: Uuid? = null,
    workspaceFileReferenceContext: WorkspaceFileReferenceContext? = null,
    onCitationClick: (String) -> Unit,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    isRecentlyRestored: Boolean = false,
    model: Model? = null,
    assistant: Assistant? = null,
    forceUseAssistantAvatar: Boolean = false,
    onAssistantAvatarLongPress: ((Assistant) -> Unit)? = null,
    onFork: () -> Unit,
    onRegenerate: () -> Unit,
    onContinue: () -> Unit,
    canContinue: Boolean,
    isInterrupted: Boolean = false,
    onEdit: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    onUpdate: (MessageNode) -> Unit,
    onEditLorebookEntry: ((me.rerere.ai.ui.UsedLorebookEntry) -> Unit)? = null,
    onModeClick: ((me.rerere.ai.ui.UsedMode) -> Unit)? = null,
    currentSessionMemories: List<SessionMemory> = emptyList(),
    onUpdateSessionMemory: ((memoryId: Int, content: String) -> Unit)? = null,
    onDeleteSessionMemory: ((memoryId: Int) -> Unit)? = null,
    streamingContentUpdateIntervalMs: Long = 0L,
    onQuoteFollowUp: (String) -> Unit = {},
    onReferenceImage: (UIMessagePart.Image) -> Unit = {},
) {
    val rawMessage = node.messages[node.selectIndex]
    val displayInput = rememberThrottledStreamingValue(
        value = StreamingMessageDisplayInput(
            message = rawMessage,
            leadingProcessParts = leadingProcessParts,
            trailingProcessParts = trailingProcessParts,
        ),
        intervalMs = streamingContentUpdateIntervalMs,
        key = rawMessage.id,
    )
    val displayState = remember(
        displayInput.message,
        displayInput.leadingProcessParts,
        displayInput.trailingProcessParts,
        workspaceFileReferenceContext,
    ) {
        buildChatMessageDisplayState(
            message = displayInput.message,
            leadingDisplaySegments = displayInput.leadingProcessParts,
            trailingDisplaySegments = displayInput.trailingProcessParts,
            workspaceFileReferenceContext = workspaceFileReferenceContext,
        )
    }
    val message = displayState.message
    val hasInteractiveContent = conversationId != null && message.role == MessageRole.ASSISTANT &&
        remember(displayState.renderBlocks) {
            displayState.renderBlocks.filterIsInstance<MessageRenderBlock.TextBlock>()
                .any { interactiveFences(it.part.text).isNotEmpty() }
        }
    // 只有亲眼经历生成结束的消息播放一次；滚出再滚回和后续交互不会补播。
    var observedGeneration by rememberSaveable(message.id) { mutableStateOf(loading) }
    var completionMotionPlayed by rememberSaveable(message.id) { mutableStateOf(false) }
    val completionOffset = remember(message.id) { Animatable(0f) }
    val completionDistancePx = with(LocalDensity.current) { 4.dp.toPx() }
    LaunchedEffect(loading, hasInteractiveContent) {
        if (loading) {
            observedGeneration = true
            completionOffset.snapTo(0f)
        } else if (hasInteractiveContent && observedGeneration && !completionMotionPlayed) {
            completionMotionPlayed = true
            completionOffset.snapTo(-completionDistancePx)
            completionOffset.animateTo(0f, spring(dampingRatio = 0.7f, stiffness = 400f))
        }
    }
    val settings = LocalSettings.current.displaySetting
    val textStyle = LocalTextStyle.current.copy(
        fontSize = LocalTextStyle.current.fontSize * settings.fontSizeRatio,
        lineHeight = LocalTextStyle.current.lineHeight * settings.fontSizeRatio
    )
    val footerFadeThresholdPx = with(LocalDensity.current) {
        if (textStyle.lineHeight != TextUnit.Unspecified) {
            (textStyle.lineHeight.toPx() * 2).roundToInt().coerceAtLeast(1)
        } else {
            48.dp.roundToPx()
        }
    }
    val heightMotion = remember(message.id, footerFadeThresholdPx) {
        InteractiveHeightMotionState(footerFadeThresholdPx)
    }
    var showActionsSheet by remember { mutableStateOf(false) }
    var showSelectCopySheet by remember { mutableStateOf(false) }
    val navController = LocalNavController.current

    // Action buttons always shown when not loading
    val showInlineActions = !loading
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme

    // Fade-in animation for recently restored messages
    var hasAnimated by remember { mutableStateOf(!isRecentlyRestored) }
    val restoredAlpha by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (hasAnimated) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 400f),
        label = "restored_message_alpha"
    )
    LaunchedEffect(isRecentlyRestored) {
        if (isRecentlyRestored && !hasAnimated) {
            kotlinx.coroutines.delay(50)
            hasAnimated = true
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer { this.alpha = restoredAlpha },
        horizontalAlignment = if (message.role == MessageRole.USER) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        val hasVisibleContent = remember(message.parts, displayState.renderBlocks, hiddenToolCallIds) {
            hasVisibleMessageContent(
                parts = message.parts,
                renderBlocks = displayState.renderBlocks,
                hiddenToolCallIds = hiddenToolCallIds,
            )
        }
        val shouldShowMessageHeader = when (message.role) {
            MessageRole.ASSISTANT -> showAssistantHeader && hasVisibleContent
            MessageRole.USER -> !message.parts.isEmptyUIMessage()
            else -> false
        }
        if (shouldShowMessageHeader) {
            Row(
                modifier = Modifier
                    .fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                ChatMessageAssistantAvatar(
                    message = message,
                    previousRole = previousRole,
                    model = model,
                    assistant = assistant,
                    forceUseAssistantAvatar = forceUseAssistantAvatar,
                    onAvatarLongPress = onAssistantAvatarLongPress,
                    loading = loading,
                    modifier = Modifier.weight(1f)
                )
                ChatMessageUserAvatar(
                    message = message,
                    previousRole = previousRole,
                    avatar = settings.userAvatar,
                    nickname = settings.userNickname,
                    modifier = Modifier.weight(1f)
                )
            }
        }
        CompositionLocalProvider(
            LocalTextStyle provides textStyle,
            LocalInteractiveHeightMotion provides heightMotion,
        ) {
            MessagePartsBlock(
                assistant = assistant,
                role = message.role,
                messageId = message.id,
                parts = message.parts,
                annotations = message.annotations,
                isLast = isLast,
                hiddenToolCallIds = hiddenToolCallIds,
                leadingProcessParts = emptyList(),
                reasoningBodyStates = reasoningBodyStates,
                onOpenToolPreview = onOpenToolPreview,
                renderBlocksOverride = displayState.renderBlocks,
                conversationId = conversationId,
                workspaceFileReferenceContext = workspaceFileReferenceContext,
                onCitationClick = onCitationClick,
                loading = loading,
                model = model,
                usage = message.usage,
                generationDurationMs = message.generationDurationMs,
                showTokenUsage = settings.showTokenUsage && showInlineTokenUsage,
                useInteractiveMotion = hasInteractiveContent,
                completionOffset = { completionOffset.value },
                streamingContentUpdateIntervalMs = streamingContentUpdateIntervalMs,
                onQuoteFollowUp = onQuoteFollowUp,
                onReferenceImage = onReferenceImage,
            )
        }


        // Action buttons show inline based on role and position
        val showActions = showInlineActions

        AnimatedVisibility(
            visible = showActions,
            modifier = Modifier.messageFooterMotion(
                enabled = hasInteractiveContent && !loading,
                completionOffset = { completionOffset.value },
                heightMotion = heightMotion,
            ),
            enter = if (hasInteractiveContent) {
                fadeIn(animationSpec = MessageFooterFadeSpec)
            } else expandVertically(
                animationSpec = spring(
                    dampingRatio = 0.7f,
                    stiffness = 300f
                )
            ) + slideInVertically(
                animationSpec = spring(
                    dampingRatio = 0.6f,
                    stiffness = 300f
                )
            ) { -it } + fadeIn(
                animationSpec = spring(
                    dampingRatio = 0.8f,
                    stiffness = 400f
                )
            ),
            exit = if (hasInteractiveContent) {
                fadeOut(animationSpec = MessageFooterFadeSpec)
            } else shrinkVertically(
                animationSpec = spring(
                    dampingRatio = 0.8f,
                    stiffness = 400f
                )
            ) + slideOutVertically(
                animationSpec = spring(
                    dampingRatio = 0.8f,
                    stiffness = 500f
                )
            ) { -it } + fadeOut()
        ) {
            ChatMessageActionButtons(
                message = message,
                copyText = displayState.selectionCopyText,
                ttsText = displayState.ttsText,
                onRegenerate = onRegenerate,
                onContinue = onContinue,
                canContinue = canContinue,
                isInterrupted = isInterrupted,
                onFork = onFork,
                node = node,
                onUpdate = onUpdate,
                onOpenActionSheet = {
                    showActionsSheet = true
                },
                onEdit = onEdit,
                onShare = onShare,
                onDelete = onDelete,
                onSelectAndCopy = { showSelectCopySheet = true },
                onWebViewPreview = {
                    val textContent = displayState.previewText
                    if (textContent.isNotBlank()) {
                        val htmlContent = buildMarkdownPreviewHtml(
                            context = context,
                            markdown = textContent,
                            colorScheme = colorScheme
                        )
                        navController.navigate(Screen.WebView(content = htmlContent.base64Encode()))
                    }
                },
                onEditLorebookEntry = onEditLorebookEntry,
                onModeClick = onModeClick,
                assistantId = assistant?.id?.toString(),
                currentSessionMemories = currentSessionMemories,
                onUpdateSessionMemory = onUpdateSessionMemory,
                onDeleteSessionMemory = onDeleteSessionMemory,
            )
        }
    }
    if (showActionsSheet) {
        ChatMessageActionsSheet(
            message = message,
            onEdit = onEdit,
            onDelete = onDelete,
            onShare = onShare,
            onFork = onFork,
            model = model,
            onSelectAndCopy = {
                showSelectCopySheet = true
            },
            onWebViewPreview = {
                val textContent = displayState.previewText
                if (textContent.isNotBlank()) {
                    val htmlContent = buildMarkdownPreviewHtml(
                        context = context,
                        markdown = textContent,
                        colorScheme = colorScheme
                    )
                    navController.navigate(Screen.WebView(content = htmlContent.base64Encode()))
                }
            },
            onRegenerate = onRegenerate,
            onContinue = onContinue,
            canContinue = canContinue,
            copyText = displayState.selectionCopyText,
            ttsText = displayState.ttsText,
            onCustomizeToolbar = {
                navController.navigate(Screen.SettingMessageToolbar)
            },
            onDismissRequest = {
                showActionsSheet = false
            }
        )
    }

    if (showSelectCopySheet) {
        ChatMessageCopySheet(
            copyBlocks = displayState.selectionCopyBlocks,
            copyText = displayState.selectionCopyText,
            onDismissRequest = {
                showSelectCopySheet = false
            }
        )
    }
}

@OptIn(FlowPreview::class)
@Composable
private fun MessagePartsBlock(
    assistant: Assistant?,
    role: MessageRole,
    model: Model?,
    messageId: Uuid? = null,
    parts: List<UIMessagePart>,
    annotations: List<UIMessageAnnotation>,
    isLast: Boolean,
    hiddenToolCallIds: Set<String>,
    leadingProcessParts: List<UIMessagePart>,
    reasoningBodyStates: SnapshotStateMap<String, ReasoningBodyState>? = null,
    onOpenToolPreview: (toolCallId: String, toolName: String, hasResult: Boolean) -> Unit = { _, _, _ -> },
    renderBlocksOverride: List<MessageRenderBlock>? = null,
    conversationId: Uuid?,
    workspaceFileReferenceContext: WorkspaceFileReferenceContext?,
    onCitationClick: (String) -> Unit,
    loading: Boolean,
    usage: me.rerere.ai.core.TokenUsage? = null,
    generationDurationMs: Long? = null,
    showTokenUsage: Boolean = false,
    useInteractiveMotion: Boolean = false,
    completionOffset: () -> Float = { 0f },
    streamingContentUpdateIntervalMs: Long = 0L,
    onQuoteFollowUp: (String) -> Unit = {},
    onReferenceImage: (UIMessagePart.Image) -> Unit = {},
) {
    val contentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)

    // 常驻回调实例：函数引用每次重组都会重建，会让流式期间未变化的文本块无法跳过重组
    val currentOnCitationClick by rememberUpdatedState(onCitationClick)
    val handleClickCitation: (String) -> Unit = remember { { citationId -> currentOnCitationClick(citationId) } }

    // 消息输出HapticFeedback：仅在流式生成且开启震动时启动监听协程，避免静态历史消息空挂协程
    val hapticFeedback = LocalHapticFeedback.current
    val settings = LocalSettings.current
    val partsState by rememberUpdatedState(parts)
    val enableGenerationHaptic = loading && settings.displaySetting.enableMessageGenerationHapticEffect
    LaunchedEffect(enableGenerationHaptic) {
        if (!enableGenerationHaptic) return@LaunchedEffect
        snapshotFlow { partsState }
            .debounce(50.milliseconds)
            .collect { latestParts ->
                if (latestParts.isNotEmpty()) {
                    hapticFeedback.performHapticFeedback(HapticFeedbackType.KeyboardTap)
                }
            }
    }

    val renderBlocks = renderBlocksOverride ?: remember(leadingProcessParts, parts) {
        buildMessageRenderBlocks(
            leadingProcessParts = leadingProcessParts,
            parts = parts,
        )
    }
    val workspaceFileReferenceGroupIndexes = remember(renderBlocks) {
        renderBlocks.mapIndexedNotNull { index, block ->
            index.takeIf { block is MessageRenderBlock.WorkspaceFileReferenceGroup }
        }
    }
    var resolvedWorkspaceFileReferenceGroupIndexes by remember(renderBlocks) {
        mutableStateOf(emptySet<Int>())
    }
    val workspaceFileReferencesReady = resolvedWorkspaceFileReferenceGroupIndexes
        .containsAll(workspaceFileReferenceGroupIndexes)

    renderBlocks.fastForEachIndexed { blockIndex, block ->
        when (block) {
            is MessageRenderBlock.ProcessGroup -> {
                ChatProcessTimeline(
                    processParts = block.parts,
                    conversationId = conversationId,
                    hiddenToolCallIds = hiddenToolCallIds,
                    loading = loading,
                    model = model,
                    assistant = assistant,
                    reasoningBodyStates = reasoningBodyStates,
                    onOpenToolPreview = onOpenToolPreview,
                    streamingContentUpdateIntervalMs = streamingContentUpdateIntervalMs,
                )
            }

            is MessageRenderBlock.WorkspaceFileReferenceGroup -> {
                if (role == MessageRole.ASSISTANT && !loading) {
                    WorkspaceFileReferenceCards(
                        items = block.items,
                        entryScope = block.entryScope,
                        onResolved = {
                            resolvedWorkspaceFileReferenceGroupIndexes =
                                resolvedWorkspaceFileReferenceGroupIndexes + blockIndex
                        },
                    )
                }
            }

            is MessageRenderBlock.TextBlock -> {
                InteractiveTextContext(conversationId, messageId, block.part, role, block.sourceParts, block.sourcePartIndex) {
                MessageTextPart(
                    assistant = assistant,
                    role = role,
                    // 合并气泡会把前一条消息的文本段并入本条渲染，textIndex 每段从 0 重新计数，
                    // 高度缓存键必须用渲染块在整条列表中的序号，避免同键互相污染
                    lazyBlockHeightsCacheKey = messageId?.let { "$it:$blockIndex" },
                    part = block.part,
                    textIndex = block.textIndex,
                    workspaceFileReferenceContext = workspaceFileReferenceContext,
                    onCitationClick = handleClickCitation,
                    loading = loading,
                    onQuoteFollowUp = onQuoteFollowUp,
                )
                }
            }

            is MessageRenderBlock.ImageGroup -> {
                ImagePartsBlock(parts = block.parts, onReferenceImage = onReferenceImage)
            }

            is MessageRenderBlock.VideoGroup -> {
                VideoPartsBlock(parts = block.parts)
            }

            is MessageRenderBlock.AudioGroup -> {
                AudioPartsBlock(parts = block.parts)
            }

            is MessageRenderBlock.DocumentGroup -> {
                DocumentPartsBlock(parts = block.parts)
            }

            is MessageRenderBlock.QuotedFollowUpBlock -> {
                QuotedFollowUpLine(text = block.part.text)
            }
        }
    }

    // Token statistics wait for any workspace file card rows to be resolved, so a late
    // card insertion cannot move an already visible row.
    val hasTextContent = remember(parts) {
        parts.filterIsInstance<UIMessagePart.Text>()
            .any { it.text.stripInterruptedAppContextForDisplay().isNotBlank() }
    }
    val shouldShowTokenStats = role == MessageRole.ASSISTANT && showTokenUsage && !loading && hasTextContent && usage != null
    // Existing history already has token stats on first composition; only animate when the
    // stats appear later, which indicates that the current message just finished generating.
    val animateTokenStatsEntry by remember(messageId) {
        mutableStateOf(!shouldShowTokenStats)
    }

    AnimatedVisibility(
        visible = shouldShowTokenStats && workspaceFileReferencesReady,
        modifier = Modifier.messageFooterMotion(useInteractiveMotion && !loading, completionOffset),
        enter = if (useInteractiveMotion) {
            fadeIn(animationSpec = MessageFooterFadeSpec)
        } else if (animateTokenStatsEntry) {
            fadeIn(
                animationSpec = spring(dampingRatio = 0.8f, stiffness = 400f),
            ) + expandVertically(
                animationSpec = spring(dampingRatio = 0.7f, stiffness = 400f),
            )
        } else {
            EnterTransition.None
        },
        exit = if (useInteractiveMotion) {
            fadeOut(animationSpec = MessageFooterFadeSpec)
        } else if (animateTokenStatsEntry) {
            fadeOut(
                animationSpec = spring(dampingRatio = 0.8f, stiffness = 400f),
            ) + shrinkVertically(
                animationSpec = spring(dampingRatio = 0.7f, stiffness = 400f),
            )
        } else {
            ExitTransition.None
        },
    ) {
        usage?.let { tokenUsage ->
            // Calculate tokens per second from generation duration
            val tokensPerSecond: Float? = generationDurationMs?.let { durationMs ->
                if (durationMs > 0) {
                    val durationSeconds = durationMs / 1000.0
                    (tokenUsage.completionTokens / durationSeconds).toFloat()
                } else null
            }
            TokenStatisticsRowInline(usage = tokenUsage, tokensPerSecond = tokensPerSecond)
        }
    }

    // Annotations
    if (annotations.isNotEmpty()) {
        Column(
            modifier = Modifier.animateContentSize(),
        ) {
            var expand by remember { mutableStateOf(false) }
            if (expand) {
                ProvideTextStyle(
                    MaterialTheme.typography.labelMedium.copy(
                        color = MaterialTheme.extendColors.gray8.copy(alpha = 0.65f)
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .drawWithContent {
                                drawContent()
                                drawRoundRect(
                                    color = contentColor.copy(alpha = 0.2f),
                                    size = Size(width = 10f, height = size.height),
                                )
                            }
                            .padding(start = 16.dp)
                            .padding(4.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        annotations.fastForEachIndexed { index, annotation ->
                            when (annotation) {
                                is UIMessageAnnotation.UrlCitation -> {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Favicon(annotation.url, modifier = Modifier.size(20.dp))
                                        Text(
                                            text = buildAnnotatedString {
                                                append("${index + 1}. ")
                                                withLink(LinkAnnotation.Url(annotation.url)) {
                                                    append(annotation.title.urlDecode())
                                                }
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            TextButton(
                onClick = {
                    expand = !expand
                }
            ) {
                Text(stringResource(R.string.citations_count, annotations.size))
            }
        }
    }

}

/**
 * 追问引用行：在用户消息气泡上方独立显示的小号淡色文字，提示"这条消息是对选中内容的追问"。
 * 仅 UI 展示用，引用的真实内容已由 [QuotedFollowUpTransformer] 转为发给 provider 的提示词前缀。
 */
@Composable
internal fun QuotedFollowUpLine(
    text: String,
    modifier: Modifier = Modifier,
) {
    // 显示层截断为 20 字预览；完整原文保留在 QuotedFollowUp part 中供模型/数据库使用
    val display = truncateQuotedFollowUp(text)
    Row(
        modifier = modifier
            .widthIn(max = 280.dp)
            .padding(end = 4.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = "↪",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        )
        Text(
            text = display,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun InteractiveTextContext(conversationId: Uuid?, messageId: Uuid?, part: UIMessagePart.Text, role: MessageRole, sourceParts: List<UIMessagePart>?, sourcePartIndex: Int?, content: @Composable () -> Unit) {
    val host = if (conversationId != null && messageId != null && role == MessageRole.ASSISTANT && part.text.contains("a2ui", true)) {
        val service = koinInject<ChatService>()
        val conversation by remember(conversationId) { service.getConversationFlow(conversationId) }.collectAsState()
        val job by remember(conversationId) { service.getGenerationJobStateFlow(conversationId) }.collectAsState(initial = null)
        remember(conversation, job, messageId, part, sourceParts, sourcePartIndex) { service.interactiveContext(conversationId, messageId, part, sourceParts, sourcePartIndex) }
    } else null
    CompositionLocalProvider(LocalInteractiveContentContext provides host, content = content)
}

@Composable
private fun MessageTextPart(
    assistant: Assistant?,
    role: MessageRole,
    lazyBlockHeightsCacheKey: String?,
    part: UIMessagePart.Text,
    textIndex: Int,
    workspaceFileReferenceContext: WorkspaceFileReferenceContext?,
    onCitationClick: (String) -> Unit,
    loading: Boolean,
    onQuoteFollowUp: (String) -> Unit = {},
) {
    val textWorkspaceFileReferenceContext =
        part.workspaceFileReferenceContextOrNull() ?: workspaceFileReferenceContext
    val onClickWorkspaceFile = rememberWorkspaceFileReferenceClickHandler(
        workspaceContext = textWorkspaceFileReferenceContext,
    )
    // 历史长消息滚回屏幕也走惰性分块渲染，避免整篇 Markdown 树在一帧内组合造成滑动顿挫；
    // 共享分块实测高度，滚出再滚回时占位高度精确，不会引起滚动跳动。
    // 完成态（非流式）渲染过的块不退回占位，保证选择态稳定
    if (role == MessageRole.USER) {
        val displayText = remember(part.text, assistant?.regexes) {
            part.text.replaceRegexes(
                assistant = assistant,
                scope = AssistantAffectScope.USER,
                visual = true,
            )
        }
        Card(
            modifier = Modifier.limitedTextGrowthAnimation(contentLength = displayText.length),
            shape = me.rerere.rikkahub.ui.theme.AppShapes.CardLarge,
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                // 流式生成期间不启用 SelectionContainer：Markdown 在不断重渲染，
                // 内部可选择的 Text 会频繁注册/注销，与 Compose 选择工具栏在绘制阶段
                // 对 selectable 列表的排序产生并发修改，导致 ConcurrentModificationException。
                // 生成结束后内容稳定，再启用文本选择。对齐上游行为。
                if (loading) {
                    MarkdownBlock(
                        content = displayText,
                        onClickCitation = onCitationClick,
                        onClickWorkspaceFile = onClickWorkspaceFile,
                        lazyRenderOffscreen = true,
                        lazyBlockHeightsCacheKey = lazyBlockHeightsCacheKey,
                    )
                } else {
                    SelectableMessageMarkdown(
                        content = displayText,
                        onClickCitation = onCitationClick,
                        onClickWorkspaceFile = onClickWorkspaceFile,
                        lazyBlockHeightsCacheKey = lazyBlockHeightsCacheKey,
                    )
                }
                if (textIndex == 0) {
                    MarkdownFontDebugInfo(role = role)
                }
            }
        }
        return
    }

    val interactiveHost = LocalInteractiveContentContext.current
    val displayText = remember(part.text, assistant?.regexes, interactiveHost != null) {
        if (interactiveHost == null) part.text.stripInterruptedAppContextForDisplay().replaceRegexes(
            assistant = assistant, scope = AssistantAffectScope.ASSISTANT, visual = true,
        ) else transformAroundInteractiveFences(part.text) {
            it.stripInterruptedAppContextForDisplay().replaceRegexes(assistant = assistant, scope = AssistantAffectScope.ASSISTANT, visual = true)
        }
    }
    val hasInteractiveContent = interactiveHost != null && remember(displayText) {
        interactiveFences(displayText).isNotEmpty()
    }
    // A2UI 的布局变化直接传递给消息底部，避免外层正文弹簧再次追赶、裁剪组件高度。
    // 同时覆盖流式和完成态；普通正文仍保留原有高度动画。
    val contentModifier = if (hasInteractiveContent) {
        Modifier
    } else {
        Modifier.limitedTextGrowthAnimation(contentLength = displayText.length)
    }
    Column {
        if (loading) {
            MarkdownBlock(
                content = displayText,
                onClickCitation = onCitationClick,
                onClickWorkspaceFile = onClickWorkspaceFile,
                modifier = contentModifier,
                lazyRenderOffscreen = true,
                lazyBlockHeightsCacheKey = lazyBlockHeightsCacheKey,
            )
        } else {
            // 追问：选中助手回复文本后弹出菜单中的"追问"项，把选中文本回填到输入框作为引用。
            val quoteFollowUpLabel = stringResource(R.string.chat_quote_follow_up)
            SelectableMessageMarkdown(
                content = displayText,
                onClickCitation = onCitationClick,
                onClickWorkspaceFile = onClickWorkspaceFile,
                lazyBlockHeightsCacheKey = lazyBlockHeightsCacheKey,
                modifier = contentModifier,
                quoteFollowUpLabel = quoteFollowUpLabel,
                onQuoteFollowUp = onQuoteFollowUp,
            )
        }
        if (textIndex == 0) {
            MarkdownFontDebugInfo(role = role)
        }
    }
}

@Composable
private fun SelectableMessageMarkdown(
    content: String,
    onClickCitation: (String) -> Unit,
    onClickWorkspaceFile: (String) -> Unit,
    lazyBlockHeightsCacheKey: String?,
    modifier: Modifier = Modifier,
    quoteFollowUpLabel: String? = null,
    onQuoteFollowUp: (String) -> Unit = {},
) {
    val selectionState = rememberSelectionState()
    var renderAllForSelection by remember(content) { mutableStateOf(false) }
    val selectedTexts = selectionState.selectedTexts
    val selectableTexts = selectionState.getSelectableTexts()
    val allRenderedTextSelected = selectedTexts.isNotEmpty() &&
        selectedTexts.size == selectableTexts.size &&
        selectedTexts.indices.all { index ->
            selectedTexts[index].text == selectableTexts[index].text
        }

    LaunchedEffect(allRenderedTextSelected) {
        if (allRenderedTextSelected) renderAllForSelection = true
    }
    LaunchedEffect(renderAllForSelection) {
        if (renderAllForSelection) {
            // 先等完整 Markdown 块完成注册，再把针对可见块的全选扩展到整条消息。
            withFrameNanos { }
            selectionState.selectAll()
        }
    }

    val quoteFollowUpUpdate = rememberUpdatedState(onQuoteFollowUp)
    val selectionModifier = if (quoteFollowUpLabel == null) {
        modifier
    } else {
        modifier.appendTextContextMenuComponents {
            item(
                key = "quoteFollowUp",
                label = quoteFollowUpLabel,
            ) {
                val selected = selectionState.selectedTexts
                    .joinToString("") { it.text }
                    .trim()
                if (selected.isNotEmpty()) {
                    quoteFollowUpUpdate.value(selected)
                }
            }
        }
    }

    SelectionContainer(
        state = selectionState,
        modifier = selectionModifier,
    ) {
        MarkdownBlock(
            content = content,
            onClickCitation = onClickCitation,
            onClickWorkspaceFile = onClickWorkspaceFile,
            lazyRenderOffscreen = !renderAllForSelection,
            lazyBlockHeightsCacheKey = lazyBlockHeightsCacheKey,
            lazyKeepRenderedBlocks = true,
        )
    }
}

@Composable
private fun ImagePartsBlock(
    parts: List<UIMessagePart.Image>,
    onReferenceImage: (UIMessagePart.Image) -> Unit,
) {
    if (parts.isEmpty()) return

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        parts.fastForEach { image ->
            ZoomableAsyncImage(
                model = image.url,
                contentDescription = null,
                onReferenceImage = { onReferenceImage(image) },
                modifier = Modifier
                    .clip(MaterialTheme.shapes.medium)
                    .height(72.dp)
            )
        }
    }
}

@Composable
private fun VideoPartsBlock(parts: List<UIMessagePart.Video>) {
    if (parts.isEmpty()) return

    val context = LocalContext.current
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        parts.fastForEach { video ->
            Surface(
                tonalElevation = 2.dp,
                onClick = {
                    val intent = Intent(Intent.ACTION_VIEW)
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    intent.data = FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        video.url.toUri().toFile()
                    )
                    val chooserIndent = Intent.createChooser(intent, null)
                    context.startActivity(chooserIndent)
                },
                modifier = Modifier,
                shape = RoundedCornerShape(8.dp),
            ) {
                Box(modifier = Modifier.size(72.dp), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Videocam, null)
                }
            }
        }
    }
}

@Composable
private fun AudioPartsBlock(parts: List<UIMessagePart.Audio>) {
    if (parts.isEmpty()) return

    val context = LocalContext.current
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        parts.fastForEach { audio ->
            Surface(
                tonalElevation = 2.dp,
                onClick = {
                    val intent = Intent(Intent.ACTION_VIEW)
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    intent.data = FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        audio.url.toUri().toFile()
                    )
                    val chooserIndent = Intent.createChooser(intent, null)
                    context.startActivity(chooserIndent)
                },
                modifier = Modifier,
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.secondaryContainer
            ) {
                ProvideTextStyle(MaterialTheme.typography.labelSmall) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MusicNote,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DocumentPartsBlock(parts: List<UIMessagePart.Document>) {
    if (parts.isEmpty()) return

    val context = LocalContext.current
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        parts.fastForEach { document ->
            Surface(
                tonalElevation = 2.dp,
                onClick = {
                    val intent = Intent(Intent.ACTION_VIEW)
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    intent.data = FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        document.url.toUri().toFile()
                    )
                    val chooserIndent = Intent.createChooser(intent, null)
                    context.startActivity(chooserIndent)
                },
                modifier = Modifier,
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.tertiaryContainer
            ) {
                ProvideTextStyle(MaterialTheme.typography.labelSmall) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        when (document.mime) {
                            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> {
                                Icon(
                                    painter = painterResource(R.drawable.docx),
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp)
                                )
                            }

                            "application/pdf" -> {
                                Icon(
                                    painter = painterResource(R.drawable.pdf),
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp)
                                )
                            }

                            else -> {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.InsertDriveFile,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        Text(
                            text = document.fileName,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 200.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Token statistics row shown at the bottom of AI responses.
 * Shows: sent tokens (arrow up), received tokens (arrow down), tokens per second (bolt)
 */
@Composable
private fun TokenStatisticsRow(
    usage: me.rerere.ai.core.TokenUsage,
    message: UIMessage
) {
    val grayColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
    
    // Calculate tokens per second from generation duration
    val tokensPerSecond: Float? = message.generationDurationMs?.let { durationMs ->
        if (durationMs > 0) {
            val durationSeconds = durationMs / 1000.0
            (usage.completionTokens / durationSeconds).toFloat()
        } else null
    }
    
    Row(
        modifier = Modifier.padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Sent tokens (prompt tokens)
        Row(
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.ArrowUpward,
                contentDescription = stringResource(R.string.a11y_sent),
                modifier = Modifier.size(14.dp),
                tint = grayColor
            )
            Text(
                text = buildString {
                    append(stringResource(R.string.tokens_format, usage.promptTokens.formatNumber()))
                    if (usage.cachedTokens > 0) {
                        append(stringResource(R.string.tokens_cached_suffix, usage.cachedTokens.formatNumber()))
                    }
                },
                style = MaterialTheme.typography.labelSmall,
                color = grayColor
            )
        }
        
        // Received tokens (completion tokens)
        Row(
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.ArrowDownward,
                contentDescription = stringResource(R.string.a11y_received),
                modifier = Modifier.size(14.dp),
                tint = grayColor
            )
            Text(
                text = stringResource(R.string.tokens_format, usage.completionTokens.formatNumber()),
                style = MaterialTheme.typography.labelSmall,
                color = grayColor
            )
        }
        
        // Tokens per second (only shown if calculable)
        tokensPerSecond?.let { tps ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Bolt,
                    contentDescription = stringResource(R.string.a11y_speed),
                    modifier = Modifier.size(14.dp),
                    tint = grayColor
                )
                Text(
                    text = if (tps < 1000) {
                        String.format("%.0f tok/s", tps)
                    } else {
                        String.format("%.1f tok/s", tps)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = grayColor
                )
            }
        }
    }
}

/**
 * Token statistics row (inline version that takes pre-computed values).
 * Used when the full UIMessage is not available.
 */
@Composable
private fun TokenStatisticsRowInline(
    usage: me.rerere.ai.core.TokenUsage,
    tokensPerSecond: Float?
) {
    val grayColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
    
    Row(
        modifier = Modifier.padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Sent tokens (prompt tokens)
        Row(
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.ArrowUpward,
                contentDescription = "Sent",
                modifier = Modifier.size(14.dp),
                tint = grayColor
            )
            Text(
                text = buildString {
                    append("${usage.promptTokens.formatNumber()} tokens")
                    if (usage.cachedTokens > 0) {
                        append(" (${usage.cachedTokens.formatNumber()} cached)")
                    }
                },
                style = MaterialTheme.typography.labelSmall,
                color = grayColor
            )
        }
        
        // Received tokens (completion tokens)
        Row(
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.ArrowDownward,
                contentDescription = "Received",
                modifier = Modifier.size(14.dp),
                tint = grayColor
            )
            Text(
                text = "${usage.completionTokens.formatNumber()} tokens",
                style = MaterialTheme.typography.labelSmall,
                color = grayColor
            )
        }
        
        // Tokens per second (only shown if calculable)
        tokensPerSecond?.let { tps ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Bolt,
                    contentDescription = "Speed",
                    modifier = Modifier.size(14.dp),
                    tint = grayColor
                )
                Text(
                    text = if (tps < 1000) {
                        String.format("%.0f tok/s", tps)
                    } else {
                        String.format("%.1f tok/s", tps)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = grayColor
                )
            }
        }
    }
}
