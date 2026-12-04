package me.rerere.rikkahub.ui.pages.setting

import me.rerere.rikkahub.ui.theme.LocalDarkMode

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.TipsAndUpdates
import androidx.compose.material.icons.rounded.Title
import androidx.compose.material.icons.rounded.Translate
import me.rerere.ai.provider.ModelType
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_LIVE_VOICE_PROMPT
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_MODEL_NAME_GENERATION_PROMPT
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_OCR_PROMPT
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_SUGGESTION_PROMPT
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_TITLE_PROMPT
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_TRANSLATION_PROMPT
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.ui.components.ai.ModelSelector
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.nav.OneUITopAppBar
import me.rerere.rikkahub.ui.components.ui.FormItem
import me.rerere.rikkahub.ui.hooks.HapticPattern
import me.rerere.rikkahub.ui.hooks.rememberPremiumHaptics
import me.rerere.rikkahub.ui.theme.AppShapes
import me.rerere.rikkahub.utils.plus
import org.koin.androidx.compose.koinViewModel

private val GEMINI_LIVE_PRESET_VOICES = listOf(
    "Puck",
    "Charon",
    "Kore",
    "Fenrir",
    "Aoede",
    "Zephyr",
    "Leda",
    "Orus",
)

@Composable
fun SettingModelPage(vm: SettingVM = koinViewModel()) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val lazyListState = rememberLazyListState()
    
    Scaffold(
        topBar = {
            OneUITopAppBar(
                title = stringResource(R.string.setting_model_page_title),
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    BackButton()
                }
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)
    ) { contentPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = lazyListState,
            contentPadding = contentPadding + PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                DefaultChatModelSetting(settings = settings, vm = vm)
            }

            item {
                DefaultLiveModelSetting(settings = settings, vm = vm)
            }

            item {
                DefaultSearchAgentModelSetting(settings = settings, vm = vm)
            }

            item {
                DefaultTitleModelSetting(settings = settings, vm = vm)
            }

            item {
                DefaultModelNameGenerationModelSetting(settings = settings, vm = vm)
            }

            item {
                DefaultSuggestionModelSetting(settings = settings, vm = vm)
            }

            item {
                DefaultTranslationModelSetting(settings = settings, vm = vm)
            }

            item {
                DefaultOcrModelSetting(settings = settings, vm = vm)
            }

            item {
                DefaultEmbeddingModelSetting(settings = settings, vm = vm)
            }
        }
    }
}

@Composable
private fun DefaultSearchAgentModelSetting(
    settings: Settings,
    vm: SettingVM
) {
    ModelFeatureCard(
        icon = {
            Icon(Icons.Rounded.Search, null)
        },
        title = {
            Text(stringResource(R.string.setting_model_page_search_agent_model), maxLines = 1)
        },
        description = {
            Text(stringResource(R.string.setting_model_page_search_agent_model_desc))
        },
        actions = {
            Box(modifier = Modifier.weight(1f)) {
                ModelSelector(
                    modelId = settings.searchAgentModelId,
                    type = ModelType.CHAT,
                    onSelect = {
                        vm.updateSettings(
                            settings.copy(
                                searchAgentModelId = it.id
                            )
                        )
                    },
                    onClear = {
                        vm.updateSettings(
                            settings.copy(
                                searchAgentModelId = null
                            )
                        )
                    },
                    allowClear = true,
                    providers = settings.providers,
                    modifier = Modifier.wrapContentWidth()
                )
            }
        }
    )
}

