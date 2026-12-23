package me.rerere.rikkahub.ui.pages.chat

import android.content.Intent
import me.rerere.rikkahub.ui.theme.LocalDarkMode

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.focusable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Edit
import me.rerere.common.android.appTempFolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Project
import me.rerere.rikkahub.data.datastore.ConversationWorkDirBinding
import me.rerere.rikkahub.data.datastore.ConversationWorkDirMode
import me.rerere.rikkahub.data.datastore.clearConversationWorkspace
import me.rerere.rikkahub.data.datastore.clearRememberedWorkspaceForNewChats
import me.rerere.rikkahub.data.datastore.getEffectiveWorkspaceRootTreeUri
import me.rerere.rikkahub.data.datastore.getConversationWorkspaceRootTreeUri
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.datastore.hasConversationWorkspaceRoot
import me.rerere.rikkahub.data.datastore.rememberWorkspaceForNewChatsIfEnabled
import me.rerere.rikkahub.data.model.ChatTarget
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.id
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.ui.components.ai.AssistantPicker
import me.rerere.rikkahub.ui.components.ui.Greeting
import me.rerere.rikkahub.ui.components.ui.ToastType
import me.rerere.rikkahub.ui.components.ui.Tooltip
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import me.rerere.rikkahub.ui.components.ui.UpdateEntryButton
import me.rerere.rikkahub.ui.hooks.EditStateContent
import me.rerere.rikkahub.ui.hooks.HapticPattern
import me.rerere.rikkahub.ui.hooks.readBooleanPreference
import me.rerere.rikkahub.ui.hooks.rememberIsPlayStoreVersion
import me.rerere.rikkahub.ui.hooks.rememberPremiumHaptics
import me.rerere.rikkahub.ui.hooks.useEditState
import me.rerere.rikkahub.ui.modifier.onClick
import me.rerere.rikkahub.utils.navigateToChatPage
import me.rerere.rikkahub.utils.toDp
import org.koin.compose.koinInject
import java.io.File
import kotlin.uuid.Uuid

