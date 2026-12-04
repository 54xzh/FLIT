package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import me.rerere.rikkahub.ui.hooks.rememberAmoledDarkMode
import me.rerere.rikkahub.ui.hooks.rememberPremiumHaptics
import me.rerere.rikkahub.ui.theme.LocalDarkMode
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
)

private const val LIVE_AVATAR_NOISE_FLOOR = 0.02f
private const val LIVE_AVATAR_MAX_SCALE_BOOST = 0.22f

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
 * Maps live voice session energy levels into avatar scale targets.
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
        LiveCallStatus.Ending,
        LiveCallStatus.Error -> LiveAvatarScaleMetrics(
            activeEnergy = 0f,
            avatarScale = 1f,
        )

        LiveCallStatus.Connecting,
        LiveCallStatus.Reconnecting -> {
            val pulse = sanitizeLevel(connectingPulse)
            val energy = pulse * 0.28f
            LiveAvatarScaleMetrics(
                activeEnergy = energy,
                avatarScale = 1f + energy * 0.16f,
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
            LiveAvatarScaleMetrics(
                activeEnergy = energy,
                avatarScale = 1f + energy * LIVE_AVATAR_MAX_SCALE_BOOST,
            )
        }
    }
}

/**
 * Native Material 3 TopAppBar action button for starting or returning to a Live Voice Call.
 * Matches adjacent ChatPage TopBar IconButtons and BackButton's 0.85f physics-spring press scale.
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
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "topbar_live_call_press_scale",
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

    IconButton(
        onClick = onClick,
        modifier = modifier.graphicsLayer {
            scaleX = pressScale
            scaleY = pressScale
        },
        interactionSource = interactionSource,
    ) {
        Icon(
            imageVector = Icons.Rounded.GraphicEq,
            contentDescription = actionDescription,
            tint = contentColor,
        )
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

    // Compact active-call bar below TopAppBar while viewing the conversation
    AnimatedVisibility(
        visible = overlayMode == LiveCallOverlayMode.CompactBar,
        modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(top = compactBarTopOffset + 4.dp, start = 16.dp, end = 16.dp),
        enter = fadeIn(spring(dampingRatio = 0.6f, stiffness = 300f)) +
            scaleIn(
                initialScale = 0.94f,
                animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
            ) +
            slideInVertically(
                initialOffsetY = { -it / 2 },
                animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
            ),
        exit = fadeOut(spring(dampingRatio = 0.6f, stiffness = 300f)) +
            scaleOut(
                targetScale = 0.94f,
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

    // Physics-spring breathing pulse while connecting / reconnecting
    val connectingPulse = remember { Animatable(0f) }
    val isConnecting = state.status == LiveCallStatus.Connecting ||
        state.status == LiveCallStatus.Reconnecting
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

    val backgroundBlockerInteraction = remember { MutableInteractionSource() }
    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = backgroundBlockerInteraction,
                indication = null,
                onClick = {},
            ),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                navigationIcon = {
                    LiveTopBarIconButton(
                        icon = if (isError) Icons.Rounded.Close else Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(
                            if (isError) R.string.live_call_action_close else R.string.back
                        ),
                        onClick = {
                            haptics.perform(HapticPattern.Pop)
                            if (isError) onDismissError() else onSwitchToChat()
                        },
                    )
                },
                title = {
                    Column {
                        Text(
                            text = assistantName,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = modelDisplayName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        if (isError) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 24.dp),
                contentAlignment = Alignment.Center,
            ) {
                LiveFullScreenErrorCard(
                    errorMessage = state.errorMessage
                        ?: stringResource(R.string.live_call_error_generic),
                    enableHaptics = enableHaptics,
                    onRetry = onRetry,
                    onClose = onDismissError,
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 24.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        LiveVoiceAvatarCenterpiece(
                            assistant = assistant,
                            assistantName = assistantName,
                            avatarScale = animatedAvatarScale,
                        )

                        LiveFullScreenStatusLine(
                            status = state.status,
                            isMuted = state.isMuted,
                            connectedAtMillis = state.connectedAtMillis,
                            isOtherConversation = isOtherConversation && state.isSessionRunning,
                        )
                    }
                }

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

@Composable
private fun LiveTopBarIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.85f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_topbar_icon_scale",
    )

    IconButton(
        onClick = onClick,
        modifier = modifier.graphicsLayer {
            scaleX = scale
            scaleY = scale
        },
        interactionSource = interactionSource,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
        )
    }
}

@Composable
private fun LiveVoiceAvatarCenterpiece(
    assistant: Assistant,
    assistantName: String,
    avatarScale: Float,
) {
    val avatarDiameter = 140.dp
    // Reserve layout headroom for peak audio-reactive scale without shifting surrounding text
    Box(
        modifier = Modifier.size(184.dp),
        contentAlignment = Alignment.Center,
    ) {
        UIAvatar(
            name = assistantName,
            value = assistant.avatar,
            modifier = Modifier
                .size(avatarDiameter)
                .graphicsLayer {
                    scaleX = avatarScale
                    scaleY = avatarScale
                }
                .clip(AppShapes.Avatar),
            loading = false,
        )
    }
}

@Composable
private fun LiveFullScreenStatusLine(
    status: LiveCallStatus,
    isMuted: Boolean,
    connectedAtMillis: Long?,
    isOtherConversation: Boolean,
) {
    val elapsedMillis = rememberLiveElapsedMillis(
        isActive = status == LiveCallStatus.Active,
        connectedAtMillis = connectedAtMillis,
    )
    val baseStatus = when (status) {
        LiveCallStatus.Active -> if (isMuted) {
            stringResource(R.string.notification_live_call_muted)
        } else {
            formatLiveCallDuration(elapsedMillis)
        }
        LiveCallStatus.Connecting -> stringResource(R.string.live_call_status_connecting)
        LiveCallStatus.Reconnecting -> stringResource(R.string.live_call_status_reconnecting)
        LiveCallStatus.Ending -> stringResource(R.string.live_call_status_ending)
        LiveCallStatus.Error -> stringResource(R.string.live_call_status_error)
        LiveCallStatus.Idle -> ""
    }
    val text = if (isOtherConversation && baseStatus.isNotEmpty()) {
        "$baseStatus · ${stringResource(R.string.live_call_other_conversation)}"
    } else {
        baseStatus
    }

    Text(
        text = text,
        // Tabular digits keep the centered timer from jittering sideways every second
        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
}

@Composable
private fun LiveFullScreenErrorCard(
    errorMessage: String,
    enableHaptics: Boolean,
    onRetry: () -> Unit,
    onClose: () -> Unit,
) {
    val haptics = rememberPremiumHaptics(enabled = enableHaptics)
    val closeInteraction = remember { MutableInteractionSource() }
    val closePressed by closeInteraction.collectIsPressedAsState()
    val closeScale by animateFloatAsState(
        targetValue = if (closePressed) 0.85f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_error_close_scale",
    )
    val retryInteraction = remember { MutableInteractionSource() }
    val retryPressed by retryInteraction.collectIsPressedAsState()
    val retryScale by animateFloatAsState(
        targetValue = if (retryPressed) 0.85f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_error_retry_scale",
    )

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 400.dp),
        shape = AppShapes.CardMedium,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(24.dp),
                )
                Text(
                    text = stringResource(R.string.live_call_status_error),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = {
                        haptics.perform(HapticPattern.Pop)
                        onClose()
                    },
                    interactionSource = closeInteraction,
                    modifier = Modifier.graphicsLayer {
                        scaleX = closeScale
                        scaleY = closeScale
                    },
                ) {
                    Text(stringResource(R.string.live_call_action_close))
                }
                Button(
                    onClick = {
                        haptics.perform(HapticPattern.Pop)
                        onRetry()
                    },
                    interactionSource = retryInteraction,
                    modifier = Modifier.graphicsLayer {
                        scaleX = retryScale
                        scaleY = retryScale
                    },
                ) {
                    Text(stringResource(R.string.live_call_action_retry))
                }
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
            .padding(bottom = 24.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.Top,
    ) {
        LiveLabeledControlButton(
            icon = if (isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
            label = muteLabel,
            containerColor = muteBg,
            contentColor = muteFg,
            filled = false,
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
            filled = false,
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
            filled = true,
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
    filled: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.85f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_control_btn_scale",
    )
    val buttonModifier = Modifier
        .size(60.dp)
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (filled) {
            FilledIconButton(
                onClick = onClick,
                modifier = buttonModifier,
                enabled = enabled,
                shape = AppShapes.ButtonPill,
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = containerColor,
                    contentColor = contentColor,
                ),
                interactionSource = interactionSource,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    modifier = Modifier.size(24.dp),
                )
            }
        } else {
            FilledTonalIconButton(
                onClick = onClick,
                modifier = buttonModifier,
                enabled = enabled,
                shape = AppShapes.ButtonPill,
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = containerColor,
                    contentColor = contentColor,
                ),
                interactionSource = interactionSource,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    modifier = Modifier.size(24.dp),
                )
            }
        }

        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Short floating call capsule shown on top of the conversation while a Live call runs:
 * assistant avatar (gently reacting to voice energy) + call status, followed by mute and hang-up.
 * Tapping the avatar/status area returns to the full-screen voice view.
 */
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
    val isEnding = state.status == LiveCallStatus.Ending
    val amoledMode by rememberAmoledDarkMode()
    val isAmoled = amoledMode && LocalDarkMode.current

    val elapsedMillis = rememberLiveElapsedMillis(
        isActive = state.status == LiveCallStatus.Active,
        connectedAtMillis = state.connectedAtMillis,
    )
    // 静音状态已由麦克风按钮的红色底表达，这里始终保留通话时长
    val statusText = when (state.status) {
        LiveCallStatus.Active -> formatLiveCallDuration(elapsedMillis)
        LiveCallStatus.Connecting -> stringResource(R.string.live_call_status_connecting)
        LiveCallStatus.Reconnecting -> stringResource(R.string.live_call_status_reconnecting)
        LiveCallStatus.Ending -> stringResource(R.string.live_call_status_ending)
        LiveCallStatus.Error -> stringResource(R.string.live_call_status_error)
        LiveCallStatus.Idle -> ""
    }
    val statusColor by animateColorAsState(
        targetValue = when (state.status) {
            LiveCallStatus.Active -> MaterialTheme.colorScheme.onSurface
            LiveCallStatus.Error -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_capsule_status_color",
    )

    // 头像随说话能量轻微起伏，幅度比全屏小，保证不撑出胶囊
    val avatarMetrics = resolveLiveAvatarScaleMetrics(state)
    val avatarScale by animateFloatAsState(
        targetValue = 1f + avatarMetrics.activeEnergy * 0.12f,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 400f),
        label = "live_capsule_avatar_scale",
    )

    val returnInteractionSource = remember { MutableInteractionSource() }
    val returnPressed by returnInteractionSource.collectIsPressedAsState()
    val returnScale by animateFloatAsState(
        targetValue = if (returnPressed) 0.94f else 1f,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 400f),
        label = "live_capsule_scale",
    )

    val muteInteractionSource = remember { MutableInteractionSource() }
    val mutePressed by muteInteractionSource.collectIsPressedAsState()
    val muteScale by animateFloatAsState(
        targetValue = if (mutePressed && !isEnding) 0.85f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_capsule_mute_scale",
    )
    val muteContainer by animateColorAsState(
        targetValue = if (state.isMuted) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            Color.Transparent
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_capsule_mute_bg",
    )
    val muteContent by animateColorAsState(
        targetValue = if (state.isMuted) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_capsule_mute_fg",
    )

    val hangUpInteractionSource = remember { MutableInteractionSource() }
    val hangUpPressed by hangUpInteractionSource.collectIsPressedAsState()
    val hangUpScale by animateFloatAsState(
        targetValue = if (hangUpPressed && !isEnding) 0.85f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
        label = "live_capsule_hangup_scale",
    )

    val returnDescription = stringResource(R.string.live_call_action_return_to_voice)
    val muteDescription = stringResource(
        if (state.isMuted) R.string.live_call_action_unmute else R.string.live_call_action_mute
    )
    val hangUpDescription = stringResource(R.string.live_call_action_hang_up)

    // 与悬浮输入框同一套材质：surfaceContainerHigh + 色调抬升，AMOLED 下纯黑
    Surface(
        modifier = Modifier.graphicsLayer {
            scaleX = returnScale
            scaleY = returnScale
        },
        shape = AppShapes.ButtonPill,
        color = if (isAmoled) Color.Black else MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = if (isAmoled) 0.dp else 6.dp,
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier
                .animateContentSize(spring(dampingRatio = 0.6f, stiffness = 300f))
                .padding(4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier
                    .clip(AppShapes.ButtonPill)
                    .semantics(mergeDescendants = true) {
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
                    .padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                UIAvatar(
                    name = assistantName,
                    value = assistant.avatar,
                    modifier = Modifier
                        .size(32.dp)
                        .graphicsLayer {
                            scaleX = avatarScale
                            scaleY = avatarScale
                        }
                        .clip(AppShapes.Avatar),
                    loading = false,
                )
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = FontWeight.Medium,
                        fontFeatureSettings = "tnum",
                    ),
                    color = statusColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 160.dp),
                )
            }

            FilledTonalIconButton(
                onClick = {
                    haptics.perform(HapticPattern.Pop)
                    onToggleMute()
                },
                enabled = !isEnding,
                modifier = Modifier
                    .size(32.dp)
                    .graphicsLayer {
                        scaleX = muteScale
                        scaleY = muteScale
                    },
                shape = AppShapes.ButtonPill,
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = muteContainer,
                    contentColor = muteContent,
                ),
                interactionSource = muteInteractionSource,
            ) {
                Icon(
                    imageVector = if (state.isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                    contentDescription = muteDescription,
                    modifier = Modifier.size(18.dp),
                )
            }

            FilledIconButton(
                onClick = {
                    haptics.perform(HapticPattern.Thud)
                    onHangUp()
                },
                enabled = !isEnding,
                modifier = Modifier
                    .size(32.dp)
                    .graphicsLayer {
                        scaleX = hangUpScale
                        scaleY = hangUpScale
                    },
                shape = AppShapes.ButtonPill,
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
                interactionSource = hangUpInteractionSource,
            ) {
                Icon(
                    imageVector = Icons.Rounded.CallEnd,
                    contentDescription = hangUpDescription,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun rememberLiveElapsedMillis(
    isActive: Boolean,
    connectedAtMillis: Long?,
): Long {
    var elapsedMillis by remember(isActive, connectedAtMillis) {
        mutableLongStateOf(
            if (isActive && connectedAtMillis != null) {
                (System.currentTimeMillis() - connectedAtMillis).coerceAtLeast(0L)
            } else {
                0L
            }
        )
    }

    LaunchedEffect(isActive, connectedAtMillis) {
        if (!isActive) return@LaunchedEffect
        val start = connectedAtMillis ?: System.currentTimeMillis()
        while (true) {
            elapsedMillis = (System.currentTimeMillis() - start).coerceAtLeast(0L)
            delay(1000L)
        }
    }

    return elapsedMillis
}
