package me.rerere.rikkahub.ui.components.ai

import me.rerere.rikkahub.data.model.includingBuiltInSkills
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Spacer
import me.rerere.rikkahub.ui.components.ui.AutoAIIcon
import me.rerere.search.SearchServiceOptions
import me.rerere.search.displayName
import coil3.compose.AsyncImage
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.isGeminiThoughtSignatureModelId
import me.rerere.rikkahub.utils.deleteChatFiles
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.util.fastForEach
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.animation.core.spring
import androidx.core.net.toUri
import androidx.compose.foundation.background
import androidx.compose.foundation.LocalIndication
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Book
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Summarize
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.ViewModule
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Badge
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import androidx.core.content.FileProvider
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.supportsBuiltInSearch
import me.rerere.ai.provider.supportsFastMode
import me.rerere.ai.provider.supportsProMode
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.mcp.McpManager
import me.rerere.rikkahub.data.ai.mcp.McpStatus
import me.rerere.rikkahub.data.ai.mcp.isVisibleForWorkspace
import me.rerere.rikkahub.data.ai.mcp.applyMcpSelectionDelta
import me.rerere.rikkahub.data.ai.mcp.isMcpServerEffective
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.ConversationWorkDirBinding
import me.rerere.rikkahub.data.datastore.ConversationWorkDirMode
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.getAssistantById
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.datastore.getCurrentChatModel
import me.rerere.rikkahub.data.datastore.getConversationWorkspaceRootTreeUri
import me.rerere.rikkahub.data.datastore.getEffectiveWorkspaceRootTreeUri
import me.rerere.rikkahub.data.datastore.hasConversationWorkspaceRoot
import me.rerere.rikkahub.data.datastore.rememberWorkspaceForNewChatsIfEnabled
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.buildAssistantProviderSearchMode
import me.rerere.rikkahub.data.model.withBuiltInSearchDisabled
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.ModelModeState
import me.rerere.rikkahub.data.model.Project
import me.rerere.rikkahub.data.model.WorkspaceLocationSource
import me.rerere.rikkahub.data.model.formatWorkspaceCwdForDisplay
import me.rerere.rikkahub.data.model.resolveEffectiveWorkspaceLocation
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.ui.components.crop.CropImageScreen
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import me.rerere.rikkahub.ui.components.ui.ToastType
import me.rerere.rikkahub.ui.components.ui.permission.PermissionCamera
import me.rerere.rikkahub.ui.components.ui.permission.PermissionManager
import me.rerere.rikkahub.ui.components.ui.permission.rememberPermissionState
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.hooks.ChatInputState
import me.rerere.rikkahub.ui.hooks.HapticPattern
import me.rerere.rikkahub.ui.hooks.rememberPremiumHaptics
import me.rerere.rikkahub.utils.createChatFilesByContents
import me.rerere.rikkahub.utils.getFileMimeType
import me.rerere.rikkahub.utils.getFileNameFromUri
import java.io.File
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import kotlin.uuid.Uuid

