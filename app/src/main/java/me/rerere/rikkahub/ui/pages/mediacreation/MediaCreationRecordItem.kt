package me.rerere.rikkahub.ui.pages.mediacreation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.model.MediaCreationNode
import me.rerere.rikkahub.data.model.MediaCreationOutput
import me.rerere.rikkahub.data.model.MediaCreationRecord
import me.rerere.rikkahub.data.model.MediaCreationStatus
import me.rerere.rikkahub.ui.components.ui.ImagePreviewDialog
import me.rerere.rikkahub.ui.components.ui.ToastType
import me.rerere.rikkahub.ui.components.ui.Tooltip
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.hooks.HapticPattern
import me.rerere.rikkahub.ui.hooks.rememberPremiumHaptics
import me.rerere.rikkahub.ui.theme.AppShapes
import me.rerere.rikkahub.utils.writeClipboardText
import java.io.File
import java.time.Duration
import java.time.Instant

/**
 * 时间线上的一张生成卡片：输入参考图与提示词、进度/产出、快捷操作与版本切换。
 */
@Composable
internal fun MediaCreationRecordItem(
    node: MediaCreationNode,
    editing: Boolean,
    selected: Boolean?,
    vm: MediaCreationVM,
    modifier: Modifier = Modifier,
) {
    val record = node.record
    var previewFile by remember { mutableStateOf<File?>(null) }
    val haptics = rememberPremiumHaptics()

    Card(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (selected == null) {
                    Modifier.pointerInput(node.id) {
                        detectTapGestures(
                            onLongPress = {
                                haptics.perform(HapticPattern.Thud)
                                vm.startSelection(node.id)
                            },
                        )
                    }
                } else {
                    Modifier
                }
            ),
        shape = AppShapes.CardLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = if (selected ?: editing) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
    ) {
        Box {
            Column(
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                RecordInput(
                    record = record,
                    resolve = vm::resolve,
                    onPreview = { previewFile = it },
                )
                when {
                    record.status.isActive -> RecordProgress(record)
                    record.status == MediaCreationStatus.SUCCEEDED -> RecordOutputs(
                        record = record,
                        vm = vm,
                        onPreview = { previewFile = it },
                    )

                    else -> RecordFailure(record)
                }
                RecordActions(node = node, vm = vm)
            }
            if (selected != null) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .toggleable(value = selected, onValueChange = {
                            haptics.perform(HapticPattern.Pop)
                            vm.toggleSelection(node.id)
                        }),
                ) {
                    SelectionMark(
                        selected = selected,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(12.dp),
                    )
                }
            }
        }
    }

    previewFile?.let { file ->
        ImagePreviewDialog(
            images = listOf("file://${file.absolutePath}"),
            onDismissRequest = { previewFile = null },
            prompt = record.prompt.takeIf { it.isNotBlank() },
        )
    }
}

