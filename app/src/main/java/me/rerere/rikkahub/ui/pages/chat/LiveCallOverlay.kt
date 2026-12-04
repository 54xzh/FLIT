package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.BluetoothAudio
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Headset
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.isGeminiLiveModel
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.datastore.getEffectiveLiveModel
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.service.live.LiveAudioRoute
import me.rerere.rikkahub.service.live.LiveCallStatus
import me.rerere.rikkahub.service.live.LiveSessionState
import me.rerere.rikkahub.ui.components.ui.KeepScreenOn
import me.rerere.rikkahub.ui.hooks.HapticPattern
import me.rerere.rikkahub.ui.hooks.rememberPremiumHaptics
import me.rerere.rikkahub.ui.theme.AppShapes
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin
import kotlin.uuid.Uuid

internal enum class LiveCallOverlayMode {
    Hidden,
    Expanded,
    MiniPill,
}

internal enum class LiveVisualizerPhase {
    Connecting,
    Muted,
    Listening,
    AssistantSpeaking,
    Error,
}

/**
 * Determines whether the Live Voice Call UI should be hidden, docked as an expanded floating card,
 * or collapsed into a floating mini-pill.
 *
 * @param panelPreference User's explicit expand (`true`) or collapse (`false`) choice on the current
 *   screen, or `null` when using the default policy (expanded for the active conversation, mini-pill
 *   when viewing a different conversation).
 */
internal fun resolveLiveCallOverlayMode(
    status: LiveCallStatus,
    activeConversationId: Uuid?,
    currentConversationId: Uuid,
    panelPreference: Boolean?,
): LiveCallOverlayMode {
    if (status == LiveCallStatus.Idle) return LiveCallOverlayMode.Hidden
    val isCurrentConversation = activeConversationId == currentConversationId
    if (status == LiveCallStatus.Error) {
        return if (isCurrentConversation) LiveCallOverlayMode.Expanded else LiveCallOverlayMode.Hidden
    }
    return when (panelPreference) {
        true -> LiveCallOverlayMode.Expanded
        false -> LiveCallOverlayMode.MiniPill
        null -> if (isCurrentConversation) LiveCallOverlayMode.Expanded else LiveCallOverlayMode.MiniPill
    }
}

/**
 * Formats an active Live voice call duration as `MM:SS` (or `H:MM:SS` for calls >= 1 hour).
 */
internal fun formatLiveCallDuration(elapsedMillis: Long): String {
    val totalSeconds = elapsedMillis.coerceAtLeast(0L) / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}

/**
 * Resolves the effective Google Gemini Live model available for [assistant] under [settings],
 * matching [me.rerere.rikkahub.service.live.LiveSessionCoordinator]'s model resolution order.
 * Returns `null` when no valid Google Live model is configured or enabled.
 */
internal fun resolveAvailableLiveModel(
    settings: Settings,
    assistant: Assistant = settings.getCurrentAssistant(),
): Model? {
    val configuredModel = settings.getEffectiveLiveModel(assistant)
    if (configuredModel != null) {
        val provider = configuredModel.findProvider(settings.providers, checkOverwrite = true)
        return if (provider is ProviderSetting.Google) configuredModel else null
    }

    for (provider in settings.providers) {
        if (!provider.enabled || provider !is ProviderSetting.Google) continue
        val liveModel = provider.models.firstOrNull {
            it.type == ModelType.LIVE || it.isGeminiLiveModel()
        } ?: continue
        val effectiveProvider = liveModel.findProvider(settings.providers, checkOverwrite = true)
        if (effectiveProvider is ProviderSetting.Google) {
            return liveModel
        }
    }

    return null
}