/**
 * Minimal ChatGPT-style input bar with bottom sheet picker.
 * Shows a simple input bar with + button, text field, and send button.
 * The + button opens a bottom sheet with file upload, model picker, and other options.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MinimalChatInput(
    state: ChatInputState,
    conversation: Conversation,
    settings: Settings,
    mcpManager: McpManager,
    currentChatModel: Model? = null,
    currentProject: Project? = null,
    uiMode: ChatInputUiMode = ChatInputUiMode.Normal,
    enableSearch: Boolean,
    onToggleSearch: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    chatSuggestions: List<String> = emptyList(),
    onClickSuggestion: (String) -> Unit = {},
    onUpdateChatModel: (Model) -> Unit,
    onUpdateAssistant: (Assistant) -> Unit,
    onUpdateConversation: (Conversation) -> Unit,
    onUpdateSettings: (Settings) -> Unit,
    onUpdateSearchService: (Int) -> Unit,
    onClearContext: () -> Unit,
    onCancelClick: () -> Unit,
    onSendClick: () -> Unit,
    onLongSendClick: () -> Unit,
    onNavigateToLorebook: (String) -> Unit = {},
    onRefreshContext: suspend () -> ChatService.ContextRefreshResult = { ChatService.ContextRefreshResult(false, errorMessage = "Not configured") },
    onClearThoughtSignatures: suspend () -> ChatService.ClearThoughtSignaturesResult = {
        ChatService.ClearThoughtSignaturesResult(ChatService.ClearThoughtSignaturesStatus.FAILED)
    },
    autoHideSuggestions: Boolean = false,
    onSuggestionsTopYChanged: (Float) -> Unit = {},
    isLiveCallActive: Boolean = false,
    onLiveCallClick: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val toaster = LocalToaster.current
    val assistant = settings.getCurrentAssistant()
    val haptics = rememberPremiumHaptics(enabled = settings.displaySetting.enableUIHaptics)
    val defaultAssistantName = stringResource(R.string.assistant_page_default_assistant)
    val keyboardController = LocalSoftwareKeyboardController.current
    val chatFocusRequester = remember { FocusRequester() }
    // fork 用户消息进入分支会话后, 主动请求焦点并弹出输入法
    LaunchedEffect(state.requestFocusSignal) {
        if (state.requestFocusSignal > 0) {
            repeat(2) { withFrameNanos { } }
            try {
                chatFocusRequester.requestFocus()
            } catch (e: Exception) {
                // 焦点请求失败时不影响主流程, 键盘仍尝试弹出
            }
            keyboardController?.show()
        }
    }
    val localSettings = LocalSettings.current
    
    // OLED dark mode handling for picker sheet
    val amoledMode by me.rerere.rikkahub.ui.hooks.rememberAmoledDarkMode()
    val isDarkMode = me.rerere.rikkahub.ui.theme.LocalDarkMode.current
    val isAmoled = amoledMode && isDarkMode
    // Picker sheet styling - optical roundness: outer (40dp) = button corners (24dp) + padding (16dp)
    // Sheet uses surfaceContainerLow always, buttons inside handle OLED colors
    val pickerSheetColor = MaterialTheme.colorScheme.surfaceContainerLow
    val pickerSheetShape = RoundedCornerShape(topStart = 40.dp, topEnd = 40.dp)
    
    // Camera permission - must be in parent, not inside ModalBottomSheet
    val cameraPermission = rememberPermissionState(PermissionCamera)
    
    var showPicker by remember { mutableStateOf(false) }
    var showContextRefreshDialog by remember { mutableStateOf(false) }
    var showClearThoughtSignaturesDialog by remember { mutableStateOf(false) }
    var isFocused by remember { mutableStateOf(false) }
    var isFullScreen by remember { mutableStateOf(false) }

    val groupChatTemplateForMentions = remember(
        uiMode,
        settings.groupChatTemplates,
        conversation.assistantId,
    ) {
        if (uiMode != ChatInputUiMode.GroupChat) return@remember null
        settings.groupChatTemplates.firstOrNull { it.id == conversation.assistantId }
    }

    val groupChatMentionKeys = remember(
        groupChatTemplateForMentions,
        settings.assistants,
        settings.assistantTags,
        defaultAssistantName,
    ) {
        groupChatTemplateForMentions?.let { template ->
            buildGroupChatMentionKeySuggestions(
                settings = settings,
                template = template,
                defaultAssistantName = defaultAssistantName,
            )
        }.orEmpty()
    }

    // Collapse picker when keyboard opens
    val imeVisible = WindowInsets.isImeVisible
    val focusManager = LocalFocusManager.current
    LaunchedEffect(imeVisible) {
        if (imeVisible) {
            showPicker = false
        } else {
            focusManager.clearFocus()
        }
    }
    val isInputRaised = isFocused || state.textContent.text.isNotEmpty()
    val canInterruptAndSend = shouldInterruptGenerationAndSend(
        isGenerating = state.loading,
        isInputRaised = isInputRaised,
        hasDraftText = state.textContent.text.isNotBlank(),
    )
    
    fun sendMessage() {
        keyboardController?.hide()
        haptics.perform(HapticPattern.Send)
        when {
            canInterruptAndSend -> onSendClick()
            state.loading -> onCancelClick()
            else -> onSendClick()
        }
    }
    
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.BottomCenter
    ) {
        Column(
            modifier = Modifier
                .imePadding()
                .navigationBarsPadding()
                .padding(bottom = 24.dp, start = 16.dp, end = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Media preview row
            if (state.messageContent.isNotEmpty()) {
                MediaFileInputRow(state = state, context = context)
            }
            
            // Suggestions row
            androidx.compose.animation.AnimatedVisibility(
                visible = uiMode == ChatInputUiMode.Normal && chatSuggestions.isNotEmpty(),
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                val suggestionAutoHideAlpha by animateFloatAsState(
                    targetValue = if (autoHideSuggestions) 0f else 1f,
                    animationSpec = tween(durationMillis = 200),
                    label = "suggestion_auto_hide_alpha"
                )
                ChatSuggestionsRow(
                    modifier = Modifier
                        .graphicsLayer { alpha = suggestionAutoHideAlpha }
                        .onGloballyPositioned {
                            if (it.isAttached) onSuggestionsTopYChanged(it.boundsInWindow().top)
                        },
                    suggestions = chatSuggestions,
                    onClickSuggestion = onClickSuggestion,
                    onLongPressSuggestion = { suggestion ->
                        haptics.perform(HapticPattern.Pop)
                        if (isFocused) {
                            state.insertTextAtCursor(suggestion)
                        } else {
                            state.appendText(suggestion)
                        }
                    }
                )
            }
            
            // Minimal input bar - plus button + text field with embedded action button
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                // Plus button - 48dp pill button
                Surface(
                    onClick = {
                        haptics.perform(HapticPattern.Pop)
                        showPicker = true
                        keyboardController?.hide()
                    },
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.size(48.dp)
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                // Text field capsule with embedded action button
                // Corner radius = 24dp (user confirmed this was correct)
                Surface(
                    shape = RoundedCornerShape(24.dp),  // Fixed radius - correct per user
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)  // Matches plus button, allows 4dp padding all around
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        val showFullscreenInputButton = settings.displaySetting.showFullscreenInputButton &&
                            (isFocused || state.textContent.text.isNotEmpty())
                        val endPadding = if (showFullscreenInputButton) 96.dp else 48.dp
                        val isEditing = state.isEditing()

                        // 编辑态时胶囊向上延伸一行, 内部顶端放编辑标签 + 取消按钮
                        Column(
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            // 编辑标签与追问引用胶囊始终同行展示：引用文字会进一步省略以避免换行
                            val quotedFollowUp = state.quotedFollowUp
                            val showQuoteChip = !quotedFollowUp.isNullOrBlank()
                            if (isEditing || showQuoteChip) {
                                Row(
                                    modifier = Modifier.padding(top = 8.dp, start = 8.dp, end = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (isEditing) {
                                        // 与标准模式一致的胶囊标签: 带圆角背景 + tonalElevation 的小药丸
                                        Surface(
                                            tonalElevation = 8.dp,
                                            shape = RoundedCornerShape(16.dp),
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = stringResource(R.string.editing),
                                                    style = MaterialTheme.typography.labelMedium,
                                                    modifier = Modifier.padding(end = 8.dp)
                                                )
                                                IconButton(
                                                    onClick = {
                                                        state.editingMessage = null
                                                        state.clearInput()
                                                    },
                                                    modifier = Modifier.size(24.dp)
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Close,
                                                        contentDescription = stringResource(R.string.cancel),
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    if (showQuoteChip) {
                                        QuotedFollowUpChip(
                                            text = quotedFollowUp!!,
                                            onClear = {
                                                haptics.perform(HapticPattern.Pop)
                                                state.clearQuotedFollowUp()
                                            },
                                            // 与编辑标签同框时收紧引用文字宽度，确保始终同一行
                                            maxTextWidthDp = if (isEditing) 64 else 160,
                                        )
                                    }
                                }
                            }

                            // Text input
                            TextField(
                                state = state.textContent,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 1.dp)  // Override internal min height (56dp)
                                    .focusRequester(chatFocusRequester)
                                    .onFocusChanged { isFocused = it.isFocused },
                                placeholder = {
                                    Text(
                                        text = stringResource(R.string.chat_input_placeholder),
                                        maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 5),  // MultiLine for proper Enter key
                            colors = TextFieldDefaults.colors().copy(
                                unfocusedIndicatorColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                            ),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                start = 16.dp,
                                end = endPadding,  // Space for action buttons + padding
                                top = if (isEditing) 4.dp else 12.dp,  // 编辑态顶部空间留给上面的标签行
                                bottom = 12.dp
                            )
                        )
                        }  // Column ends

                        val enableMentionSuggestions = groupChatMentionKeys.isNotEmpty()
                        if (enableMentionSuggestions) {
                            val validMentionKeySet = remember(groupChatMentionKeys) {
                                groupChatMentionKeys.map { it.normalizedKey }.toSet()
                            }
                            val text = state.textContent.text.toString()
                            val selection = state.textContent.selection
                            val cursor = kotlin.math.max(selection.start, selection.end).coerceIn(0, text.length)

                            LaunchedEffect(enableMentionSuggestions, validMentionKeySet) {
                                if (!enableMentionSuggestions) return@LaunchedEffect
                                var previousText = state.textContent.text.toString()
                                var previousSelection = state.textContent.selection
                                var skipNext = false

                                snapshotFlow { state.textContent.text.toString() to state.textContent.selection }
                                    .collect { (currentText, currentSelection) ->
                                        if (skipNext) {
                                            skipNext = false
                                            previousText = currentText
                                            previousSelection = currentSelection
                                            return@collect
                                        }

                                        val previousCursor =
                                            kotlin.math.max(previousSelection.start, previousSelection.end)
                                                .coerceIn(0, previousText.length)
                                        val currentCursor =
                                            kotlin.math.max(currentSelection.start, currentSelection.end)
                                                .coerceIn(0, currentText.length)

                                        val isBackspace = previousSelection.start == previousSelection.end &&
                                            currentSelection.start == currentSelection.end &&
                                            previousText.length == currentText.length + 1 &&
                                            currentCursor == previousCursor - 1

                                        if (isBackspace) {
                                            val mentionStart = findMentionTokenStartForAtomicBackspace(
                                                text = previousText,
                                                cursor = previousCursor,
                                                validMentionKeys = validMentionKeySet,
                                            )
                                            if (mentionStart != null && mentionStart < currentCursor) {
                                                skipNext = true
                                                haptics.perform(HapticPattern.Pop)
                                                state.replaceText(mentionStart, currentCursor, "")
                                            }
                                        }

                                        previousText = currentText
                                        previousSelection = currentSelection
                                    }
                            }

                            val activeMention = remember(text, cursor, selection) {
                                if (selection.start != selection.end) return@remember null
                                findActiveMentionContext(text = text, cursor = cursor)
                            }

                            val queryNormalized = remember(activeMention) {
                                activeMention?.query?.lowercase(Locale.ROOT).orEmpty()
                            }

                            val filteredSuggestions = remember(groupChatMentionKeys, queryNormalized) {
                                filterGroupChatMentionSuggestions(
                                    suggestions = groupChatMentionKeys,
                                    queryNormalized = queryNormalized,
                                )
                            }

                            var menuExpanded by remember { mutableStateOf(false) }
                            LaunchedEffect(activeMention, isFocused, filteredSuggestions) {
                                menuExpanded = isFocused && activeMention != null && filteredSuggestions.isNotEmpty()
                            }

                            DropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = { menuExpanded = false },
                                modifier = Modifier.fillMaxWidth(),
                                properties = PopupProperties(focusable = false),
                            ) {
                                filteredSuggestions.take(8).forEach { suggestion ->
                                    val suggestionAssistant = suggestion.sampleAssistantId
                                        ?.let(settings::getAssistantById)
                                    DropdownMenuItem(
                                        leadingIcon = {
                                            suggestionAssistant?.let { assistant ->
                                                UIAvatar(
                                                    name = assistant.name.ifBlank { suggestion.displayName },
                                                    value = assistant.avatar,
                                                    modifier = Modifier.size(28.dp),
                                                    loading = false,
                                                )
                                            }
                                        },
                                        text = { Text(text = "@${suggestion.displayName}") },
                                        trailingIcon = {
                                            if (suggestion.seatCount > 1) {
                                                Badge { Text(suggestion.seatCount.toString()) }
                                            }
                                        },
                                        onClick = {
                                            val context = activeMention ?: return@DropdownMenuItem
                                            val needsTrailingSpace =
                                                cursor >= text.length || !text[cursor].isWhitespace()
                                            val replacement = buildString {
                                                append('@')
                                                append(suggestion.displayName)
                                                if (needsTrailingSpace) append(' ')
                                            }
                                            haptics.perform(HapticPattern.Pop)
                                            state.replaceText(context.atIndex, context.cursor, replacement)
                                            menuExpanded = false
                                        },
                                    )
                                }
                            }
                        }
                        
                        // Action buttons - bottom-right, 4dp padding ("4dp all around")
                        Row(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (showFullscreenInputButton) {
                                val fullscreenInteractionSource = remember { MutableInteractionSource() }
                                val isFullscreenPressed by fullscreenInteractionSource.collectIsPressedAsState()
                                val fullscreenScale by animateFloatAsState(
                                    targetValue = if (isFullscreenPressed) 0.85f else 1f,
                                    animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
                                    label = "fullscreen_input_scale",
                                )

                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(40.dp)
                                        .graphicsLayer {
                                            scaleX = fullscreenScale
                                            scaleY = fullscreenScale
                                        }
                                        .clip(CircleShape)
                                        .clickable(
                                            interactionSource = fullscreenInteractionSource,
                                            indication = LocalIndication.current,
                                        ) {
                                            haptics.perform(HapticPattern.Pop)
                                            isFullScreen = true
                                        }
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Fullscreen,
                                        contentDescription = stringResource(R.string.chat_input_fullscreen),
                                        modifier = Modifier.size(22.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }

                            val currentAction = when {
                                canInterruptAndSend -> "send"
                                state.loading -> "loading"
                                !state.isEmpty() -> "send"
                                showPicker -> "picker_open"  // New state when picker is visible
                                else -> "picker"
                            }
                            
                            val containerColor by animateColorAsState(
                                targetValue = when (currentAction) {
                                    "loading" -> MaterialTheme.colorScheme.errorContainer
                                    "send" -> MaterialTheme.colorScheme.primary
                                    else -> Color.Transparent
                                },
                                label = "ActionContainerColor"
                            )
                            
                            Surface(
                                onClick = { 
                                    if (currentAction == "send" || currentAction == "loading") sendMessage()
                                    else showPicker = true
                                },
                                shape = CircleShape,
                                color = containerColor,
                                modifier = Modifier.size(40.dp)  // Same as plus button
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                                    AnimatedContent(
                                        targetState = currentAction,
                                        transitionSpec = { fadeIn() togetherWith fadeOut() },
                                        label = "ActionContent"
                                    ) { action ->
                                        when (action) {
                                            "loading" -> {
                                                Icon(
                                                    imageVector = Icons.Rounded.Stop,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(22.dp),
                                                    tint = MaterialTheme.colorScheme.onErrorContainer
                                                )
                                            }
                                            "send" -> {
                                                Icon(
                                                    imageVector = Icons.Rounded.ArrowUpward,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(22.dp),
                                                    tint = MaterialTheme.colorScheme.onPrimary
                                                )
                                            }
                                            "picker_open" -> {
                                                // Show file folder icon when picker is open (like LastChat floating toolbar)
                                                Icon(
                                                    imageVector = Icons.Rounded.FolderOpen,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(22.dp),
                                                    tint = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                            "picker" -> {
                                                if (uiMode == ChatInputUiMode.GroupChat) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Group,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(24.dp),
                                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                } else {
                                                    ModelSelector(
                                                        modelId = currentChatModel?.id ?: (assistant.chatModelId ?: settings.chatModelId),
                                                        providers = settings.providers,
                                                        onSelect = { onUpdateChatModel(it) },
                                                        type = me.rerere.ai.provider.ModelType.CHAT,
                                                        onlyIcon = true,
                                                        modifier = Modifier.size(24.dp),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Gemini Live voice call button - 48dp pill matching the left + button
                AnimatedVisibility(
                    visible = onLiveCallClick != null &&
                        uiMode == ChatInputUiMode.Normal &&
                        (!isInputRaised || isLiveCallActive),
                    enter = fadeIn(spring(dampingRatio = 0.6f, stiffness = 300f)) +
                        expandHorizontally(spring(dampingRatio = 0.6f, stiffness = 300f)),
                    exit = fadeOut(spring(dampingRatio = 0.6f, stiffness = 300f)) +
                        shrinkHorizontally(spring(dampingRatio = 0.6f, stiffness = 300f)),
                    label = "minimal_chat_input_live_call_btn",
                ) {
                    val liveInteractionSource = remember { MutableInteractionSource() }
                    val isLivePressed by liveInteractionSource.collectIsPressedAsState()
                    val livePressScale by animateFloatAsState(
                        targetValue = if (isLivePressed) 0.85f else 1f,
                        animationSpec = spring(dampingRatio = 0.5f, stiffness = 400f),
                        label = "minimal_live_press_scale",
                    )
                    val livePulseScale = remember { Animatable(1f) }
                    LaunchedEffect(isLiveCallActive) {
                        if (!isLiveCallActive) {
                            livePulseScale.animateTo(
                                targetValue = 1f,
                                animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
                            )
                            return@LaunchedEffect
                        }
                        while (true) {
                            livePulseScale.animateTo(
                                targetValue = 1.07f,
                                animationSpec = spring(dampingRatio = 0.55f, stiffness = 220f),
                            )
                            kotlinx.coroutines.delay(500L)
                            livePulseScale.animateTo(
                                targetValue = 0.96f,
                                animationSpec = spring(dampingRatio = 0.55f, stiffness = 220f),
                            )
                            kotlinx.coroutines.delay(500L)
                        }
                    }
                    val liveContainerColor by animateColorAsState(
                        targetValue = if (isLiveCallActive) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        },
                        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
                        label = "minimal_live_bg",
                    )
                    val liveContentColor by animateColorAsState(
                        targetValue = if (isLiveCallActive) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
                        label = "minimal_live_fg",
                    )

                    Surface(
                        shape = me.rerere.rikkahub.ui.theme.AppShapes.ButtonPill,
                        color = liveContainerColor,
                        modifier = Modifier
                            .size(48.dp)
                            .graphicsLayer {
                                val combined = livePressScale * livePulseScale.value
                                scaleX = combined
                                scaleY = combined
                            }
                            .clip(me.rerere.rikkahub.ui.theme.AppShapes.ButtonPill)
                            .clickable(
                                interactionSource = liveInteractionSource,
                                indication = LocalIndication.current,
                            ) {
                                showPicker = false
                                focusManager.clearFocus()
                                keyboardController?.hide()
                                onLiveCallClick?.invoke()
                            },
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                            Icon(
                                imageVector = Icons.Rounded.GraphicEq,
                                contentDescription = stringResource(R.string.live_call_start),
                                modifier = Modifier.size(22.dp),
                                tint = liveContentColor,
                            )
                        }
                    }
                }
            }  // Row ends
        }  // Column ends
    }  // Box ends

    if (isFullScreen) {
        FullScreenEditor(
            state = state,
            onSend = { sendMessage() },
        ) {
            isFullScreen = false
        }
    }
    
    // Bottom sheet picker with custom MinimalPickerContent
    // Optical roundness: sheet corners (40dp) = button corners (24dp) + padding (16dp)
    if (showPicker) {
        ModalBottomSheet(
            onDismissRequest = { showPicker = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = pickerSheetColor,
            shape = pickerSheetShape,
            dragHandle = null
        ) {
            MinimalPickerContent(
                state = state,
                conversation = conversation,
                settings = settings,
                currentChatModel = currentChatModel,
                currentProject = currentProject,
                mcpManager = mcpManager,
                assistant = assistant,
                uiMode = uiMode,
                cameraPermission = cameraPermission,
                enableSearch = enableSearch,
                onToggleSearch = onToggleSearch,
                onUpdateChatModel = onUpdateChatModel,
                onUpdateConversation = onUpdateConversation,
                onUpdateAssistant = onUpdateAssistant,
                onUpdateSearchService = onUpdateSearchService,
                onNavigateToLorebook = onNavigateToLorebook,
                onShowContextRefreshDialog = { showContextRefreshDialog = true },
                onShowClearThoughtSignaturesDialog = { showClearThoughtSignaturesDialog = true },
                onDismiss = { showPicker = false }
            )
        }
    }

    if (showContextRefreshDialog) {
        ContextRefreshDialog(
            conversation = conversation,
            onRefresh = onRefreshContext,
            onDismiss = { showContextRefreshDialog = false }
        )
    }

    if (showClearThoughtSignaturesDialog) {
        ClearThoughtSignaturesConfirmDialog(
            onConfirm = onClearThoughtSignatures,
            onResult = { result ->
                showClearThoughtSignaturesDialog = false
                when (result.status) {
                    ChatService.ClearThoughtSignaturesStatus.CLEARED -> {
                        showPicker = false
                        haptics.perform(HapticPattern.Success)
                        toaster.show(
                            context.getString(R.string.clear_thought_signatures_success, result.clearedMessageCount),
                            type = ToastType.Success,
                        )
                    }

                    ChatService.ClearThoughtSignaturesStatus.NO_SIGNATURES_IN_CONTEXT -> {
                        toaster.show(
                            context.getString(R.string.clear_thought_signatures_empty),
                            type = ToastType.Info,
                        )
                    }

                    ChatService.ClearThoughtSignaturesStatus.UNSUPPORTED_MODEL -> {
                        toaster.show(
                            context.getString(R.string.clear_thought_signatures_unsupported_model),
                            type = ToastType.Warning,
                        )
                    }

                    ChatService.ClearThoughtSignaturesStatus.GENERATING -> {
                        toaster.show(
                            context.getString(R.string.clear_thought_signatures_generating),
                            type = ToastType.Warning,
                        )
                    }

                    ChatService.ClearThoughtSignaturesStatus.FAILED -> {
                        toaster.show(
                            context.getString(R.string.clear_thought_signatures_failed),
                            type = ToastType.Error,
                        )
                    }
                }
            },
            onDismiss = { showClearThoughtSignaturesDialog = false },
        )
    }
}

@Composable
private fun MinimalPickerContent(
    state: ChatInputState,
    conversation: Conversation,
    settings: Settings,
    mcpManager: McpManager,
    assistant: Assistant,
    uiMode: ChatInputUiMode,
    cameraPermission: me.rerere.rikkahub.ui.components.ui.permission.PermissionState,
    enableSearch: Boolean,
    onToggleSearch: (Boolean) -> Unit,
    onUpdateChatModel: (Model) -> Unit,
    onUpdateConversation: (Conversation) -> Unit,
    onUpdateAssistant: (Assistant) -> Unit,
    onUpdateSearchService: (Int) -> Unit,
    onNavigateToLorebook: (String) -> Unit,
    onShowContextRefreshDialog: () -> Unit,
    onShowClearThoughtSignaturesDialog: () -> Unit,
    onDismiss: () -> Unit,
    currentChatModel: Model? = null,
    currentProject: Project? = null,
) {
    val context = LocalContext.current
    val localSettings = LocalSettings.current
    val scope = rememberCoroutineScope()
    val settingsStore = org.koin.compose.koinInject<me.rerere.rikkahub.data.datastore.SettingsStore>()
    val toaster = LocalToaster.current
    val haptics = rememberPremiumHaptics(enabled = localSettings.displaySetting.enableUIHaptics)
    
    // OLED dark mode detection for buttons (not sheet backgrounds)
    val amoledMode by me.rerere.rikkahub.ui.hooks.rememberAmoledDarkMode()
    val isDarkMode = me.rerere.rikkahub.ui.theme.LocalDarkMode.current
    val isAmoled = amoledMode && isDarkMode
    // Sheet background uses surfaceContainerLow always
    val sheetContainerColor = MaterialTheme.colorScheme.surfaceContainerLow
    
    // Camera state
    var cameraOutputUri by remember { mutableStateOf<Uri?>(null) }
    var cameraOutputFile by remember { mutableStateOf<File?>(null) }
    
    // Crop state
    var showCropScreen by remember { mutableStateOf(false) }
    var imageToCrop by remember { mutableStateOf<Uri?>(null) }
    
    // Sub-picker states
    var showModelPicker by remember { mutableStateOf(false) }
    var showReasoningPicker by remember { mutableStateOf(false) }
    var showContextManagementSheet by remember { mutableStateOf(false) }
    var showInjectionPicker by remember { mutableStateOf(false) }
    var showSearchPicker by remember { mutableStateOf(false) }
    var showMcpPicker by remember { mutableStateOf(false) }
    var showModePicker by remember { mutableStateOf(false) }
    var showAttachmentMenu by remember { mutableStateOf(false) }
    var showWorkspacePicker by remember { mutableStateOf(false) }
    val currentChatModel = currentChatModel ?: settings.getCurrentChatModel()
    val showGeminiAttachmentMenu = remember(currentChatModel?.modelId) {
        isGeminiAttachmentMenuEnabled(currentChatModel)
    }

    val mcpServers = settings.mcpServers
    val mcpSyncStatus by mcpManager.syncingStatus.collectAsStateWithLifecycle()
    val mcpLoading = mcpSyncStatus.values.any { it == McpStatus.Connecting }
    val enabledSkills = remember(settings.skills.includingBuiltInSkills(), assistant.enabledSkills) {
        settings.skills.includingBuiltInSkills().filter { skill -> skill.name in assistant.enabledSkills }
    }

    // 会话工作区同时影响工作区工具与 STDIO MCP，因此入口不依赖工作区文件工具。
    val workspaceRepository: me.rerere.rikkahub.data.repository.WorkspaceRepository =
        org.koin.compose.koinInject()
    val workspaces by remember(workspaceRepository) { workspaceRepository.listFlow() }
        .collectAsStateWithLifecycle(emptyList())
    // 会话级工作位置覆写入口门闩：
    // - uiMode == Normal：排除群聊模板（群聊座位各自用各自助手的工作区，覆写会被忽略，不显示入口避免误导）；
    // - 助手需显式开启 allowConversationWorkspaceOverride。
    val showWorkspaceOverrideEntry = uiMode == ChatInputUiMode.Normal &&
        assistant.allowConversationWorkspaceOverride
    val workspaceIdSet = remember(workspaces) { workspaces.map { it.id }.toSet() }
    val inheritedWorkspaceLocation = remember(
        assistant.workspaceId,
        currentProject?.workspaceId,
        currentProject?.workspaceCwd,
        workspaceIdSet,
    ) {
        resolveEffectiveWorkspaceLocation(
            assistantWorkspaceId = assistant.workspaceId,
            projectWorkspaceId = currentProject?.workspaceId,
            projectWorkspaceCwd = currentProject?.workspaceCwd,
            workspaceExists = { it in workspaceIdSet },
        )
    }
    val effectiveWorkspaceLocation = remember(
        assistant.workspaceId,
        currentProject?.workspaceId,
        currentProject?.workspaceCwd,
        conversation.workspaceOverrideId,
        conversation.workspaceCwd,
        assistant.allowConversationWorkspaceOverride,
        workspaceIdSet,
    ) {
        resolveEffectiveWorkspaceLocation(
            assistantWorkspaceId = assistant.workspaceId,
            projectWorkspaceId = currentProject?.workspaceId,
            projectWorkspaceCwd = currentProject?.workspaceCwd,
            conversationWorkspaceId = conversation.workspaceOverrideId,
            conversationWorkspaceCwd = conversation.workspaceCwd,
            allowConversationOverride = assistant.allowConversationWorkspaceOverride,
            workspaceExists = { it in workspaceIdSet },
        )
    }
    val effectiveWorkspaceId = effectiveWorkspaceLocation.workspaceId
    // 当前会话生效的沙盒能否按需读取 /upload 附件，否则附件选择只接受可直接解析的文档
    val sandboxWorkspaceManager = org.koin.compose.koinInject<me.rerere.rikkahub.workspace.SandboxWorkspaceManager>()
    val effectiveWorkspace = workspaces.firstOrNull { it.id == effectiveWorkspaceId }
    val sandboxReady = isSandboxUploadReady(assistant, effectiveWorkspace) { workspaceId ->
        runCatching { sandboxWorkspaceManager.hasRootfs(workspaceId) }.getOrDefault(false)
    }
    val hasConversationWorkspaceOverride =
        effectiveWorkspaceLocation.workspaceSource == WorkspaceLocationSource.CONVERSATION ||
            effectiveWorkspaceLocation.cwdSource == WorkspaceLocationSource.CONVERSATION
    val inheritedWorkspaceLabel = if (currentProject != null) {
        stringResource(R.string.chat_input_workspace_override_follow_project)
    } else {
        stringResource(R.string.chat_input_workspace_override_follow_assistant)
    }
    val workspaceOverrideSubtitle = when {
        hasConversationWorkspaceOverride -> when {
            effectiveWorkspaceLocation.workspaceSource == WorkspaceLocationSource.CONVERSATION &&
                effectiveWorkspaceLocation.cwd.isNotEmpty() ->
                "${effectiveWorkspace?.name.orEmpty()} · ${formatWorkspaceCwdForDisplay(effectiveWorkspaceLocation.cwd, effectiveWorkspace?.type)}"
            effectiveWorkspaceLocation.workspaceSource == WorkspaceLocationSource.CONVERSATION ->
                effectiveWorkspace?.name.orEmpty()
            effectiveWorkspaceLocation.cwd.isNotEmpty() ->
                formatWorkspaceCwdForDisplay(effectiveWorkspaceLocation.cwd, effectiveWorkspace?.type)
            else -> stringResource(R.string.project_workspace_root_label)
        }
        currentProject != null -> when {
            inheritedWorkspaceLocation.cwd.isNotEmpty() ->
                stringResource(
                    R.string.chat_input_workspace_override_follow_project_detail,
                    formatWorkspaceCwdForDisplay(inheritedWorkspaceLocation.cwd, effectiveWorkspace?.type),
                )
            effectiveWorkspace != null && inheritedWorkspaceLocation.workspaceSource == WorkspaceLocationSource.PROJECT ->
                stringResource(R.string.chat_input_workspace_override_follow_project_detail, effectiveWorkspace.name)
            else -> stringResource(R.string.chat_input_workspace_override_follow_project)
        }
        effectiveWorkspace != null ->
            stringResource(R.string.chat_input_workspace_override_follow_assistant_detail, effectiveWorkspace.name)
        else -> stringResource(R.string.chat_input_workspace_override_follow_assistant)
    }
    val visibleMcpServers = remember(mcpServers, effectiveWorkspaceId) {
        mcpServers.filter {
            it.commonOptions.enable && it.isVisibleForWorkspace(effectiveWorkspaceId)
        }
    }
    val enabledMcpServersCount = remember(visibleMcpServers, assistant.mcpServers, workspaces) {
        visibleMcpServers.count { server ->
            isMcpServerEffective(server, assistant.mcpServers, effectiveWorkspaceId) &&
                (server !is me.rerere.rikkahub.data.ai.mcp.McpServerConfig.StdioServer ||
                    workspaces.firstOrNull { it.id == server.workspaceId }?.sandboxStatus ==
                    me.rerere.rikkahub.data.db.entity.SandboxRootfsStatus.READY)
        }
    }
    val activeExplicitSkillNames = remember(
        conversation.explicitSkillContexts,
        assistant.enabledSkills,
        enabledSkills,
    ) {
        conversation.explicitSkillContexts.filter { skillName ->
            skillName in assistant.enabledSkills && enabledSkills.any { skill -> skill.name == skillName }
        }.toSet()
    }
    
    // Track the last valid search provider index so selection persists when search is disabled
    var lastValidProviderIndex by rememberSaveable { mutableStateOf(settings.searchServiceSelected.coerceAtLeast(0)) }
    
    // Update lastValidProviderIndex when a valid external index is set
    val currentSearchProviderIndices = when (val mode = assistant.searchMode) {
        is me.rerere.rikkahub.data.model.AssistantSearchMode.Provider -> listOf(mode.index)
        is me.rerere.rikkahub.data.model.AssistantSearchMode.MultiProvider -> mode.indices
        else -> emptyList()
    }
    val currentProviderIndex = currentSearchProviderIndices.firstOrNull() ?: -1
    val enableSearchAgent = assistant.enableSearchAgent
    LaunchedEffect(currentProviderIndex) {
        if (currentProviderIndex >= 0 && currentProviderIndex < settings.searchServices.size) {
            lastValidProviderIndex = currentProviderIndex
        }
    }
    
    // Calculate effective provider index (use tracked value when current is invalid)
    val effectiveProviderIndex = if (currentProviderIndex >= 0 && currentProviderIndex < settings.searchServices.size) {
        currentProviderIndex
    } else {
        lastValidProviderIndex.coerceIn(0, (settings.searchServices.size - 1).coerceAtLeast(0))
    }
    
    // Button shapes for grouped appearance (24dp outer corners, 10dp inner, matches floating toolbar)
    val leftButtonShape = RoundedCornerShape(topStart = 24.dp, topEnd = 10.dp, bottomStart = 24.dp, bottomEnd = 10.dp)
    val middleButtonShape = RoundedCornerShape(10.dp)
    val rightButtonShape = RoundedCornerShape(topStart = 10.dp, topEnd = 24.dp, bottomStart = 10.dp, bottomEnd = 24.dp)
    
    // Crop screen dialog
    if (showCropScreen && imageToCrop != null) {
        CropImageScreen(
            sourceUri = imageToCrop!!,
            onCropComplete = { croppedUri ->
                state.addImages(context.createChatFilesByContents(listOf(croppedUri)))
                showCropScreen = false
                imageToCrop = null
                cameraOutputFile?.delete()
                cameraOutputFile = null
                cameraOutputUri = null
            },
            onCancel = {
                showCropScreen = false
                imageToCrop = null
                cameraOutputFile?.delete()
                cameraOutputFile = null
                cameraOutputUri = null
            }
        )
    }
    
    // Camera launcher
    val cameraLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { captureSuccessful ->
        if (captureSuccessful && cameraOutputUri != null) {
            if (localSettings.displaySetting.skipCropImage) {
                state.addImages(context.createChatFilesByContents(listOf(cameraOutputUri!!)))
                cameraOutputFile?.delete()
                cameraOutputFile = null
                cameraOutputUri = null
            } else {
                imageToCrop = cameraOutputUri
                showCropScreen = true
            }
        } else {
            cameraOutputFile?.delete()
            cameraOutputFile = null
            cameraOutputUri = null
        }
    }
    
    // Photo picker launcher
    val imagePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { selectedUris ->
        if (selectedUris.isNotEmpty()) {
            if (localSettings.displaySetting.skipCropImage) {
                state.addImages(context.createChatFilesByContents(selectedUris))
                onDismiss()
            } else {
                if (selectedUris.size == 1) {
                    imageToCrop = selectedUris.first()
                    showCropScreen = true
                } else {
                    state.addImages(context.createChatFilesByContents(selectedUris))
                    onDismiss()
                }
            }
        }
    }
    
    // File picker launcher
    val videoPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { selectedUris ->
        if (selectedUris.isNotEmpty()) {
            scope.launch {
                val localUris = withContext(Dispatchers.IO) {
                    context.createChatFilesByContents(selectedUris)
                }
                state.addVideos(localUris)
                onDismiss()
            }
        }
    }

    val audioPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { selectedUris ->
        if (selectedUris.isNotEmpty()) {
            scope.launch {
                val localUris = withContext(Dispatchers.IO) {
                    context.createChatFilesByContents(selectedUris)
                }
                state.addAudios(localUris)
                onDismiss()
            }
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { selectedUris ->
        if (selectedUris.isNotEmpty()) {
            scope.launch {
                val documents = withContext(Dispatchers.IO) {
                    if (sandboxReady) {
                        // 有沙盒工作区：任意类型文件挂载进沙盒按需读取
                        context.toChatUploadDocuments(conversation.id.toString(), selectedUris)
                    } else {
                        // 无沙盒工作区：沿用原有白名单，内容发送时全量内联进 prompt
                        context.toSupportedChatDocuments(selectedUris)
                    }
                }

                if (documents.isNotEmpty()) {
                    state.addFiles(documents)
                    onDismiss()
                }
                if (documents.size < selectedUris.size) {
                    val fileName = selectedUris.firstOrNull()?.let(context::getFileNameFromUri) ?: "file"
                    toaster.show(
                        context.getString(R.string.assistant_importer_unsupported_file_type, fileName),
                        type = ToastType.Error,
                    )
                }
            }
        }
    }
    
    val activeModesCount = settings.modes.count { mode ->
        conversation.enabledModeIds.contains(mode.id)
    }
    val activeLorebooksCount = settings.lorebooks.count { lorebook ->
        lorebook.id in assistant.enabledLorebookIds
    }
    val showSkillsTab = uiMode == ChatInputUiMode.Normal && enabledSkills.isNotEmpty()
    val activeSkillCount = if (showSkillsTab) activeExplicitSkillNames.size else 0
    val activeInjectionCount = activeModesCount + activeLorebooksCount + activeSkillCount
    val injectionSummary = injectionPickerSummaryText(
        showSkills = showSkillsTab,
        activeSkillCount = activeSkillCount,
        totalSkillCount = enabledSkills.size,
        activeLorebookCount = activeLorebooksCount,
        totalLorebookCount = settings.lorebooks.size,
        activeModeCount = activeModesCount,
        totalModeCount = settings.modes.size,
    )
    val canSummarizeConversation = uiMode == ChatInputUiMode.Normal &&
        assistant.enableContextRefresh &&
        conversation.currentMessages.size > 2
    val canClearThoughtSignatures = uiMode == ChatInputUiMode.Normal &&
        isGeminiThoughtSignatureModelId(currentChatModel?.modelId)
    val contextManagementSubtitle = when {
        activeInjectionCount > 0 -> injectionSummary
        uiMode == ChatInputUiMode.Normal -> stringResource(R.string.minimal_input_context_management_desc)
        else -> injectionSummary
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        // File upload buttons - grouped with corner shapes (no outer container)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(80.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            // Camera button - icon only, no label
            Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                PermissionManager(permissionState = cameraPermission) {
                    MinimalFileButtonGroupedIconOnly(
                        icon = Icons.Rounded.CameraAlt,
                        shape = leftButtonShape,
                        modifier = Modifier.fillMaxSize(),
                        onClick = {
                            if (cameraPermission.allRequiredPermissionsGranted) {
                                cameraOutputFile = context.cacheDir.resolve("camera_${Uuid.random()}.jpg")
                                cameraOutputUri = FileProvider.getUriForFile(
                                    context,
                                    "${context.packageName}.fileprovider",
                                    cameraOutputFile!!
                                )
                                cameraLauncher.launch(cameraOutputUri!!)
                            } else {
                                cameraPermission.requestPermissions()
                            }
                        }
                    )
                }
            }
            
            // Photos button - icon only, no label
            MinimalFileButtonGroupedIconOnly(
                icon = Icons.Rounded.Image,
                shape = middleButtonShape,
                modifier = Modifier.weight(1f).fillMaxHeight(),
                onClick = {
                    imagePickerLauncher.launch("image/*")
                }
            )
            
            // Files button - icon only, no label
            Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                MinimalFileButtonGroupedIconOnly(
                    shape = rightButtonShape,
                    modifier = Modifier.fillMaxSize(),
                    onClick = {
                        haptics.perform(HapticPattern.Pop)
                        if (showGeminiAttachmentMenu) {
                            showAttachmentMenu = true
                        } else {
                            filePickerLauncher.launch(arrayOf("*/*"))
                        }
                    },
                    content = {
                        if (showGeminiAttachmentMenu) {
                            GeminiAttachmentMenuIcon()
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.FolderOpen,
                                contentDescription = null,
                                modifier = Modifier.size(28.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                )

                if (showGeminiAttachmentMenu) {
                    GeminiAttachmentMenu(
                        expanded = showAttachmentMenu,
                        onDismissRequest = { showAttachmentMenu = false },
                        onPickVideo = {
                            haptics.perform(HapticPattern.Pop)
                            videoPickerLauncher.launch("video/*")
                        },
                        onPickAudio = {
                            haptics.perform(HapticPattern.Pop)
                            audioPickerLauncher.launch("audio/*")
                        },
                        onPickFile = {
                            haptics.perform(HapticPattern.Pop)
                            filePickerLauncher.launch(arrayOf("*/*"))
                        },
                        modifier = Modifier,
                    )
                }
            }
        }

        // Separator
        HorizontalDivider(
            modifier = Modifier.padding(vertical = 8.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
        )
        
        if (uiMode == ChatInputUiMode.Normal) {
            // Model picker - uses actual model icon, full-width clickable
            val currentModel = currentChatModel
            val provider = currentModel?.findProvider(providers = settings.providers)
            MinimalPickerItem(
                icon = {
                    // Show model icon (not ModelSelector which handles its own clicks)
                    if (currentModel != null) {
                        me.rerere.rikkahub.ui.components.ui.ModelIcon(
                            model = currentModel,
                            provider = provider,
                            modifier = Modifier.size(24.dp),
                            color = androidx.compose.ui.graphics.Color.Transparent
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.ViewModule,
                            contentDescription = null,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                },
                title = currentModel?.displayName ?: "Select Model",
                subtitle = currentModel?.modelId ?: "Choose a model to use",
                onClick = {
                    // Open model selector sheet
                    showModelPicker = true
                }
            )

            // Reasoning picker - show if model is selected
            if (currentModel != null) {
                val reasoningLevel = assistant.reasoningLevel
                MinimalPickerItem(
                    icon = {
                        Icon(
                            imageVector = if (reasoningLevel == ReasoningLevel.AUTO) {
                                Icons.Rounded.AutoAwesome
                            } else {
                                Icons.Rounded.Lightbulb
                            },
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                            tint = if (reasoningLevel.isEnabled) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    },
                    title = stringResource(
                        R.string.minimal_input_thinking_status,
                        reasoningLevel.label(),
                    ),
                    subtitle = stringResource(R.string.minimal_input_thinking_desc),
                    onClick = {
                        showReasoningPicker = true
                    }
                )
            }

            // 模式 (Pro / 快速): 跟随模型白名单显隐, 收进 + 菜单
            val hasPro = currentChatModel?.supportsProMode() == true
            val hasFast = currentChatModel?.supportsFastMode() == true
            if (hasPro || hasFast) {
                val modeStates = currentChatModel?.modelId?.let {
                    assistant.modelModeStates[it]
                } ?: ModelModeState()
                val activeModeNames = buildList {
                    if (modeStates.pro) add(stringResource(R.string.mode_pro))
                    if (modeStates.fast) add(stringResource(R.string.mode_fast))
                }
                MinimalPickerItem(
                    icon = {
                        Icon(
                            imageVector = Icons.Rounded.Tune,
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                            tint = if (activeModeNames.isNotEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    title = stringResource(R.string.mode_button),
                    subtitle = if (activeModeNames.isEmpty()) stringResource(R.string.mode_picker_none)
                    else activeModeNames.joinToString(", "),
                    onClick = {
                        showModePicker = true
                    }
                )
            }

            // Search picker - show selected provider if enabled
            val selectedSearchServices = currentSearchProviderIndices
                .asSequence()
                .filter { index -> index in settings.searchServices.indices }
                .distinct()
                .sorted()
                .map { index -> index to settings.searchServices[index] }
                .toList()
            val firstSearchService = selectedSearchServices.firstOrNull()?.second
            val searchProviderTypeName = firstSearchService?.let { service ->
                SearchServiceOptions.TYPES[service::class]
            }
            val searchProviderName = selectedSearchServices
                .joinToString(", ") { (index, service) ->
                    service.displayName.ifBlank { "Provider ${index + 1}" }
                }
                .takeIf { it.isNotBlank() }
            val modelProviderForSearch = currentChatModel?.findProvider(settings.providers)
            val isUsingBuiltInSearch = enableSearch &&
                currentChatModel?.supportsBuiltInSearch(modelProviderForSearch) == true &&
                !enableSearchAgent &&
                (
                    assistant.searchMode is me.rerere.rikkahub.data.model.AssistantSearchMode.BuiltIn ||
                        assistant.preferBuiltInSearch
                    )
            val searchTitle = when {
                !enableSearch -> stringResource(R.string.minimal_input_search)
                isUsingBuiltInSearch -> stringResource(R.string.built_in_search_title)
                searchProviderName != null -> searchProviderName
                else -> stringResource(R.string.minimal_input_search)
            }
            val searchSubtitle = when {
                enableSearch && enableSearchAgent -> stringResource(R.string.search_agent_enabled_mode)
                enableSearch -> stringResource(R.string.web_search_enabled)
                else -> stringResource(R.string.minimal_input_search_desc)
            }

            // Show provider icon when search is enabled and a provider is configured
            MinimalPickerItem(
                icon = {
                    if (enableSearch && !isUsingBuiltInSearch && searchProviderTypeName != null) {
                        AutoAIIcon(
                            name = searchProviderTypeName,
                            modifier = Modifier.size(24.dp)
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                            tint = if (enableSearch) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                title = searchTitle,
                subtitle = searchSubtitle,
                onClick = {
                    showSearchPicker = true
                }
            )

            if (uiMode == ChatInputUiMode.Normal && mcpServers.isNotEmpty()) {
                MinimalPickerItem(
                    icon = {
                        if (mcpLoading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Terminal,
                                contentDescription = null,
                                modifier = Modifier.size(24.dp),
                                tint = if (enabledMcpServersCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    title = stringResource(R.string.mcp_picker_title),
                    subtitle = "${enabledMcpServersCount}/${visibleMcpServers.size} · ${stringResource(R.string.assistant_page_mcp_servers_desc)}",
                    onClick = {
                        showMcpPicker = true
                    }
                )
            }

        }

        MinimalPickerItem(
            icon = {
                Icon(
                    imageVector = Icons.Rounded.Layers,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                    tint = if (activeInjectionCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            title = stringResource(R.string.minimal_input_context_management),
            subtitle = contextManagementSubtitle,
            onClick = {
                haptics.perform(HapticPattern.Pop)
                showContextManagementSheet = true
            },
        )

        // 会话级工作区覆写入口：放在总结按钮之后
        if (showWorkspaceOverrideEntry) {
            MinimalPickerItem(
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.Folder,
                        contentDescription = null,
                        modifier = Modifier.size(24.dp),
                        // 按「有效覆写」高亮：会话切了目录或工作区时高亮，失效回退时不高亮。
                        tint = if (hasConversationWorkspaceOverride)
                            MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                title = stringResource(R.string.chat_input_workspace_override_title),
                subtitle = workspaceOverrideSubtitle,
                onClick = { showWorkspacePicker = true }
            )
        }
    }
    
    // Reasoning picker sheet
    if (uiMode == ChatInputUiMode.Normal && showReasoningPicker) {
        ReasoningPicker(
            reasoningLevel = assistant.reasoningLevel,
            onDismissRequest = { showReasoningPicker = false },
            onUpdateReasoningLevel = { level ->
                onUpdateAssistant(assistant.copy(reasoningLevel = level))
            }
        )
    }
    
    // 模式 picker sheet (Pro / 快速)
    if (uiMode == ChatInputUiMode.Normal && showModePicker) {
        val model = currentChatModel
        val hasPro = model?.supportsProMode() == true
        val hasFast = model?.supportsFastMode() == true
        if (model != null && (hasPro || hasFast)) {
            val modeStates = model.modelId.let { assistant.modelModeStates[it] } ?: ModelModeState()
            ModePicker(
                states = modeStates,
                supportsPro = hasPro,
                supportsFast = hasFast,
                onDismissRequest = { showModePicker = false },
                onUpdate = { newStates ->
                    onUpdateAssistant(
                        assistant.copy(
                            modelModeStates = assistant.modelModeStates + (model.modelId to newStates)
                        )
                    )
                },
            )
        }
    }

    // Model picker sheet - direct ModalBottomSheet (not ModelSelector which shows its own button)
    if (uiMode == ChatInputUiMode.Normal && showModelPicker) {
        val modelPickerSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val filteredProviders = settings.providers.filter { 
            it.enabled && it.models.any { model -> model.type == me.rerere.ai.provider.ModelType.CHAT }
        }
        
        ModalBottomSheet(
            onDismissRequest = { showModelPicker = false },
            sheetState = modelPickerSheetState,
            sheetGesturesEnabled = false,
            containerColor = sheetContainerColor,
            dragHandle = {
                IconButton(
                    onClick = {
                        scope.launch {
                            modelPickerSheetState.hide()
                            showModelPicker = false
                        }
                    }
                ) {
                    Icon(Icons.Rounded.KeyboardArrowDown, null)
                }
            }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxHeight(0.8f)
                    .imePadding(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                ModelList(
                    currentModel = currentChatModel?.id ?: (assistant.chatModelId ?: settings.chatModelId),
                    providers = filteredProviders,
                    modelType = me.rerere.ai.provider.ModelType.CHAT,
                    onSelect = { selectedModel: Model ->
                        onUpdateChatModel(selectedModel)
                        scope.launch {
                            modelPickerSheetState.hide()
                            showModelPicker = false
                        }
                    },
                    onDismiss = {
                        scope.launch {
                            modelPickerSheetState.hide()
                            showModelPicker = false
                        }
                    }
                )
            }
        }
    }
    
    if (showContextManagementSheet) {
        ContextManagementSheet(
            activeInjectionCount = activeInjectionCount,
            injectionSummary = injectionSummary,
            showSummarize = canSummarizeConversation,
            showClearThoughtSignatures = canClearThoughtSignatures,
            onOpenInjection = {
                showContextManagementSheet = false
                showInjectionPicker = true
            },
            onOpenSummarize = {
                showContextManagementSheet = false
                onShowContextRefreshDialog()
            },
            onOpenClearThoughtSignatures = {
                showContextManagementSheet = false
                onShowClearThoughtSignaturesDialog()
            },
            onDismissRequest = { showContextManagementSheet = false },
        )
    }

    if (showInjectionPicker) {
        InjectionPickerSheet(
            settings = settings,
            conversation = conversation,
            assistant = assistant,
            enabledSkills = enabledSkills,
            selectedSkillNames = activeExplicitSkillNames,
            uiMode = uiMode,
            onUpdateConversation = onUpdateConversation,
            onUpdateAssistant = onUpdateAssistant,
            onNavigateToLorebook = { lorebookId: String ->
                showInjectionPicker = false
                onNavigateToLorebook(lorebookId)
            },
            onSelectedSkillNamesChange = { nextNames: Set<String> ->
                onUpdateConversation(conversation.copy(explicitSkillContexts = nextNames))
            },
            onDismiss = { showInjectionPicker = false },
        )
    }

    if (showWorkspacePicker) {
        val navController = me.rerere.rikkahub.ui.context.LocalNavController.current
        WorkspaceLocationSheet(
            title = stringResource(R.string.chat_input_workspace_override_title),
            inheritedWorkspaceId = inheritedWorkspaceLocation.workspaceId,
            inheritedCwd = inheritedWorkspaceLocation.cwd,
            inheritedLabel = inheritedWorkspaceLabel,
            selectedWorkspaceId = conversation.workspaceOverrideId,
            selectedCwd = conversation.workspaceCwd,
            workspaces = workspaces,
            workspaceRepository = workspaceRepository,
            onApply = { workspaceId, workspaceCwd ->
                onUpdateConversation(
                    conversation.copy(
                        workspaceOverrideId = workspaceId,
                        workspaceCwd = workspaceCwd,
                    )
                )
            },
            onManageWorkspaces = { navController.navigate(me.rerere.rikkahub.Screen.Workspaces) },
            onDismiss = { showWorkspacePicker = false },
        )
    }
    
    if (uiMode == ChatInputUiMode.Normal && showMcpPicker) {
        ModalBottomSheet(
            onDismissRequest = { showMcpPicker = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = sheetContainerColor
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.7f)
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text(
                    text = stringResource(id = R.string.mcp_picker_title),
                    style = MaterialTheme.typography.titleLarge
                )
                if (mcpLoading) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                        )
                        Text(
                            text = stringResource(id = R.string.mcp_picker_syncing),
                            style = MaterialTheme.typography.bodyLarge
                        )
                    }
                }
                McpPicker(
                    selectedServerIds = assistant.mcpServers,
                    visibleWorkspaceId = effectiveWorkspaceId,
                    servers = mcpServers,
                    onSelectionChange = { selected ->
                        scope.launch {
                            settingsStore.update { latest ->
                                latest.copy(
                                    assistants = latest.assistants.map { current ->
                                        if (current.id == assistant.id) {
                                            current.copy(
                                                mcpServers = applyMcpSelectionDelta(
                                                    latestSelection = current.mcpServers,
                                                    displayedSelection = assistant.mcpServers,
                                                    requestedSelection = selected,
                                                )
                                            )
                                        } else {
                                            current
                                        }
                                    }
                                )
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                )
            }
        }
    }

    // Search picker sheet (same as floating toolbar) - direct content, no intermediate button
    if (uiMode == ChatInputUiMode.Normal && showSearchPicker) {
        ModalBottomSheet(
            onDismissRequest = { showSearchPicker = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = sheetContainerColor
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
                    .padding(bottom = 16.dp)
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text(
                    text = stringResource(R.string.search_picker_title),
                    style = MaterialTheme.typography.titleLarge
                )
                
                // Direct SearchPicker content
                SearchPicker(
                    enableSearch = enableSearch,
                    settings = settings,
                    model = currentChatModel,
                    onToggleSearch = onToggleSearch,
                    onUpdateSearchService = { index ->
                        // Track this selection
                        lastValidProviderIndex = index
                        onUpdateSearchService(index)
                    },
                    selectedProviderIndex = effectiveProviderIndex,  // Use effective index so selection persists when off
                    selectedProviderIndices = currentSearchProviderIndices,
                    onUpdateSearchProviders = { indices ->
                        val sanitized = indices
                            .asSequence()
                            .filter { index -> index >= 0 && index < settings.searchServices.size }
                            .distinct()
                            .sorted()
                            .toList()

                        val nextMode = buildAssistantProviderSearchMode(indices = sanitized)

                        onUpdateAssistant(assistant.copy(searchMode = nextMode))
                    },
                    preferBuiltInSearch = assistant.preferBuiltInSearch,
                    onTogglePreferBuiltInSearch = { enabled ->
                        onUpdateAssistant(
                            assistant.copy(
                                preferBuiltInSearch = enabled,
                                enableSearchAgent = if (enabled) false else assistant.enableSearchAgent,
                                searchMode = if (enabled) assistant.searchMode else {
                                    assistant.searchMode.withBuiltInSearchDisabled(
                                        searchServiceCount = settings.searchServices.size,
                                        selectedSearchServiceIndex = settings.searchServiceSelected,
                                    )
                                },
                            )
                        )
                    },
                    enableSearchAgent = enableSearchAgent,
                    onToggleSearchAgent = { enabled ->
                        val nextSearchMode = if (
                            enabled &&
                            assistant.searchMode !is me.rerere.rikkahub.data.model.AssistantSearchMode.Provider &&
                            assistant.searchMode !is me.rerere.rikkahub.data.model.AssistantSearchMode.MultiProvider &&
                            settings.searchServices.isNotEmpty()
                        ) {
                            buildAssistantProviderSearchMode(
                                indices = listOf(
                                    settings.searchServiceSelected.coerceIn(0, settings.searchServices.lastIndex)
                                )
                            )
                        } else {
                            assistant.searchMode
                        }
                        onUpdateAssistant(
                            assistant.copy(
                                enableSearchAgent = enabled,
                                preferBuiltInSearch = if (enabled) false else assistant.preferBuiltInSearch,
                                searchMode = nextSearchMode,
                            )
                        )
                    },
                    onDismiss = { showSearchPicker = false },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun MinimalFileButton(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.height(80.dp)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(28.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

// Compact file button for use inside grouped container (24dp inner radius for optical roundness)
@Composable
private fun MinimalFileButtonCompact(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(24.dp),  // Optically round with 40dp outer container
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.height(72.dp)
    ) {
        Column(
            modifier = Modifier.padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

// Grouped file button with custom shape for grouped appearance (same as floating toolbar)
@Composable
private fun MinimalFileButtonGrouped(
    icon: ImageVector,
    label: String,
    shape: androidx.compose.ui.graphics.Shape,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    // OLED-aware button color (same as floating toolbar's BigIconTextButton)
    val amoledMode by me.rerere.rikkahub.ui.hooks.rememberAmoledDarkMode()
    val isDarkMode = me.rerere.rikkahub.ui.theme.LocalDarkMode.current
    val isAmoled = amoledMode && isDarkMode
    val buttonColor = if (isAmoled) androidx.compose.ui.graphics.Color.Black 
                      else MaterialTheme.colorScheme.surfaceContainerHigh
    
    Surface(
        onClick = onClick,
        shape = shape,
        color = buttonColor,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(28.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

// Grouped file button icon-only variant (no text label) for compact picker display
@Composable
private fun MinimalFileButtonGroupedIconOnly(
    shape: androidx.compose.ui.graphics.Shape,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    // OLED-aware button color (same as floating toolbar's BigIconTextButton)
    val amoledMode by me.rerere.rikkahub.ui.hooks.rememberAmoledDarkMode()
    val isDarkMode = me.rerere.rikkahub.ui.theme.LocalDarkMode.current
    val isAmoled = amoledMode && isDarkMode
    val buttonColor = if (isAmoled) androidx.compose.ui.graphics.Color.Black 
                      else MaterialTheme.colorScheme.surfaceContainerHigh
    
    Surface(
        onClick = onClick,
        shape = shape,
        color = buttonColor,
        modifier = modifier
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            content()
        }
    }
}

@Composable
private fun MinimalFileButtonGroupedIconOnly(
    icon: ImageVector,
    shape: androidx.compose.ui.graphics.Shape,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    MinimalFileButtonGroupedIconOnly(
        shape = shape,
        modifier = modifier,
        onClick = onClick,
        content = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(28.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    )
}

@Composable
private fun MinimalPickerItem(
    icon: @Composable () -> Unit,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        color = Color.Transparent,
        modifier = Modifier.fillMaxWidth()
    ) {
        // Custom Row layout with less padding than ListItem (12dp vertical, 8dp horizontal)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Box(
                modifier = Modifier.size(24.dp),
                contentAlignment = Alignment.Center
            ) {
                icon()
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

    }
}

@Composable
private fun MediaFileInputRow(
    state: ChatInputState,
    context: android.content.Context
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .horizontalScroll(rememberScrollState())
    ) {
        state.messageContent.filterIsInstance<UIMessagePart.Image>().fastForEach { image ->
            Box {
                Surface(
                    modifier = Modifier.size(48.dp),
                    shape = RoundedCornerShape(8.dp),
                    tonalElevation = 4.dp
                ) {
                    AsyncImage(
                        model = image.url,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = null,
                    modifier = Modifier
                        .clip(CircleShape)
                        .size(20.dp)
                        .clickable {
                            state.messageContent = state.messageContent.filterNot { it == image }
                            context.deleteChatFiles(listOf(image.url.toUri()))
                        }
                        .align(Alignment.TopEnd)
                        .background(MaterialTheme.colorScheme.secondary),
                    tint = MaterialTheme.colorScheme.onSecondary
                )
            }
        }
        state.messageContent.filterIsInstance<UIMessagePart.Video>().fastForEach { video ->
            Box {
                Surface(
                    modifier = Modifier.size(48.dp),
                    shape = RoundedCornerShape(8.dp),
                    tonalElevation = 4.dp
                ) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.VideoLibrary, null)
                    }
                }
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = null,
                    modifier = Modifier
                        .clip(CircleShape)
                        .size(20.dp)
                        .clickable {
                            state.messageContent = state.messageContent.filterNot { it == video }
                            context.deleteChatFiles(listOf(video.url.toUri()))
                        }
                        .align(Alignment.TopEnd)
                        .background(MaterialTheme.colorScheme.secondary),
                    tint = MaterialTheme.colorScheme.onSecondary
                )
            }
        }
        state.messageContent.filterIsInstance<UIMessagePart.Audio>().fastForEach { audio ->
            Box {
                Surface(
                    modifier = Modifier.size(48.dp),
                    shape = RoundedCornerShape(8.dp),
                    tonalElevation = 4.dp
                ) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.AudioFile, null)
                    }
                }
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = null,
                    modifier = Modifier
                        .clip(CircleShape)
                        .size(20.dp)
                        .clickable {
                            state.messageContent = state.messageContent.filterNot { it == audio }
                            context.deleteChatFiles(listOf(audio.url.toUri()))
                        }
                        .align(Alignment.TopEnd)
                        .background(MaterialTheme.colorScheme.secondary),
                    tint = MaterialTheme.colorScheme.onSecondary
                )
            }
        }
        state.messageContent.filterIsInstance<UIMessagePart.Document>().fastForEach { document ->
            Box {
                Surface(
                    modifier = Modifier
                        .height(48.dp)
                        .defaultMinSize(minWidth = 48.dp),
                    shape = RoundedCornerShape(8.dp),
                    tonalElevation = 4.dp
                ) {
                        androidx.compose.runtime.CompositionLocalProvider(
                        androidx.compose.material3.LocalContentColor provides MaterialTheme.colorScheme.onSurface.copy(0.8f)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(4.dp)
                        ) {
                            Text(
                                text = document.fileName,
                                maxLines = 1,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 4.dp)
                            )
                        }
                    }
                }
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = null,
                    modifier = Modifier
                        .clip(CircleShape)
                        .padding(end = 4.dp)
                        .size(24.dp)
                        .clickable {
                            state.messageContent = state.messageContent.filterNot { it == document }
                            context.deleteChatFiles(listOf(document.url.toUri()))
                        }
                        .align(Alignment.TopEnd)
                        .background(MaterialTheme.colorScheme.secondary),
                    tint = MaterialTheme.colorScheme.onSecondary
                )
            }
        }
    }
}

@Composable
private fun ChatSuggestionsRow(
    modifier: Modifier = Modifier,
    suggestions: List<String>,
    onClickSuggestion: (String) -> Unit,
    onLongPressSuggestion: (String) -> Unit,
) {
    val scrollState = rememberScrollState()
    var pressedSuggestionIndex by remember { mutableStateOf<Int?>(null) }
    var selectedSuggestionIndex by remember { mutableStateOf<Int?>(null) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(scrollState),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        suggestions.forEachIndexed { index, suggestion ->
            var visible by remember { mutableStateOf(false) }
            val interactionSource = remember { MutableInteractionSource() }
            val isInteractionPressed by interactionSource.collectIsPressedAsState()

            LaunchedEffect(isInteractionPressed) {
                if (isInteractionPressed) {
                    pressedSuggestionIndex = index
                } else if (pressedSuggestionIndex == index) {
                    pressedSuggestionIndex = null
                }
            }

            LaunchedEffect(suggestion) {
                kotlinx.coroutines.delay(index * 50L)
                visible = true
            }

            val isSelected = selectedSuggestionIndex == index
            val isPressed = pressedSuggestionIndex == index
            val isAnythingSelected = selectedSuggestionIndex != null
            val isAnythingPressed = pressedSuggestionIndex != null
            
            val targetScale = when {
                isSelected -> 1.05f
                isPressed -> 0.9f
                else -> 1f
            }
            
            val targetAlpha = when {
                isSelected -> 0f
                isAnythingSelected -> 0f
                isAnythingPressed && !isPressed -> 0.5f 
                visible -> 1f
                else -> 0f
            }

            val scale by animateFloatAsState(
                targetValue = targetScale,
                animationSpec = spring(dampingRatio = 0.7f, stiffness = 300f),
                label = "suggestion_scale"
            )

            val alpha by animateFloatAsState(
                targetValue = targetAlpha,
                animationSpec = spring(dampingRatio = 0.8f, stiffness = 300f),
                label = "suggestion_alpha"
            )
            
            LaunchedEffect(isSelected) {
                if (isSelected) {
                    kotlinx.coroutines.delay(200)
                    onClickSuggestion(suggestion)
                }
            }

            if (visible || targetAlpha > 0f) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            this.alpha = alpha
                        }
                        .combinedClickable(
                            interactionSource = interactionSource,
                            indication = null,
                            onClick = { selectedSuggestionIndex = index },
                            onLongClick = { onLongPressSuggestion(suggestion) },
                        )
                ) {
                    Text(
                        text = suggestion,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }
    }
}
