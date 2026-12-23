package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalScrollCaptureInProgress
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceAtLeast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.KeyboardDoubleArrowDown
import androidx.compose.material.icons.rounded.KeyboardDoubleArrowUp
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.TouchApp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.ai.GenerationRetryStatus
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.getAssistantById
import me.rerere.rikkahub.data.datastore.getEffectiveDisplaySetting
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Project
import me.rerere.rikkahub.data.model.WorkspaceFileReferenceContext
import me.rerere.rikkahub.data.model.buildSeatDisplayNames
import me.rerere.rikkahub.data.model.resolveEffectiveWorkspaceLocation
import me.rerere.rikkahub.service.ConversationGenerationError
import me.rerere.rikkahub.service.isTrailingTurnInterrupted
import me.rerere.rikkahub.service.resolveContinueTargetMessage
import me.rerere.rikkahub.service.resolveRetryTargetMessage
import me.rerere.rikkahub.ui.components.message.ChatGenerationErrorCard
import me.rerere.rikkahub.ui.components.message.ChatMessage
import me.rerere.rikkahub.ui.components.message.ChatMessageAssistantAvatar
import me.rerere.rikkahub.ui.components.message.ChatProcessTimeline
import me.rerere.rikkahub.ui.components.message.LocalWorkspaceFileReferenceEntryTracker
import me.rerere.rikkahub.ui.components.message.MessageRenderBlock
import me.rerere.rikkahub.ui.components.message.ReasoningBodyState
import me.rerere.rikkahub.ui.components.message.ToolCallPreviewSheet
import me.rerere.rikkahub.ui.components.message.WorkspaceFileReferenceCandidate
import me.rerere.rikkahub.ui.components.message.WorkspaceFileReferenceEntryTracker
import me.rerere.rikkahub.ui.components.message.buildMessageRenderBlocksFromSegments
import me.rerere.rikkahub.ui.components.message.findCurrentGenerationNodeIndexes
import me.rerere.rikkahub.ui.components.message.IncrementalChatProcessDisplayPlanner
import me.rerere.rikkahub.ui.components.message.workspaceFileReferenceEntryKey
import me.rerere.rikkahub.data.model.workspaceFileReferenceContextOrNull
import me.rerere.rikkahub.ui.components.richtext.extractWorkspaceFileReferencePaths
import me.rerere.rikkahub.ui.components.ui.ListSelectableItem
import me.rerere.rikkahub.ui.components.ui.ListSelectableItemContentPadding
import me.rerere.rikkahub.ui.components.ui.Tooltip
import me.rerere.rikkahub.ui.hooks.ImeLazyListAutoScroller
import me.rerere.rikkahub.ui.theme.AppShapes
import me.rerere.rikkahub.utils.plus
import kotlin.uuid.Uuid
import androidx.compose.ui.platform.LocalContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.isStandaloneInterruptedAppContextMarker
import me.rerere.rikkahub.ui.hooks.HapticPattern
import me.rerere.rikkahub.ui.hooks.rememberPremiumHaptics
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.utils.openUrl
import kotlin.math.abs

private const val TAG = "ChatList"
private const val LoadingIndicatorKey = "LoadingIndicator"
private const val GenerationErrorCardKey = "GenerationErrorCard"
private const val ScrollBottomKey = "ScrollBottomKey"
private const val SendScrollMaxAnimationRetryCount = 20
private const val SendScrollAnimationRetryDelayMs = 40L
private const val OffscreenStreamingUpdateIntervalMs = 1_000L
private val ChatListItemSpacing = 4.dp
private val ScrollBottomBaseHeight = 5.dp
private val AutoFollowBottomThreshold = 16.dp
private val AutoFollowReattachMinDownwardDrag = 8.dp

private data class AssistantDisplayIdentity(
    val seatId: Uuid?,
    val assistantId: Uuid?,
    val modelId: Uuid?,
    val displayName: String?,
    val usesAssistantAvatar: Boolean,
)

private data class VisibleMessageNeighbors(
    val previousVisibleIndexByIndex: IntArray,
    val nextVisibleIndexByIndex: IntArray,
)

private data class AutoFollowScrollSample(
    val touching: Boolean,
    val scrolling: Boolean,
    val index: Int,
    val offset: Int,
    val atBottom: Boolean,
    val canScrollForward: Boolean,
    val visibleItemsInfo: List<LazyListItemInfo>,
    val totalItemsCount: Int,
    val autoFollowState: ChatAutoFollowState,
)

private data class ToolPreviewContent(
    val toolCallId: String,
    val toolName: String,
    val arguments: JsonElement,
    val content: JsonElement,
    val metadata: JsonObject?,
    val images: List<me.rerere.ai.ui.ToolResultImage> = emptyList(),
    val hasResult: Boolean,
)

private val EmptyToolPreviewJson = JsonObject(emptyMap())

private fun toolPreviewKey(toolName: String, toolCallId: String): String = "$toolName:$toolCallId"

private fun parseToolPreviewKey(key: String): Pair<String, String>? {
    val separatorIndex = key.indexOf(':')
    if (separatorIndex <= 0 || separatorIndex == key.lastIndex) return null
    return key.substring(0, separatorIndex) to key.substring(separatorIndex + 1)
}

private fun resolveWorkspaceFileReferenceFallbackWorkspaceId(
    message: UIMessage,
    conversation: Conversation,
    settings: Settings,
    activeProject: Project? = null,
): String? {
    val groupTemplate = settings.groupChatTemplates.firstOrNull { it.id == conversation.assistantId }
    val seatAssistant = message.speakerSeatId
        ?.let { seatId -> groupTemplate?.seats?.firstOrNull { it.id == seatId } }
        ?.let { seat -> settings.getAssistantById(seat.assistantId) }
    val assistant = seatAssistant
        ?: message.speakerAssistantId?.let(settings::getAssistantById)
        ?: settings.getAssistantById(conversation.assistantId)
    return if (groupTemplate == null) {
        resolveEffectiveWorkspaceLocation(
            assistantWorkspaceId = assistant?.workspaceId,
            projectWorkspaceId = activeProject?.workspaceId,
            projectWorkspaceCwd = activeProject?.workspaceCwd,
            conversationWorkspaceId = conversation.workspaceOverrideId,
            conversationWorkspaceCwd = conversation.workspaceCwd,
            allowConversationOverride = assistant?.allowConversationWorkspaceOverride == true,
            projectFeatureEnabled = settings.projectFeatureEnabled,
        ).workspaceId
    } else {
        assistant?.workspaceId
    }
}

private fun resolveStreamingContentUpdateIntervalMs(
    index: Int,
    messageCount: Int,
    loading: Boolean,
    layoutInfo: LazyListLayoutInfo,
): Long {
    if (!loading || index != messageCount - 1) return 0L

    if (layoutInfo.visibleItemsInfo.isEmpty()) return 0L

    val item = layoutInfo.visibleItemsInfo.firstOrNull { item -> item.index == index }
        ?: return OffscreenStreamingUpdateIntervalMs
    val streamingBottom = item.offset + item.size
    val visible = streamingBottom in layoutInfo.viewportStartOffset..layoutInfo.viewportEndOffset

    return if (visible) 0L else OffscreenStreamingUpdateIntervalMs
}

internal fun initialWorkspaceFileReferenceEntryKeys(
    messageNodes: List<MessageNode>,
    conversationInitialized: Boolean,
    workspaceIdForMessage: (UIMessage) -> String? = { null },
): Set<String> {
    if (!conversationInitialized) return emptySet()
    return messageNodes
        .asSequence()
        .filter { it.currentMessage.role == MessageRole.ASSISTANT }
        .flatMap { node ->
            val fallbackWorkspaceId = workspaceIdForMessage(node.currentMessage)
            node.currentMessage.parts
                .asSequence()
                .filterIsInstance<UIMessagePart.Text>()
                .flatMap { part ->
                    val workspaceId = part.workspaceFileReferenceContextOrNull()?.workspaceId
                        ?: fallbackWorkspaceId
                    if (workspaceId.isNullOrBlank()) {
                        emptySequence()
                    } else {
                        extractWorkspaceFileReferencePaths(part.text)
                            .asSequence()
                            .map { path ->
                                WorkspaceFileReferenceCandidate(
                                    workspaceId = workspaceId,
                                    path = path,
                                ).workspaceFileReferenceEntryKey(
                                    entryScope = node.currentMessage.id.toString(),
                                )
                            }
                    }
                }
        }
        .toSet()
}

private fun Conversation.findToolPreviewContent(key: String): ToolPreviewContent? {
    val (targetToolName, targetToolCallId) = parseToolPreviewKey(key) ?: return null
    var callToolName = targetToolName
    var callArguments: JsonElement? = null
    var resultPart: UIMessagePart.ToolResult? = null

    messageNodes.forEach { node ->
        node.currentMessage.parts.forEach { part ->
            when (part) {
                is UIMessagePart.ToolCall -> {
                    if (part.toolCallId == targetToolCallId && part.toolName == targetToolName) {
                        callToolName = part.toolName
                        if (callArguments == null) {
                            callArguments = runCatching {
                                JsonInstant.parseToJsonElement(part.arguments)
                            }.getOrElse { EmptyToolPreviewJson }
                        }
                    }
                }

                is UIMessagePart.ToolResult -> {
                    if (part.toolCallId == targetToolCallId && part.toolName == targetToolName) {
                        resultPart = part
                    }
                }

                else -> Unit
            }
        }
    }

    resultPart?.let { result ->
        return ToolPreviewContent(
            toolCallId = result.toolCallId,
            toolName = result.toolName,
            arguments = result.arguments,
            content = result.content,
            metadata = result.metadata,
            images = result.images,
            hasResult = true,
        )
    }

    val arguments = callArguments ?: if (targetToolName == "search_agent") {
        EmptyToolPreviewJson
    } else {
        return null
    }

    return ToolPreviewContent(
        toolCallId = targetToolCallId,
        toolName = callToolName,
        arguments = arguments,
        content = EmptyToolPreviewJson,
        metadata = null,
        images = emptyList(),
        hasResult = false,
    )
}