@Composable
private fun SelectionMark(selected: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(24.dp)
            .clip(CircleShape)
            .then(
                if (selected) {
                    Modifier.background(MaterialTheme.colorScheme.primary)
                } else {
                    Modifier
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                        .border(2.dp, MaterialTheme.colorScheme.outline, CircleShape)
                }
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun RecordInput(
    record: MediaCreationRecord,
    resolve: (String) -> File,
    onPreview: (File) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (record.inputs.isNotEmpty()) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                record.inputs.forEach { asset ->
                    val file = resolve(asset.path)
                    MediaThumbnail(
                        file = file,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onPreview(file) },
                    )
                }
            }
        }
        if (record.prompt.isNotBlank()) {
            var expanded by remember { mutableStateOf(false) }
            Text(
                text = record.prompt,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = if (expanded) Int.MAX_VALUE else 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clickable { expanded = !expanded },
            )
        }
        val time = remember(record.createAt) { record.createAt.formatShortTime() }
        Text(
            text = (listOf(record.modelId) + record.params.summary() + time).joinToString(" · "),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun RecordProgress(record: MediaCreationRecord) {
    val elapsed by produceState(initialValue = elapsedSeconds(record.updateAt), record.updateAt) {
        while (true) {
            value = elapsedSeconds(record.updateAt)
            delay(1000)
        }
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ContainedLoadingIndicator(modifier = Modifier.size(32.dp))
            Text(
                text = "${record.status.label}  %d:%02d".format(elapsed / 60, elapsed % 60),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

private fun elapsedSeconds(since: Instant): Long = Duration.between(since, Instant.now()).seconds.coerceAtLeast(0)

@Composable
private fun RecordFailure(record: MediaCreationRecord) {
    val cancelled = record.status == MediaCreationStatus.CANCELLED
    Surface(
        color = if (cancelled) {
            MaterialTheme.colorScheme.surfaceContainerHighest
        } else {
            MaterialTheme.colorScheme.errorContainer
        },
        contentColor = if (cancelled) {
            MaterialTheme.colorScheme.onSurfaceVariant
        } else {
            MaterialTheme.colorScheme.onErrorContainer
        },
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        SelectionContainer {
            Text(
                text = when {
                    !cancelled -> record.error ?: record.status.label
                    record.taskId != null -> stringResource(R.string.media_creation_page_cancelled_task_running)
                    else -> record.status.label
                },
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(12.dp),
            )
        }
    }
}

private val SingleOutputMaxWidth = 220.dp
private val OutputMaxHeight = 180.dp
private const val OUTPUT_COLUMNS = 3

@Composable
private fun RecordOutputs(
    record: MediaCreationRecord,
    vm: MediaCreationVM,
    onPreview: (File) -> Unit,
) {
    val outputs = record.outputs
    if (outputs.size == 1) {
        OutputTile(
            output = outputs.single(),
            vm = vm,
            onPreview = onPreview,
            modifier = Modifier.sizeIn(maxWidth = SingleOutputMaxWidth, maxHeight = OutputMaxHeight),
        )
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            outputs.chunked(OUTPUT_COLUMNS).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { output ->
                        Box(modifier = Modifier.weight(1f)) {
                            OutputTile(
                                output = output,
                                vm = vm,
                                onPreview = onPreview,
                                modifier = Modifier.heightIn(max = OutputMaxHeight),
                            )
                        }
                    }
                    repeat(OUTPUT_COLUMNS - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

private fun MediaCreationOutput.aspectRatio(): Float {
    val width = width ?: return 1f
    val height = height ?: return 1f
    if (width <= 0 || height <= 0) return 1f
    return (width.toFloat() / height).coerceIn(0.5f, 2.4f)
}

@Composable
private fun OutputTile(
    output: MediaCreationOutput,
    vm: MediaCreationVM,
    onPreview: (File) -> Unit,
    modifier: Modifier = Modifier,
) {
    val file = remember(output.path) { vm.resolve(output.path) }
    Box(
        modifier = modifier
            .aspectRatio(output.aspectRatio())
            .clip(RoundedCornerShape(12.dp))
            .clickable { onPreview(file) },
    ) {
        MediaThumbnail(
            file = file,
            modifier = Modifier.fillMaxSize(),
        )
        OutputMenu(
            output = output,
            file = file,
            vm = vm,
            modifier = Modifier.align(Alignment.TopEnd),
        )
    }
}

@Composable
private fun OutputMenu(
    output: MediaCreationOutput,
    file: File,
    vm: MediaCreationVM,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val toaster = LocalToaster.current
    val haptics = rememberPremiumHaptics()
    val scope = rememberCoroutineScope()
    var expanded by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        Box(
            modifier = Modifier
                .padding(6.dp)
                .size(28.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.45f))
                .clickable { expanded = true },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.MoreVert,
                contentDescription = stringResource(R.string.media_creation_page_more_options),
                tint = Color.White,
                modifier = Modifier.size(16.dp),
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.media_creation_page_use_as_reference_image)) },
                leadingIcon = { Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = null) },
                onClick = {
                    expanded = false
                    haptics.perform(HapticPattern.Pop)
                    vm.useImage(output)
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.media_creation_page_save_to_gallery)) },
                leadingIcon = { Icon(Icons.Rounded.Download, contentDescription = null) },
                onClick = {
                    expanded = false
                    scope.launch {
                        runCatching { saveMediaToGallery(context, file, output.mimeType) }
                            .onSuccess {
                                haptics.perform(HapticPattern.Success)
                                toaster.show(
                                    context.getString(R.string.media_creation_page_saved_to_gallery),
                                    type = ToastType.Success,
                                )
                            }
                            .onFailure {
                                toaster.show(
                                    it.message ?: context.getString(R.string.media_creation_page_save_failed),
                                    type = ToastType.Error,
                                )
                            }
                    }
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.media_creation_page_share)) },
                leadingIcon = { Icon(Icons.Rounded.Share, contentDescription = null) },
                onClick = {
                    expanded = false
                    runCatching { shareMedia(context, file, output.mimeType) }
                        .onFailure {
                            toaster.show(
                                it.message ?: context.getString(R.string.media_creation_page_share_failed),
                                type = ToastType.Error,
                            )
                        }
                },
            )
        }
    }
}

