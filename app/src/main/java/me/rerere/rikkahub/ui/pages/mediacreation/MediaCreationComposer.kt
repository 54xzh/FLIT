package me.rerere.rikkahub.ui.pages.mediacreation

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.mediagen.model.MediaGenerationModel
import me.rerere.mediagen.provider.MediaGenerationParameter
import me.rerere.mediagen.provider.MediaGenerationProviderSetting
import me.rerere.mediagen.provider.capabilities
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.model.MediaCreationAsset
import me.rerere.rikkahub.data.model.MediaCreationDraft
import me.rerere.rikkahub.data.model.MediaCreationOutput
import me.rerere.rikkahub.data.model.MediaCreationParams
import me.rerere.rikkahub.data.model.canSubmit
import me.rerere.rikkahub.data.model.withRequired
import me.rerere.rikkahub.ui.components.ui.AutoAIIcon
import me.rerere.rikkahub.ui.components.ui.FormItem
import me.rerere.rikkahub.ui.components.ui.Tooltip
import me.rerere.rikkahub.ui.hooks.HapticPattern
import me.rerere.rikkahub.ui.hooks.rememberPremiumHaptics
import me.rerere.rikkahub.ui.pages.setting.components.typeName
import me.rerere.rikkahub.ui.theme.AppShapes
import java.io.File
import kotlin.uuid.Uuid

private const val MAX_PICKED_IMAGES = 8

/**
 * 页面底部的悬浮输入区：参考图、提示词、模型选择和参数配置。
 */
@Composable
internal fun MediaCreationComposer(
    vm: MediaCreationVM,
    draft: MediaCreationDraft,
    selection: MediaCreationModelSelection?,
    providers: List<MediaGenerationProviderSetting>,
    recentOutputs: List<MediaCreationRecentOutput>,
    onOpenMediaSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberPremiumHaptics()
    var showModels by remember { mutableStateOf(false) }
    var showParams by remember { mutableStateOf(false) }
    var showAssetPicker by remember { mutableStateOf(false) }

    val imagesPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(MAX_PICKED_IMAGES)
    ) { uris ->
        vm.importImages(uris)
    }

    val capabilities = selection?.capabilities
    val hasContent = vm.promptState.text.isNotEmpty() || draft.assets.isNotEmpty()
    val canSubmit = capabilities != null &&
        draft.copy(prompt = vm.promptState.text.toString()).canSubmit(capabilities)
    val acceptsAssets = capabilities != null && capabilities.imageRoles.isNotEmpty()

    Surface(
        modifier = modifier
            .windowInsetsPadding(
                WindowInsets.ime.union(WindowInsets.navigationBars).only(WindowInsetsSides.Bottom)
            )
            .padding(horizontal = 8.dp)
            .padding(bottom = 8.dp)
            .fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = AppShapes.CardMedium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (draft.editingNodeId != null) {
                EditingBar(
                    onStop = vm::stopEditing,
                    modifier = Modifier.padding(start = 8.dp, end = 4.dp, top = 6.dp),
                )
            }
            AnimatedVisibility(visible = acceptsAssets && draft.assets.isNotEmpty()) {
                AssetRow(
                    assets = draft.assets,
                    resolve = vm::resolve,
                    onRemove = vm::removeAsset,
                    modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp),
                )
            }

            TextField(
                state = vm.promptState,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(stringResource(R.string.media_creation_page_prompt_placeholder)) },
                lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 1, maxHeightInLines = 5),
                shape = AppShapes.CardMedium,
                textStyle = MaterialTheme.typography.bodyMedium,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                leadingIcon = if (acceptsAssets) {
                    {
                        IconButton(
                            onClick = {
                                haptics.perform(HapticPattern.Pop)
                                showAssetPicker = true
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = stringResource(R.string.media_creation_page_add_reference_asset),
                            )
                        }
                    }
                } else null,
            )

            Row(
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ModelButton(
                        model = selection?.model,
                        onClick = {
                            haptics.perform(HapticPattern.Pop)
                            showModels = true
                        },
                    )
                    if (selection != null && capabilities != null && capabilities.parameters.isNotEmpty()) {
                        val summary = draft.params
                            .withRequired(capabilities, selection.provider.presets().defaults)
                            .summary()
                        ComposerChip(
                            icon = Icons.Rounded.Tune,
                            text = summary.take(3).joinToString(" · ")
                                .ifEmpty { stringResource(R.string.media_creation_page_params) },
                            onClick = {
                                haptics.perform(HapticPattern.Pop)
                                showParams = true
                            },
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                }
                if (hasContent) {
                    IconButton(
                        onClick = {
                            haptics.perform(HapticPattern.Pop)
                            vm.clearDraft()
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CleaningServices,
                            contentDescription = stringResource(R.string.media_creation_page_clear_input),
                        )
                    }
                }
                GenerateButton(
                    enabled = canSubmit,
                    onClick = {
                        haptics.perform(HapticPattern.Pop)
                        vm.generate()
                    },
                )
            }
        }
    }

    if (showModels) {
        ModelSheet(
            providers = providers,
            selectedModelId = draft.modelId,
            onSelect = { provider, model ->
                haptics.perform(HapticPattern.Pop)
                vm.selectModel(provider, model)
                showModels = false
            },
            onManage = {
                showModels = false
                onOpenMediaSettings()
            },
            onDismiss = { showModels = false },
        )
    }

    if (showParams && selection != null) {
        ParamsSheet(
            selection = selection,
            params = draft.params,
            onParamsChange = vm::updateParams,
            onDismiss = { showParams = false },
        )
    }

    if (showAssetPicker) {
        AssetPickerSheet(
            recentOutputs = recentOutputs,
            resolve = vm::resolve,
            onPickImages = {
                showAssetPicker = false
                imagesPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            onSelect = { output ->
                haptics.perform(HapticPattern.Pop)
                showAssetPicker = false
                vm.useImage(output)
            },
            onDismiss = { showAssetPicker = false },
        )
    }
}