private suspend fun LazyListState.tryAnimateSendScrollToItem(
    index: Int,
    scrollOffset: Int,
): Boolean {
    return try {
        animateScrollToItem(
            index = index,
            scrollOffset = scrollOffset,
        )
        true
    } catch (error: CancellationException) {
        if (!currentCoroutineContext().isActive) {
            throw error
        }
        false
    } catch (_: Exception) {
        false
    }
}

@Composable
internal fun ChatList(
    modifier: Modifier = Modifier,
    innerPadding: PaddingValues,
    conversation: Conversation,
    conversationInitialized: Boolean,
    state: LazyListState,
    loading: Boolean,
    generationRetryStatus: GenerationRetryStatus? = null,
    generationError: ConversationGenerationError? = null,
    onRetryFailedTurn: () -> Unit = {},
    onContinueFailedTurn: () -> Unit = {},
    onDismissGenerationError: () -> Unit = {},
    liveTranscripts: Flow<List<MessageNode>>?,
    previewMode: Boolean,
    settings: Settings,
    activeProject: Project? = null,
    recentlyRestoredNodeIds: Set<Uuid> = emptySet(),
    initialSearchQuery: String? = null,
    onAssistantAvatarLongPress: ((Assistant) -> Unit)? = null,
    onRegenerate: (UIMessage) -> Unit = {},
    onContinue: (UIMessage) -> Unit = {},
    onEdit: (UIMessage) -> Unit = {},
    onForkMessage: (UIMessage) -> Unit = {},
    onDelete: (UIMessage) -> Unit = {},
    onUpdateMessage: (MessageNode) -> Unit = {},
    onUpdateConversation: (Conversation) -> Unit = {},
    canLoadOlderHistory: Boolean = false,
    loadingOlderHistory: Boolean = false,
    onLoadOlderHistory: () -> Unit = {},
    onJumpToMessage: (Uuid) -> Unit = {},
    onReadPositionSample: (nodeId: Uuid, offset: Int) -> Unit = { _, _ -> },
    onEditContextSummary: () -> Unit = {},
    sendScrollRequest: ChatSendScrollRequest? = null,
    onSendScrollRequestHandled: (Long) -> Unit = {},
    onQuoteFollowUp: (String) -> Unit = {},
    onReferenceImage: (UIMessagePart.Image) -> Unit = {},
) {
    val workspaceFileReferenceEntryTracker = remember(conversation.id, conversationInitialized) {
        WorkspaceFileReferenceEntryTracker(
            initiallyEnteredKeys = initialWorkspaceFileReferenceEntryKeys(
                messageNodes = conversation.messageNodes,
                conversationInitialized = conversationInitialized,
                workspaceIdForMessage = { message ->
                    resolveWorkspaceFileReferenceFallbackWorkspaceId(
                        message = message,
                        conversation = conversation,
                        settings = settings,
                        activeProject = activeProject,
                    )
                },
            ),
        )
    }
    CompositionLocalProvider(
        LocalWorkspaceFileReferenceEntryTracker provides workspaceFileReferenceEntryTracker,
    ) {
        SharedTransitionLayout(modifier = modifier) {
            AnimatedContent(
                targetState = previewMode,
                label = "ChatListMode",
                transitionSpec = {
                    (fadeIn() + scaleIn(initialScale = 0.8f) togetherWith fadeOut() + scaleOut(targetScale = 0.8f))
                }
            ) { target ->
                if (target) {
                    ChatListPreview(
                        innerPadding = innerPadding,
                        conversation = conversation,
                        settings = settings,
                        onJumpToMessage = onJumpToMessage,
                        animatedVisibilityScope = this@AnimatedContent,
                        initialSearchQuery = initialSearchQuery,
                    )
                } else {
                    ChatListNormal(
                        innerPadding = innerPadding,
                        conversation = conversation,
                        state = state,
                        loading = loading,
                        generationRetryStatus = generationRetryStatus,
                        generationError = generationError,
                        onRetryFailedTurn = onRetryFailedTurn,
                        onContinueFailedTurn = onContinueFailedTurn,
                        onDismissGenerationError = onDismissGenerationError,
                        liveTranscripts = liveTranscripts,
                        settings = settings,
                        activeProject = activeProject,
                        recentlyRestoredNodeIds = recentlyRestoredNodeIds,
                        onAssistantAvatarLongPress = onAssistantAvatarLongPress,
                        onRegenerate = onRegenerate,
                        onContinue = onContinue,
                        onEdit = onEdit,
                        onForkMessage = onForkMessage,
                        onDelete = onDelete,
                        onUpdateMessage = onUpdateMessage,
                        onUpdateConversation = onUpdateConversation,
                        canLoadOlderHistory = canLoadOlderHistory,
                        loadingOlderHistory = loadingOlderHistory,
                        onLoadOlderHistory = onLoadOlderHistory,
                        onReadPositionSample = onReadPositionSample,
                        onEditContextSummary = onEditContextSummary,
                        sendScrollRequest = sendScrollRequest,
                        onSendScrollRequestHandled = onSendScrollRequestHandled,
                        onQuoteFollowUp = onQuoteFollowUp,
                        onReferenceImage = onReferenceImage,
                        animatedVisibilityScope = this@AnimatedContent,
                    )
                }
            }
        }
    }
}

private fun Conversation.updateSessionMemoryContent(
    memoryId: Int,
    content: String,
): Conversation {
    val trimmedContent = content.trim()
    if (trimmedContent.isBlank()) return this

    var memoryChanged = false
    val updatedSessionMemories = sessionMemories.map { memory ->
        if (memory.id == memoryId && memory.content != trimmedContent) {
            memoryChanged = true
            memory.copy(
                content = trimmedContent,
                updatedAt = System.currentTimeMillis()
            )
        } else {
            memory
        }
    }
    if (!memoryChanged) return this

    return copy(
        sessionMemories = updatedSessionMemories,
        messageNodes = messageNodes.mapUsedSessionMemory(memoryId) { usedMemory ->
            usedMemory.copy(memoryContent = trimmedContent)
        }
    )
}

private fun Conversation.deleteSessionMemory(memoryId: Int): Conversation {
    val updatedSessionMemories = sessionMemories.filterNot { it.id == memoryId }
    if (updatedSessionMemories.size == sessionMemories.size) return this

    return copy(
        sessionMemories = updatedSessionMemories,
        messageNodes = messageNodes.mapUsedSessionMemoryList { usedMemories ->
            usedMemories.filterNot { it.memoryId == memoryId }
        }
    )
}

private fun List<MessageNode>.mapUsedSessionMemory(
    memoryId: Int,
    transform: (me.rerere.ai.ui.UsedSessionMemory) -> me.rerere.ai.ui.UsedSessionMemory,
): List<MessageNode> = mapUsedSessionMemoryList { usedMemories ->
    usedMemories.map { usedMemory ->
        if (usedMemory.memoryId == memoryId) transform(usedMemory) else usedMemory
    }
}

private fun List<MessageNode>.mapUsedSessionMemoryList(
    transform: (List<me.rerere.ai.ui.UsedSessionMemory>) -> List<me.rerere.ai.ui.UsedSessionMemory>,
): List<MessageNode> {
    var anyNodeChanged = false
    val updatedNodes = map { node ->
        var nodeChanged = false
        val updatedMessages = node.messages.map { message ->
            val usedMemories = message.usedSessionMemories ?: return@map message
            val updatedUsedMemories = transform(usedMemories)
            if (updatedUsedMemories == usedMemories) {
                message
            } else {
                nodeChanged = true
                message.copy(usedSessionMemories = updatedUsedMemories.ifEmpty { null })
            }
        }
        if (nodeChanged) {
            anyNodeChanged = true
            node.copy(messages = updatedMessages)
        } else {
            node
        }
    }
    return if (anyNodeChanged) updatedNodes else this
}

// 按内容相等复用旧实例：流式 tick 会全量重建各类派生集合/对象，经此中转后
// 内容未变时返回上一次的实例，让下游组合函数在引用比较（strong skipping）下跳过重组
@Composable
private fun <T> rememberStableValue(value: T): T = remember(value) { value }