@Composable
fun ChatDrawerContent(
    navController: NavHostController,
    vm: ChatVM,
    settings: Settings,
    // 只传会话 id 而非整个 Conversation：流式输出时会话对象每个 token 都在变，
    // 传对象会让关闭状态的抽屉整棵子树跟着每 token 重组；id 在页面生命周期内恒定。
    currentId: Uuid,
    currentExistsInStorage: Boolean,
    drawerState: androidx.compose.material3.DrawerState? = null,  // Optional for animated close
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val toaster = me.rerere.rikkahub.ui.context.LocalToaster.current
    val isPlayStore = rememberIsPlayStoreVersion()
    val repo = koinInject<ConversationRepository>()
    val drawerHaptics = rememberPremiumHaptics()

    val conversations = vm.conversations.collectAsLazyPagingItems()
    val searchQuery by vm.searchQuery.collectAsStateWithLifecycle()

    val projects by vm.projects.collectAsStateWithLifecycle()
    val previewProjectId by vm.previewProjectId.collectAsStateWithLifecycle()

    // 手机上抽屉每次重新打开都从当前会话所属项目开始预览，避免上一次
    // 仅用于浏览列表的 Tab 选择残留到下一次打开。
    LaunchedEffect(drawerState?.isOpen) {
        if (drawerState?.isOpen == true) {
            vm.resetProjectPreview()
        }
    }

    var showCreateProjectDialog by remember { mutableStateOf(false) }
    var projectToRename by remember { mutableStateOf<Project?>(null) }
    var projectToDelete by remember { mutableStateOf<Project?>(null) }
    var conversationToMove by remember { mutableStateOf<Conversation?>(null) }

    LaunchedEffect(settings.projectFeatureEnabled) {
        if (!settings.projectFeatureEnabled) {
            showCreateProjectDialog = false
            projectToRename = null
            projectToDelete = null
            conversationToMove = null
        }
    }

    val conversationJobs by vm.conversationJobs.collectAsStateWithLifecycle(
        initialValue = emptyMap(),
    )
    val manualMemoryConsolidationConversationIds by vm.manualMemoryConsolidationConversationIds
        .collectAsStateWithLifecycle()

    val recentlyRestoredIds by vm.recentlyRestoredIds.collectAsStateWithLifecycle()
    fun exportConversationJson(conversation: Conversation) {
        scope.launch {
            runCatching {
                val outputFile = withContext(Dispatchers.IO) {
                    val rawJson = repo.exportConversationRawJson(conversation.id)
                        ?: error(context.getString(R.string.chat_page_export_conversation_json_not_found))
                    val file = File(
                        context.appTempFolder,
                        "conversation-${conversation.id}-${System.currentTimeMillis()}.json"
                    )
                    file.writeText(rawJson, Charsets.UTF_8)
                    file
                }

                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    outputFile,
                )
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/json"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(
                    Intent.createChooser(
                        intent,
                        context.getString(R.string.chat_page_export_share_via)
                    )
                )
            }.onSuccess {
                drawerHaptics.perform(HapticPattern.Success)
                toaster.show(
                    message = context.getString(R.string.chat_page_export_conversation_json_success),
                    type = ToastType.Success,
                )
            }.onFailure { error ->
                drawerHaptics.perform(HapticPattern.Error)
                toaster.show(
                    message = context.getString(
                        R.string.chat_page_export_conversation_json_failed,
                        error.message ?: "Unknown error"
                    ),
                    type = ToastType.Error,
                )
            }
        }
    }

    // 昵称编辑状态
    val nicknameEditState = useEditState<String> { newNickname ->
        vm.updateSettings(
            settings.copy(
                displaySetting = settings.displaySetting.copy(
                    userNickname = newNickname
                )
            )
        )
    }
    var consolidationTarget by remember { mutableStateOf<Conversation?>(null) }

    ModalDrawerSheet(
        modifier = Modifier.width(300.dp),
        drawerShape = me.rerere.rikkahub.ui.theme.AppShapes.CardLarge,
        drawerContainerColor = if (LocalDarkMode.current) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 用户头像和昵称自定义区域
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                UIAvatar(
                    name = settings.displaySetting.userNickname.ifBlank { stringResource(R.string.user_default_name) },
                    value = settings.displaySetting.userAvatar,
                    onUpdate = { newAvatar ->
                        vm.updateSettings(
                            settings.copy(
                                displaySetting = settings.displaySetting.copy(
                                    userAvatar = newAvatar
                                )
                            )
                        )
                    },
                    modifier = Modifier.size(50.dp),
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = settings.displaySetting.userNickname.ifBlank { stringResource(R.string.user_default_name) },
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable {
                                nicknameEditState.open(settings.displaySetting.userNickname)
                            }
                    )
                    }
                    Greeting(
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Medium
                        ),
                        assistant = settings.getCurrentAssistant()
                    )
                }

                if (settings.displaySetting.showUpdates && !isPlayStore) {
                    UpdateEntryButton(vm = vm)
                }
            }

            val canConsolidate = when (val target = settings.chatTarget) {
                is ChatTarget.Assistant -> {
                    val assistant = settings.getCurrentAssistant()
                    assistant.enableMemory && assistant.enableMemoryConsolidation
                }

                is ChatTarget.GroupChat -> {
                    val template = settings.groupChatTemplates.firstOrNull { it.id == target.templateId }
                    if (template == null || template.integrationModelId == null) {
                        false
                    } else {
                        template.seats
                            .asSequence()
                            .filter { seat -> seat.overrides.memoryEnabled }
                            .map { seat -> seat.assistantId }
                            .distinct()
                            .mapNotNull { assistantId -> settings.assistants.firstOrNull { it.id == assistantId } }
                            .any { assistant -> assistant.enableMemory && assistant.enableMemoryConsolidation }
                    }
                }
            }

            // 聊天搜索框
            Box(modifier = Modifier.focusable())
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextField(
                    value = searchQuery,
                    onValueChange = { vm.updateSearchQuery(it) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(50),
                    trailingIcon = {
                        AnimatedVisibility(searchQuery.isNotEmpty()) {
                            IconButton(onClick = { vm.updateSearchQuery("") }) {
                                Icon(Icons.Rounded.Close, null)
                            }
                        }
                    },
                    colors = TextFieldDefaults.colors(
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent,
                    ),
                    placeholder = {
                        Text(stringResource(id = R.string.chat_page_search_placeholder))
                    }
                )
            }

            // 项目选择栏（严格置于搜索框下方）
            if (settings.projectFeatureEnabled && settings.chatTarget is ChatTarget.Assistant) {
                ProjectBar(
                    projects = projects,
                    selectedProjectId = previewProjectId,
                    onSelectProject = { vm.selectProject(it) },
                    onCreateProject = {
                        showCreateProjectDialog = true
                    },
                    onEditProject = { project ->
                        navController.navigate(Screen.ProjectDetail(id = project.id.toString()))
                    },
                    onRenameProject = { project ->
                        projectToRename = project
                    },
                    onDeleteProject = { project ->
                        projectToDelete = project
                    },
                )
            }

            ConversationList(
                currentId = currentId,
                currentExistsInStorage = currentExistsInStorage,
                conversations = conversations,
                conversationJobs = conversationJobs.keys,
                manualMemoryConsolidationConversationIds = manualMemoryConsolidationConversationIds,
                recentlyRestoredIds = recentlyRestoredIds,
                searchQuery = searchQuery,
                onSearchQueryChange = { vm.updateSearchQuery(it) },
                drawerState = drawerState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                onClick = {
                    // Only pass search query if the match was from message content (not title)
                    // This scrolls to the matching message; for title matches, just open normally
                    val titleMatches = searchQuery.isNotBlank() && it.title.contains(searchQuery, ignoreCase = true)
                    navigateToChatPage(navController, it.id, searchQuery = if (titleMatches) null else searchQuery.ifBlank { null })
                },
                onRegenerateTitle = {
                    vm.generateTitle(it, true)
                },
                onConsolidate = {
                    consolidationTarget = it
                },
                onCancelConsolidation = {
                    vm.cancelConversationConsolidation(it)
                    toaster.show(
                        message = context.getString(R.string.chat_page_consolidation_cancelled),
                    )
                },
                onDelete = {
                    vm.deleteConversation(it)
                    toaster.show(
                        message = context.getString(R.string.conversation_deleted),
                        action = me.rerere.rikkahub.ui.components.ui.ToastAction(
                            label = context.getString(R.string.undo),
                            onClick = {
                                vm.undoDeleteConversation(it.id)
                            }
                        )
                    )
                    if (it.id == currentId) {
                        navigateToChatPage(navController)
                    }
                },
                onPin = {
                    vm.updatePinnedStatus(it)
                },
                onExportConversationJson = { conversation ->
                    exportConversationJson(conversation)
                },
                onMoveToProject = { conversation ->
                    conversationToMove = conversation
                },
                showMoveToProjectOption = settings.projectFeatureEnabled,
                showConsolidateOption = canConsolidate,
                showExportConversationJsonButton = settings.displaySetting.showExportConversationJsonButton,
            )

            // 助手选择器
            if (settings.assistants.size > 1 || settings.groupChatTemplates.isNotEmpty()) {
                AssistantPicker(
                    settings = settings,
                    // The picker starts this job before its hide animation, then waits for this
                    // exact target before invoking onNavigate. No timer is involved.
                    onSelectTarget = { target -> vm.selectChatTarget(target) },
                    onNavigate = { target ->
                        scope.launch {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                                try {
                                    drawerState?.close()
                                } catch (_: Throwable) {
                                    // If drawer close animation is interrupted by touch, continue to navigate
                                }

                                // Avoid racing: wait until settings reflect the selected chat target.
                                // Takes 0ms when write is already finished, zero artificial delay.
                                withTimeoutOrNull(1500) {
                                    vm.settings.first { settings -> !settings.init && settings.chatTarget == target }
                                }

                                val id = if (context.readBooleanPreference("create_new_conversation_on_start", true)) {
                                    Uuid.random()
                                } else {
                                    runCatching {
                                        withContext(Dispatchers.IO) {
                                            repo.getTopConversationIdOfAssistant(target.id)
                                        }
                                    }.getOrNull() ?: Uuid.random()
                                }
                                navigateToChatPage(navController = navController, chatId = id)
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    onClickSetting = {
                        when (val target = settings.chatTarget) {
                            is ChatTarget.Assistant -> {
                                navController.navigate(Screen.AssistantDetail(id = target.assistantId.toString()))
                            }

                            is ChatTarget.GroupChat -> {
                                navController.navigate(Screen.GroupChatTemplateDetail(id = target.templateId.toString()))
                            }
                        }
                    }
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)
            ) {
                DrawerAction(
                    icon = {
                        Icon(imageVector = Icons.Rounded.Group, contentDescription = stringResource(R.string.assistant_page_title))
                    },
                    label = {
                        Text(stringResource(R.string.assistant_page_title))
                    },
                    onClick = {
                        navController.navigate(Screen.Assistant)
                    },
                )

                DrawerAction(
                    icon = {
                        Icon(
                            Icons.Rounded.Build,
                            contentDescription = stringResource(R.string.menu_page_tools_section_title)
                        )
                    },
                    label = {
                        Text(stringResource(R.string.menu_page_tools_section_title))
                    },
                    onClick = {
                        navController.navigate(Screen.Menu)
                    },
                )

                Spacer(Modifier.weight(1f))

                DrawerAction(
                    icon = {
                        Icon(Icons.Rounded.Settings, null)
                    },
                    label = { Text(stringResource(R.string.settings)) },
                    onClick = {
                        navController.navigate(Screen.Setting)
                    },
                )
            }
        }
    }

    consolidationTarget?.let { conversation ->
        AlertDialog(
            onDismissRequest = { consolidationTarget = null },
            title = { Text(stringResource(R.string.chat_page_consolidate_confirm_title)) },
            text = { Text(stringResource(R.string.chat_page_consolidate_confirm_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        consolidationTarget = null
                        vm.consolidateConversation(conversation)
                        toaster.show(
                            message = context.getString(R.string.chat_page_consolidation_started),
                            action = me.rerere.rikkahub.ui.components.ui.ToastAction(
                                label = context.getString(R.string.chat_page_consolidation_cancel),
                                onClick = { vm.cancelConversationConsolidation(conversation) },
                            ),
                        )
                    },
                ) {
                    Text(stringResource(R.string.assistant_page_memory_consolidation_start))
                }
            },
            dismissButton = {
                TextButton(onClick = { consolidationTarget = null }) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            },
        )
    }

    // 昵称编辑对话框
    nicknameEditState.EditStateContent { nickname, onUpdate ->
        AlertDialog(
            onDismissRequest = {
                nicknameEditState.dismiss()
            },
            title = {
                Text(stringResource(R.string.chat_page_edit_nickname))
            },
            text = {
                OutlinedTextField(
                    value = nickname,
                    onValueChange = onUpdate,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.chat_page_nickname_placeholder)) }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        nicknameEditState.confirm()
                    }
                ) {
                    Text(stringResource(R.string.chat_page_save))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        nicknameEditState.dismiss()
                    }
                ) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            }
        )
    }

    if (settings.projectFeatureEnabled && showCreateProjectDialog) {
        var newProjectName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCreateProjectDialog = false },
            title = { Text(stringResource(R.string.project_new)) },
            text = {
                OutlinedTextField(
                    value = newProjectName,
                    onValueChange = { newProjectName = it },
                    placeholder = { Text(stringResource(R.string.project_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (newProjectName.isNotBlank()) {
                            vm.createProject(name = newProjectName.trim())
                        }
                        showCreateProjectDialog = false
                    },
                    enabled = newProjectName.isNotBlank(),
                ) {
                    Text(stringResource(R.string.confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateProjectDialog = false }) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            }
        )
    }

    conversationToMove?.takeIf { settings.projectFeatureEnabled }?.let { conversation ->
        MoveToProjectBottomSheet(
            conversation = conversation,
            projects = projects,
            onSelect = { projectId ->
                vm.moveConversationToProject(conversation.id, projectId)
                conversationToMove = null
            },
            onDismiss = { conversationToMove = null }
        )
    }

    projectToRename?.takeIf { settings.projectFeatureEnabled }?.let { project ->
        var renameText by remember(project.id) { mutableStateOf(project.name) }
        AlertDialog(
            onDismissRequest = { projectToRename = null },
            title = { Text(stringResource(R.string.project_rename)) },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    placeholder = { Text(stringResource(R.string.project_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (renameText.isNotBlank()) {
                            vm.renameProject(project.id, renameText.trim())
                        }
                        projectToRename = null
                    },
                    enabled = renameText.isNotBlank()
                ) {
                    Text(stringResource(R.string.confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { projectToRename = null }) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            }
        )
    }

    projectToDelete?.takeIf { settings.projectFeatureEnabled }?.let { project ->
        AlertDialog(
            onDismissRequest = { projectToDelete = null },
            title = { Text(stringResource(R.string.project_delete)) },
            text = { Text(stringResource(R.string.project_delete_confirm, project.name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.deleteProject(project)
                        projectToDelete = null
                    }
                ) {
                    Text(
                        text = stringResource(R.string.chat_page_delete),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { projectToDelete = null }) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            }
        )
    }
}

@Composable
private fun DrawerAction(
    modifier: Modifier = Modifier,
    icon: @Composable () -> Unit,
    label: @Composable () -> Unit,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.88f else 1f,
        animationSpec = spring(
            dampingRatio = 0.4f,
            stiffness = 400f
        ),
        label = "drawer_scale"
    )
    val alpha by animateFloatAsState(
        targetValue = if (isPressed) 0.7f else 1f,
        animationSpec = spring(
            dampingRatio = 0.6f,
            stiffness = 300f
        ),
        label = "drawer_alpha"
    )
    val haptics = rememberPremiumHaptics()
    Surface(
        onClick = {
            haptics.perform(HapticPattern.Tick)
            onClick()
        },
        modifier = modifier.graphicsLayer {
            scaleX = scale
            scaleY = scale
            this.alpha = alpha
        },
        interactionSource = interactionSource,
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = CircleShape,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Tooltip(
            tooltip = {
               label()
            }
        ) {
            Box(
                modifier = Modifier
                    .padding(10.dp)
                    .size(20.dp),
            ) {
                icon()
            }
        }
    }
}
