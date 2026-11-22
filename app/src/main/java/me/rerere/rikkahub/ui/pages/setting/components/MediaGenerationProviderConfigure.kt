package me.rerere.rikkahub.ui.pages.setting.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.rerere.mediagen.model.MediaGenerationModel
import me.rerere.mediagen.model.MediaKind
import me.rerere.mediagen.provider.MediaGenerationProviderSetting
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.ui.FormItem
import me.rerere.rikkahub.ui.hooks.HapticPattern
import me.rerere.rikkahub.ui.hooks.rememberPremiumHaptics
import me.rerere.rikkahub.ui.theme.AppShapes

val MediaGenerationProviderSetting.typeName: String
    @Composable get() = when (this) {
        is MediaGenerationProviderSetting.OpenAI -> "OpenAI"
        is MediaGenerationProviderSetting.Aliyun -> stringResource(R.string.media_provider_type_aliyun)
        is MediaGenerationProviderSetting.Volcengine -> stringResource(R.string.media_provider_type_volcengine)
        is MediaGenerationProviderSetting.OpenRouter -> "OpenRouter"
    }

@Composable
fun MediaGenerationProviderBasicConfigure(
    setting: MediaGenerationProviderSetting,
    modifier: Modifier = Modifier,
    onValueChange: (MediaGenerationProviderSetting) -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 128.dp),
    ) {
        Card(
            shape = AppShapes.CardMedium,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.setting_media_page_provider_type),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = setting.typeName,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }

                FormItem(label = { Text(stringResource(R.string.setting_media_page_provider_name)) }) {
                    OutlinedTextField(
                        value = setting.name,
                        onValueChange = { onValueChange(setting.copyProvider(name = it)) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        shape = AppShapes.InputField,
                    )
                }

                FormItem(label = { Text("API Key") }) {
                    OutlinedTextField(
                        value = setting.apiKey,
                        onValueChange = { onValueChange(setting.copyProvider(apiKey = it.trim())) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        shape = AppShapes.InputField,
                    )
                }

                FormItem(label = { Text("Base URL") }) {
                    OutlinedTextField(
                        value = setting.baseUrl,
                        onValueChange = { onValueChange(setting.copyProvider(baseUrl = it.trim())) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        shape = AppShapes.InputField,
                    )
                }

                if (setting is MediaGenerationProviderSetting.Aliyun) {
                    FormItem(
                        label = { Text(stringResource(R.string.setting_media_page_workspace_id)) },
                        description = {
                            Text(
                                stringResource(
                                    R.string.setting_media_page_workspace_id_desc,
                                    MediaGenerationProviderSetting.Aliyun.WORKSPACE_PLACEHOLDER,
                                )
                            )
                        },
                    ) {
                        OutlinedTextField(
                            value = setting.workspaceId,
                            onValueChange = { onValueChange(setting.copy(workspaceId = it.trim())) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            shape = AppShapes.InputField,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun MediaGenerationProviderModelsConfigure(
    setting: MediaGenerationProviderSetting,
    modifier: Modifier = Modifier,
    onValueChange: (MediaGenerationProviderSetting) -> Unit,
) {
    val models = setting.models
    val haptics = rememberPremiumHaptics()

    fun updateModels(updated: List<MediaGenerationModel>) {
        onValueChange(setting.copyProvider(models = updated))
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 128.dp),
    ) {
        Card(
            shape = AppShapes.CardMedium,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.setting_media_page_models_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                models.forEach { model ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = model.modelId,
                            onValueChange = { value ->
                                updateModels(
                                    models.map { if (it.id == model.id) model.copy(modelId = value.trim()) else it }
                                )
                            },
                            modifier = Modifier.weight(1f),
                            placeholder = { Text(stringResource(R.string.setting_media_page_model_id)) },
                            singleLine = true,
                            shape = AppShapes.InputField,
                        )
                        IconButton(
                            onClick = {
                                haptics.perform(HapticPattern.Pop)
                                updateModels(models.filter { it.id != model.id })
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = stringResource(R.string.delete),
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }

                FilledTonalButton(
                    onClick = {
                        haptics.perform(HapticPattern.Pop)
                        updateModels(models + MediaGenerationModel(modelId = "", kind = MediaKind.IMAGE))
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = AppShapes.ButtonPill,
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null)
                    Text(
                        text = stringResource(R.string.setting_media_page_add_model),
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        }
    }
}