@Composable
private fun SharedTransitionScope.ChatListNormal(
    innerPadding: PaddingValues,
    conversation: Conversation,
    state: LazyListState,
    liveTranscripts: Flow<List<MessageNode>>?,
    loading: Boolean,
    generationRetryStatus: GenerationRetryStatus? = null,
    generationError: ConversationGenerationError? = null,
    onRetryFailedTurn: () -> Unit = {},
    onContinueFailedTurn: () -> Unit = {},
    onDismissGenerationError: () -> Unit = {},
    settings: Settings,
    activeProject: Project? = null,
    recentlyRestoredNodeIds: Set<Uuid> = emptySet(),
    onAssistantAvatarLongPress: ((Assistant) -> Unit)?,
    onRegenerate: (UIMessage) -> Unit,
    onContinue: (UIMessage) -> Unit,
    onEdit: (UIMessage) -> Unit,
    onForkMessage: (UIMessage) -> Unit,
    onDelete: (UIMessage) -> Unit,
    onUpdateMessage: (MessageNode) -> Unit,
    onUpdateConversation: (Conversation) -> Unit,
    canLoadOlderHistory: Boolean,
    loadingOlderHistory: Boolean,
    onLoadOlderHistory: () -> Unit,
    onReadPositionSample: (nodeId: Uuid, offset: Int) -> Unit,
    onEditContextSummary: () -> Unit,
    sendScrollRequest: ChatSendScrollRequest?,
    onSendScrollRequestHandled: (Long) -> Unit,
    onQuoteFollowUp: (String) -> Unit,
    onReferenceImage: (UIMessagePart.Image) -> Unit,
    animatedVisibilityScope: AnimatedVisibilityScope,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val listItemSpacingPx = with(density) { ChatListItemSpacing.roundToPx() }
    val bottomMarkerHeightPx = with(density) { ScrollBottomBaseHeight.roundToPx() }
    val autoFollowBottomThresholdPx = with(density) { AutoFollowBottomThreshold.roundToPx() }
    val autoFollowReattachMinDownwardDragPx = with(density) { AutoFollowReattachMinDownwardDrag.toPx() }
    val liveNodes = liveTranscripts?.collectAsStateWithLifecycle(initialValue = emptyList())?.value.orEmpty()
    // Only the rendered list contains drafts. History, selection, exports and read positions
    // still use the saved conversation.
    val displayNodes = remember(conversation.messageNodes, liveNodes) {
        appendLiveTranscripts(conversation.messageNodes, liveNodes)
    }
    val streaming = loading || liveTranscripts != null
    val streamingState by rememberUpdatedState(streaming)
    val loadingState by rememberUpdatedState(loading)
    val loadingOlderState by rememberUpdatedState(loadingOlderHistory)
    var isRecentScroll by remember { mutableStateOf(false) }
    var autoFollowState by remember(conversation.id) { mutableStateOf(ChatAutoFollowState()) }
    var isUserTouching by remember(conversation.id) { mutableStateOf(false) }
    var sendScrollDetachedByUser by remember(conversation.id) { mutableStateOf(false) }
    var activeSendScrollAnchor by remember(conversation.id) { mutableStateOf<ChatSendScrollAnchor?>(null) }
    var animatedSendScrollRequestId by remember(conversation.id) { mutableStateOf<Long?>(null) }
    var sendScrollAnimationRetryCount by remember(conversation.id) { mutableStateOf(0) }
    var loadingIndicatorHeightPx by remember(conversation.id) { mutableStateOf(0) }
    val messageItemHeightsPx = remember(conversation.id) { mutableStateMapOf<Uuid, Int>() }
    val conversationUpdated by rememberUpdatedState(conversation)
    // 上层（ChatPage）每个流式 tick 都会重组，部分回调实例随之重建。条目内改为捕获这些
    // rememberUpdatedState 中转值：捕获的是稳定的 State 实例，未变化消息的 ChatMessage
    // 参数保持相等，整条消息可跳过重组——每次更新只重建正在生成的那条
    val onRegenerateUpdated by rememberUpdatedState(onRegenerate)
    val onContinueUpdated by rememberUpdatedState(onContinue)
    val onEditUpdated by rememberUpdatedState(onEdit)
    val onForkMessageUpdated by rememberUpdatedState(onForkMessage)
    val onDeleteUpdated by rememberUpdatedState(onDelete)
    val onUpdateMessageUpdated by rememberUpdatedState(onUpdateMessage)
    val onUpdateConversationUpdated by rememberUpdatedState(onUpdateConversation)
    val onQuoteFollowUpUpdated by rememberUpdatedState(onQuoteFollowUp)
    val onReferenceImageUpdated by rememberUpdatedState(onReferenceImage)
    val onAssistantAvatarLongPressUpdated by rememberUpdatedState(onAssistantAvatarLongPress)
    val context = LocalContext.current
    val navController = LocalNavController.current
    val defaultAssistantName = stringResource(R.string.assistant_page_default_assistant)
    val groupChatTemplateForConversation = remember(settings.groupChatTemplates, conversation.assistantId) {
        settings.groupChatTemplates.firstOrNull { it.id == conversation.assistantId }
    }
    val assistantsById = remember(settings.assistants) { settings.assistants.associateBy { it.id } }
    val modelsById = remember(settings.providers) {
        buildMap<Uuid, Model> {
            settings.providers.forEach { provider ->
                provider.models.forEach { model ->
                    putIfAbsent(model.id, model)
                }
            }
        }
    }
    val seatDisplayNames = remember(groupChatTemplateForConversation, assistantsById, defaultAssistantName) {
        groupChatTemplateForConversation?.buildSeatDisplayNames(
            assistantsById = assistantsById,
            defaultName = defaultAssistantName,
        ).orEmpty()
    }
    val effectiveDisplay = remember(settings) { settings.getEffectiveDisplaySetting() }
    val messageNodeCount = conversation.messageNodes.size
    val compressionMarkerIndexes = remember(
        conversation.contextSummaryBoundaries,
        messageNodeCount,
    ) {
        conversation.contextSummaryBoundaries
            .asSequence()
            .filter { it in 0 until messageNodeCount }
            .toSet()
    }
    val latestCompressionMarkerIndex = remember(compressionMarkerIndexes) {
        compressionMarkerIndexes.maxOrNull()
    }
    val pendingCompressionMarkerIndex = remember(
        conversation.contextSummaryPendingBoundaryIndex,
        messageNodeCount,
    ) {
        conversation.contextSummaryPendingBoundaryIndex
            .takeIf { it in 0 until messageNodeCount }
    }
    val processDisplayPlanner = remember(conversation.id) {
        IncrementalChatProcessDisplayPlanner()
    }
    val processDisplayPlan = remember(conversation.messageNodes, loading) {
        processDisplayPlanner.plan(
            nodes = conversation.messageNodes,
            keepTrailingProcessOwnerVisible = !loading,
        )
    }
    val isTrailingInterrupted = remember(conversation.messageNodes) {
        isTrailingTurnInterrupted(conversation.messageNodes)
    }
    val canRetryFailedTurn = remember(conversation.messageNodes) {
        resolveRetryTargetMessage(conversation) != null
    }
    val canContinueFailedTurn = remember(conversation.messageNodes, groupChatTemplateForConversation) {
        groupChatTemplateForConversation == null && resolveContinueTargetMessage(conversation) != null
    }
    val currentGenerationNodeIndexes = remember(conversation.messageNodes) {
        findCurrentGenerationNodeIndexes(conversation.messageNodes)
    }
    val reasoningBodyStates = remember(conversation.id) {
        mutableStateMapOf<String, ReasoningBodyState>()
    }
    var activeToolPreviewKey by remember(conversation.id) { mutableStateOf<String?>(null) }
    var activeToolPreviewSnapshot by remember(conversation.id) { mutableStateOf<ToolPreviewContent?>(null) }
    val toolPreviewTabStates = remember(conversation.id) {
        mutableStateMapOf<String, Int>()
    }
    val activeToolPreviewContent = activeToolPreviewKey?.let { key ->
        conversation.findToolPreviewContent(key)
    }
    val displayedToolPreviewContent = activeToolPreviewContent
        ?: activeToolPreviewSnapshot?.takeIf { snapshot ->
            activeToolPreviewKey == toolPreviewKey(snapshot.toolName, snapshot.toolCallId)
        }
    // 常驻回调实例：内部经 conversationUpdated 读取最新会话。若直接捕获 conversation，
    // 每个流式 tick 都会产生新实例，连带所有可见消息的参数失效而无法跳过重组
    val openToolPreview: (String, String, Boolean) -> Unit = remember(conversation.id) {
        { toolCallId, toolName, hasResult ->
            val key = toolPreviewKey(toolName, toolCallId)
            if (toolName == "search_agent" && key !in toolPreviewTabStates) {
                toolPreviewTabStates[key] = if (hasResult) 0 else 1
            }
            activeToolPreviewSnapshot = conversationUpdated.findToolPreviewContent(key)
            activeToolPreviewKey = key
        }
    }
    LaunchedEffect(activeToolPreviewKey, activeToolPreviewContent) {
        if (activeToolPreviewContent != null) {
            activeToolPreviewSnapshot = activeToolPreviewContent
        }
    }
    val visibleMessageNeighbors = remember(displayNodes.size, processDisplayPlan.hiddenNodeIndexes) {
        val previousVisibleIndexByIndex = IntArray(displayNodes.size) { -1 }
        val nextVisibleIndexByIndex = IntArray(displayNodes.size) { -1 }
        var lastVisibleIndex = -1
        displayNodes.indices.forEach { index ->
            previousVisibleIndexByIndex[index] = lastVisibleIndex
            if (index !in processDisplayPlan.hiddenNodeIndexes) {
                lastVisibleIndex = index
            }
        }
        var nextVisibleIndex = -1
        displayNodes.indices.reversed().forEach { index ->
            nextVisibleIndexByIndex[index] = nextVisibleIndex
            if (index !in processDisplayPlan.hiddenNodeIndexes) {
                nextVisibleIndex = index
            }
        }
        VisibleMessageNeighbors(
            previousVisibleIndexByIndex = previousVisibleIndexByIndex,
            nextVisibleIndexByIndex = nextVisibleIndexByIndex,
        )
    }

    fun resolveAssistantForMessage(message: UIMessage): Assistant? {
        return message.speakerSeatId
            ?.let { seatId ->
                groupChatTemplateForConversation?.seats?.firstOrNull { it.id == seatId }
            }
            ?.let { seat ->
                assistantsById[seat.assistantId]?.let { resolved ->
                    val displayName = seatDisplayNames[seat.id]
                    if (displayName.isNullOrBlank() || displayName == resolved.name) {
                        resolved
                    } else {
                        resolved.copy(name = displayName)
                    }
                }
            }
            ?: message.speakerAssistantId
                ?.let { speakerId -> assistantsById[speakerId] }
            ?: assistantsById[conversation.assistantId]
    }

    fun resolveWorkspaceFileReferenceContextForMessage(
        assistant: Assistant?,
    ): WorkspaceFileReferenceContext? {
        val workspaceId = if (groupChatTemplateForConversation == null) {
            resolveEffectiveWorkspaceLocation(
                assistantWorkspaceId = assistant?.workspaceId,
                projectWorkspaceId = activeProject?.workspaceId,
                projectWorkspaceCwd = activeProject?.workspaceCwd,
                conversationWorkspaceId = conversation.workspaceOverrideId,
                conversationWorkspaceCwd = conversation.workspaceCwd,
                allowConversationOverride = assistant?.allowConversationWorkspaceOverride == true,
                projectFeatureEnabled = settings.projectFeatureEnabled,
            ).workspaceId
        } else {
            assistant?.workspaceId
        }
        return workspaceId
            ?.takeIf { it.isNotBlank() }
            ?.let(::WorkspaceFileReferenceContext)
    }

    fun buildAssistantDisplayIdentity(
        message: UIMessage,
        model: Model?,
        assistant: Assistant?,
    ): AssistantDisplayIdentity? {
        if (message.role != MessageRole.ASSISTANT) return null
        val assistantIdentity = assistant?.takeIf {
            groupChatTemplateForConversation != null || it.useAssistantAvatar || model == null
        }
        return AssistantDisplayIdentity(
            seatId = message.speakerSeatId,
            assistantId = assistantIdentity?.id ?: message.speakerAssistantId,
            modelId = if (assistantIdentity == null) {
                model?.id ?: message.modelId
            } else {
                null
            },
            displayName = when {
                assistantIdentity != null -> assistantIdentity.name
                model != null -> model.displayName
                else -> defaultAssistantName
            },
            usesAssistantAvatar = assistantIdentity != null,
        )
    }

    val currentConversationState = rememberUpdatedState(conversation)
    val onCitationClick = remember {
        { citationId: String ->
            run findCitation@{
                currentConversationState.value.currentMessages.forEach { message ->
                    message.parts.forEach { part ->
                        if (part is UIMessagePart.ToolResult && part.toolName == "search_web") {
                            val items = part.content.jsonObject["items"]?.jsonArray ?: return@forEach
                            items.forEach { item ->
                                val id = item.jsonObject["id"]?.jsonPrimitive?.content ?: return@forEach
                                val url = item.jsonObject["url"]?.jsonPrimitive?.content ?: return@forEach
                                if (citationId == id) {
                                    context.openUrl(url)
                                    return@findCitation
                                }
                            }
                        }
                        if (part is UIMessagePart.ToolResult && part.toolName == "search_agent") {
                            val sources = part.content.jsonObject["sources"]?.jsonArray ?: return@forEach
                            sources.forEach { source ->
                                val id = source.jsonObject["id"]?.jsonPrimitive?.content ?: return@forEach
                                val url = source.jsonObject["url"]?.jsonPrimitive?.content ?: return@forEach
                                if (citationId == id) {
                                    context.openUrl(url)
                                    return@findCitation
                                }
                            }
                        }
                    }
                }
            }
            Unit
        }
    }
    val isAtListTop by remember(state) {
        derivedStateOf {
            !state.canScrollBackward ||
                (state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset <= 20)
        }
    }
    val canTriggerLoadOlder by remember(canLoadOlderHistory, loadingOlderHistory, isAtListTop) {
        derivedStateOf {
            canLoadOlderHistory &&
                !loadingOlderHistory &&
                isAtListTop
        }
    }

    fun clearSendScrollAnchor() {
        activeSendScrollAnchor = null
        animatedSendScrollRequestId = null
        sendScrollAnimationRetryCount = 0
    }

    fun detachSendScrollByUser(markScrolledAway: Boolean = true) {
        val anchor = activeSendScrollAnchor
        if (anchor != null) {
            sendScrollDetachedByUser = true
            animatedSendScrollRequestId = anchor.requestId
            sendScrollAnimationRetryCount = 0
        }
        if (markScrolledAway && streamingState) {
            autoFollowState = ChatAutoFollowState(
                userScrolledAway = true,
                shouldAutoFollowGeneration = false,
            )
        }
    }

    fun LazyListState.isCloseToBottom(): Boolean {
        val layout = layoutInfo
        val lastItem = layout.visibleItemsInfo.lastOrNull()
        return isChatListCloseToBottom(
            totalItemsCount = layout.totalItemsCount,
            lastVisibleItemIndex = lastItem?.index,
            lastVisibleItemKey = lastItem?.key,
            expectedBottomKey = ScrollBottomKey,
            lastVisibleItemBottomPx = lastItem?.let { it.offset + it.size },
            viewportEndOffsetPx = layout.viewportEndOffset,
            afterContentPaddingPx = layout.afterContentPadding,
            canScrollForward = canScrollForward,
            thresholdPx = autoFollowBottomThresholdPx,
        )
    }

    LaunchedEffect(sendScrollRequest, conversation.messageNodes) {
        val request = sendScrollRequest ?: return@LaunchedEffect
        val node = conversation.messageNodes
            .getOrNull(request.expectedMessageIndex)
            ?.takeIf { it.role == MessageRole.USER }
            ?: conversation.messageNodes
                .drop(request.expectedMessageIndex.coerceAtLeast(0))
                .firstOrNull { it.role == MessageRole.USER }
            ?: return@LaunchedEffect

        sendScrollDetachedByUser = false
        activeSendScrollAnchor = ChatSendScrollAnchor(
            requestId = request.id,
            nodeId = node.id,
        )
        animatedSendScrollRequestId = null
        sendScrollAnimationRetryCount = 0
        onSendScrollRequestHandled(request.id)
    }

    val sendScrollAnchor = activeSendScrollAnchor
    val sendScrollAnchorIndex = sendScrollAnchor
        ?.nodeId
        ?.let { nodeId -> conversation.messageNodes.indexOfFirst { it.id == nodeId } }
        ?: -1

    LaunchedEffect(sendScrollAnchor?.nodeId, sendScrollAnchorIndex) {
        if (sendScrollAnchor != null && sendScrollAnchorIndex < 0) {
            clearSendScrollAnchor()
            sendScrollDetachedByUser = false
        }
    }

    // 布局信息与条目高度表每帧都在变化，只有送场滚动锚点激活时才需要读取；
    // 用 derivedStateOf 让无锚点的常态下不订阅这些每帧状态，避免整表重组。
    val sendScrollMetrics by remember(state, conversation.id, bottomMarkerHeightPx, listItemSpacingPx) {
        derivedStateOf {
            val anchor = activeSendScrollAnchor ?: return@derivedStateOf null
            val nodes = conversationUpdated.messageNodes
            val anchorIndex = nodes.indexOfFirst { it.id == anchor.nodeId }
            if (anchorIndex < 0) return@derivedStateOf null
            val layoutInfo = state.layoutInfo
            val heights = nodes.map { node -> messageItemHeightsPx[node.id] ?: 0 }
            ChatSendScrollMetrics(
                totalItemsCount = layoutInfo.totalItemsCount,
                viewportHeightPx = layoutInfo.viewportSize.height,
                afterContentPaddingPx = layoutInfo.afterContentPadding,
                userMessageHeightPx = heights.getOrElse(anchorIndex) { 0 },
                trailingContentHeightPx = resolveSendScrollTrailingContentHeightPx(
                    anchorIndex = anchorIndex,
                    messageItemHeightsPx = heights,
                    loading = loadingState,
                    loadingIndicatorHeightPx = loadingIndicatorHeightPx,
                    bottomMarkerHeightPx = bottomMarkerHeightPx,
                    itemSpacingPx = listItemSpacingPx,
                ),
            )
        }
    }
    val sendScrollTotalItemsCount = sendScrollMetrics?.totalItemsCount ?: 0
    val sendScrollViewportHeightPx = sendScrollMetrics?.viewportHeightPx ?: 0
    val sendScrollLayout by remember(state, conversation.id) {
        derivedStateOf {
            sendScrollMetrics?.let { metrics ->
                if (metrics.userMessageHeightPx > 0 && metrics.viewportHeightPx > 0) {
                    resolveSendScrollLayout(
                        viewportHeightPx = metrics.viewportHeightPx,
                        userMessageHeightPx = metrics.userMessageHeightPx,
                        trailingContentHeightPx = metrics.trailingContentHeightPx,
                        afterContentPaddingPx = metrics.afterContentPaddingPx,
                    )
                } else {
                    null
                }
            }
        }
    }
    val sendScrollDynamicSpacerHeight = with(density) {
        (sendScrollLayout?.dynamicSpacerHeightPx ?: 0).toDp()
    }
    // 仅在零跳动条件下回收底部透明垫片：
    // 1) 回复已自然撑满屏幕（垫片归零）；2) 用户已脱离且向上翻远到垫片完全滑出视口之外。
    // 流式且未脱离时的溢出交接仍由下方 handoff 逻辑接管，避免两者竞态。
    val canReleaseSendScrollAnchorWithoutJump by remember(state, conversation.id) {
        derivedStateOf {
            val anchor = activeSendScrollAnchor ?: return@derivedStateOf false
            if (streamingState && !sendScrollDetachedByUser) return@derivedStateOf false
            val layout = sendScrollLayout
            val layoutInfo = state.layoutInfo
            val bottomSpacerVisible = layoutInfo.visibleItemsInfo.any { it.key == ScrollBottomKey }
            shouldReleaseSendScrollAnchorWithoutJump(
                hasActiveAnchor = true,
                initialAnimationDone = animatedSendScrollRequestId == anchor.requestId,
                detachedByUser = sendScrollDetachedByUser,
                dynamicSpacerHeightPx = layout?.dynamicSpacerHeightPx ?: 0,
                replyAreaOverflowing = layout?.replyAreaOverflowing,
                bottomSpacerVisible = bottomSpacerVisible,
                hasVisibleItems = layoutInfo.visibleItemsInfo.isNotEmpty(),
            )
        }
    }
    LaunchedEffect(canReleaseSendScrollAnchorWithoutJump) {
        if (canReleaseSendScrollAnchorWithoutJump) {
            clearSendScrollAnchor()
            if (!streamingState) {
                sendScrollDetachedByUser = false
            }
        }
    }
    // 流式更新间隔只取决于最后一条消息是否在屏内，整表共用一份派生状态，
    // 避免每个可见条目各自订阅每帧变化的布局信息。
    val streamingTailContentUpdateIntervalMs by remember(state) {
        derivedStateOf {
            if (!loadingState) {
                0L
            } else {
                val nodes = conversationUpdated.messageNodes
                resolveStreamingContentUpdateIntervalMs(
                    index = nodes.lastIndex,
                    messageCount = nodes.size,
                    loading = true,
                    layoutInfo = state.layoutInfo,
                )
            }
        }
    }
    val sendScrollInitialAnimationDone = sendScrollAnchor != null &&
        animatedSendScrollRequestId == sendScrollAnchor.requestId
    val sendScrollLocksBottom = shouldLockSendScrollPosition(
        hasPendingRequest = sendScrollRequest != null,
        hasActiveAnchor = sendScrollAnchor != null,
        initialAnimationDone = sendScrollInitialAnimationDone,
        replyAreaOverflowing = sendScrollLayout?.replyAreaOverflowing,
        detachedByUser = sendScrollDetachedByUser,
    )

    // key 保持与旧版等价的子集：metrics 里的 trailingContentHeightPx 会随流式回复长高而变化，
    // 若整个 metrics 作 key，初始滚动动画会被反复打断。
    LaunchedEffect(
        sendScrollAnchor?.requestId,
        sendScrollAnchorIndex,
        sendScrollMetrics?.userMessageHeightPx,
        sendScrollLayout?.userMessageScrollOffsetPx,
        sendScrollTotalItemsCount,
        sendScrollViewportHeightPx,
        sendScrollAnimationRetryCount,
    ) {
        val anchor = sendScrollAnchor ?: return@LaunchedEffect
        if (sendScrollAnchorIndex < 0) return@LaunchedEffect
        if (sendScrollDetachedByUser) return@LaunchedEffect
        if (animatedSendScrollRequestId == anchor.requestId) return@LaunchedEffect

        repeat(2) { withFrameNanos { } }
        if (activeSendScrollAnchor?.requestId != anchor.requestId) return@LaunchedEffect
        if (sendScrollDetachedByUser || isUserTouching) {
            detachSendScrollByUser(markScrolledAway = true)
            return@LaunchedEffect
        }
        if (
            sendScrollTotalItemsCount <= sendScrollAnchorIndex ||
            sendScrollViewportHeightPx <= 0
        ) {
            if (sendScrollAnimationRetryCount < SendScrollMaxAnimationRetryCount) {
                delay(SendScrollAnimationRetryDelayMs)
                sendScrollAnimationRetryCount += 1
            } else {
                animatedSendScrollRequestId = anchor.requestId
                sendScrollAnimationRetryCount = 0
            }
            return@LaunchedEffect
        }

        val scrollOffset = sendScrollLayout?.userMessageScrollOffsetPx
        val targetOffset = scrollOffset ?: 0
        val animated = state.tryAnimateSendScrollToItem(
            index = sendScrollAnchorIndex,
            scrollOffset = targetOffset,
        )
        if (activeSendScrollAnchor?.requestId != anchor.requestId) return@LaunchedEffect
        if (!animated) {
            if (sendScrollDetachedByUser || isUserTouching || state.isScrollInProgress) {
                detachSendScrollByUser(markScrolledAway = true)
            } else if (sendScrollAnimationRetryCount < SendScrollMaxAnimationRetryCount) {
                delay(SendScrollAnimationRetryDelayMs)
                sendScrollAnimationRetryCount += 1
            } else {
                animatedSendScrollRequestId = anchor.requestId
                sendScrollAnimationRetryCount = 0
            }
            return@LaunchedEffect
        }

        if (scrollOffset == null) {
            if (sendScrollAnimationRetryCount < SendScrollMaxAnimationRetryCount) {
                delay(SendScrollAnimationRetryDelayMs)
                sendScrollAnimationRetryCount += 1
            } else {
                animatedSendScrollRequestId = anchor.requestId
                sendScrollAnimationRetryCount = 0
            }
            return@LaunchedEffect
        }

        val reachedTarget = state.firstVisibleItemIndex == sendScrollAnchorIndex &&
            abs(state.firstVisibleItemScrollOffset - scrollOffset) <= 2
        if (!reachedTarget) {
            if (sendScrollDetachedByUser || isUserTouching || state.isScrollInProgress) {
                detachSendScrollByUser(markScrolledAway = true)
            } else if (sendScrollAnimationRetryCount < SendScrollMaxAnimationRetryCount) {
                delay(SendScrollAnimationRetryDelayMs)
                sendScrollAnimationRetryCount += 1
            } else {
                animatedSendScrollRequestId = anchor.requestId
                sendScrollAnimationRetryCount = 0
            }
            return@LaunchedEffect
        }

        sendScrollAnimationRetryCount = 0
        animatedSendScrollRequestId = anchor.requestId
    }

    val autoFollowNestedScrollConnection = remember(state, conversation.id, autoFollowReattachMinDownwardDragPx) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) {
                    if (available.y > 0f && activeSendScrollAnchor != null) {
                        // 手指向下滑（向上翻看历史）：只交出定位控制并禁止自动跟随拉回，
                        // 保留底部透明垫片高度，列表只移动手指滑过的距离，不会瞬间掉回底部。
                        detachSendScrollByUser(markScrolledAway = true)
                    } else if (available.y < 0f && activeSendScrollAnchor != null) {
                        // 手指向上滑：仅中止未完成的初始定位动画，不抽空可见垫片避免反向闪掉。
                        val anchor = activeSendScrollAnchor
                        if (anchor != null && animatedSendScrollRequestId != anchor.requestId) {
                            animatedSendScrollRequestId = anchor.requestId
                            sendScrollAnimationRetryCount = 0
                        }
                    }
                    if (streamingState) {
                        autoFollowState = autoFollowState.onUserScrollInput(
                            deltaY = available.y,
                            minDownwardDragToReattachPx = autoFollowReattachMinDownwardDragPx,
                        )
                    }
                }
                return Offset.Zero
            }
        }
    }

    // 聊天选择
    val selectedItems = remember { mutableStateListOf<Uuid>() }
    var selecting by remember { mutableStateOf(false) }
    var showExportSheet by remember { mutableStateOf(false) }

    // 与单条消息无关的回调提到列表外常驻，避免每条可见消息在流式 tick 中因捕获
    // navController / selectedItems 等不稳定对象而击穿 strong skipping 重组跳过。
    val handleUpdateMessageCallback: (MessageNode) -> Unit = remember {
        { updatedNode -> onUpdateMessageUpdated(updatedNode) }
    }
    val handleEditLorebookEntry: (me.rerere.ai.ui.UsedLorebookEntry) -> Unit = remember(navController) {
        { entry ->
            navController.navigate(Screen.SettingLorebookDetail(entry.lorebookId, entry.entryId))
        }
    }
    val handleModeClick: (me.rerere.ai.ui.UsedMode) -> Unit = remember(navController) {
        { mode ->
            // Navigate to Modes page and scroll to the specific mode
            navController.navigate(Screen.SettingModes(scrollToModeId = mode.modeId))
        }
    }
    val handleUpdateSessionMemory: (Int, String) -> Unit = remember(conversation.id) {
        { memoryId, content ->
            val currentConversation = conversationUpdated
            val updatedConversation = currentConversation.updateSessionMemoryContent(
                memoryId = memoryId,
                content = content
            )
            if (updatedConversation != currentConversation) {
                onUpdateConversationUpdated(updatedConversation)
            }
        }
    }
    val handleDeleteSessionMemory: (Int) -> Unit = remember(conversation.id) {
        { memoryId ->
            val currentConversation = conversationUpdated
            val updatedConversation = currentConversation.deleteSessionMemory(memoryId)
            if (updatedConversation != currentConversation) {
                onUpdateConversationUpdated(updatedConversation)
            }
        }
    }
    val handleQuoteFollowUpCallback: (String) -> Unit = remember {
        { quoted -> onQuoteFollowUpUpdated(quoted) }
    }
    val handleReferenceImageCallback: (UIMessagePart.Image) -> Unit = remember {
        { image -> onReferenceImageUpdated(image) }
    }
    val startShareFromNode: (Uuid) -> Unit = remember(conversation.id) {
        { targetNodeId ->
            selecting = true
            selectedItems.clear()
            val nodes = conversationUpdated.messageNodes
            val nodeIndex = nodes.indexOfFirst { it.id == targetNodeId }
            // 节点已从最新会话中移除时不做选择，避免静默选中空集
            if (nodeIndex >= 0) {
                selectedItems.addAll(nodes.map { it.id }.subList(0, nodeIndex + 1))
            }
        }
    }

    // 自动跟随键盘滚动
    ImeLazyListAutoScroller(
        lazyListState = state,
        enabled = !sendScrollLocksBottom,
    )

    Box(
        modifier = Modifier
            .fillMaxSize(),
    ) {
        // Empty chat state removed - assistant icon now shown in TopBar

        LaunchedEffect(streaming, effectiveDisplay.autoScrollOnMessageGeneration, conversation.id, sendScrollLocksBottom) {
            if (sendScrollLocksBottom) {
                autoFollowState = ChatAutoFollowState(
                    userScrolledAway = true,
                    shouldAutoFollowGeneration = false,
                )
                return@LaunchedEffect
            }

            if (!streaming || !effectiveDisplay.autoScrollOnMessageGeneration) {
                autoFollowState = ChatAutoFollowState()
                if (activeSendScrollAnchor == null) {
                    sendScrollDetachedByUser = false
                }
                return@LaunchedEffect
            }

            if (sendScrollDetachedByUser) {
                autoFollowState = ChatAutoFollowState(
                    userScrolledAway = true,
                    shouldAutoFollowGeneration = false,
                )
                return@LaunchedEffect
            }

            val handingOffFromSendScroll = activeSendScrollAnchor != null &&
                sendScrollInitialAnimationDone &&
                sendScrollLayout?.replyAreaOverflowing == true
            if (handingOffFromSendScroll) {
                clearSendScrollAnchor()
                autoFollowState = ChatAutoFollowState(
                    userScrolledAway = false,
                    shouldAutoFollowGeneration = true,
                )
                return@LaunchedEffect
            }

            val atBottom = state.isCloseToBottom()
            autoFollowState = ChatAutoFollowState(
                userScrolledAway = !atBottom,
                shouldAutoFollowGeneration = atBottom,
            )
        }

        LaunchedEffect(state, streaming, effectiveDisplay.autoScrollOnMessageGeneration, sendScrollLocksBottom) {
            if (!effectiveDisplay.autoScrollOnMessageGeneration || sendScrollLocksBottom) return@LaunchedEffect

            var lastIndex = state.firstVisibleItemIndex
            var lastOffset = state.firstVisibleItemScrollOffset
            snapshotFlow {
                val layout = state.layoutInfo
                AutoFollowScrollSample(
                    touching = isUserTouching,
                    scrolling = state.isScrollInProgress,
                    index = state.firstVisibleItemIndex,
                    offset = state.firstVisibleItemScrollOffset,
                    atBottom = state.isCloseToBottom(),
                    canScrollForward = state.canScrollForward,
                    visibleItemsInfo = layout.visibleItemsInfo,
                    totalItemsCount = layout.totalItemsCount,
                    autoFollowState = autoFollowState,
                )
            }.collect { sample ->
                val movedAwayFromBottom = sample.index < lastIndex ||
                    (sample.index == lastIndex && sample.offset < lastOffset)
                lastIndex = sample.index
                lastOffset = sample.offset

                if (!streamingState) return@collect

                val nextState = sample.autoFollowState.onScrollObserved(
                    isTouching = sample.touching,
                    isScrollInProgress = sample.scrolling,
                    movedAwayFromBottom = movedAwayFromBottom,
                    isAtBottom = sample.atBottom,
                )
                if (nextState != autoFollowState) {
                    autoFollowState = nextState
                }

                if (
                    nextState.shouldRequestAutoFollowScroll(
                        loading = true,
                        isTouching = sample.touching,
                        isScrollInProgress = sample.scrolling,
                        canScrollForward = sample.canScrollForward,
                        hasVisibleItems = sample.visibleItemsInfo.isNotEmpty(),
                    )
                ) {
                    val targetIndex = (sample.totalItemsCount - 1).coerceAtLeast(0)
                    state.requestScrollToItem(targetIndex)
                }
            }
        }

        // 判断最近是否滚动
        LaunchedEffect(state.isScrollInProgress) {
            if (state.isScrollInProgress) {
                isRecentScroll = true
                delay(1500)
                isRecentScroll = false
            } else {
                delay(1500)
                isRecentScroll = false
            }
        }

        LaunchedEffect(state, conversation.id) {
            var lastNodeId: Uuid? = null
            var lastOffset = -1
            snapshotFlow { state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset }
                .collect { (index, offset) ->
                    val nodeId = conversationUpdated.messageNodes.getOrNull(index)?.id ?: return@collect
                    if (nodeId == lastNodeId && offset == lastOffset) {
                        return@collect
                    }
                    lastNodeId = nodeId
                    lastOffset = offset
                    onReadPositionSample(nodeId, offset)
                }
        }

        LazyColumn(
            state = state,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 16.dp) + PaddingValues(bottom = 32.dp) + innerPadding + androidx.compose.foundation.layout.WindowInsets.ime.asPaddingValues(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(ChatListItemSpacing),
            modifier = Modifier
                .sharedBounds(
                    sharedContentState = rememberSharedContentState(key = "conversation_list"),
                    animatedVisibilityScope = animatedVisibilityScope
                )
                .pointerInput(conversation.id) {
                    try {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                isUserTouching = event.changes.any { it.pressed }
                            }
                        }
                    } finally {
                        isUserTouching = false
                    }
                }
                .nestedScroll(autoFollowNestedScrollConnection)
                .fillMaxSize(),
        ) {
            itemsIndexed(
                items = displayNodes,
                key = { _, item -> item.id },
                contentType = { index, item ->
                    when {
                        index in processDisplayPlan.hiddenNodeIndexes -> {
                            if (processDisplayPlan.standaloneProcessSegmentsByIndex[index].isNullOrEmpty()) {
                                "hidden_node"
                            } else {
                                "standalone_process"
                            }
                        }

                        item.currentMessage.role == MessageRole.USER -> "user_message"
                        item.currentMessage.role == MessageRole.ASSISTANT -> "assistant_message"
                        else -> "other_message"
                    }
                },
            ) { index, node ->
                Column(
                    modifier = Modifier.onSizeChanged { size ->
                        if (messageItemHeightsPx[node.id] != size.height) {
                            messageItemHeightsPx[node.id] = size.height
                        }
                    }
                ) {
                    val message = node.currentMessage
                    val isLiveDraft = index >= conversation.messageNodes.size
                    // 展示计划每 tick 全量重建，这里按内容相等复用旧实例，
                    // 让未变化消息的集合参数在引用比较下保持稳定
                    val standaloneProcessSegments = rememberStableValue(
                        processDisplayPlan
                            .standaloneProcessSegmentsByIndex[index]
                            .orEmpty()
                    )
                    val standaloneAssistantOwnerMessage = processDisplayPlan
                        .standaloneAssistantOwnerIndexByIndex[index]
                        ?.let { ownerIndex -> conversation.messageNodes.getOrNull(ownerIndex)?.currentMessage }
                    val prefixedDisplaySegments = rememberStableValue(
                        processDisplayPlan
                            .prefixedDisplaySegmentsByIndex[index]
                            .orEmpty()
                    )
                    val trailingDisplaySegments = rememberStableValue(
                        processDisplayPlan
                            .trailingDisplaySegmentsByIndex[index]
                            .orEmpty()
                    )
                    val hideMessageCard = index in processDisplayPlan.hiddenNodeIndexes
                    val isSelected by remember(node.id) {
                        derivedStateOf { selectedItems.contains(node.id) }
                    }
                    val previousVisibleMessage = visibleMessageNeighbors.previousVisibleIndexByIndex[index]
                        .takeIf { it >= 0 }
                        ?.let { displayNodes[it].currentMessage }
                    val nextVisibleMessage = visibleMessageNeighbors.nextVisibleIndexByIndex[index]
                        .takeIf { it >= 0 }
                        ?.let { displayNodes[it].currentMessage }
                    val previousMessage = previousVisibleMessage
                    val isLast = index == displayNodes.lastIndex
                    val isLastVisible = !isLiveDraft && nextVisibleMessage == null
                    // 工具调用和工具结果会占用多个节点；本轮生成中的助手节点不能
                    // 因为后面追加了 TOOL 节点，就被误判为已经完成并显示工具栏。
                    val messageLoading = isLiveDraft || (loading && index in currentGenerationNodeIndexes)
                    val streamingContentUpdateIntervalMs = if (isLast) streamingTailContentUpdateIntervalMs else 0L
                    // 断流收尾会在末尾追加隐藏的打断标记节点或附属 TOOL 节点；
                    // 用 isLastVisible 判断“最后一条可见助手消息”，确保多轮工具调用断流后仍可继续。
                    val canContinue = isLastVisible &&
                        message.role == MessageRole.ASSISTANT &&
                        groupChatTemplateForConversation == null
                    val isInterruptedResumeTarget = canContinue && isTrailingInterrupted
                    val hiddenToolCallIds = rememberStableValue(
                        if (
                            index in processDisplayPlan.visibleTrailingProcessOwnerIndexes ||
                            trailingDisplaySegments.isNotEmpty()
                        ) {
                            emptySet()
                        } else {
                            conversation.messageNodes
                                .getOrNull(index + 1)
                                ?.currentMessage
                                ?.parts
                                ?.filterIsInstance<UIMessagePart.ToolResult>()
                                ?.asSequence()
                                ?.map { it.toolCallId }
                                ?.filter { it.isNotBlank() }
                                ?.toSet()
                                .orEmpty()
                        }
                    )
                    val modelForMessage = message.modelId?.let { modelsById[it] }
                    // 群聊改名场景下 resolve 可能每次返回新 copy，实例稳定化以支持跳过
                    val assistantForMessage = rememberStableValue(resolveAssistantForMessage(message))
                    val standaloneModelForMessage = standaloneAssistantOwnerMessage
                        ?.modelId
                        ?.let { modelsById[it] }
                    val standaloneAssistantForMessage = rememberStableValue(
                        standaloneAssistantOwnerMessage?.let(::resolveAssistantForMessage)
                    )
                    // 身份对象按内容相等复用旧实例，避免每 tick 为所有可见消息重复分配
                    val currentAssistantDisplayIdentity = rememberStableValue(
                        buildAssistantDisplayIdentity(
                            message = message,
                            model = modelForMessage,
                            assistant = assistantForMessage,
                        )
                    )
                    val standaloneAssistantDisplayIdentity = rememberStableValue(
                        standaloneAssistantOwnerMessage?.let { ownerMessage ->
                            buildAssistantDisplayIdentity(
                                message = ownerMessage,
                                model = standaloneModelForMessage,
                                assistant = standaloneAssistantForMessage,
                            )
                        }
                    )
                    val previousAssistantDisplayIdentity = rememberStableValue(
                        previousVisibleMessage?.let { visibleMessage ->
                            buildAssistantDisplayIdentity(
                                message = visibleMessage,
                                model = visibleMessage.modelId?.let { modelsById[it] },
                                assistant = resolveAssistantForMessage(visibleMessage),
                            )
                        }
                    )
                    val speakerChanged = previousMessage?.role == MessageRole.ASSISTANT &&
                        message.role == MessageRole.ASSISTANT &&
                        previousAssistantDisplayIdentity != currentAssistantDisplayIdentity
                    val previousRole = if (speakerChanged) null else previousMessage?.role
                    val standaloneSpeakerChanged = previousVisibleMessage?.role == MessageRole.ASSISTANT &&
                        standaloneAssistantOwnerMessage?.role == MessageRole.ASSISTANT &&
                        previousAssistantDisplayIdentity != standaloneAssistantDisplayIdentity
                    val standalonePreviousRole = if (standaloneSpeakerChanged) null else previousVisibleMessage?.role
                    val showAssistantHeader = message.role != MessageRole.ASSISTANT ||
                        previousAssistantDisplayIdentity != currentAssistantDisplayIdentity
                    val showStandaloneAssistantHeader = standaloneAssistantOwnerMessage?.role == MessageRole.ASSISTANT &&
                        previousAssistantDisplayIdentity != standaloneAssistantDisplayIdentity
                    val showInlineTokenUsage = message.role != MessageRole.ASSISTANT ||
                        nextVisibleMessage?.role != MessageRole.ASSISTANT

                    if (standaloneProcessSegments.isNotEmpty()) {
                        val standaloneRenderBlocks = remember(standaloneProcessSegments) {
                            buildMessageRenderBlocksFromSegments(standaloneProcessSegments)
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    horizontal = ListSelectableItemContentPadding,
                                    vertical = ListSelectableItemContentPadding,
                                ),
                            horizontalAlignment = Alignment.Start,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            standaloneAssistantOwnerMessage?.takeIf { showStandaloneAssistantHeader }?.let { ownerMessage ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                                ) {
                                    ChatMessageAssistantAvatar(
                                        message = ownerMessage,
                                        previousRole = standalonePreviousRole,
                                        model = standaloneModelForMessage,
                                        assistant = standaloneAssistantForMessage,
                                        forceUseAssistantAvatar = groupChatTemplateForConversation != null,
                                        onAvatarLongPress = onAssistantAvatarLongPressUpdated,
                                        loading = loading && isLast,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                            standaloneRenderBlocks.forEach { block ->
                                when (block) {
                                    is MessageRenderBlock.ProcessGroup -> {
                                        ChatProcessTimeline(
                                            processParts = block.parts,
                                            conversationId = conversation.id,
                                            hiddenToolCallIds = emptySet(),
                                            loading = loading && isLast,
                                            model = standaloneModelForMessage ?: modelForMessage,
                                            assistant = standaloneAssistantForMessage ?: assistantForMessage,
                                            reasoningBodyStates = reasoningBodyStates,
                                            onOpenToolPreview = openToolPreview,
                                            streamingContentUpdateIntervalMs = streamingContentUpdateIntervalMs,
                                        )
                                    }

                                    else -> Unit
                                }
                            }
                        }
                    }

                    if (!hideMessageCard) {
                        val onSelectChange = remember(node.id) {
                            { checked: Boolean ->
                                if (checked) {
                                    selectedItems.add(node.id)
                                } else {
                                    selectedItems.remove(node.id)
                                }
                                Unit
                            }
                        }
                        val workspaceFileReferenceContext = remember(
                            groupChatTemplateForConversation == null,
                            assistantForMessage?.workspaceId,
                            assistantForMessage?.allowConversationWorkspaceOverride,
                            activeProject?.workspaceId,
                            activeProject?.workspaceCwd,
                            conversation.workspaceOverrideId,
                            conversation.workspaceCwd,
                            settings.projectFeatureEnabled,
                        ) {
                            resolveWorkspaceFileReferenceContextForMessage(
                                assistant = assistantForMessage,
                            )
                        }
                        val messageUpdated by rememberUpdatedState(message)
                        val onRegenerateItem = remember(node.id) {
                            { onRegenerateUpdated(messageUpdated) }
                        }
                        val onContinueItem = remember(node.id) {
                            { onContinueUpdated(messageUpdated) }
                        }
                        val onEditItem = remember(node.id) {
                            { onEditUpdated(messageUpdated) }
                        }
                        val onForkItem = remember(node.id) {
                            { onForkMessageUpdated(messageUpdated) }
                        }
                        val onDeleteItem = remember(node.id) {
                            { onDeleteUpdated(messageUpdated) }
                        }
                        val onShareItem = remember(node.id) {
                            { startShareFromNode(node.id) }
                        }
                        ListSelectableItem(
                            isSelected = isSelected,
                            onSelectChange = onSelectChange,
                            enabled = selecting && !isLiveDraft,
                        ) {
                            ChatMessage(
                                node = node,
                                previousRole = previousRole,
                                isLast = isLast,
                                showAssistantHeader = showAssistantHeader,
                                showInlineTokenUsage = showInlineTokenUsage,
                                hiddenToolCallIds = hiddenToolCallIds,
                                leadingProcessParts = prefixedDisplaySegments,
                                trailingProcessParts = trailingDisplaySegments,
                                reasoningBodyStates = reasoningBodyStates,
                                onOpenToolPreview = openToolPreview,
                                conversationId = conversation.id,
                                workspaceFileReferenceContext = workspaceFileReferenceContext,
                                onCitationClick = onCitationClick,
                                model = modelForMessage,
                                assistant = assistantForMessage,
                                forceUseAssistantAvatar = groupChatTemplateForConversation != null,
                                onAssistantAvatarLongPress = onAssistantAvatarLongPressUpdated,
                                loading = messageLoading,
                                isRecentlyRestored = node.id in recentlyRestoredNodeIds,
                                onRegenerate = onRegenerateItem,
                                onContinue = onContinueItem,
                                canContinue = canContinue,
                                isInterrupted = isInterruptedResumeTarget,
                                onEdit = onEditItem,
                                onFork = onForkItem,
                                onDelete = onDeleteItem,
                                onShare = onShareItem,
                                onUpdate = handleUpdateMessageCallback,
                                onEditLorebookEntry = handleEditLorebookEntry,
                                onModeClick = handleModeClick,
                                currentSessionMemories = conversation.sessionMemories,
                                onUpdateSessionMemory = handleUpdateSessionMemory,
                                onDeleteSessionMemory = handleDeleteSessionMemory,
                                streamingContentUpdateIntervalMs = streamingContentUpdateIntervalMs,
                                onQuoteFollowUp = handleQuoteFollowUpCallback,
                                onReferenceImage = handleReferenceImageCallback,
                            )
                        }
                    }
                    if (index == conversation.truncateIndex - 1) {
                        ContextDivider(
                            label = stringResource(R.string.chat_page_clear_context),
                            enableHaptics = effectiveDisplay.enableUIHaptics,
                        )
                    }
                    if (
                        effectiveDisplay.showContextCompressionDivider &&
                        index != conversation.truncateIndex - 1
                    ) {
                        when {
                            index == pendingCompressionMarkerIndex -> {
                                ContextDivider(
                                    label = stringResource(R.string.chat_page_context_compressing),
                                    enableHaptics = effectiveDisplay.enableUIHaptics,
                                )
                            }
                            index in compressionMarkerIndexes -> {
                                val showEditAction = index == latestCompressionMarkerIndex &&
                                    !conversation.contextSummary.isNullOrBlank()
                                ContextDivider(
                                    label = stringResource(R.string.chat_page_context_compressed),
                                    showEditAction = showEditAction,
                                    isEditActionEnabled = pendingCompressionMarkerIndex == null,
                                    onEditActionClick = onEditContextSummary,
                                    enableHaptics = effectiveDisplay.enableUIHaptics,
                                )
                            }
                        }
                    }
                }
            }

            if (loading) {
                item(
                    key = LoadingIndicatorKey,
                    contentType = "loading_indicator",
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.onSizeChanged { size ->
                            if (loadingIndicatorHeightPx != size.height) {
                                loadingIndicatorHeightPx = size.height
                            }
                        }
                    ) {
                        LoadingIndicator()
                        generationRetryStatus?.let { retryStatus ->
                            val retryText = when {
                                retryStatus.isContinuingText -> stringResource(
                                    R.string.chat_retrying_auto_continue,
                                    retryStatus.attempt,
                                    retryStatus.maxAttempts,
                                )

                                retryStatus.preservedToolRounds > 0 -> stringResource(
                                    R.string.chat_retrying_connection_with_tools,
                                    retryStatus.attempt,
                                    retryStatus.maxAttempts,
                                    retryStatus.preservedToolRounds,
                                )

                                else -> stringResource(
                                    R.string.chat_retrying_connection,
                                    retryStatus.attempt,
                                    retryStatus.maxAttempts,
                                )
                            }
                            Surface(
                                shape = AppShapes.ButtonPill,
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            ) {
                                Text(
                                    text = retryText,
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                }
            }

            if (!loading && generationError != null) {
                item(
                    key = GenerationErrorCardKey,
                    contentType = "generation_error_card",
                ) {
                    ChatGenerationErrorCard(
                        error = generationError,
                        canRetry = canRetryFailedTurn,
                        canContinue = canContinueFailedTurn,
                        onRetry = onRetryFailedTurn,
                        onContinue = onContinueFailedTurn,
                        onDismiss = onDismissGenerationError,
                    )
                }
            }

            // 为了能正确滚动到这
            item(
                key = ScrollBottomKey,
                contentType = "scroll_bottom",
            ) {
                Spacer(
                    Modifier
                        .fillMaxWidth()
                        .height(ScrollBottomBaseHeight + sendScrollDynamicSpacerHeight)
                )
            }
        }

        displayedToolPreviewContent?.let { preview ->
            ToolCallPreviewSheet(
                toolCallId = preview.toolCallId,
                toolName = preview.toolName,
                arguments = preview.arguments,
                content = preview.content,
                metadata = preview.metadata,
                images = preview.images,
                hasResult = preview.hasResult,
                searchAgentSelectedTabStates = toolPreviewTabStates,
                onDismissRequest = {
                    activeToolPreviewKey = null
                    activeToolPreviewSnapshot = null
                },
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // 完成选择
            AnimatedVisibility(
                visible = selecting,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .offset(y = -(48).dp),
                enter = slideInVertically(
                    initialOffsetY = { it * 2 },
                ),
                exit = slideOutVertically(
                    targetOffsetY = { it * 2 },
                ),
            ) {
                HorizontalFloatingToolbar(
                    expanded = true,
                ) {
                    Tooltip(
                        tooltip = {
                            Text(stringResource(R.string.chat_list_tooltip_clear_selection))
                        }
                    ) {
                        IconButton(
                            onClick = {
                                selecting = false
                                selectedItems.clear()
                            }
                        ) {
                            Icon(Icons.Rounded.Close, null)
                        }
                    }
                    Tooltip(
                        tooltip = {
                            Text(stringResource(R.string.chat_list_tooltip_select_all))
                        }
                    ) {
                        IconButton(
                            onClick = {
                                if (selectedItems.isNotEmpty()) {
                                    selectedItems.clear()
                                } else {
                                    selectedItems.addAll(conversation.messageNodes.map { it.id })
                                }
                            }
                        ) {
                            Icon(Icons.Rounded.TouchApp, null)
                        }
                    }
                    Tooltip(
                        tooltip = {
                            Text(stringResource(R.string.chat_list_tooltip_confirm))
                        }
                    ) {
                        FilledIconButton(
                            onClick = {
                                selecting = false
                                val messages = conversation.messageNodes.filter { it.id in selectedItems }
                                if (messages.isNotEmpty()) {
                                    showExportSheet = true
                                }
                            }
                        ) {
                            Icon(Icons.Rounded.Check, null)
                        }
                    }
                }
            }

            // 导出对话框：未打开时跳过整表过滤与弹窗组合开销
            if (showExportSheet) {
                val selectedIdSet = selectedItems.toHashSet()
                ChatExportSheet(
                    visible = true,
                    onDismissRequest = {
                        showExportSheet = false
                        selectedItems.clear()
                    },
                    conversation = conversation,
                    selectedMessages = conversation.messageNodes
                        .filter { it.id in selectedIdSet }
                        .map { it.currentMessage }
                )
            }

            val captureProgress = LocalScrollCaptureInProgress.current

            // 消息快速跳转
            MessageJumper(
                show = isRecentScroll && !state.isScrollInProgress && effectiveDisplay.showMessageJumper && !captureProgress,
                onLeft = effectiveDisplay.messageJumperOnLeft,
                scope = scope,
                state = state,
                onJumpAwayFromBottom = {
                    detachSendScrollByUser(markScrolledAway = true)
                },
                onJumpTowardBottomStart = {
                    val anchor = activeSendScrollAnchor
                    if (anchor != null && animatedSendScrollRequestId != anchor.requestId) {
                        animatedSendScrollRequestId = anchor.requestId
                        sendScrollAnimationRetryCount = 0
                    }
                },
                onJumpStepDownCompleted = {
                    if (streamingState && !isUserTouching && state.isCloseToBottom()) {
                        autoFollowState = ChatAutoFollowState(
                            userScrolledAway = false,
                            shouldAutoFollowGeneration = true,
                        )
                    }
                },
                onJumpToBottomCompleted = {
                    if (sendScrollLayout?.replyAreaOverflowing == true) {
                        clearSendScrollAnchor()
                        sendScrollDetachedByUser = false
                    }
                    if (streamingState && !isUserTouching) {
                        autoFollowState = ChatAutoFollowState(
                            userScrolledAway = false,
                            shouldAutoFollowGeneration = true,
                        )
                    }
                },
            )

            AnimatedVisibility(
                visible = canLoadOlderHistory && (isAtListTop || loadingOlderState),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 8.dp),
                enter = slideInVertically(initialOffsetY = { -it / 2 }) + fadeIn(),
                exit = slideOutVertically(targetOffsetY = { -it / 2 }) + fadeOut(),
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surfaceColorAtElevation(4.dp),
                    tonalElevation = 4.dp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(enabled = canTriggerLoadOlder) {
                            onLoadOlderHistory()
                        }
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        if (loadingOlderState) {
                            LoadingIndicator(
                                modifier = Modifier.size(16.dp),
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.KeyboardDoubleArrowUp,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Text(
                            text = if (loadingOlderState) {
                                stringResource(R.string.chat_page_loading_older_messages)
                            } else {
                                stringResource(R.string.chat_page_load_older_messages)
                            },
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ContextDivider(
    label: String,
    showEditAction: Boolean = false,
    isEditActionEnabled: Boolean = true,
    onEditActionClick: () -> Unit = {},
    enableHaptics: Boolean = true,
) {
    val haptics = rememberPremiumHaptics(enabled = enableHaptics)
    val editInteractionSource = remember { MutableInteractionSource() }
    val isEditPressed by editInteractionSource.collectIsPressedAsState()
    val editScale by animateFloatAsState(
        targetValue = if (showEditAction && isEditActionEnabled && isEditPressed) 0.85f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "context_divider_edit_scale",
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .padding(vertical = 8.dp)
            .fillMaxWidth()
    ) {
        HorizontalDivider(modifier = Modifier.weight(1f))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
            )
            if (showEditAction) {
                IconButton(
                    onClick = {
                        haptics.perform(HapticPattern.Pop)
                        onEditActionClick()
                    },
                    enabled = isEditActionEnabled,
                    interactionSource = editInteractionSource,
                    modifier = Modifier
                        .size(28.dp)
                        .graphicsLayer {
                            scaleX = editScale
                            scaleY = editScale
                        },
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = stringResource(R.string.chat_page_edit_context_summary),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
        HorizontalDivider(modifier = Modifier.weight(1f))
    }
}

/**
 * 提取包含搜索词的文本片段，确保匹配词在开头可见
 */
private fun extractMatchingSnippet(
    text: String,
    query: String
): String {
    if (query.isBlank()) {
        return text
    }

    val matchIndex = text.indexOf(query, ignoreCase = true)
    if (matchIndex == -1) {
        return text
    }

    // 直接从匹配词开始显示，确保匹配词在最前面
    val snippet = text.substring(matchIndex)

    // 只在前面有内容时添加省略号
    return if (matchIndex > 0) {
        "...$snippet"
    } else {
        snippet
    }
}

private fun buildHighlightedText(
    text: String,
    query: String,
    highlightColor: Color
): AnnotatedString {
    if (query.isBlank()) {
        return AnnotatedString(text)
    }

    return buildAnnotatedString {
        var startIndex = 0
        var index = text.indexOf(query, startIndex, ignoreCase = true)

        while (index >= 0) {
            // 添加高亮前的文本
            append(text.substring(startIndex, index))

            // 添加高亮文本
            withStyle(
                style = SpanStyle(
                    background = highlightColor,
                    color = Color.Black
                )
            ) {
                append(text.substring(index, index + query.length))
            }

            startIndex = index + query.length
            index = text.indexOf(query, startIndex, ignoreCase = true)
        }

        // 添加剩余文本
        if (startIndex < text.length) {
            append(text.substring(startIndex))
        }
    }
}

@Composable
private fun SharedTransitionScope.ChatListPreview(
    innerPadding: PaddingValues,
    conversation: Conversation,
    settings: Settings,
    animatedVisibilityScope: AnimatedVisibilityScope,
    onJumpToMessage: (Uuid) -> Unit,
    initialSearchQuery: String? = null,
) {
    var searchQuery by remember { mutableStateOf(initialSearchQuery ?: "") }
    val keyboardController = LocalSoftwareKeyboardController.current
    val haptics = rememberPremiumHaptics()

    // Filter messages
    val filteredMessages = remember(conversation.messageNodes, searchQuery) {
        // 独立打断标记节点(只含 <app_context>...</app_context> 的隐藏 user 消息)不参与消息地图,
        // 否则用户在搜索/消息列表里会看到这条无意义的"空气消息".
        val candidates = conversation.messageNodes.filterNot { node ->
            node.currentMessage.isStandaloneInterruptedAppContextMarker()
        }
        if (searchQuery.isBlank()) {
            candidates
        } else {
            candidates.filter { node ->
                node.currentMessage.toContentText().contains(searchQuery, ignoreCase = true)
            }
        }
    }

    Column(
        modifier = Modifier
            .padding(bottom = innerPadding.calculateBottomPadding())
            .fillMaxSize(),
    ) {
        // 搜索框 (kept below the status bar so it isn't hidden under the floating top bar)
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            modifier = Modifier
                .statusBarsPadding()
                .padding(top = 56.dp)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            placeholder = { Text(stringResource(R.string.chat_page_search_placeholder)) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp)
                )
            },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.a11y_clear),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            },
            singleLine = true,
            shape = CircleShape,
            maxLines = 1,
        )

        // 消息预览
        LazyColumn(
            contentPadding = PaddingValues(16.dp) + PaddingValues(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .sharedBounds(
                    sharedContentState = rememberSharedContentState(key = "conversation_list"),
                    animatedVisibilityScope = animatedVisibilityScope
                )
                .fillMaxWidth()
                .weight(1f),
        ) {
            itemsIndexed(
                items = filteredMessages,
                key = { index, item -> item.id },
            ) { _, node ->
                val message = node.currentMessage
                val isUser = message.role == me.rerere.ai.core.MessageRole.USER
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .then(
                            if (!isUser) Modifier.padding(end = 24.dp) else Modifier
                        ),
                    horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
                ) {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = if (isUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        Row(
                            modifier = Modifier
                                .clickable {
                                    haptics.perform(HapticPattern.Pop)
                                    keyboardController?.hide()
                                    onJumpToMessage(node.id)
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val highlightColor = MaterialTheme.colorScheme.tertiaryContainer
                            val highlightedText = remember(searchQuery, message) {
                                val fullText = message.toContentText().ifBlank { "[...]" }
                                val messageText = extractMatchingSnippet(
                                    text = fullText,
                                    query = searchQuery
                                )
                                buildHighlightedText(
                                    text = messageText,
                                    query = searchQuery,
                                    highlightColor = highlightColor
                                )
                            }
                            Text(
                                text = highlightedText,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}


@Composable
private fun BoxScope.MessageJumper(
    show: Boolean,
    onLeft: Boolean,
    scope: CoroutineScope,
    state: LazyListState,
    onJumpAwayFromBottom: () -> Unit = {},
    onJumpTowardBottomStart: () -> Unit = {},
    onJumpStepDownCompleted: () -> Unit = {},
    onJumpToBottomCompleted: () -> Unit = {},
) {
    AnimatedVisibility(
        visible = show,
        modifier = Modifier.align(if (onLeft) Alignment.CenterStart else Alignment.CenterEnd),
        enter = slideInHorizontally(
            initialOffsetX = { if (onLeft) -it * 2 else it * 2 },
        ),
        exit = slideOutHorizontally(
            targetOffsetX = { if (onLeft) -it * 2 else it * 2 },
        )
    ) {
        Column(
            modifier = Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                onClick = {
                    onJumpAwayFromBottom()
                    scope.launch {
                        state.animateScrollToItem(0)
                    }
                },
                shape = CircleShape,
                tonalElevation = 4.dp,
                color = MaterialTheme.colorScheme.surfaceColorAtElevation(
                    4.dp
                ).copy(alpha = 0.65f)
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardDoubleArrowUp,
                    contentDescription = null,
                    modifier = Modifier
                        .padding(4.dp)
                )
            }
            Surface(
                onClick = {
                    onJumpAwayFromBottom()
                    scope.launch {
                        state.animateScrollToItem(
                            (state.firstVisibleItemIndex - 1).fastCoerceAtLeast(
                                0
                            )
                        )
                    }
                },
                shape = CircleShape,
                tonalElevation = 4.dp,
                color = MaterialTheme.colorScheme.surfaceColorAtElevation(
                    4.dp
                ).copy(alpha = 0.65f)
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowUp,
                    contentDescription = null,
                    modifier = Modifier
                        .padding(4.dp)
                )
            }
            Surface(
                onClick = {
                    onJumpTowardBottomStart()
                    scope.launch {
                        val maxIndex = (state.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                        val targetIndex = (state.firstVisibleItemIndex + 1).coerceAtMost(maxIndex)
                        val completed = state.tryAnimateSendScrollToItem(
                            index = targetIndex,
                            scrollOffset = 0,
                        )
                        if (completed) {
                            onJumpStepDownCompleted()
                        }
                    }
                },
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceColorAtElevation(
                    4.dp
                ).copy(alpha = 0.65f)
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    modifier = Modifier
                        .padding(4.dp)
                )
            }
            Surface(
                onClick = {
                    onJumpTowardBottomStart()
                    scope.launch {
                        val targetIndex = (state.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                        val completed = state.tryAnimateSendScrollToItem(
                            index = targetIndex,
                            scrollOffset = 0,
                        )
                        if (completed) {
                            onJumpToBottomCompleted()
                        }
                    }
                },
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceColorAtElevation(
                    4.dp
                ).copy(alpha = 0.65f),
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardDoubleArrowDown,
                    contentDescription = stringResource(R.string.chat_page_scroll_to_bottom),
                    modifier = Modifier
                        .padding(4.dp)
                )
            }
        }
    }
}