@Composable
private fun RecordActions(
    node: MediaCreationNode,
    vm: MediaCreationVM,
) {
    val record = node.record
    val hasVersions = node.versionCount > 1
    val context = LocalContext.current
    val toaster = LocalToaster.current
    val haptics = rememberPremiumHaptics()
    var confirmCancel by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    Row(verticalAlignment = Alignment.Bottom) {
        FlowRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when {
                record.status.isActive -> ActionChip(stringResource(R.string.cancel), Icons.Rounded.Close) {
                    if (record.taskId != null) confirmCancel = true else vm.cancel(record)
                }

                record.status == MediaCreationStatus.SUCCEEDED -> {
                    record.outputs.singleOrNull()?.let { output ->
                        ActionChip(
                            stringResource(R.string.media_creation_page_use_as_reference),
                            Icons.Rounded.AddPhotoAlternate,
                        ) {
                            haptics.perform(HapticPattern.Pop)
                            vm.useImage(output)
                        }
                    }
                    ActionChip(stringResource(R.string.media_creation_page_rerun), Icons.Rounded.Refresh) {
                        haptics.perform(HapticPattern.Pop)
                        vm.rerun(record)
                    }
                }

                else -> {
                    ActionChip(
                        text = stringResource(
                            if (record.taskId != null) {
                                R.string.media_creation_page_resume
                            } else {
                                R.string.media_creation_page_retry
                            }
                        ),
                        icon = Icons.Rounded.Refresh,
                    ) {
                        haptics.perform(HapticPattern.Pop)
                        vm.retry(record)
                    }
                    ActionChip(stringResource(R.string.media_creation_page_rerun), Icons.Rounded.Refresh) {
                        haptics.perform(HapticPattern.Pop)
                        vm.rerun(record)
                    }
                }
            }
            ActionChip(stringResource(R.string.media_creation_page_edit), Icons.Rounded.Edit) {
                haptics.perform(HapticPattern.Pop)
                vm.editFrom(record)
            }
            if (record.prompt.isNotBlank()) {
                ActionIcon(stringResource(R.string.media_creation_page_copy_prompt), Icons.Rounded.ContentCopy) {
                    haptics.perform(HapticPattern.Pop)
                    context.writeClipboardText(record.prompt)
                    toaster.show(
                        context.getString(R.string.media_creation_page_prompt_copied),
                        type = ToastType.Success,
                    )
                }
            }
            ActionIcon(
                text = stringResource(
                    if (hasVersions) R.string.media_creation_page_delete_version else R.string.delete
                ),
                icon = Icons.Rounded.DeleteOutline,
                destructive = true,
            ) { confirmDelete = true }
        }
        if (hasVersions) {
            VersionSwitcher(node = node, onSwitch = { vm.switchVersion(node, it) })
        }
    }

    if (confirmCancel) {
        AlertDialog(
            onDismissRequest = { confirmCancel = false },
            title = { Text(stringResource(R.string.media_creation_page_stop_waiting_title)) },
            text = { Text(stringResource(R.string.media_creation_page_stop_waiting_text)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmCancel = false
                        vm.cancel(record)
                    }
                ) {
                    Text(stringResource(R.string.media_creation_page_stop_waiting))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmCancel = false }) {
                    Text(stringResource(R.string.media_creation_page_keep_waiting))
                }
            },
        )
    }

    if (confirmDelete) {
        val active = record.status.isActive
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.confirm_delete)) },
            text = {
                Text(
                    when {
                        hasVersions && active -> stringResource(
                            R.string.media_creation_page_delete_version_active_text,
                            node.versionCount - 1,
                        )

                        hasVersions -> stringResource(
                            R.string.media_creation_page_delete_version_text,
                            node.versionCount - 1,
                        )

                        active -> stringResource(R.string.media_creation_page_delete_record_active_text)
                        else -> stringResource(R.string.media_creation_page_delete_record_text)
                    }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        haptics.perform(HapticPattern.Thud)
                        confirmDelete = false
                        vm.delete(record)
                    }
                ) {
                    Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun VersionSwitcher(
    node: MediaCreationNode,
    onSwitch: (offset: Int) -> Unit,
) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant

    @Composable
    fun Arrow(icon: ImageVector, description: String, offset: Int) {
        val enabled = node.versionIndex + offset in 0 until node.versionCount
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = color,
            modifier = Modifier
                .clip(CircleShape)
                .alpha(if (enabled) 1f else 0.45f)
                .clickable(enabled = enabled) { onSwitch(offset) }
                .padding(8.dp)
                .size(16.dp),
        )
    }

    Row(
        modifier = Modifier.heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Arrow(Icons.Rounded.ChevronLeft, stringResource(R.string.media_creation_page_previous_version), offset = -1)
        Text(
            text = "${node.versionIndex + 1}/${node.versionCount}",
            style = MaterialTheme.typography.bodySmall,
            color = color,
        )
        Arrow(Icons.Rounded.ChevronRight, stringResource(R.string.media_creation_page_next_version), offset = 1)
    }
}

@Composable
private fun ActionChip(text: String, icon: ImageVector, onClick: () -> Unit) {
    val height = ButtonDefaults.ExtraSmallContainerHeight
    FilledTonalButton(
        onClick = onClick,
        shapes = ButtonDefaults.shapesFor(height),
        modifier = Modifier.heightIn(min = height),
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        contentPadding = ButtonDefaults.contentPaddingFor(height, hasStartIcon = true),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(ButtonDefaults.iconSizeFor(height)))
        Spacer(Modifier.width(ButtonDefaults.iconSpacingFor(height)))
        Text(text = text, style = ButtonDefaults.textStyleFor(height))
    }
}

@Composable
private fun ActionIcon(
    text: String,
    icon: ImageVector,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    Box(modifier = Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        Tooltip(tooltip = { Text(text) }) {
            FilledTonalIconButton(
                onClick = onClick,
                shapes = IconButtonDefaults.shapes(),
                modifier = Modifier.size(
                    IconButtonDefaults.extraSmallContainerSize(IconButtonDefaults.IconButtonWidthOption.Wide)
                ),
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = if (destructive) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                ),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = text,
                    modifier = Modifier.size(IconButtonDefaults.extraSmallIconSize),
                )
            }
        }
    }
}
