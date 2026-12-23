package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import me.rerere.rikkahub.ui.components.ui.HapticSwitch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.AppLanguage
import me.rerere.rikkahub.data.datastore.DisplaySetting
import me.rerere.rikkahub.data.datastore.MessageInputStyle
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.nav.OneUITopAppBar
import me.rerere.rikkahub.ui.components.richtext.MarkdownBlock
import me.rerere.rikkahub.ui.components.ui.Select
import me.rerere.rikkahub.ui.hooks.rememberColorMode
import me.rerere.rikkahub.ui.theme.ColorMode
import me.rerere.rikkahub.ui.pages.setting.components.PresetThemeButtonGroup
import me.rerere.rikkahub.ui.pages.setting.components.SettingsGroup
import me.rerere.rikkahub.ui.pages.setting.components.SettingGroupItem
import me.rerere.rikkahub.utils.applyAppLanguage
import org.koin.androidx.compose.koinViewModel

@Composable
fun SettingDisplayPage(vm: SettingVM = koinViewModel()) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    var displaySetting by remember(settings) { mutableStateOf(settings.displaySetting) }
    val navController = me.rerere.rikkahub.ui.context.LocalNavController.current

    fun updateDisplaySetting(setting: DisplaySetting) {
        displaySetting = setting
        vm.updateSettings(
            settings.copy(
                displaySetting = setting
            )
        )
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val lazyListState = rememberLazyListState()

    Scaffold(
        topBar = {
            OneUITopAppBar(
                title = stringResource(R.string.setting_display_page_title),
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
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(0.dp)
        ) {
            // Theme Settings
            item {
                SettingsGroup(
                    title = stringResource(R.string.setting_page_theme_setting)
                ) {
                    var colorMode by rememberColorMode()
                    SettingGroupItem(
                        title = stringResource(R.string.setting_page_color_mode),
                        subtitle = stringResource(R.string.setting_page_color_mode_desc),
                        trailing = {
                            Select(
                                options = ColorMode.entries,
                                selectedOption = colorMode,
                                onOptionSelected = {
                                    colorMode = it
                                },
                                optionToString = {
                                    when (it) {
                                        ColorMode.SYSTEM -> stringResource(R.string.setting_page_color_mode_system)
                                        ColorMode.LIGHT -> stringResource(R.string.setting_page_color_mode_light)
                                        ColorMode.DARK -> stringResource(R.string.setting_page_color_mode_dark)
                                    }
                                },
                                modifier = Modifier.width(130.dp)
                            )
                        }
                    )
                    SettingGroupItem(
                        title = stringResource(R.string.setting_page_dynamic_color),
                        subtitle = stringResource(R.string.setting_page_dynamic_color_desc),
                        trailing = {
                            HapticSwitch(
                                checked = settings.dynamicColor,
                                onCheckedChange = {
                                    vm.updateSettings(settings.copy(dynamicColor = it))
                                },
                            )
                        }
                    )
                    SettingGroupItem(
                        title = stringResource(R.string.setting_display_page_fonts_title),
                        subtitle = stringResource(R.string.setting_display_page_fonts_desc),
                        onClick = { navController.navigate(me.rerere.rikkahub.Screen.SettingFonts) }
                    )
                    SettingGroupItem(
                        title = stringResource(R.string.setting_display_page_language_title),
                        subtitle = stringResource(R.string.setting_display_page_language_desc),
                        trailing = {
                            val options = remember { AppLanguage.entries.toList() }
                            val selected = remember(displaySetting) { displaySetting.appLanguage }
                            Select(
                                options = options,
                                selectedOption = selected,
                                onOptionSelected = { option ->
                                    updateDisplaySetting(displaySetting.copy(appLanguage = option))
                                    applyAppLanguage(option)
                                },
                                optionToString = { option ->
                                    when (option) {
                                        AppLanguage.SYSTEM -> stringResource(R.string.setting_language_system)
                                        AppLanguage.ENGLISH -> stringResource(R.string.setting_language_english)
                                        AppLanguage.SIMPLIFIED_CHINESE -> stringResource(R.string.setting_language_simplified_chinese)
                                        AppLanguage.TRADITIONAL_CHINESE -> stringResource(R.string.setting_language_traditional_chinese)
                                    }
                                },
                                modifier = Modifier.widthIn(min = 64.dp, max = 140.dp)
                            )
                        }
                    )
                }
            }

            if (!settings.dynamicColor) {
                item {
                    PresetThemeButtonGroup(
                        themeId = settings.themeId,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        onChangeTheme = {
                            vm.updateSettings(settings.copy(themeId = it))
                        }
                    )
                }
            }

            // Chat Display Settings
            item {
                SettingsGroup(
                    title = stringResource(R.string.setting_page_chat_settings)
                ) {
                    SettingGroupItem(
                        title = stringResource(R.string.setting_page_message_toolbar),
                        subtitle = stringResource(R.string.setting_page_message_toolbar_desc),
                        onClick = { navController.navigate(me.rerere.rikkahub.Screen.SettingMessageToolbar) }
                    )
                    SettingGroupItem(
                        title = stringResource(R.string.setting_display_page_show_user_avatar_title),
                        subtitle = stringResource(R.string.setting_display_page_show_user_avatar_desc),
                        trailing = {
                            HapticSwitch(
                                checked = displaySetting.showUserAvatar,
                                onCheckedChange = {
                                    updateDisplaySetting(displaySetting.copy(showUserAvatar = it))
                                }
                            )
                        }
                    )
                    SettingGroupItem(
                        title = stringResource(R.string.setting_display_page_show_assistant_avatar_title),
                        subtitle = stringResource(R.string.setting_display_page_show_assistant_avatar_desc),
                        trailing = {
                            HapticSwitch(
                                checked = displaySetting.showModelIcon,
                                onCheckedChange = {
                                    updateDisplaySetting(displaySetting.copy(showModelIcon = it))
                                }
                            )
                        }
                    )
                    SettingGroupItem(
                        title = stringResource(R.string.setting_display_page_show_model_name_title),
                        subtitle = stringResource(R.string.setting_display_page_show_model_name_desc),
                        trailing = {
                            HapticSwitch(
                                checked = displaySetting.showModelName,
                                onCheckedChange = {
                                    updateDisplaySetting(displaySetting.copy(showModelName = it))
                                }
                            )
                        }
                    )
                    SettingGroupItem(
                        title = stringResource(R.string.setting_display_page_merge_providers_in_model_selector_title),
                        subtitle = stringResource(R.string.setting_display_page_merge_providers_in_model_selector_desc),
                        trailing = {
                            HapticSwitch(
                                checked = displaySetting.mergeProvidersInModelSelector,
                                onCheckedChange = {
                                    updateDisplaySetting(displaySetting.copy(mergeProvidersInModelSelector = it))
                                }
                            )
                        }
                    )
                    SettingGroupItem(
                        title = stringResource(R.string.setting_display_page_show_token_usage_title),
                        subtitle = stringResource(R.string.setting_display_page_show_token_usage_desc),
                        trailing = {
                            HapticSwitch(
                                checked = displaySetting.showTokenUsage,
                                onCheckedChange = {
                                    updateDisplaySetting(displaySetting.copy(showTokenUsage = it))
                                }
                            )
                        }
                    )
                    SettingGroupItem(
                        title = stringResource(R.string.setting_display_page_message_input_style_title),
                        subtitle = stringResource(R.string.setting_display_page_message_input_style_desc),
                        trailing = {
                            val options = remember { MessageInputStyle.entries.toList() }
                            val selected = remember(displaySetting) { displaySetting.messageInputStyle }
                            Select(
                                options = options,
                                selectedOption = selected,
                                onOptionSelected = { option ->
                                    updateDisplaySetting(displaySetting.copy(messageInputStyle = option))
                                },
                                optionToString = { option ->
                                    when (option) {
                                        MessageInputStyle.STANDARD -> stringResource(
                                            R.string.setting_display_page_message_input_style_standard
                                        )

                                        MessageInputStyle.MINIMAL -> stringResource(
                                            R.string.setting_display_page_message_input_style_minimal
                                        )
                                    }
                                },
                                modifier = Modifier.widthIn(min = 64.dp, max = 140.dp)
                            )
                        }
                    )
                    SettingGroupItem(
                        title = stringResource(R.string.setting_display_page_hide_suggestions_overlap_title),
                        subtitle = stringResource(R.string.setting_display_page_hide_suggestions_overlap_desc),
                        trailing = {
                            HapticSwitch(
                                checked = displaySetting.hideSuggestionsOnOverlap,
                                onCheckedChange = {
                                    updateDisplaySetting(displaySetting.copy(hideSuggestionsOnOverlap = it))
                                }
                            )
                        }
                    )
                    SettingGroupItem(
                        title = stringResource(R.string.setting_display_page_top_bar_blur_title),
                        subtitle = stringResource(R.string.setting_display_page_top_bar_blur_desc),
                        trailing = {
                            HapticSwitch(
                                checked = displaySetting.topBarBlur,
                                onCheckedChange = {
                                    updateDisplaySetting(displaySetting.copy(topBarBlur = it))
                                }
                            )
                        }
                    )
                    SettingGroupItem(
                        title = stringResource(R.string.setting_display_page_auto_scroll_generation_title),
                        subtitle = stringResource(R.string.setting_display_page_auto_scroll_generation_desc),
                        trailing = {
                            HapticSwitch(
                                checked = displaySetting.autoScrollOnMessageGeneration,
                                onCheckedChange = {
                                    updateDisplaySetting(displaySetting.copy(autoScrollOnMessageGeneration = it))
                                }
                            )
                        }
                    )
                    SettingGroupItem(
                        title = stringResource(R.string.setting_display_page_show_fullscreen_input_button_title),
                        subtitle = stringResource(R.string.setting_display_page_show_fullscreen_input_button_desc),
                        trailing = {
                            HapticSwitch(
                                checked = displaySetting.showFullscreenInputButton,
                                onCheckedChange = {
                                    updateDisplaySetting(displaySetting.copy(showFullscreenInputButton = it))
                                }
                            )
                        }
                    )
                    SettingGroupItem(
                        title = stringResource(R.string.setting_display_page_auto_collapse_thinking_title),
                        subtitle = stringResource(R.string.setting_display_page_auto_collapse_thinking_desc),
                        trailing = {
                            HapticSwitch(
                                checked = displaySetting.autoCloseThinking,
                                onCheckedChange = {
                                    updateDisplaySetting(displaySetting.copy(autoCloseThinking = it))
                                }
                            )
                        }
                    )
                    SettingGroupItem(
                        title = stringResource(R.string.setting_display_page_show_context_stacks_title),
                        subtitle = stringResource(R.string.setting_display_page_show_context_stacks_desc),
                        trailing = {
                            HapticSwitch(
                                checked = displaySetting.showContextStacks,
                                onCheckedChange = {
                                    updateDisplaySetting(displaySetting.copy(showContextStacks = it))
                                }
                            )
                        }
                    )
                    SettingGroupItem(
                        title = stringResource(R.string.setting_display_page_show_context_compression_divider_title),
                        subtitle = stringResource(R.string.setting_display_page_show_context_compression_divider_desc),
                        trailing = {
                            HapticSwitch(
                                checked = displaySetting.showContextCompressionDivider,
                                onCheckedChange = {
                                    updateDisplaySetting(displaySetting.copy(showContextCompressionDivider = it))
                                }
                            )
                        }
                    )
                }
            }
             
            // Message Jumper Settings
            item {
                SettingsGroup(
                    title = stringResource(R.string.setting_display_page_section_message_jumper)
                ) {
                    SettingGroupItem(
                        title = stringResource(R.string.setting_display_page_show_message_jumper_title),
                        subtitle = stringResource(R.string.setting_display_page_show_message_jumper_desc),
                        trailing = {
                            HapticSwitch(
                                checked = displaySetting.showMessageJumper,
                                onCheckedChange = {
                                    updateDisplaySetting(displaySetting.copy(showMessageJumper = it))
                                }
                            )
                        }
                    )
                    if (displaySetting.showMessageJumper) {
                        SettingGroupItem(
                            title = stringResource(R.string.setting_display_page_message_jumper_position_title),
                            subtitle = stringResource(R.string.setting_display_page_message_jumper_position_desc),
                            trailing = {
                                HapticSwitch(
                                    checked = displaySetting.messageJumperOnLeft,
                                    onCheckedChange = {
                                        updateDisplaySetting(displaySetting.copy(messageJumperOnLeft = it))
                                    }
                                )
                            }
                        )
                    }
                }
            }

            // Code Blocks Settings
            item {
                SettingsGroup(
                    title = stringResource(R.string.setting_display_page_section_code_blocks)
                ) {
                    SettingGroupItem(
                        title = stringResource(R.string.setting_display_page_code_block_auto_wrap_title),
                        subtitle = stringResource(R.string.setting_display_page_code_block_auto_wrap_desc),
                        trailing = {
                            HapticSwitch(
                                checked = displaySetting.codeBlockAutoWrap,
                                onCheckedChange = {
                                    updateDisplaySetting(displaySetting.copy(codeBlockAutoWrap = it))
                                }
                            )
                        }
                    )
                    SettingGroupItem(
                        title = stringResource(R.string.setting_display_page_code_block_auto_collapse_title),
                        subtitle = stringResource(R.string.setting_display_page_code_block_auto_collapse_desc),
                        trailing = {
                            HapticSwitch(
                                checked = displaySetting.codeBlockAutoCollapse,
                                onCheckedChange = {
                                    updateDisplaySetting(displaySetting.copy(codeBlockAutoCollapse = it))
                                }
                            )
                        }
                    )
                }
            }

            // Font Size Slider
            item {
                SettingsGroup(
                    title = stringResource(R.string.setting_display_page_font_size_title)
                ) {
                    Row(
                        modifier = Modifier
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                            .fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Slider(
                            value = displaySetting.fontSizeRatio,
                            onValueChange = {
                                updateDisplaySetting(displaySetting.copy(fontSizeRatio = it))
                            },
                            valueRange = 0.5f..2f,
                            steps = 11,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "${(displaySetting.fontSizeRatio * 100).toInt()}%",
                        )
                    }
                    MarkdownBlock(
                        content = stringResource(R.string.setting_display_page_font_size_preview),
                        modifier = Modifier.padding(8.dp),
                        style = LocalTextStyle.current.copy(
                            fontSize = LocalTextStyle.current.fontSize * displaySetting.fontSizeRatio,
                            lineHeight = LocalTextStyle.current.lineHeight * displaySetting.fontSizeRatio,
                        )
                    )
                }
            }
        }
    }
}