internal fun resolveLiveVisualizerPhase(state: LiveSessionState): LiveVisualizerPhase {
    return when (state.status) {
        LiveCallStatus.Error -> LiveVisualizerPhase.Error
        LiveCallStatus.Connecting,
        LiveCallStatus.Reconnecting,
        LiveCallStatus.Ending,
        LiveCallStatus.Idle -> LiveVisualizerPhase.Connecting
        LiveCallStatus.Active -> when {
            state.outputLevel > 0.04f && state.outputLevel >= state.inputLevel ->
                LiveVisualizerPhase.AssistantSpeaking
            state.isMuted -> LiveVisualizerPhase.Muted
            else -> LiveVisualizerPhase.Listening
        }
    }
}

/**
 * Self-contained Live Call overlay host.
 *
 * Collects [ChatVM.liveSessionState] strictly inside this composable subtree so high-frequency
 * audio level and subtitle updates never recompose `ChatList` or `TopBar`.
 */
@Composable
internal fun BoxScope.ChatLiveCallOverlayHost(
    vm: ChatVM,
    settings: Settings,
    currentConversationId: Uuid,
    overlayMode: LiveCallOverlayMode,
    miniPillTopOffset: Dp,
    onCollapse: () -> Unit,
    onExpand: () -> Unit,
    onRetry: () -> Unit,
    onExpandedHeightChanged: (Int) -> Unit,
) {
    val liveState by vm.liveSessionState.collectAsStateWithLifecycle()
    val enableHaptics = settings.displaySetting.enableUIHaptics
    val haptics = rememberPremiumHaptics(enabled = enableHaptics)

    var previousStatus by remember { mutableStateOf(liveState.status) }
    LaunchedEffect(liveState.status) {
        val prev = previousStatus
        val curr = liveState.status
        if (curr == LiveCallStatus.Active &&
            (prev == LiveCallStatus.Connecting || prev == LiveCallStatus.Reconnecting)
        ) {
            haptics.perform(HapticPattern.Success)
        } else if (curr == LiveCallStatus.Error && prev != LiveCallStatus.Error) {
            haptics.perform(HapticPattern.Error)
        }
        previousStatus = curr
    }

    if (liveState.isSessionRunning) {
        KeepScreenOn()
    }

    DisposableEffect(overlayMode) {
        if (overlayMode != LiveCallOverlayMode.Expanded) {
            onExpandedHeightChanged(0)
        }
        onDispose {
            if (overlayMode == LiveCallOverlayMode.Expanded) {
                onExpandedHeightChanged(0)
            }
        }
    }

    val modelDisplayName = remember(liveState.modelId, settings.providers) {
        val model = liveState.modelId?.let { settings.findModelById(it) }
            ?: resolveAvailableLiveModel(settings)
        model?.displayName?.ifBlank { model.modelId } ?: "Gemini Live"
    }
    val isOtherConversation =
        liveState.conversationId != null && liveState.conversationId != currentConversationId

    // Collapsed floating mini-pill docked below the top bar
    AnimatedVisibility(
        visible = overlayMode == LiveCallOverlayMode.MiniPill,
        modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(top = miniPillTopOffset + 8.dp, start = 16.dp, end = 16.dp),
        enter = fadeIn(spring(dampingRatio = 0.6f, stiffness = 300f)) +
            scaleIn(
                initialScale = 0.88f,
                animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
            ) +
            slideInVertically(
                initialOffsetY = { -it / 2 },
                animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
            ),
        exit = fadeOut(spring(dampingRatio = 0.6f, stiffness = 300f)) +
            scaleOut(
                targetScale = 0.88f,
                animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
            ) +
            slideOutVertically(
                targetOffsetY = { -it / 2 },
                animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
            ),
        label = "live_call_mini_pill",
    ) {
        LiveCallMiniPill(
            state = liveState,
            enableHaptics = enableHaptics,
            onExpand = onExpand,
            onToggleMute = { vm.toggleLiveMute() },
            onHangUp = { vm.stopLiveCall() },
        )
    }

    // Expanded floating card docked cleanly at the bottom of ChatPage
    AnimatedVisibility(
        visible = overlayMode == LiveCallOverlayMode.Expanded,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .onSizeChanged { size ->
                if (overlayMode == LiveCallOverlayMode.Expanded) {
                    onExpandedHeightChanged(size.height)
                }
            },
        enter = fadeIn(spring(dampingRatio = 0.6f, stiffness = 300f)) +
            slideInVertically(
                initialOffsetY = { it / 2 },
                animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
            ) +
            scaleIn(
                initialScale = 0.94f,
                animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
            ),
        exit = fadeOut(spring(dampingRatio = 0.6f, stiffness = 300f)) +
            slideOutVertically(
                targetOffsetY = { it / 2 },
                animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
            ) +
            scaleOut(
                targetScale = 0.94f,
                animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
            ),
        label = "live_call_expanded_card",
    ) {
        LiveCallExpandedCard(
            state = liveState,
            modelDisplayName = modelDisplayName,
            isOtherConversation = isOtherConversation,
            enableHaptics = enableHaptics,
            onCollapse = onCollapse,
            onToggleMute = { vm.toggleLiveMute() },
            onToggleSpeakerphone = { vm.toggleLiveSpeakerphone() },
            onHangUp = { vm.stopLiveCall() },
            onRetry = onRetry,
            onDismissError = { vm.dismissLiveError() },
        )
    }
}