@Composable
private fun DefaultModelNameGenerationModelSetting(
    settings: Settings,
    vm: SettingVM
) {
    var showModal by remember { mutableStateOf(false) }
    ModelFeatureCard(
        title = {
            Text(stringResource(R.string.setting_model_page_model_name_generation_model), maxLines = 1)
        },
        description = {
            Text(stringResource(R.string.setting_model_page_model_name_generation_model_desc))
        },
        icon = {
            Icon(Icons.Rounded.AutoAwesome, null)
        },
        actions = {
            Box(modifier = Modifier.weight(1f)) {
                ModelSelector(
                    modelId = settings.modelNameGenerationModelId,
                    type = ModelType.CHAT,
                    onSelect = {
                        vm.updateSettings(
                            settings.copy(
                                modelNameGenerationModelId = it.id
                            )
                        )
                    },
                    providers = settings.providers,
                    modifier = Modifier.wrapContentWidth()
                )
            }
            IconButton(
                onClick = {
                    showModal = true
                }
            ) {
                Icon(Icons.Rounded.Settings, null)
            }
        }
    )

    if (showModal) {
        ModalBottomSheet(
            onDismissRequest = {
                showModal = false
            },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FormItem(
                    label = {
                        Text(stringResource(R.string.setting_model_page_prompt))
                    },
                    description = {
                        Text(stringResource(R.string.setting_model_page_model_name_generation_prompt_vars))
                    }
                ) {
                    OutlinedTextField(
                        value = settings.modelNameGenerationPrompt,
                        onValueChange = {
                            vm.updateSettings(
                                settings.copy(
                                    modelNameGenerationPrompt = it
                                )
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 16,
                    )
                    TextButton(
                        onClick = {
                            vm.updateSettings(
                                settings.copy(
                                    modelNameGenerationPrompt = DEFAULT_MODEL_NAME_GENERATION_PROMPT
                                )
                            )
                        }
                    ) {
                        Text(stringResource(R.string.setting_model_page_reset_to_default))
                    }
                }
            }
        }
    }
}

@Composable
private fun DefaultTranslationModelSetting(
    settings: Settings,
    vm: SettingVM
) {
    var showModal by remember { mutableStateOf(false) }
    ModelFeatureCard(
        title = {
            Text(
                stringResource(R.string.setting_model_page_translate_model),
                maxLines = 1
            )
        },
        description = {
            Text(stringResource(R.string.setting_model_page_translate_model_desc))
        },
        icon = {
            Icon(Icons.Rounded.Translate, null)
        },
        actions = {
            Box(modifier = Modifier.weight(1f)) {
                ModelSelector(
                    modelId = settings.translateModeId,
                    type = ModelType.CHAT,
                    onSelect = {
                        vm.updateSettings(
                            settings.copy(
                                translateModeId = it.id
                            )
                        )
                    },
                    providers = settings.providers,
                    modifier = Modifier.wrapContentWidth()
                )
            }
            IconButton(
                onClick = {
                    showModal = true
                }
            ) {
                Icon(Icons.Rounded.Settings, null)
            }
        }
    )

    if (showModal) {
        ModalBottomSheet(
            onDismissRequest = {
                showModal = false
            },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FormItem(
                    label = {
                        Text(stringResource(R.string.setting_model_page_prompt))
                    },
                    description = {
                        Text(stringResource(R.string.setting_model_page_translate_prompt_vars))
                    }
                ) {
                    OutlinedTextField(
                        value = settings.translatePrompt,
                        onValueChange = {
                            vm.updateSettings(
                                settings.copy(
                                    translatePrompt = it
                                )
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 10,
                    )
                    TextButton(
                        onClick = {
                            vm.updateSettings(
                                settings.copy(
                                    translatePrompt = DEFAULT_TRANSLATION_PROMPT
                                )
                            )
                        }
                    ) {
                        Text(stringResource(R.string.setting_model_page_reset_to_default))
                    }
                }
            }
        }
    }
}

@Composable
private fun DefaultSuggestionModelSetting(
    settings: Settings,
    vm: SettingVM
) {
    var showModal by remember { mutableStateOf(false) }
    ModelFeatureCard(
        title = {
            Text(
                text = stringResource(R.string.setting_model_page_suggestion_model),
                maxLines = 1
            )
        },
        description = {
            Text(stringResource(R.string.setting_model_page_suggestion_model_desc))
        },
        icon = {
            Icon(Icons.Rounded.TipsAndUpdates, null)
        },
        actions = {
            Box(modifier = Modifier.weight(1f)) {
                ModelSelector(
                    modelId = settings.suggestionModelId,
                    type = ModelType.CHAT,
                    onSelect = {
                        vm.updateSettings(
                            settings.copy(
                                suggestionModelId = it.id
                            )
                        )
                    },
                    providers = settings.providers,
                    allowClear = true,
                    modifier = Modifier.wrapContentWidth()
                )
            }
            IconButton(
                onClick = {
                    showModal = true
                }
            ) {
                Icon(Icons.Rounded.Settings, null)
            }
        }
    )

    if (showModal) {
        ModalBottomSheet(
            onDismissRequest = {
                showModal = false
            },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FormItem(
                    label = {
                        Text(stringResource(R.string.setting_model_page_prompt))
                    },
                    description = {
                        Text(stringResource(R.string.setting_model_page_suggestion_prompt_vars))
                    }
                ) {
                    OutlinedTextField(
                        value = settings.suggestionPrompt,
                        onValueChange = {
                            vm.updateSettings(
                                settings.copy(
                                    suggestionPrompt = it
                                )
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 8
                    )
                    TextButton(
                        onClick = {
                            vm.updateSettings(
                                settings.copy(
                                    suggestionPrompt = DEFAULT_SUGGESTION_PROMPT
                                )
                            )
                        }
                    ) {
                        Text(stringResource(R.string.setting_model_page_reset_to_default))
                    }
                }
            }
        }
    }
}

@Composable
private fun DefaultTitleModelSetting(
    settings: Settings,
    vm: SettingVM
) {
    var showModal by remember { mutableStateOf(false) }
    ModelFeatureCard(
        title = {
            Text(stringResource(R.string.setting_model_page_title_model), maxLines = 1)
        },
        description = {
            Text(stringResource(R.string.setting_model_page_title_model_desc))
        },
        icon = {
            Icon(Icons.Rounded.Title, null)
        },
        actions = {
            Box(modifier = Modifier.weight(1f)) {
                ModelSelector(
                    modelId = settings.titleModelId,
                    type = ModelType.CHAT,
                    onSelect = {
                        vm.updateSettings(
                            settings.copy(
                                titleModelId = it.id
                            )
                        )
                    },
                    providers = settings.providers,
                    modifier = Modifier.wrapContentWidth()
                )
            }
            IconButton(
                onClick = {
                    showModal = true
                }
            ) {
                Icon(Icons.Rounded.Settings, null)
            }
        }
    )

    if (showModal) {
        ModalBottomSheet(
            onDismissRequest = {
                showModal = false
            },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FormItem(
                    label = {
                        Text(stringResource(R.string.setting_model_page_prompt))
                    },
                    description = {
                        Text(stringResource(R.string.setting_model_page_suggestion_prompt_vars))
                    }
                ) {
                    OutlinedTextField(
                        value = settings.titlePrompt,
                        onValueChange = {
                            vm.updateSettings(
                                settings.copy(
                                    titlePrompt = it
                                )
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 8
                    )
                    TextButton(
                        onClick = {
                            vm.updateSettings(
                                settings.copy(
                                    titlePrompt = DEFAULT_TITLE_PROMPT
                                )
                            )
                        }
                    ) {
                        Text(stringResource(R.string.setting_model_page_reset_to_default))
                    }
                }
            }
        }
    }
}

@Composable
private fun DefaultChatModelSetting(
    settings: Settings,
    vm: SettingVM
) {
    ModelFeatureCard(
        icon = {
            Icon(Icons.AutoMirrored.Rounded.Chat, null)
        },
        title = {
            Text(stringResource(R.string.setting_model_page_chat_model), maxLines = 1)
        },
        description = {
            Text(stringResource(R.string.setting_model_page_chat_model_desc))
        },
        actions = {
            Box(modifier = Modifier.weight(1f)) {
                ModelSelector(
                    modelId = settings.chatModelId,
                    type = ModelType.CHAT,
                    onSelect = {
                        vm.updateSettings(
                            settings.copy(
                                chatModelId = it.id
                            )
                        )
                    },
                    providers = settings.providers,
                    modifier = Modifier.wrapContentWidth()
                )
            }
        }
    )
}

@Composable
private fun DefaultOcrModelSetting(
    settings: Settings,
    vm: SettingVM
) {
    var showModal by remember { mutableStateOf(false) }
    ModelFeatureCard(
        title = {
            Text(
                stringResource(R.string.setting_model_page_ocr_model),
                maxLines = 1
            )
        },
        description = {
            Text(stringResource(R.string.setting_model_page_ocr_model_desc))
        },
        icon = {
            Icon(Icons.Rounded.DocumentScanner, null)
        },
        actions = {
            Box(modifier = Modifier.weight(1f)) {
                ModelSelector(
                    modelId = settings.ocrModelId,
                    type = ModelType.CHAT,
                    onSelect = {
                        vm.updateSettings(
                            settings.copy(
                                ocrModelId = it.id
                            )
                        )
                    },
                    providers = settings.providers,
                    modifier = Modifier.wrapContentWidth()
                )
            }
            IconButton(
                onClick = {
                    showModal = true
                }
            ) {
                Icon(Icons.Rounded.Settings, null)
            }
        }
    )

    if (showModal) {
        ModalBottomSheet(
            onDismissRequest = {
                showModal = false
            },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FormItem(
                    label = {
                        Text(stringResource(R.string.setting_model_page_prompt))
                    },
                    description = {
                        Text(stringResource(R.string.setting_model_page_ocr_prompt_vars))
                    }
                ) {
                    OutlinedTextField(
                        value = settings.ocrPrompt,
                        onValueChange = {
                            vm.updateSettings(
                                settings.copy(
                                    ocrPrompt = it
                                )
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 10,
                    )
                    TextButton(
                        onClick = {
                            vm.updateSettings(
                                settings.copy(
                                    ocrPrompt = DEFAULT_OCR_PROMPT
                                )
                            )
                        }
                    ) {
                        Text(stringResource(R.string.setting_model_page_reset_to_default))
                    }
                }
            }
        }
    }
}

@Composable
private fun DefaultEmbeddingModelSetting(
    settings: Settings,
    vm: SettingVM
) {
    ModelFeatureCard(
        title = {
            Text(
                stringResource(R.string.setting_model_page_embedding_model),
                maxLines = 1
            )
        },
        description = {
            Text(stringResource(R.string.setting_model_page_embedding_model_desc))
        },
        icon = {
            Icon(Icons.Rounded.Psychology, null)
        },
        actions = {
            Box(modifier = Modifier.weight(1f)) {
                ModelSelector(
                    modelId = settings.embeddingModelId,
                    type = ModelType.EMBEDDING,
                    onSelect = {
                        vm.updateSettings(
                            settings.copy(
                                embeddingModelId = it.id
                            )
                        )
                    },
                    providers = settings.providers,
                    allowClear = true,
                    modifier = Modifier.wrapContentWidth()
                )
            }
        }
    )
}

@Composable
private fun DefaultLiveModelSetting(
    settings: Settings,
    vm: SettingVM
) {
    val haptics = rememberPremiumHaptics(enabled = settings.displaySetting.enableUIHaptics)
    var showModal by remember { mutableStateOf(false) }
    var voiceInput by remember { mutableStateOf(settings.liveVoiceName.orEmpty()) }
    var pendingVoiceTarget by remember { mutableStateOf<String?>(null) }
    var hasPendingVoiceUpdate by remember { mutableStateOf(false) }
    var promptInput by remember { mutableStateOf(settings.liveVoicePrompt) }
    var pendingPromptTarget by remember { mutableStateOf<String?>(null) }
    var hasPendingPromptUpdate by remember { mutableStateOf(false) }

    LaunchedEffect(settings.liveVoiceName) {
        val saved = settings.liveVoiceName?.trim()?.takeIf { it.isNotBlank() }
        if (hasPendingVoiceUpdate) {
            if (saved == pendingVoiceTarget) {
                hasPendingVoiceUpdate = false
            }
            return@LaunchedEffect
        }
        if (voiceInput.trim().takeIf { it.isNotBlank() } != saved) {
            voiceInput = saved.orEmpty()
        }
    }

    LaunchedEffect(settings.liveVoicePrompt) {
        val saved = settings.liveVoicePrompt
        if (hasPendingPromptUpdate) {
            if (saved == pendingPromptTarget) {
                hasPendingPromptUpdate = false
            }
            return@LaunchedEffect
        }
        if (promptInput != saved) {
            promptInput = saved
        }
    }

    fun updateLiveVoice(rawInput: String, normalized: String?) {
        voiceInput = rawInput
        val currentSaved = settings.liveVoiceName?.trim()?.takeIf { it.isNotBlank() }
        if (normalized == currentSaved && !hasPendingVoiceUpdate) {
            return
        }
        if (hasPendingVoiceUpdate && normalized == pendingVoiceTarget) {
            return
        }
        pendingVoiceTarget = normalized
        hasPendingVoiceUpdate = true
        vm.updateSettings { current ->
            current.copy(liveVoiceName = normalized)
        }
    }

    fun updateLiveVoicePrompt(newValue: String) {
        promptInput = newValue
        if (newValue == settings.liveVoicePrompt && !hasPendingPromptUpdate) {
            return
        }
        if (hasPendingPromptUpdate && newValue == pendingPromptTarget) {
            return
        }
        pendingPromptTarget = newValue
        hasPendingPromptUpdate = true
        vm.updateSettings { current ->
            current.copy(liveVoicePrompt = newValue)
        }
    }

    val effectiveVoice = voiceInput.trim().takeIf { it.isNotBlank() }
    val settingsInteractionSource = remember { MutableInteractionSource() }
    val isSettingsPressed by settingsInteractionSource.collectIsPressedAsState()
    val settingsScale by animateFloatAsState(
        targetValue = if (isSettingsPressed) 0.85f else 1f,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 400f),
        label = "liveSettingsButtonScale"
    )

    ModelFeatureCard(
        icon = {
            Icon(Icons.Rounded.GraphicEq, null)
        },
        title = {
            Text(stringResource(R.string.setting_model_page_live_model), maxLines = 1)
        },
        description = {
            Text(
                text = if (effectiveVoice != null) {
                    stringResource(R.string.setting_model_page_live_model_desc_with_voice, effectiveVoice)
                } else {
                    stringResource(R.string.setting_model_page_live_model_desc)
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        },
        actions = {
            Box(modifier = Modifier.weight(1f)) {
                ModelSelector(
                    modelId = settings.liveModelId,
                    type = ModelType.LIVE,
                    onSelect = { model ->
                        haptics.perform(HapticPattern.Pop)
                        vm.updateSettings { current ->
                            current.copy(liveModelId = model.id)
                        }
                    },
                    onClear = {
                        haptics.perform(HapticPattern.Pop)
                        vm.updateSettings { current ->
                            current.copy(liveModelId = null)
                        }
                    },
                    allowClear = true,
                    providers = settings.providers,
                    modifier = Modifier.wrapContentWidth()
                )
            }
            IconButton(
                onClick = {
                    haptics.perform(HapticPattern.Pop)
                    showModal = true
                },
                interactionSource = settingsInteractionSource,
                modifier = Modifier.graphicsLayer {
                    scaleX = settingsScale
                    scaleY = settingsScale
                }
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = stringResource(R.string.setting_model_page_live_voice)
                )
            }
        }
    )

    if (showModal) {
        ModalBottomSheet(
            onDismissRequest = {
                voiceInput = effectiveVoice.orEmpty()
                showModal = false
            },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            val focusManager = LocalFocusManager.current
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                FormItem(
                    label = {
                        Text(stringResource(R.string.setting_model_page_live_voice))
                    },
                    description = {
                        Text(stringResource(R.string.setting_model_page_live_voice_desc))
                    }
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            LiveVoiceChip(
                                label = stringResource(R.string.setting_model_page_live_voice_default),
                                selected = effectiveVoice == null,
                                onClick = {
                                    haptics.perform(HapticPattern.Pop)
                                    focusManager.clearFocus()
                                    updateLiveVoice(rawInput = "", normalized = null)
                                }
                            )
                            GEMINI_LIVE_PRESET_VOICES.forEach { preset ->
                                LiveVoiceChip(
                                    label = preset,
                                    selected = effectiveVoice != null && effectiveVoice.equals(preset, ignoreCase = true),
                                    onClick = {
                                        haptics.perform(HapticPattern.Pop)
                                        focusManager.clearFocus()
                                        updateLiveVoice(rawInput = preset, normalized = preset)
                                    }
                                )
                            }
                        }

                        OutlinedTextField(
                            value = voiceInput,
                            onValueChange = { raw ->
                                val normalized = raw.trim().takeIf { it.isNotBlank() }
                                updateLiveVoice(rawInput = raw, normalized = normalized)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            shape = AppShapes.InputField,
                            label = {
                                Text(stringResource(R.string.setting_model_page_live_voice_custom_label))
                            },
                            placeholder = {
                                Text(stringResource(R.string.setting_model_page_live_voice_custom_placeholder))
                            },
                            trailingIcon = if (voiceInput.isNotEmpty()) {
                                {
                                    val clearInteractionSource = remember { MutableInteractionSource() }
                                    val isClearPressed by clearInteractionSource.collectIsPressedAsState()
                                    val clearScale by animateFloatAsState(
                                        targetValue = if (isClearPressed) 0.85f else 1f,
                                        animationSpec = spring(dampingRatio = 0.5f, stiffness = 400f),
                                        label = "liveVoiceClearScale"
                                    )
                                    IconButton(
                                        onClick = {
                                            haptics.perform(HapticPattern.Pop)
                                            focusManager.clearFocus()
                                            updateLiveVoice(rawInput = "", normalized = null)
                                        },
                                        interactionSource = clearInteractionSource,
                                        modifier = Modifier.graphicsLayer {
                                            scaleX = clearScale
                                            scaleY = clearScale
                                        }
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = stringResource(R.string.a11y_clear)
                                        )
                                    }
                                }
                            } else {
                                null
                            },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(
                                onDone = { focusManager.clearFocus() }
                            )
                        )

                        if (effectiveVoice != null) {
                            val resetInteractionSource = remember { MutableInteractionSource() }
                            val isResetPressed by resetInteractionSource.collectIsPressedAsState()
                            val resetScale by animateFloatAsState(
                                targetValue = if (isResetPressed) 0.85f else 1f,
                                animationSpec = spring(dampingRatio = 0.5f, stiffness = 400f),
                                label = "liveVoiceResetScale"
                            )
                            TextButton(
                                onClick = {
                                    haptics.perform(HapticPattern.Pop)
                                    focusManager.clearFocus()
                                    updateLiveVoice(rawInput = "", normalized = null)
                                },
                                shape = AppShapes.ButtonPill,
                                interactionSource = resetInteractionSource,
                                modifier = Modifier.graphicsLayer {
                                    scaleX = resetScale
                                    scaleY = resetScale
                                }
                            ) {
                                Text(stringResource(R.string.setting_model_page_reset_to_default))
                            }
                        }
                    }
                }

                HorizontalDivider()

                FormItem(
                    label = {
                        Text(stringResource(R.string.setting_model_page_live_voice_prompt))
                    },
                    description = {
                        Text(stringResource(R.string.setting_model_page_live_voice_prompt_desc))
                    }
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                    ) {
                        OutlinedTextField(
                            value = promptInput,
                            onValueChange = { updateLiveVoicePrompt(it) },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 4,
                            maxLines = 10,
                            shape = AppShapes.InputField,
                            placeholder = {
                                Text(stringResource(R.string.setting_model_page_live_voice_prompt_placeholder))
                            },
                        )

                        if (promptInput != DEFAULT_LIVE_VOICE_PROMPT) {
                            val resetPromptInteractionSource = remember { MutableInteractionSource() }
                            val isResetPromptPressed by resetPromptInteractionSource.collectIsPressedAsState()
                            val resetPromptScale by animateFloatAsState(
                                targetValue = if (isResetPromptPressed) 0.85f else 1f,
                                animationSpec = spring(dampingRatio = 0.5f, stiffness = 400f),
                                label = "liveVoicePromptResetScale"
                            )
                            TextButton(
                                onClick = {
                                    haptics.perform(HapticPattern.Pop)
                                    focusManager.clearFocus()
                                    updateLiveVoicePrompt(DEFAULT_LIVE_VOICE_PROMPT)
                                },
                                shape = AppShapes.ButtonPill,
                                interactionSource = resetPromptInteractionSource,
                                modifier = Modifier.graphicsLayer {
                                    scaleX = resetPromptScale
                                    scaleY = resetPromptScale
                                }
                            ) {
                                Text(stringResource(R.string.setting_model_page_reset_to_default))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveVoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.92f else 1f,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 400f),
        label = "liveVoiceChipScale"
    )

    FilterChip(
        selected = selected,
        onClick = onClick,
        label = {
            Text(
                text = label,
                maxLines = 1
            )
        },
        shape = AppShapes.ButtonPill,
        interactionSource = interactionSource,
        modifier = Modifier.graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
    )
}

@Composable
private fun ModelFeatureCard(
    modifier: Modifier = Modifier,
    description: @Composable () -> Unit = {},
    icon: @Composable () -> Unit,
    title: @Composable () -> Unit,
    actions: @Composable RowScope.() -> Unit,
) {
    Card(
        modifier = modifier,
        shape = AppShapes.CardLarge,
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = if (LocalDarkMode.current) androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerLow else androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh
        )
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.padding(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        icon()
                        ProvideTextStyle(MaterialTheme.typography.titleLarge) {
                            title()
                        }
                    }
                    ProvideTextStyle(
                        MaterialTheme.typography.bodySmall.copy(
                            color = LocalContentColor.current.copy(
                                alpha = 0.7f
                            )
                        )
                    ) {
                        description()
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                actions()
            }
        }
    }
}
