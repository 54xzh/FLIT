package me.rerere.rikkahub.ui.pages.extensions.workspace

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.repository.SandboxMountHealthSummary
import me.rerere.rikkahub.data.repository.SandboxMountIssueReason
import me.rerere.rikkahub.data.repository.SandboxMountStatus
import me.rerere.rikkahub.ui.hooks.HapticPattern
import me.rerere.rikkahub.ui.hooks.rememberPremiumHaptics
import me.rerere.rikkahub.ui.theme.AppShapes

/**
 * 仿照设置页「未配置 API」样式的挂载重新授权小提示卡片。
 * 仅在存在挂载记录但实际缺少权限或目录失效时展示。
 */
@Composable
fun SandboxMountReauthWarningCard(
    summary: SandboxMountHealthSummary,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    if (!summary.hasIssues) return
    val haptics = rememberPremiumHaptics()
    val count = summary.invalidMounts.size
    val description = if (summary.missingAllFilesAccess) {
        stringResource(R.string.workspace_mount_reauth_banner_all_files_desc, count)
    } else {
        stringResource(R.string.workspace_mount_reauth_banner_folder_desc, count)
    }
    Card(
        onClick = {
            haptics.perform(HapticPattern.Pop)
            onClick()
        },
        shape = AppShapes.CardLarge,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
        ),
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.workspace_mount_reauth_banner_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f),
                )
            }
        }
    }
}

@Composable
fun SandboxMountReauthDialog(
    invalidMounts: List<SandboxMountStatus>,
    onDismiss: () -> Unit,
    onReauthorize: (SandboxMountStatus) -> Unit,
    onUnmount: (SandboxMountStatus) -> Unit,
) {
    val haptics = rememberPremiumHaptics()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.workspace_mount_reauth_dialog_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(R.string.workspace_mount_reauth_dialog_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                invalidMounts.forEach { status ->
                    Surface(
                        shape = AppShapes.CardMedium,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = status.mount.targetPath,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = status.mount.sourcePath,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = mountIssueShortText(status.issue),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                TextButton(
                                    onClick = {
                                        haptics.perform(HapticPattern.Pop)
                                        onUnmount(status)
                                    },
                                ) {
                                    Text(stringResource(R.string.workspace_mount_unmount))
                                }
                                TextButton(
                                    onClick = {
                                        haptics.perform(HapticPattern.Pop)
                                        onReauthorize(status)
                                    },
                                ) {
                                    Text(stringResource(R.string.workspace_mount_reauth_action))
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.workspace_mount_reauth_close))
            }
        },
    )
}

@Composable
fun mountIssueShortText(issue: SandboxMountIssueReason?): String = when (issue) {
    SandboxMountIssueReason.MISSING_ALL_FILES_ACCESS ->
        stringResource(R.string.workspace_mount_issue_all_files)
    SandboxMountIssueReason.MISSING_FOLDER_PERMISSION ->
        stringResource(R.string.workspace_mount_issue_folder_permission)
    SandboxMountIssueReason.SOURCE_UNAVAILABLE ->
        stringResource(R.string.workspace_mount_issue_source_unavailable)
    null -> ""
}

@Composable
fun ObserveOnResume(onResume: () -> Unit) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnResume by rememberUpdatedState(onResume)
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                latestOnResume()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
}