@Composable
private fun LiveCallExpandedCard(
    state: LiveSessionState,
    modelDisplayName: String,
    isOtherConversation: Boolean,
    enableHaptics: Boolean,
    onCollapse: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeakerphone: () -> Unit,
    onHangUp: () -> Unit,
    onRetry: () -> Unit,
    onDismissError: () -> Unit,
) {
    val haptics = rememberPremiumHaptics(enabled = enableHaptics)
    val isError = state.status == LiveCallStatus.Error
    val borderColor by animateColorAsState(
        targetValue = when (state.status) {
            LiveCallStatus.Error -> MaterialTheme.colorScheme.error.copy(alpha = 0.4f)
            LiveCallStatus.Active -> MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)
            else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_card_border",
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .imePadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        shape = AppShapes.CardLarge,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 6.dp,
        shadowElevation = 10.dp,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Header row: status pill + model info + collapse button
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LiveStatusBadge(
                            status = state.status,
                            connectedAtMillis = state.connectedAtMillis,
                        )
                        if (isOtherConversation && state.isSessionRunning) {
                            Text(
                                text = stringResource(R.string.live_call_other_conversation),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Text(
                        text = modelDisplayName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                if (!isError) {
                    LiveFidgetIconButton(
                        icon = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.live_call_action_collapse),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        size = 40.dp,
                        iconSize = 22.dp,
                        onClick = {
                            haptics.perform(HapticPattern.Pop)
                            onCollapse()
                        },
                    )
                }
            }

            if (isError) {
                LiveErrorSection(
                    errorMessage = state.errorMessage ?: stringResource(R.string.live_call_error_generic),
                    enableHaptics = enableHaptics,
                    onRetry = onRetry,
                    onClose = onDismissError,
                )
            } else {
                // Center dual-reactive audio visualizer
                LiveAudioVisualizer(
                    state = state,
                    modifier = Modifier.fillMaxWidth(),
                )

                // Live streaming subtitles (auto-collapses cleanly when finalized into ChatList)
                val hasSubtitles =
                    state.liveUserTranscript.isNotBlank() || state.liveAssistantTranscript.isNotBlank()
                AnimatedVisibility(
                    visible = hasSubtitles,
                    enter = fadeIn(spring(dampingRatio = 0.6f, stiffness = 300f)) +
                        expandVertically(spring(dampingRatio = 0.6f, stiffness = 300f)),
                    exit = fadeOut(spring(dampingRatio = 0.6f, stiffness = 300f)) +
                        shrinkVertically(spring(dampingRatio = 0.6f, stiffness = 300f)),
                    label = "live_subtitles_visibility",
                ) {
                    LiveSubtitleBox(
                        userTranscript = state.liveUserTranscript,
                        assistantTranscript = state.liveAssistantTranscript,
                    )
                }

                // Bottom controls row: Mute / Speaker / Hang Up
                LiveControlsRow(
                    isMuted = state.isMuted,
                    isSpeakerphoneOn = state.isSpeakerphoneOn,
                    audioRoute = state.audioRoute,
                    isEnding = state.status == LiveCallStatus.Ending,
                    enableHaptics = enableHaptics,
                    onToggleMute = onToggleMute,
                    onToggleSpeakerphone = onToggleSpeakerphone,
                    onHangUp = onHangUp,
                )
            }
        }
    }
}

