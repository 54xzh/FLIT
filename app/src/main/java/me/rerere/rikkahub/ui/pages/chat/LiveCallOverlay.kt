package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.BluetoothAudio
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headset
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
import me.rerere.rikkahub.data.datastore.getAssistantById
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.datastore.getEffectiveLiveModel
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.service.live.LiveAudioRoute
import me.rerere.rikkahub.service.live.LiveCallStatus
import me.rerere.rikkahub.service.live.LiveSessionState
import me.rerere.rikkahub.ui.components.ui.KeepScreenOn
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import me.rerere.rikkahub.ui.hooks.HapticPattern
import me.rerere.rikkahub.ui.hooks.rememberPremiumHaptics
import me.rerere.rikkahub.ui.theme.AppShapes
import java.util.Locale
import kotlin.math.pow
import kotlin.uuid.Uuid

internal enum class LiveCallOverlayMode {
    Hidden,
    FullScreen,
    CompactBar,
}

internal enum class LiveVisualizerPhase {
    Connecting,
    Muted,
    Listening,
    AssistantSpeaking,
    Error,
}

internal data class LiveAvatarScaleMetrics(
    val activeEnergy: Float,
    val avatarScale: Float,
    val innerHaloScale: Float,
    val outerHaloScale: Float,
    val haloAlpha: Float,
)

private const val LIVE_AVATAR_NOISE_FLOOR = 0.02f
private const val LIVE_AVATAR_MAX_SCALE_BOOST = 0.22f
private const val LIVE_INNER_HALO_MAX_SCALE_BOOST = 0.30f
private const val LIVE_OUTER_HALO_MAX_SCALE_BOOST = 0.42f

/**
 * Determines whether the Live Voice Call UI should be hidden, shown as the full-screen voice call
 * view, or collapsed into the compact active-call bar on top of the conversation view.
 *
 * @param panelPreference User's explicit full-screen (`true`) or chat-view (`false`) choice on the
 *   current screen, or `null` when using the default policy (full-screen for the active
 *   conversation, compact bar when viewing a different conversation).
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
        return if (isCurrentConversation) LiveCallOverlayMode.FullScreen else LiveCallOverlayMode.Hidden
    }
    return when (panelPreference) {
        true -> LiveCallOverlayMode.FullScreen
        false -> LiveCallOverlayMode.CompactBar
        null -> if (isCurrentConversation) LiveCallOverlayMode.FullScreen else LiveCallOverlayMode.CompactBar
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

/**
 * Resolves the [Assistant] displayed in the Live Voice Call UI, prioritizing the active call's
 * assistant, then the current conversation's assistant, and finally the global default assistant.
 */
