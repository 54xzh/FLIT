package me.rerere.rikkahub.ui.pages.mediacreation

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.toShape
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.model.MediaCreationNode
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.AppToasterState
import me.rerere.rikkahub.ui.components.ui.ToastType
import me.rerere.rikkahub.ui.components.ui.Tooltip
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.hooks.HapticPattern
import me.rerere.rikkahub.ui.hooks.rememberPremiumHaptics
import me.rerere.rikkahub.ui.theme.AppShapes
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf
import kotlin.uuid.Uuid

/**
 * 一个媒体创作会话：一条倒序时间线，最新记录在最下方紧挨输入区，
 * 上一轮生成的图片可以直接放回输入区作为参考图继续创作。
 */
@Composable
fun MediaCreationPage(id: String) {
    val vm: MediaCreationVM = koinViewModel(key = id, parameters = { parametersOf(id) })
    val navController = LocalNavController.current
    val toaster = LocalToaster.current
    val haptics = rememberPremiumHaptics()

    val settings by vm.settings.collectAsStateWithLifecycle()
    val session by vm.session.collectAsStateWithLifecycle()
    val draft by vm.draft.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val recentOutputs by vm.recentOutputs.collectAsStateWithLifecycle()
    val selectedNodes by vm.selectedNodes.collectAsStateWithLifecycle()
    val nodes = vm.nodes.collectAsLazyPagingItems()

    var confirmDeleteSelected by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }

    BackHandler(enabled = selectedNodes != null) {
        vm.endSelection()
    }

    LaunchedEffect(vm) {
        vm.events.collect { event ->
            when (event) {
                is MediaCreationEvent.Error -> toaster.show(event.message, type = ToastType.Error)
                MediaCreationEvent.SessionGone -> navController.popBackStack()
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    val selected = selectedNodes
                    val current = session
                    if (selected != null) {
                        Text(
                            text = stringResource(R.string.media_creation_page_selected_count, selected.size),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Surface(
                            onClick = { renaming = true },
                            enabled = current != null,
                            shape = CircleShape,
                            color = Color.Transparent,
                        ) {
                            Text(
                                text = when {
                                    current == null -> stringResource(R.string.media_creation_title)
                                    current.title.isBlank() -> stringResource(R.string.media_creation_page_new_session)
                                    else -> current.title
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                            )
                        }
                    }
                },
                navigationIcon = { BackButton() },
                actions = {
                    if (selectedNodes == null && nodes.itemCount > 0) {
                        val label = stringResource(R.string.media_creation_page_select)
                        Tooltip(tooltip = { Text(label) }) {
                            IconButton(
                                onClick = {
                                    haptics.perform(HapticPattern.Pop)
                                    vm.startSelection()
                                }
                            ) {
                                Icon(Icons.Rounded.Checklist, contentDescription = label)
                            }
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        val layoutDirection = LocalLayoutDirection.current
        Column(
            modifier = Modifier
                .padding(
                    top = innerPadding.calculateTopPadding(),
                    start = innerPadding.calculateStartPadding(layoutDirection),
                    end = innerPadding.calculateEndPadding(layoutDirection),
                )
                .fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                MediaCreationTimeline(
                    vm = vm,
                    nodes = nodes,
                    editingNodeId = draft.editingNodeId,
                    selectedNodes = selectedNodes,
                    hasModels = settings.mediaGenerationProviders.any { it.models.isNotEmpty() },
                    onOpenMediaSettings = { navController.navigate(Screen.SettingMedia) },
                )
            }
            val selected = selectedNodes
            if (selected != null) {
                MediaCreationSelectionBar(
                    vm = vm,
                    selectedCount = selected.size,
                    allSelected = nodes.itemCount > 0 && selected.size >= nodes.itemCount,
                    onDelete = { confirmDeleteSelected = true },
                )
            } else {
                MediaCreationComposer(
                    vm = vm,
                    draft = draft,
                    selection = selection,
                    providers = settings.mediaGenerationProviders,
                    recentOutputs = recentOutputs,
                    onOpenMediaSettings = { navController.navigate(Screen.SettingMedia) },
                )
            }
        }
    }

    session?.takeIf { renaming }?.let { current ->
        RenameSessionDialog(
            initialTitle = current.title,
            onConfirm = { title ->
                vm.rename(title)
                renaming = false
            },
            onDismiss = { renaming = false },
        )
    }

    if (confirmDeleteSelected) {
        AlertDialog(
            onDismissRequest = { confirmDeleteSelected = false },
            title = { Text(stringResource(R.string.confirm_delete)) },
            text = {
                Text(stringResource(R.string.media_creation_page_delete_selected_text, selectedNodes?.size ?: 0))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        haptics.perform(HapticPattern.Thud)
                        confirmDeleteSelected = false
                        vm.deleteSelected()
                    }
                ) {
                    Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteSelected = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun MediaCreationTimeline(
    vm: MediaCreationVM,
    nodes: LazyPagingItems<MediaCreationNode>,
    editingNodeId: Uuid?,
    selectedNodes: Set<Uuid>?,
    hasModels: Boolean,
    onOpenMediaSettings: () -> Unit,
) {
    val listState = rememberLazyListState()

    val newestId = nodes.newestId()
    LaunchedEffect(newestId) {
        if (newestId != null && listState.firstVisibleItemIndex <= 1) listState.scrollToItem(0)
    }
    LaunchedEffect(vm) {
        vm.submitted.collect { submitted ->
            val key = submitted.nodeId.toString()
            if (listState.layoutInfo.visibleItemsInfo.none { it.key == key }) {
                listState.scrollToItem(submitted.position)
            }
        }
    }

    if (nodes.loadState.refresh is LoadState.NotLoading && nodes.itemCount == 0) {
        TimelineEmpty(hasModels = hasModels, onOpenMediaSettings = onOpenMediaSettings)
        return
    }

    LazyColumn(
        state = listState,
        reverseLayout = true,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(
            count = nodes.itemCount,
            key = nodes.itemKey { it.id.toString() },
        ) { index ->
            val node = nodes[index]
            if (node != null) {
                MediaCreationRecordItem(
                    node = node,
                    editing = node.id == editingNodeId,
                    selected = selectedNodes?.let { node.id in it },
                    vm = vm,
                )
            } else {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(160.dp),
                    shape = AppShapes.CardLarge,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {}
            }
        }
    }
}

private fun LazyPagingItems<MediaCreationNode>.newestId(): Uuid? =
    if (itemCount > 0) peek(0)?.id else null

@Composable
private fun TimelineEmpty(
    hasModels: Boolean,
    onOpenMediaSettings: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .padding(bottom = 12.dp)
                .size(112.dp)
                .background(
                    color = if (hasModels) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    },
                    shape = (if (hasModels) MaterialShapes.Flower else MaterialShapes.Cookie4Sided).toShape(),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (hasModels) Icons.Rounded.AutoAwesome else Icons.Rounded.Settings,
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = if (hasModels) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
        if (hasModels) {
            Text(
                text = stringResource(R.string.media_creation_page_empty_hint),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        } else {
            Text(
                text = stringResource(R.string.media_creation_page_no_providers),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
            )
            Button(
                onClick = onOpenMediaSettings,
                shape = AppShapes.ButtonPill,
            ) {
                Text(stringResource(R.string.media_creation_page_go_configure))
            }
        }
    }
}

@Composable
private fun MediaCreationSelectionBar(
    vm: MediaCreationVM,
    selectedCount: Int,
    allSelected: Boolean,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val toaster = LocalToaster.current
    val haptics = rememberPremiumHaptics()
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier
            .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars).only(WindowInsetsSides.Bottom))
            .padding(horizontal = 8.dp)
            .padding(bottom = 8.dp)
            .fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = AppShapes.CardMedium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    ) {
        Row(
            modifier = Modifier.padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val exitLabel = stringResource(R.string.media_creation_page_exit_selection)
            Tooltip(tooltip = { Text(exitLabel) }) {
                IconButton(onClick = { vm.endSelection() }) {
                    Icon(Icons.Rounded.Close, contentDescription = exitLabel)
                }
            }
            TextButton(
                onClick = {
                    haptics.perform(HapticPattern.Pop)
                    if (allSelected) vm.clearSelection() else vm.selectAll()
                },
            ) {
                Text(
                    stringResource(
                        if (allSelected) R.string.media_creation_page_deselect_all else R.string.media_creation_page_select_all
                    )
                )
            }
            Spacer(Modifier.weight(1f))
            FilledTonalButton(
                onClick = {
                    haptics.perform(HapticPattern.Pop)
                    scope.launch {
                        saving = true
                        try {
                            saveSelected(context, toaster, vm)
                        } finally {
                            saving = false
                        }
                    }
                },
                enabled = selectedCount > 0 && !saving,
                contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
            ) {
                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(
                    stringResource(if (saving) R.string.media_creation_page_saving else R.string.media_creation_page_save)
                )
            }
            Button(
                onClick = {
                    haptics.perform(HapticPattern.Pop)
                    onDelete()
                },
                enabled = selectedCount > 0 && !saving,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
                contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
            ) {
                Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.delete))
            }
        }
    }
}

private suspend fun saveSelected(context: Context, toaster: AppToasterState, vm: MediaCreationVM) {
    val outputs = vm.getSelectedOutputs()
    if (outputs.isEmpty()) {
        toaster.show(context.getString(R.string.media_creation_page_nothing_to_save), type = ToastType.Info)
        return
    }
    val failures = outputs.mapNotNull { output ->
        try {
            saveMediaToGallery(context, vm.resolve(output.path), output.mimeType)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e
        }
    }
    when {
        failures.isEmpty() -> toaster.show(
            context.getString(R.string.media_creation_page_saved_files, outputs.size),
            type = ToastType.Success,
        )

        else -> {
            val reason = failures.first().message ?: context.getString(R.string.media_creation_page_save_failed)
            toaster.show(
                if (failures.size == outputs.size) {
                    reason
                } else {
                    context.getString(
                        R.string.media_creation_page_saved_files_partial,
                        outputs.size - failures.size,
                        failures.size,
                        reason,
                    )
                },
                type = ToastType.Error,
            )
        }
    }
}