@Composable
private fun LiveStatusBadge(
    status: LiveCallStatus,
    connectedAtMillis: Long?,
) {
    val badgeContainerColor by animateColorAsState(
        targetValue = when (status) {
            LiveCallStatus.Active -> MaterialTheme.colorScheme.primaryContainer
            LiveCallStatus.Error -> MaterialTheme.colorScheme.errorContainer
            else -> MaterialTheme.colorScheme.secondaryContainer
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_status_badge_bg",
    )
    val badgeContentColor by animateColorAsState(
        targetValue = when (status) {
            LiveCallStatus.Active -> MaterialTheme.colorScheme.onPrimaryContainer
            LiveCallStatus.Error -> MaterialTheme.colorScheme.onErrorContainer
            else -> MaterialTheme.colorScheme.onSecondaryContainer
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_status_badge_fg",
    )

    Surface(
        shape = AppShapes.ButtonPill,
        color = badgeContainerColor,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LiveStatusPulseDot(status = status)
            LiveStatusText(
                status = status,
                connectedAtMillis = connectedAtMillis,
                color = badgeContentColor,
            )
        }
    }
}

@Composable
private fun LiveStatusPulseDot(
    status: LiveCallStatus,
    modifier: Modifier = Modifier,
) {
    val dotColor by animateColorAsState(
        targetValue = when (status) {
            LiveCallStatus.Active -> MaterialTheme.colorScheme.primary
            LiveCallStatus.Error -> MaterialTheme.colorScheme.error
            LiveCallStatus.Reconnecting,
            LiveCallStatus.Connecting -> MaterialTheme.colorScheme.tertiary
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_dot_color",
    )

    val pulseScale = remember { Animatable(1f) }
    val shouldPulse = status == LiveCallStatus.Active ||
        status == LiveCallStatus.Connecting ||
        status == LiveCallStatus.Reconnecting

    LaunchedEffect(shouldPulse) {
        if (!shouldPulse) {
            pulseScale.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
            )
            return@LaunchedEffect
        }
        while (true) {
            pulseScale.animateTo(
                targetValue = 1.32f,
                animationSpec = spring(dampingRatio = 0.55f, stiffness = 220f),
            )
            delay(450L)
            pulseScale.animateTo(
                targetValue = 0.88f,
                animationSpec = spring(dampingRatio = 0.55f, stiffness = 220f),
            )
            delay(450L)
        }
    }

    Box(
        modifier = modifier
            .size(9.dp)
            .graphicsLayer {
                val s = pulseScale.value
                scaleX = s
                scaleY = s
            }
            .clip(AppShapes.ButtonPill)
            .background(dotColor),
    )
}

@Composable
private fun LiveStatusText(
    status: LiveCallStatus,
    connectedAtMillis: Long?,
    color: Color,
) {
    when (status) {
        LiveCallStatus.Active -> {
            LiveCallDurationText(
                connectedAtMillis = connectedAtMillis,
                color = color,
            )
        }
        LiveCallStatus.Connecting -> {
            Text(
                text = stringResource(R.string.live_call_status_connecting),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = color,
                maxLines = 1,
            )
        }
        LiveCallStatus.Reconnecting -> {
            Text(
                text = stringResource(R.string.live_call_status_reconnecting),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = color,
                maxLines = 1,
            )
        }
        LiveCallStatus.Ending -> {
            Text(
                text = stringResource(R.string.live_call_status_ending),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = color,
                maxLines = 1,
            )
        }
        LiveCallStatus.Error -> {
            Text(
                text = stringResource(R.string.live_call_status_error),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = color,
                maxLines = 1,
            )
        }
        LiveCallStatus.Idle -> Unit
    }
}

@Composable
private fun LiveCallDurationText(
    connectedAtMillis: Long?,
    color: Color,
) {
    var elapsedMillis by remember(connectedAtMillis) {
        mutableLongStateOf(
            if (connectedAtMillis != null) {
                (System.currentTimeMillis() - connectedAtMillis).coerceAtLeast(0L)
            } else {
                0L
            }
        )
    }

    LaunchedEffect(connectedAtMillis) {
        val start = connectedAtMillis ?: System.currentTimeMillis()
        while (true) {
            elapsedMillis = (System.currentTimeMillis() - start).coerceAtLeast(0L)
            delay(1000L)
        }
    }

    val livePrefix = stringResource(R.string.live_call_status_live)
    Text(
        text = "$livePrefix · ${formatLiveCallDuration(elapsedMillis)}",
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = color,
        maxLines = 1,
    )
}

@Composable
private fun LiveAudioVisualizer(
    state: LiveSessionState,
    modifier: Modifier = Modifier,
) {
    val phase = resolveLiveVisualizerPhase(state)

    // Spring-smoothed audio energy levels
    val smoothInput by animateFloatAsState(
        targetValue = if (state.isMuted) 0f else state.inputLevel.coerceIn(0f, 1f),
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 400f),
        label = "live_vis_input",
    )
    val smoothOutput by animateFloatAsState(
        targetValue = state.outputLevel.coerceIn(0f, 1f),
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 400f),
        label = "live_vis_output",
    )

    // Gentle spring-driven connecting ripple (strictly physics-based spring, zero tween)
    val connectingStep = remember { Animatable(0f) }
    val isConnecting = phase == LiveVisualizerPhase.Connecting
    LaunchedEffect(isConnecting) {
        if (!isConnecting) {
            connectingStep.animateTo(
                targetValue = 0f,
                animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
            )
            return@LaunchedEffect
        }
        var target = 1f
        while (true) {
            connectingStep.animateTo(
                targetValue = target,
                animationSpec = spring(dampingRatio = 0.6f, stiffness = 180f),
            )
            target += 1f
            delay(220L)
        }
    }

    val primaryBarColor by animateColorAsState(
        targetValue = when (phase) {
            LiveVisualizerPhase.AssistantSpeaking -> MaterialTheme.colorScheme.primary
            LiveVisualizerPhase.Listening -> MaterialTheme.colorScheme.secondary
            LiveVisualizerPhase.Muted -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
            LiveVisualizerPhase.Connecting -> MaterialTheme.colorScheme.tertiary
            LiveVisualizerPhase.Error -> MaterialTheme.colorScheme.error
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_vis_primary_color",
    )
    val accentBarColor by animateColorAsState(
        targetValue = when (phase) {
            LiveVisualizerPhase.AssistantSpeaking -> MaterialTheme.colorScheme.tertiary
            LiveVisualizerPhase.Listening -> MaterialTheme.colorScheme.primary
            LiveVisualizerPhase.Muted -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.22f)
            LiveVisualizerPhase.Connecting -> MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
            LiveVisualizerPhase.Error -> MaterialTheme.colorScheme.error.copy(alpha = 0.5f)
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_vis_accent_color",
    )

    val caption = when (phase) {
        LiveVisualizerPhase.AssistantSpeaking -> stringResource(R.string.live_call_ai_speaking)
        LiveVisualizerPhase.Listening -> stringResource(R.string.live_call_listening)
        LiveVisualizerPhase.Muted -> stringResource(R.string.live_call_muted)
        LiveVisualizerPhase.Connecting -> when (state.status) {
            LiveCallStatus.Reconnecting -> stringResource(R.string.live_call_status_reconnecting)
            LiveCallStatus.Ending -> stringResource(R.string.live_call_status_ending)
            else -> stringResource(R.string.live_call_status_connecting)
        }
        LiveVisualizerPhase.Error -> stringResource(R.string.live_call_status_error)
    }

    val barWeights = remember {
        floatArrayOf(0.38f, 0.58f, 0.78f, 0.94f, 1.0f, 0.94f, 0.78f, 0.58f, 0.38f)
    }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(84.dp),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(84.dp),
            ) {
                val centerY = size.height / 2f
                val centerX = size.width / 2f
                val activeEnergy = maxOf(smoothInput, smoothOutput)

                // Soft reactive halo behind the equalizer bars
                val haloRadius = (size.height * (0.48f + activeEnergy * 0.42f))
                    .coerceAtMost(size.width * 0.46f)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            primaryBarColor.copy(alpha = 0.16f + activeEnergy * 0.18f),
                            Color.Transparent,
                        ),
                        center = Offset(centerX, centerY),
                        radius = haloRadius.coerceAtLeast(1f),
                    ),
                    radius = haloRadius,
                    center = Offset(centerX, centerY),
                )

                val barCount = barWeights.size
                val barWidth = 7.dp.toPx()
                val gap = 8.dp.toPx()
                val totalWidth = barCount * barWidth + (barCount - 1) * gap
                val startX = (size.width - totalWidth) / 2f
                val minBarHeight = 10.dp.toPx()
                val maxBarHeight = size.height - 14.dp.toPx()

                for (i in 0 until barCount) {
                    val weight = barWeights[i]
                    val normalizedHeight = when (phase) {
                        LiveVisualizerPhase.Connecting -> {
                            val wave = (sin((connectingStep.value * 1.4f) + i * 0.75) + 1.0) * 0.5
                            0.14f + (wave.toFloat() * 0.42f * weight)
                        }
                        LiveVisualizerPhase.Muted -> {
                            0.10f * weight + 0.04f
                        }
                        LiveVisualizerPhase.AssistantSpeaking -> {
                            val harmonic = (0.78f + 0.22f * sin((i * PI / 3.0) + smoothOutput * 8.0).toFloat())
                            (0.14f + smoothOutput * 0.86f * weight * harmonic).coerceIn(0.12f, 1f)
                        }
                        LiveVisualizerPhase.Listening -> {
                            val harmonic = (0.82f + 0.18f * sin((i * PI / 2.5) + smoothInput * 9.0).toFloat())
                            (0.12f + smoothInput * 0.88f * weight * harmonic).coerceIn(0.10f, 1f)
                        }
                        LiveVisualizerPhase.Error -> 0.10f
                    }

                    val barHeight = minBarHeight + (maxBarHeight - minBarHeight) * normalizedHeight
                    val left = startX + i * (barWidth + gap)
                    val top = centerY - barHeight / 2f
                    val barColor = if (i % 2 == 0) primaryBarColor else accentBarColor

                    drawRoundRect(
                        color = barColor,
                        topLeft = Offset(left, top),
                        size = Size(barWidth, barHeight),
                        cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
                    )
                }
            }
        }

        Text(
            text = caption,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun LiveSubtitleBox(
    userTranscript: String,
    assistantTranscript: String,
) {
    val scrollState = rememberScrollState()
    LaunchedEffect(userTranscript, assistantTranscript) {
        if (scrollState.maxValue > 0) {
            scrollState.animateScrollTo(scrollState.maxValue)
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = AppShapes.CardMedium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 124.dp)
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (userTranscript.isNotBlank()) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.live_call_speaker_user),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                    Text(
                        text = userTranscript.trim(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            if (assistantTranscript.isNotBlank()) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.live_call_speaker_assistant),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = assistantTranscript.trim(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveErrorSection(
    errorMessage: String,
    enableHaptics: Boolean,
    onRetry: () -> Unit,
    onClose: () -> Unit,
) {
    val haptics = rememberPremiumHaptics(enabled = enableHaptics)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = AppShapes.CardMedium,
            color = MaterialTheme.colorScheme.errorContainer,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LiveFidgetPillButton(
                text = stringResource(R.string.live_call_action_close),
                icon = Icons.Rounded.Close,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
                onClick = {
                    haptics.perform(HapticPattern.Pop)
                    onClose()
                },
            )
            LiveFidgetPillButton(
                text = stringResource(R.string.live_call_action_retry),
                icon = Icons.Rounded.Refresh,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.weight(1f),
                onClick = {
                    haptics.perform(HapticPattern.Pop)
                    onRetry()
                },
            )
        }
    }
}

@Composable
private fun LiveControlsRow(
    isMuted: Boolean,
    isSpeakerphoneOn: Boolean,
    audioRoute: LiveAudioRoute,
    isEnding: Boolean,
    enableHaptics: Boolean,
    onToggleMute: () -> Unit,
    onToggleSpeakerphone: () -> Unit,
    onHangUp: () -> Unit,
) {
    val haptics = rememberPremiumHaptics(enabled = enableHaptics)

    val muteBg by animateColorAsState(
        targetValue = if (isMuted) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_mute_bg",
    )
    val muteFg by animateColorAsState(
        targetValue = if (isMuted) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_mute_fg",
    )

    val isSpeakerHighlighted = isSpeakerphoneOn ||
        audioRoute == LiveAudioRoute.SPEAKER ||
        audioRoute == LiveAudioRoute.BLUETOOTH
    val speakerBg by animateColorAsState(
        targetValue = if (isSpeakerHighlighted) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_speaker_bg",
    )
    val speakerFg by animateColorAsState(
        targetValue = if (isSpeakerHighlighted) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_speaker_fg",
    )

    val audioRouteIcon = when (audioRoute) {
        LiveAudioRoute.BLUETOOTH -> Icons.Rounded.BluetoothAudio
        LiveAudioRoute.WIRED_HEADSET -> Icons.Rounded.Headset
        LiveAudioRoute.SPEAKER -> Icons.AutoMirrored.Rounded.VolumeUp
        LiveAudioRoute.EARPIECE,
        LiveAudioRoute.UNKNOWN -> if (isSpeakerphoneOn) Icons.AutoMirrored.Rounded.VolumeUp else Icons.Rounded.Hearing
    }
    val audioRouteDescription = when (audioRoute) {
        LiveAudioRoute.BLUETOOTH -> stringResource(R.string.live_call_action_bluetooth)
        LiveAudioRoute.WIRED_HEADSET -> stringResource(R.string.live_call_action_headset)
        LiveAudioRoute.SPEAKER -> stringResource(R.string.live_call_action_speaker)
        LiveAudioRoute.EARPIECE,
        LiveAudioRoute.UNKNOWN -> if (isSpeakerphoneOn) {
            stringResource(R.string.live_call_action_speaker)
        } else {
            stringResource(R.string.live_call_action_earpiece)
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LiveFidgetIconButton(
            icon = if (isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
            contentDescription = stringResource(
                if (isMuted) R.string.live_call_action_unmute else R.string.live_call_action_mute
            ),
            containerColor = muteBg,
            contentColor = muteFg,
            size = 54.dp,
            iconSize = 24.dp,
            enabled = !isEnding,
            onClick = {
                haptics.perform(HapticPattern.Pop)
                onToggleMute()
            },
        )

        LiveFidgetIconButton(
            icon = audioRouteIcon,
            contentDescription = audioRouteDescription,
            containerColor = speakerBg,
            contentColor = speakerFg,
            size = 54.dp,
            iconSize = 24.dp,
            enabled = !isEnding,
            onClick = {
                haptics.perform(HapticPattern.Pop)
                onToggleSpeakerphone()
            },
        )

        LiveFidgetPillButton(
            text = stringResource(R.string.live_call_action_hang_up),
            icon = Icons.Rounded.CallEnd,
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
            enabled = !isEnding,
            modifier = Modifier
                .weight(1f)
                .height(54.dp),
            onClick = {
                haptics.perform(HapticPattern.Thud)
                onHangUp()
            },
        )
    }
}

@Composable
private fun LiveCallMiniPill(
    state: LiveSessionState,
    enableHaptics: Boolean,
    onExpand: () -> Unit,
    onToggleMute: () -> Unit,
    onHangUp: () -> Unit,
) {
    val haptics = rememberPremiumHaptics(enabled = enableHaptics)
    val expandInteractionSource = remember { MutableInteractionSource() }
    val isExpandPressed by expandInteractionSource.collectIsPressedAsState()
    val expandScale by animateFloatAsState(
        targetValue = if (isExpandPressed) 0.94f else 1f,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 400f),
        label = "live_mini_pill_expand_scale",
    )

    val muteBg by animateColorAsState(
        targetValue = if (state.isMuted) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_mini_mute_bg",
    )
    val muteFg by animateColorAsState(
        targetValue = if (state.isMuted) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_mini_mute_fg",
    )

    val expandDescription = stringResource(R.string.live_call_action_expand)

    Surface(
        modifier = Modifier
            .widthIn(max = 360.dp)
            .graphicsLayer {
                scaleX = expandScale
                scaleY = expandScale
            },
        shape = AppShapes.ButtonPill,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.32f)),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .clip(AppShapes.ButtonPill)
                    .semantics {
                        role = Role.Button
                        contentDescription = expandDescription
                    }
                    .clickable(
                        interactionSource = expandInteractionSource,
                        indication = null,
                        onClick = {
                            haptics.perform(HapticPattern.Pop)
                            onExpand()
                        },
                    )
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LiveStatusPulseDot(status = state.status)
                LiveStatusText(
                    status = state.status,
                    connectedAtMillis = state.connectedAtMillis,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowUp,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }

            LiveFidgetIconButton(
                icon = if (state.isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                contentDescription = stringResource(
                    if (state.isMuted) R.string.live_call_action_unmute else R.string.live_call_action_mute
                ),
                containerColor = muteBg,
                contentColor = muteFg,
                size = 36.dp,
                iconSize = 18.dp,
                onClick = {
                    haptics.perform(HapticPattern.Pop)
                    onToggleMute()
                },
            )

            LiveFidgetIconButton(
                icon = Icons.Rounded.CallEnd,
                contentDescription = stringResource(R.string.live_call_action_hang_up),
                containerColor = MaterialTheme.colorScheme.error,
                contentColor = MaterialTheme.colorScheme.onError,
                size = 36.dp,
                iconSize = 18.dp,
                onClick = {
                    haptics.perform(HapticPattern.Thud)
                    onHangUp()
                },
            )
        }
    }
}

@Composable
private fun LiveFidgetIconButton(
    icon: ImageVector,
    contentDescription: String,
    containerColor: Color,
    contentColor: Color,
    size: Dp,
    iconSize: Dp,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.85f else 1f,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 400f),
        label = "live_icon_btn_scale",
    )

    Surface(
        modifier = Modifier
            .size(size)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (enabled) 1f else 0.5f
            }
            .clip(AppShapes.ButtonPill)
            .semantics {
                role = Role.Button
                this.contentDescription = contentDescription
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            ),
        shape = AppShapes.ButtonPill,
        color = containerColor,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(iconSize),
            )
        }
    }
}

@Composable
private fun LiveFidgetPillButton(
    text: String,
    icon: ImageVector,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.85f else 1f,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 400f),
        label = "live_pill_btn_scale",
    )

    Surface(
        modifier = modifier
            .heightIn(min = 48.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (enabled) 1f else 0.5f
            }
            .clip(AppShapes.ButtonPill)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            ),
        shape = AppShapes.ButtonPill,
        color = containerColor,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