internal fun resolveLiveCallAssistant(
    settings: Settings,
    state: LiveSessionState,
    currentConversationAssistantId: Uuid?,
): Assistant {
    return state.assistantId?.let { settings.getAssistantById(it) }
        ?: currentConversationAssistantId?.let { settings.getAssistantById(it) }
        ?: settings.getCurrentAssistant()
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
 * Maps live voice session energy levels into avatar and concentric halo scale targets.
 *
 * - Idle / Ending / Error remain calm at `1.0f`.
 * - Connecting / Reconnecting gently breathe using [connectingPulse] (`0f..1f`).
 * - Active calls react to `outputLevel` when the assistant speaks and `inputLevel` when the user
 *   speaks (muted suppresses `inputLevel` while still letting `outputLevel` animate the avatar).
 */
internal fun resolveLiveAvatarScaleMetrics(
    state: LiveSessionState,
    connectingPulse: Float = 0f,
): LiveAvatarScaleMetrics {
    fun sanitizeLevel(value: Float): Float = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f

    return when (state.status) {
        LiveCallStatus.Idle,
        LiveCallStatus.Ending -> LiveAvatarScaleMetrics(
            activeEnergy = 0f,
            avatarScale = 1f,
            innerHaloScale = 1f,
            outerHaloScale = 1f,
            haloAlpha = 0.08f,
        )

        LiveCallStatus.Error -> LiveAvatarScaleMetrics(
            activeEnergy = 0f,
            avatarScale = 1f,
            innerHaloScale = 1f,
            outerHaloScale = 1f,
            haloAlpha = 0.14f,
        )

        LiveCallStatus.Connecting,
        LiveCallStatus.Reconnecting -> {
            val pulse = sanitizeLevel(connectingPulse)
            val energy = pulse * 0.28f
            LiveAvatarScaleMetrics(
                activeEnergy = energy,
                avatarScale = 1f + energy * 0.16f,
                innerHaloScale = 1f + energy * 0.36f,
                outerHaloScale = 1f + energy * 0.56f,
                haloAlpha = 0.12f + energy * 0.26f,
            )
        }

        LiveCallStatus.Active -> {
            val output = sanitizeLevel(state.outputLevel)
            val input = if (state.isMuted) 0f else sanitizeLevel(state.inputLevel)
            val raw = maxOf(output, input)
            val normalized = if (raw <= LIVE_AVATAR_NOISE_FLOOR) {
                0f
            } else {
                ((raw - LIVE_AVATAR_NOISE_FLOOR) / (1f - LIVE_AVATAR_NOISE_FLOOR)).coerceIn(0f, 1f)
            }
            val energy = if (normalized <= 0f) 0f else normalized.pow(0.65f).coerceIn(0f, 1f)
            val haloAlpha = when {
                energy > 0f -> 0.16f + energy * 0.28f
                state.isMuted -> 0.08f
                else -> 0.14f
            }
            LiveAvatarScaleMetrics(
                activeEnergy = energy,
                avatarScale = 1f + energy * LIVE_AVATAR_MAX_SCALE_BOOST,
                innerHaloScale = 1f + energy * LIVE_INNER_HALO_MAX_SCALE_BOOST,
                outerHaloScale = 1f + energy * LIVE_OUTER_HALO_MAX_SCALE_BOOST,
                haloAlpha = haloAlpha,
            )
        }
    }
}

/**
 * TopAppBar action entry button for starting or returning to a Live Voice Call.
 * Uses `0.85f` physics-spring press scaling and subtle spring pulsing while a call is running.
 */
@Composable
internal fun TopBarLiveCallButton(
    isLiveCallActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (isPressed) 0.85f else 1f,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 400f),
        label = "topbar_live_call_press_scale",
    )

    val activePulse = remember { Animatable(1f) }
    LaunchedEffect(isLiveCallActive) {
        if (!isLiveCallActive) {
            activePulse.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
            )
            return@LaunchedEffect
        }
        while (true) {
            activePulse.animateTo(
                targetValue = 1.08f,
                animationSpec = spring(dampingRatio = 0.55f, stiffness = 220f),
            )
            delay(500L)
            activePulse.animateTo(
                targetValue = 0.96f,
                animationSpec = spring(dampingRatio = 0.55f, stiffness = 220f),
            )
            delay(500L)
        }
    }

    val containerColor by animateColorAsState(
        targetValue = if (isLiveCallActive) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            Color.Transparent
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "topbar_live_call_bg",
    )
    val defaultContentColor = LocalContentColor.current
    val contentColor by animateColorAsState(
        targetValue = if (isLiveCallActive) {
            MaterialTheme.colorScheme.primary
        } else {
            defaultContentColor
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "topbar_live_call_fg",
    )
    val actionDescription = stringResource(R.string.live_call_start)

    Box(
        modifier = modifier
            .size(48.dp)
            .semantics {
                role = Role.Button
                contentDescription = actionDescription
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .graphicsLayer {
                    val combined = pressScale * activePulse.value
                    scaleX = combined
                    scaleY = combined
                }
                .clip(AppShapes.ButtonPill)
                .background(containerColor),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.GraphicEq,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

/**
 * Self-contained Live Call overlay host.
 *
 * Collects [ChatVM.liveSessionState] strictly inside this composable subtree so high-frequency
 * audio level updates never recompose `ChatList`, `TopBar`, or `ChatInput`.
 */
@Composable
internal fun BoxScope.ChatLiveCallOverlayHost(
    vm: ChatVM,
    settings: Settings,
    currentConversationId: Uuid,
    currentConversationAssistantId: Uuid?,
    overlayMode: LiveCallOverlayMode,
    compactBarTopOffset: Dp,
    onSwitchToChat: () -> Unit,
    onReturnToVoice: () -> Unit,
    onRetry: () -> Unit,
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

    val assistant = remember(liveState.assistantId, currentConversationAssistantId, settings.assistants, settings.assistantId) {
        resolveLiveCallAssistant(
            settings = settings,
            state = liveState,
            currentConversationAssistantId = currentConversationAssistantId,
        )
    }
    val assistantName = assistant.name.ifBlank { stringResource(R.string.assistant_page_default_assistant) }
    val modelDisplayName = remember(liveState.modelId, assistant.id, settings.providers, settings.liveModelId) {
        val model = liveState.modelId?.let { settings.findModelById(it) }
            ?: resolveAvailableLiveModel(settings, assistant)
        model?.displayName?.ifBlank { model.modelId } ?: "Gemini Live"
    }
    val isOtherConversation =
        liveState.conversationId != null && liveState.conversationId != currentConversationId

    // Compact active-call bar floating below TopAppBar while viewing the conversation
    AnimatedVisibility(
        visible = overlayMode == LiveCallOverlayMode.CompactBar,
        modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(top = compactBarTopOffset + 8.dp, start = 12.dp, end = 12.dp),
        enter = fadeIn(spring(dampingRatio = 0.6f, stiffness = 300f)) +
            scaleIn(
                initialScale = 0.90f,
                animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
            ) +
            slideInVertically(
                initialOffsetY = { -it / 2 },
                animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
            ),
        exit = fadeOut(spring(dampingRatio = 0.6f, stiffness = 300f)) +
            scaleOut(
                targetScale = 0.90f,
                animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
            ) +
            slideOutVertically(
                targetOffsetY = { -it / 2 },
                animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
            ),
        label = "live_call_compact_bar",
    ) {
        LiveCallCompactBar(
            state = liveState,
            assistant = assistant,
            assistantName = assistantName,
            enableHaptics = enableHaptics,
            onReturnToVoice = onReturnToVoice,
            onToggleMute = { vm.toggleLiveMute() },
            onHangUp = { vm.stopLiveCall() },
        )
    }

    // Full-screen Voice Call experience covering the entire chat surface
    AnimatedVisibility(
        visible = overlayMode == LiveCallOverlayMode.FullScreen,
        modifier = Modifier.fillMaxSize(),
        enter = fadeIn(spring(dampingRatio = 0.6f, stiffness = 300f)) +
            scaleIn(
                initialScale = 0.96f,
                animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
            ),
        exit = fadeOut(spring(dampingRatio = 0.6f, stiffness = 300f)) +
            scaleOut(
                targetScale = 0.96f,
                animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
            ),
        label = "live_call_full_screen",
    ) {
        LiveCallFullScreenView(
            state = liveState,
            assistant = assistant,
            assistantName = assistantName,
            modelDisplayName = modelDisplayName,
            isOtherConversation = isOtherConversation,
            enableHaptics = enableHaptics,
            onSwitchToChat = onSwitchToChat,
            onToggleMute = { vm.toggleLiveMute() },
            onToggleSpeakerphone = { vm.toggleLiveSpeakerphone() },
            onHangUp = { vm.stopLiveCall() },
            onRetry = onRetry,
            onDismissError = { vm.dismissLiveError() },
        )
    }
}

@Composable
private fun LiveCallFullScreenView(
    state: LiveSessionState,
    assistant: Assistant,
    assistantName: String,
    modelDisplayName: String,
    isOtherConversation: Boolean,
    enableHaptics: Boolean,
    onSwitchToChat: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeakerphone: () -> Unit,
    onHangUp: () -> Unit,
    onRetry: () -> Unit,
    onDismissError: () -> Unit,
) {
    val haptics = rememberPremiumHaptics(enabled = enableHaptics)
    val isError = state.status == LiveCallStatus.Error
    val phase = resolveLiveVisualizerPhase(state)

    // Physics-spring breathing pulse while connecting / reconnecting
    val connectingPulse = remember { Animatable(0f) }
    val isConnecting = phase == LiveVisualizerPhase.Connecting &&
        (state.status == LiveCallStatus.Connecting || state.status == LiveCallStatus.Reconnecting)
    LaunchedEffect(isConnecting) {
        if (!isConnecting) {
            connectingPulse.animateTo(
                targetValue = 0f,
                animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
            )
            return@LaunchedEffect
        }
        while (true) {
            connectingPulse.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.55f, stiffness = 180f),
            )
            delay(520L)
            connectingPulse.animateTo(
                targetValue = 0.15f,
                animationSpec = spring(dampingRatio = 0.55f, stiffness = 180f),
            )
            delay(520L)
        }
    }

    val metrics = resolveLiveAvatarScaleMetrics(
        state = state,
        connectingPulse = connectingPulse.value,
    )
    val animatedAvatarScale by animateFloatAsState(
        targetValue = metrics.avatarScale,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 400f),
        label = "live_avatar_scale",
    )
    val animatedInnerHaloScale by animateFloatAsState(
        targetValue = metrics.innerHaloScale,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 400f),
        label = "live_inner_halo_scale",
    )
    val animatedOuterHaloScale by animateFloatAsState(
        targetValue = metrics.outerHaloScale,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 400f),
        label = "live_outer_halo_scale",
    )
    val animatedHaloAlpha by animateFloatAsState(
        targetValue = metrics.haloAlpha,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 400f),
        label = "live_halo_alpha",
    )

    val accentColor by animateColorAsState(
        targetValue = when (phase) {
            LiveVisualizerPhase.AssistantSpeaking -> MaterialTheme.colorScheme.primary
            LiveVisualizerPhase.Listening -> MaterialTheme.colorScheme.tertiary
            LiveVisualizerPhase.Connecting -> MaterialTheme.colorScheme.secondary
            LiveVisualizerPhase.Muted -> MaterialTheme.colorScheme.outlineVariant
            LiveVisualizerPhase.Error -> MaterialTheme.colorScheme.error
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_ambient_accent_color",
    )

    val statusCaption = when (phase) {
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

    val backgroundBlockerInteraction = remember { MutableInteractionSource() }
    Surface(
        modifier = Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = backgroundBlockerInteraction,
                indication = null,
                onClick = {},
            ),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Soft radial ambient glow centered behind the avatar
            Canvas(modifier = Modifier.fillMaxSize()) {
                val glowCenter = Offset(size.width * 0.5f, size.height * 0.45f)
                val baseRadius = minOf(size.width, size.height) * 0.52f
                val reactiveRadius = (baseRadius * (0.90f + (animatedOuterHaloScale - 1f) * 0.55f))
                    .coerceAtLeast(1f)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            accentColor.copy(alpha = (animatedHaloAlpha * 0.65f).coerceIn(0.05f, 0.28f)),
                            accentColor.copy(alpha = (animatedHaloAlpha * 0.22f).coerceIn(0.02f, 0.10f)),
                            Color.Transparent,
                        ),
                        center = glowCenter,
                        radius = reactiveRadius,
                    ),
                    radius = reactiveRadius,
                    center = glowCenter,
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 16.dp),
            ) {
                // Top bar: Live status pill + model name + Switch to Chat button
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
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
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    }

                    if (!isError) {
                        Spacer(modifier = Modifier.width(12.dp))
                        LiveFidgetCompactPillButton(
                            text = stringResource(R.string.live_call_action_switch_to_chat),
                            icon = Icons.AutoMirrored.Rounded.Chat,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            border = BorderStroke(
                                1.dp,
                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                            ),
                            onClick = {
                                haptics.perform(HapticPattern.Pop)
                                onSwitchToChat()
                            },
                        )
                    }
                }

                // Center hero area: Assistant Avatar + Name + Status label (or centered Error card)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isError) {
                        LiveFullScreenErrorCard(
                            errorMessage = state.errorMessage
                                ?: stringResource(R.string.live_call_error_generic),
                            enableHaptics = enableHaptics,
                            onRetry = onRetry,
                            onClose = onDismissError,
                        )
                    } else {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(20.dp),
                        ) {
                            LiveVoiceAvatarCenterpiece(
                                assistant = assistant,
                                assistantName = assistantName,
                                accentColor = accentColor,
                                avatarScale = animatedAvatarScale,
                                innerHaloScale = animatedInnerHaloScale,
                                outerHaloScale = animatedOuterHaloScale,
                                haloAlpha = animatedHaloAlpha,
                            )

                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(horizontal = 16.dp),
                            ) {
                                Text(
                                    text = assistantName,
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = statusCaption,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (phase == LiveVisualizerPhase.Muted) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else {
                                        accentColor
                                    },
                                    textAlign = TextAlign.Center,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                // Bottom tactile controls dock
                if (!isError) {
                    LiveFullScreenControlsDock(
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
}

@Composable
private fun LiveVoiceAvatarCenterpiece(
    assistant: Assistant,
    assistantName: String,
    accentColor: Color,
    avatarScale: Float,
    innerHaloScale: Float,
    outerHaloScale: Float,
    haloAlpha: Float,
) {
    val avatarDiameter = 140.dp
    Box(
        modifier = Modifier.size(248.dp),
        contentAlignment = Alignment.Center,
    ) {
        // Outer concentric translucent halo ring
        Box(
            modifier = Modifier
                .size(avatarDiameter)
                .graphicsLayer {
                    scaleX = outerHaloScale
                    scaleY = outerHaloScale
                }
                .clip(AppShapes.ButtonPill)
                .background(accentColor.copy(alpha = (haloAlpha * 0.45f).coerceIn(0.03f, 0.24f))),
        )

        // Inner concentric translucent halo ring
        Box(
            modifier = Modifier
                .size(avatarDiameter)
                .graphicsLayer {
                    scaleX = innerHaloScale
                    scaleY = innerHaloScale
                }
                .clip(AppShapes.ButtonPill)
                .background(accentColor.copy(alpha = (haloAlpha * 0.78f).coerceIn(0.06f, 0.34f))),
        )

        // Audio-reactive Assistant Avatar reusing FLIT's UIAvatar
        Surface(
            modifier = Modifier
                .size(avatarDiameter)
                .graphicsLayer {
                    scaleX = avatarScale
                    scaleY = avatarScale
                }
                .border(
                    width = 2.dp,
                    color = accentColor.copy(alpha = (0.30f + haloAlpha).coerceIn(0.25f, 0.85f)),
                    shape = AppShapes.ButtonPill,
                ),
            shape = AppShapes.ButtonPill,
            shadowElevation = 10.dp,
            tonalElevation = 4.dp,
            color = MaterialTheme.colorScheme.secondaryContainer,
        ) {
            UIAvatar(
                name = assistantName,
                value = assistant.avatar,
                modifier = Modifier.fillMaxSize(),
                loading = false,
            )
        }
    }
}

@Composable
private fun LiveFullScreenErrorCard(
    errorMessage: String,
    enableHaptics: Boolean,
    onRetry: () -> Unit,
    onClose: () -> Unit,
) {
    val haptics = rememberPremiumHaptics(enabled = enableHaptics)

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 360.dp),
        shape = AppShapes.CardLarge,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.38f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Surface(
                shape = AppShapes.ButtonPill,
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.size(56.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }

            Text(
                text = errorMessage,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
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
}

@Composable
private fun LiveFullScreenControlsDock(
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
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_dock_mute_bg",
    )
    val muteFg by animateColorAsState(
        targetValue = if (isMuted) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_dock_mute_fg",
    )

    val isSpeakerHighlighted = isSpeakerphoneOn ||
        audioRoute == LiveAudioRoute.SPEAKER ||
        audioRoute == LiveAudioRoute.BLUETOOTH
    val speakerBg by animateColorAsState(
        targetValue = if (isSpeakerHighlighted) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_dock_speaker_bg",
    )
    val speakerFg by animateColorAsState(
        targetValue = if (isSpeakerHighlighted) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_dock_speaker_fg",
    )

    val audioRouteIcon = when (audioRoute) {
        LiveAudioRoute.BLUETOOTH -> Icons.Rounded.BluetoothAudio
        LiveAudioRoute.WIRED_HEADSET -> Icons.Rounded.Headset
        LiveAudioRoute.SPEAKER -> Icons.AutoMirrored.Rounded.VolumeUp
        LiveAudioRoute.EARPIECE,
        LiveAudioRoute.UNKNOWN -> if (isSpeakerphoneOn) Icons.AutoMirrored.Rounded.VolumeUp else Icons.Rounded.Hearing
    }
    val audioRouteLabel = when (audioRoute) {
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
    val muteLabel = stringResource(
        if (isMuted) R.string.live_call_action_unmute else R.string.live_call_action_mute
    )
    val hangUpLabel = stringResource(R.string.live_call_action_hang_up)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 16.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.Top,
    ) {
        LiveLabeledControlButton(
            icon = if (isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
            label = muteLabel,
            containerColor = muteBg,
            contentColor = muteFg,
            enabled = !isEnding,
            onClick = {
                haptics.perform(HapticPattern.Pop)
                onToggleMute()
            },
        )

        LiveLabeledControlButton(
            icon = audioRouteIcon,
            label = audioRouteLabel,
            containerColor = speakerBg,
            contentColor = speakerFg,
            enabled = !isEnding,
            onClick = {
                haptics.perform(HapticPattern.Pop)
                onToggleSpeakerphone()
            },
        )

        LiveLabeledControlButton(
            icon = Icons.Rounded.CallEnd,
            label = hangUpLabel,
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
            enabled = !isEnding,
            onClick = {
                haptics.perform(HapticPattern.Thud)
                onHangUp()
            },
        )
    }
}

@Composable
private fun LiveLabeledControlButton(
    icon: ImageVector,
    label: String,
    containerColor: Color,
    contentColor: Color,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LiveFidgetIconButton(
            icon = icon,
            contentDescription = label,
            containerColor = containerColor,
            contentColor = contentColor,
            size = 64.dp,
            iconSize = 26.dp,
            enabled = enabled,
            onClick = onClick,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun LiveCallCompactBar(
    state: LiveSessionState,
    assistant: Assistant,
    assistantName: String,
    enableHaptics: Boolean,
    onReturnToVoice: () -> Unit,
    onToggleMute: () -> Unit,
    onHangUp: () -> Unit,
) {
    val haptics = rememberPremiumHaptics(enabled = enableHaptics)
    val returnInteractionSource = remember { MutableInteractionSource() }
    val isReturnPressed by returnInteractionSource.collectIsPressedAsState()
    val returnScale by animateFloatAsState(
        targetValue = if (isReturnPressed) 0.96f else 1f,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 400f),
        label = "live_compact_bar_scale",
    )

    val muteBg by animateColorAsState(
        targetValue = if (state.isMuted) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_compact_mute_bg",
    )
    val muteFg by animateColorAsState(
        targetValue = if (state.isMuted) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_compact_mute_fg",
    )

    val returnDescription = stringResource(R.string.live_call_action_return_to_voice)

    Surface(
        modifier = Modifier
            .widthIn(max = 420.dp)
            .graphicsLayer {
                scaleX = returnScale
                scaleY = returnScale
            },
        shape = AppShapes.ButtonPill,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.30f)),
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .clip(AppShapes.ButtonPill)
                    .semantics {
                        role = Role.Button
                        contentDescription = returnDescription
                    }
                    .clickable(
                        interactionSource = returnInteractionSource,
                        indication = null,
                        onClick = {
                            haptics.perform(HapticPattern.Pop)
                            onReturnToVoice()
                        },
                    )
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                LiveStatusPulseDot(status = state.status)
                UIAvatar(
                    name = assistantName,
                    value = assistant.avatar,
                    modifier = Modifier.size(26.dp),
                    loading = false,
                )
                LiveStatusText(
                    status = state.status,
                    connectedAtMillis = state.connectedAtMillis,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            LiveFidgetCompactPillButton(
                text = returnDescription,
                icon = Icons.Rounded.GraphicEq,
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                height = 34.dp,
                horizontalPadding = 10.dp,
                iconSize = 16.dp,
                onClick = {
                    haptics.perform(HapticPattern.Pop)
                    onReturnToVoice()
                },
            )

            LiveFidgetIconButton(
                icon = if (state.isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                contentDescription = stringResource(
                    if (state.isMuted) R.string.live_call_action_unmute else R.string.live_call_action_mute
                ),
                containerColor = muteBg,
                contentColor = muteFg,
                size = 34.dp,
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
                size = 34.dp,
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
                overflow = TextOverflow.Ellipsis,
            )
        }
        LiveCallStatus.Reconnecting -> {
            Text(
                text = stringResource(R.string.live_call_status_reconnecting),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        LiveCallStatus.Ending -> {
            Text(
                text = stringResource(R.string.live_call_status_ending),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        LiveCallStatus.Error -> {
            Text(
                text = stringResource(R.string.live_call_status_error),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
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
        overflow = TextOverflow.Ellipsis,
    )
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
private fun LiveFidgetCompactPillButton(
    text: String,
    icon: ImageVector,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    height: Dp = 38.dp,
    horizontalPadding: Dp = 14.dp,
    iconSize: Dp = 18.dp,
    border: BorderStroke? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.85f else 1f,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 400f),
        label = "live_compact_pill_scale",
    )

    Surface(
        modifier = modifier
            .height(height)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (enabled) 1f else 0.5f
            }
            .clip(AppShapes.ButtonPill)
            .semantics {
                role = Role.Button
                contentDescription = text
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            ),
        shape = AppShapes.ButtonPill,
        color = containerColor,
        border = border,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = horizontalPadding),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(iconSize),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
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
