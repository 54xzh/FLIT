package me.rerere.rikkahub.ui.pages.extensions.workspace

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.repository.SandboxMountHealthSummary
import me.rerere.rikkahub.data.repository.WorkspaceFileEntry
import me.rerere.rikkahub.ui.pages.extensions.workspace.WorkspaceDetailVM.FilesState
import me.rerere.rikkahub.ui.hooks.HapticPattern
import me.rerere.rikkahub.ui.hooks.rememberPremiumHaptics
import me.rerere.rikkahub.ui.theme.AppShapes
import me.rerere.rikkahub.workspace.SandboxStorageArea

/**
 * 工作区详情 - 文件管理页（page 1）。
 *
 * 列出当前目录条目，目录可进入、文件可打开/删除。所有操作回调由壳持有。
 */
@Composable
fun WorkspaceFilesPage(
    state: FilesState,
    mountHealth: SandboxMountHealthSummary,
    showAreaSelector: Boolean,
    onSelectArea: (SandboxStorageArea) -> Unit,
    onGoUp: () -> Unit,
    onOpen: (WorkspaceFileEntry) -> Unit,
    onDelete: (WorkspaceFileEntry) -> Unit,
    onUnmount: (WorkspaceFileEntry) -> Unit,
    onRepairMounts: () -> Unit,
    onReauthorizeMount: (WorkspaceFileEntry) -> Unit,
    onOpenFile: (WorkspaceFileEntry) -> Unit,
    onExport: (WorkspaceFileEntry) -> Unit,
) {
    val context = LocalContext.current
    val haptics = rememberPremiumHaptics()
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (showAreaSelector) {
            item {
                WorkspaceAreaSelector(
                    selected = state.area,
                    onSelected = { area ->
                        haptics.perform(HapticPattern.Pop)
                        onSelectArea(area)
                    },
                )
            }
        }
        if (showAreaSelector && state.area == SandboxStorageArea.FILES && mountHealth.hasIssues) {
            item(key = "mount_reauth_warning") {
                SandboxMountReauthWarningCard(
                    summary = mountHealth,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    onClick = onRepairMounts,
                )
            }
        }
        item { WorkspacePathBar(path = state.path, canGoUp = state.path.isNotBlank(), onGoUp = onGoUp) }

        if (state.error != null) {
            item { ErrorCard(error = state.error) }
        }

        if (!state.loading && state.entries.isEmpty() && state.error == null) {
            item { EmptyDirectoryState() }
        }

        items(state.entries, key = { "${state.area.name}:${it.path}" }) { entry ->
            WorkspaceFileCard(
                entry = entry,
                context = context,
                onOpen = {
                    if (entry.isMountRoot && entry.mountIssue != null) {
                        haptics.perform(HapticPattern.Pop)
                        onReauthorizeMount(entry)
                    } else {
                        onOpen(entry)
                    }
                },
                onDelete = { onDelete(entry) },
                onUnmount = {
                    haptics.perform(HapticPattern.Pop)
                    onUnmount(entry)
                },
                onReauthorizeMount = {
                    haptics.perform(HapticPattern.Pop)
                    onReauthorizeMount(entry)
                },
                onOpenFile = { onOpenFile(entry) },
                onExport = { onExport(entry) },
            )
        }

        // 底部留白，避免最后一条被导入 FAB 遮住
        item { Spacer(modifier = Modifier.height(96.dp)) }
    }
}

@Composable
private fun WorkspaceAreaSelector(
    selected: SandboxStorageArea,
    onSelected: (SandboxStorageArea) -> Unit,
) {
    val areas = listOf(
        SandboxStorageArea.FILES to stringResource(R.string.workspace_detail_area_files),
        SandboxStorageArea.ROOTFS to stringResource(R.string.workspace_detail_area_rootfs),
    )
    SingleChoiceSegmentedButtonRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
    ) {
        areas.forEachIndexed { index, (area, label) ->
            SegmentedButton(
                selected = selected == area,
                onClick = { onSelected(area) },
                shape = SegmentedButtonDefaults.itemShape(index, areas.size),
            ) {
                Text(label)
            }
        }
    }
}

@Composable
private fun WorkspacePathBar(path: String, canGoUp: Boolean, onGoUp: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
    ) {
        IconButton(onClick = onGoUp, enabled = canGoUp) {
            Icon(Icons.Rounded.ArrowBack, contentDescription = null)
        }
        Text(
            text = path.ifBlank { stringResource(R.string.workspace_detail_path_bar_root) },
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}

@Composable
private fun WorkspaceFileCard(
    entry: WorkspaceFileEntry,
    context: android.content.Context,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
    onUnmount: () -> Unit,
    onReauthorizeMount: () -> Unit,
    onOpenFile: () -> Unit,
    onExport: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val hasMountIssue = entry.isMountRoot && entry.mountIssue != null
    // 文件点击直接打开，文件夹点击进入子目录（失效挂载点击走重新授权）
    val onClick: () -> Unit = if (entry.isDirectory) onOpen else onOpenFile
    Card(
        shape = AppShapes.CardMedium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(modifier = Modifier.size(28.dp)) {
                Icon(
                    imageVector = if (entry.isDirectory) Icons.Rounded.Folder else Icons.Rounded.InsertDriveFile,
                    contentDescription = null,
                    tint = when {
                        hasMountIssue -> MaterialTheme.colorScheme.error
                        entry.isDirectory -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(24.dp),
                )
                if (entry.isMountRoot) {
                    Icon(
                        imageVector = Icons.Rounded.Link,
                        contentDescription = null,
                        tint = if (hasMountIssue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier
                            .size(14.dp)
                            .align(Alignment.BottomEnd),
                    )
                }
            }
            Column(
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = entry.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = when {
                    hasMountIssue -> "${mountIssueShortText(entry.mountIssue)} · ${entry.path}"
                    entry.isDirectory -> entry.path
                    else -> {
                        val size = runCatching {
                            Formatter.formatShortFileSize(context, entry.sizeBytes)
                        }.getOrDefault(entry.sizeBytes.toString())
                        size
                    }
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (hasMountIssue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(Icons.Rounded.MoreVert, contentDescription = null)
                }
                DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                    if (hasMountIssue) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.workspace_mount_reauth_action)) },
                            leadingIcon = { Icon(Icons.Rounded.Link, contentDescription = null) },
                            onClick = { menuExpanded = false; onReauthorizeMount() },
                        )
                    }
                    if (entry.isMountRoot) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.workspace_mount_unmount)) },
                            leadingIcon = { Icon(Icons.Rounded.LinkOff, contentDescription = null) },
                            onClick = { menuExpanded = false; onUnmount() },
                        )
                    } else if (!entry.isDirectory) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.workspace_detail_export_file)) },
                            leadingIcon = { Icon(Icons.Rounded.FileUpload, contentDescription = null) },
                            onClick = { menuExpanded = false; onExport() },
                        )
                    }
                    if (!entry.isMountRoot) DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(R.string.workspace_detail_delete_file_or_dir),
                                color = MaterialTheme.colorScheme.error,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                Icons.Rounded.Delete,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyDirectoryState() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = Icons.Rounded.Folder,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(48.dp),
        )
        Text(
            text = stringResource(R.string.workspace_detail_empty_directory),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}

@Composable
private fun ErrorCard(error: String) {
    Card(
        shape = AppShapes.CardMedium,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.workspace_detail_error_generic),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            if (error.isNotBlank()) {
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}