@Composable
private fun EditingBar(onStop: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Edit,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = stringResource(R.string.media_creation_page_editing_hint),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = stringResource(R.string.media_creation_page_stop_editing),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .clip(CircleShape)
                .clickable(onClick = onStop)
                .padding(4.dp)
                .size(16.dp),
        )
    }
}

private val MediaGenerationModel.name: String
    get() = displayName.ifBlank { modelId }

@Composable
private fun ModelButton(model: MediaGenerationModel?, onClick: () -> Unit) {
    val selectModel = stringResource(R.string.media_creation_page_select_model)
    Tooltip(tooltip = { Text(model?.name ?: selectModel) }) {
        IconButton(onClick = onClick) {
            if (model != null) {
                AutoAIIcon(
                    name = model.modelId,
                    modifier = Modifier.size(32.dp),
                    color = Color.Transparent,
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Image,
                    contentDescription = selectModel,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun ComposerChip(
    icon: ImageVector,
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FilledTonalButton(
        onClick = onClick,
        shapes = ButtonDefaults.shapes(),
        modifier = modifier,
        contentPadding = ButtonDefaults.contentPaddingFor(ButtonDefaults.MinHeight, hasStartIcon = true),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Text(
            text = text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}

@Composable
private fun GenerateButton(enabled: Boolean, onClick: () -> Unit) {
    FilledIconButton(
        onClick = onClick,
        shapes = IconButtonDefaults.shapes(),
        modifier = Modifier.size(
            IconButtonDefaults.smallContainerSize(IconButtonDefaults.IconButtonWidthOption.Wide)
        ),
        enabled = enabled,
    ) {
        Icon(
            imageVector = Icons.Rounded.ArrowUpward,
            contentDescription = stringResource(R.string.media_creation_page_generate),
            modifier = Modifier.size(IconButtonDefaults.smallIconSize),
        )
    }
}

private val AssetTileSize = 60.dp
private val AssetTileShape = RoundedCornerShape(12.dp)

@Composable
private fun AssetRow(
    assets: List<MediaCreationAsset>,
    resolve: (String) -> File,
    onRemove: (MediaCreationAsset) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        assets.forEach { asset ->
            Box(modifier = Modifier.size(AssetTileSize)) {
                MediaThumbnail(
                    file = resolve(asset.path),
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(AssetTileShape),
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(3.dp)
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.55f))
                        .clickable { onRemove(asset) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.media_creation_page_remove),
                        tint = Color.White,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AssetPickerSheet(
    recentOutputs: List<MediaCreationRecentOutput>,
    resolve: (String) -> File,
    onPickImages: () -> Unit,
    onSelect: (MediaCreationOutput) -> Unit,
    onDismiss: () -> Unit,
) {
    ComposerSheet(onDismiss = onDismiss) {
        Text(
            text = stringResource(R.string.media_creation_page_add_reference_asset),
            style = MaterialTheme.typography.titleMedium,
        )

        OutlinedButton(
            onClick = onPickImages,
            modifier = Modifier.fillMaxWidth(),
            shape = AppShapes.ButtonPill,
        ) {
            Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.media_creation_page_gallery_image))
        }

        Text(
            text = stringResource(R.string.media_creation_page_recent_outputs),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (recentOutputs.isEmpty()) {
            Text(
                text = stringResource(R.string.media_creation_page_recent_outputs_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 16.dp),
            )
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 96.dp),
                modifier = Modifier.heightIn(max = 360.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(recentOutputs, key = { it.output.path }) { item ->
                    MediaThumbnail(
                        file = resolve(item.output.path),
                        modifier = Modifier
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onSelect(item.output) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ModelSheet(
    providers: List<MediaGenerationProviderSetting>,
    selectedModelId: Uuid?,
    onSelect: (MediaGenerationProviderSetting, MediaGenerationModel) -> Unit,
    onManage: () -> Unit,
    onDismiss: () -> Unit,
) {
    val groups = providers
        .map { provider -> provider to provider.models.filter { provider.capabilities(it.kind) != null } }
        .filter { it.second.isNotEmpty() }

    ComposerSheet(onDismiss = onDismiss) {
        Text(
            text = stringResource(R.string.media_creation_page_select_model),
            style = MaterialTheme.typography.titleMedium,
        )

        if (groups.isEmpty()) {
            Text(
                text = stringResource(R.string.media_creation_page_no_models),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 16.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier.heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                groups.forEach { (provider, models) ->
                    item(key = "provider-${provider.id}") {
                        Row(
                            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val name = provider.name.ifEmpty { provider.typeName }
                            AutoAIIcon(name = name, modifier = Modifier.size(20.dp))
                            Text(
                                text = name,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    items(models, key = { it.id.toString() }) { model ->
                        val selected = model.id == selectedModelId
                        Surface(
                            onClick = { onSelect(provider, model) },
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Image,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                )
                                Text(
                                    text = model.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (selected) {
                                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }

        TextButton(onClick = onManage, modifier = Modifier.align(Alignment.End)) {
            Text(stringResource(R.string.media_creation_page_manage_providers))
        }
    }
}

@Composable
private fun ParamsSheet(
    selection: MediaCreationModelSelection,
    params: MediaCreationParams,
    onParamsChange: (MediaCreationParams) -> Unit,
    onDismiss: () -> Unit,
) {
    var current by remember { mutableStateOf(params) }
    fun update(value: MediaCreationParams) {
        current = value
        onParamsChange(value)
    }

    val supported = selection.capabilities.parameters
    val required = selection.capabilities.requiredParameters
    val presets = remember(selection.provider) { selection.provider.presets() }
    val defaults = presets.defaults

    ComposerSheet(onDismiss = onDismiss) {
        val changed = current.summary()
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.media_creation_page_params_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = changed.joinToString(" · ")
                        .ifEmpty { stringResource(R.string.media_creation_page_param_default) },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(
                onClick = { update(MediaCreationParams()) },
                enabled = changed.isNotEmpty(),
            ) {
                Text(stringResource(R.string.media_creation_page_params_reset))
            }
        }

        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (MediaGenerationParameter.ASPECT_RATIO in supported) {
                TextParam(
                    label = stringResource(R.string.media_creation_page_param_aspect_ratio),
                    value = current.aspectRatio,
                    presets = presets.aspectRatios,
                    default = defaults.aspectRatio.takeIf { MediaGenerationParameter.ASPECT_RATIO in required },
                    placeholder = stringResource(R.string.media_creation_page_param_aspect_ratio_hint),
                    presetIcon = { AspectRatioIcon(it) },
                    onValueChange = { update(current.copy(aspectRatio = it)) },
                )
            }
            if (MediaGenerationParameter.RESOLUTION in supported) {
                TextParam(
                    label = stringResource(R.string.media_creation_page_param_resolution),
                    value = current.resolution,
                    presets = presets.resolutions,
                    default = defaults.resolution.takeIf { MediaGenerationParameter.RESOLUTION in required },
                    placeholder = stringResource(R.string.media_creation_page_param_resolution_hint_image),
                    onValueChange = { update(current.copy(resolution = it)) },
                )
            }
            if (MediaGenerationParameter.COUNT in supported) {
                NumberParam(
                    label = stringResource(R.string.media_creation_page_param_count),
                    value = current.count?.toLong(),
                    presets = presets.counts.map { it.toLong() },
                    default = defaults.count?.toLong().takeIf { MediaGenerationParameter.COUNT in required },
                    onValueChange = { update(current.copy(count = it?.toInt())) },
                )
            }
            if (MediaGenerationParameter.WATERMARK in supported) {
                ToggleParam(
                    label = stringResource(R.string.media_creation_page_param_watermark),
                    value = current.watermark,
                    onValueChange = { update(current.copy(watermark = it)) },
                )
            }
            if (MediaGenerationParameter.PROMPT_ENHANCEMENT in supported) {
                ToggleParam(
                    label = stringResource(R.string.media_creation_page_param_prompt_enhancement),
                    value = current.promptEnhancement,
                    onValueChange = { update(current.copy(promptEnhancement = it)) },
                )
            }
            if (MediaGenerationParameter.SEED in supported) {
                NumberParam(
                    label = stringResource(R.string.media_creation_page_param_seed),
                    value = current.seed,
                    presets = emptyList(),
                    allowZero = true,
                    maxDigits = 10,
                    onValueChange = { update(current.copy(seed = it)) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> PresetChips(
    value: T?,
    presets: List<T>,
    default: T?,
    onValueChange: (T?) -> Unit,
    label: (T) -> String = { it.toString() },
    icon: (@Composable (T) -> Unit)? = null,
) {
    FlowRow(
        modifier = Modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (default == null) {
            PresetButton(
                selected = value == null,
                onClick = { onValueChange(null) },
                text = stringResource(R.string.media_creation_page_param_default),
            )
        }
        presets.forEach { preset ->
            PresetButton(
                selected = (value ?: default) == preset,
                onClick = { onValueChange(preset) },
                text = label(preset),
                icon = icon?.let { { it(preset) } },
            )
        }
    }
}

@Composable
private fun PresetButton(
    selected: Boolean,
    onClick: () -> Unit,
    text: String,
    icon: (@Composable () -> Unit)? = null,
) {
    ToggleButton(
        checked = selected,
        onCheckedChange = { onClick() },
        modifier = Modifier.semantics { role = Role.RadioButton },
        colors = ToggleButtonDefaults.toggleButtonColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        ),
    ) {
        if (icon != null) {
            icon()
            Spacer(Modifier.width(6.dp))
        }
        Text(text)
    }
}

@Composable
private fun AspectRatioIcon(value: String) {
    val ratio = remember(value) { parseAspectRatio(value) }
    val color = LocalContentColor.current
    Canvas(modifier = Modifier.size(16.dp)) {
        val strokeWidth = 1.5.dp.toPx()
        val box = size.minDimension - strokeWidth
        val shape = (ratio ?: 1f).coerceIn(0.4f, 2.5f)
        val frame = if (shape >= 1f) Size(box, box / shape) else Size(box * shape, box)
        drawRoundRect(
            color = color,
            topLeft = Offset((size.width - frame.width) / 2, (size.height - frame.height) / 2),
            size = frame,
            cornerRadius = CornerRadius(2.dp.toPx()),
            style = Stroke(
                width = strokeWidth,
                pathEffect = if (ratio == null) {
                    PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 2.dp.toPx()))
                } else {
                    null
                },
            ),
        )
    }
}

private fun parseAspectRatio(value: String): Float? {
    val parts = value.split(':')
    if (parts.size != 2) return null
    val width = parts[0].trim().toFloatOrNull() ?: return null
    val height = parts[1].trim().toFloatOrNull() ?: return null
    return if (width > 0 && height > 0) width / height else null
}

@Composable
private fun TextParam(
    label: String,
    value: String?,
    presets: List<String>,
    default: String?,
    placeholder: String,
    onValueChange: (String?) -> Unit,
    presetIcon: (@Composable (String) -> Unit)? = null,
) {
    FormItem(label = { Text(label) }) {
        PresetChips(
            value = value,
            presets = presets,
            default = default,
            onValueChange = onValueChange,
            icon = presetIcon,
        )
        OutlinedTextField(
            value = value.orEmpty(),
            onValueChange = { text -> onValueChange(text.trim().ifEmpty { null }) },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(default ?: placeholder) },
            singleLine = true,
            shape = AppShapes.InputField,
            textStyle = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun NumberParam(
    label: String,
    value: Long?,
    presets: List<Long>,
    onValueChange: (Long?) -> Unit,
    default: Long? = null,
    allowZero: Boolean = false,
    maxDigits: Int = 3,
) {
    FormItem(label = { Text(label) }) {
        if (presets.isNotEmpty()) {
            PresetChips(
                value = value,
                presets = presets,
                default = default,
                onValueChange = onValueChange,
            )
        }
        OutlinedTextField(
            value = value?.toString().orEmpty(),
            onValueChange = { text ->
                val number = text.trim()
                    .filter(Char::isDigit)
                    .take(maxDigits)
                    .toLongOrNull()
                    ?.takeIf { allowZero || it > 0 }
                onValueChange(number)
            },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(default?.toString() ?: stringResource(R.string.media_creation_page_param_default)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            shape = AppShapes.InputField,
            textStyle = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun ToggleParam(
    label: String,
    value: Boolean?,
    onValueChange: (Boolean?) -> Unit,
) {
    val options = listOf<Pair<Boolean?, String>>(
        null to stringResource(R.string.media_creation_page_param_default),
        true to stringResource(R.string.media_creation_page_param_on),
        false to stringResource(R.string.media_creation_page_param_off),
    )
    FormItem(label = { Text(label) }) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
        ) {
            options.forEachIndexed { index, (option, text) ->
                ToggleButton(
                    checked = value == option,
                    onCheckedChange = { onValueChange(option) },
                    modifier = Modifier
                        .weight(1f)
                        .semantics { role = Role.RadioButton },
                    shapes = when (index) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    },
                    colors = ToggleButtonDefaults.toggleButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    ),
                ) {
                    Text(text = text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun ComposerSheet(
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp)
                .imePadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}
