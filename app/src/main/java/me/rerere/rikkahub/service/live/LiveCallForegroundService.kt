package me.rerere.rikkahub.service.live

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import me.rerere.rikkahub.R
import me.rerere.rikkahub.RouteActivity

private const val TAG = "LiveCallFgs"

/**
 * User actions triggered from the ongoing live voice call notification.
 */
enum class LiveCallServiceAction {
    TOGGLE_MUTE,
    HANG_UP,
}

/**
 * Microphone foreground service keeping real-time Gemini Live voice calls alive across
 * backgrounding and screen lock on Android 12–16 (targetSdk 36).
 *
 * All user-facing notification strings can be supplied via Intent extras by the caller
 * (with sensible fallback defaults) so localization stays centralized in the session layer.
 */
class LiveCallForegroundService : Service() {

    private var currentTitle: String = DEFAULT_TITLE
    private var currentContent: String = DEFAULT_CONTENT
    private var currentIsMuted: Boolean = false
    private var currentMuteActionLabel: String = DEFAULT_MUTE_ACTION_LABEL
    private var currentUnmuteActionLabel: String = DEFAULT_UNMUTE_ACTION_LABEL
    private var currentHangUpActionLabel: String = DEFAULT_HANG_UP_ACTION_LABEL
    private var currentChannelName: String = DEFAULT_CHANNEL_NAME
    private var currentConversationId: String? = null
    private var isForeground: Boolean = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == null) {
            // Mirror KeepAliveService's null-intent restart hardening for Android 14–16:
            // satisfy startForeground() quickly only when RECORD_AUDIO is still granted,
            // then tear down immediately instead of resurrecting a dead voice call.
            if (hasRecordAudioPermission(this)) {
                startForegroundCompat(buildNotification())
            }
            stopAll()
            return START_NOT_STICKY
        }

        when (action) {
            ACTION_START -> {
                if (!hasRecordAudioPermission(this)) {
                    Log.w(TAG, "RECORD_AUDIO not granted; refusing to start microphone FGS")
                    stopAll()
                    return START_NOT_STICKY
                }
                applyExtras(intent, resetMissingToDefaults = true)
                if (!startForegroundCompat(buildNotification())) {
                    stopAll()
                }
            }

            ACTION_UPDATE -> {
                if (!hasRecordAudioPermission(this)) {
                    Log.w(TAG, "RECORD_AUDIO revoked; stopping microphone FGS")
                    stopAll()
                    return START_NOT_STICKY
                }
                applyExtras(intent, resetMissingToDefaults = false)
                if (!updateOrStartForegroundNotification()) {
                    stopAll()
                }
            }

            ACTION_TOGGLE_MUTE -> {
                _actions.tryEmit(LiveCallServiceAction.TOGGLE_MUTE)
                if (!hasRecordAudioPermission(this)) {
                    stopAll()
                    return START_NOT_STICKY
                }
                currentIsMuted = !currentIsMuted
                if (!updateOrStartForegroundNotification()) {
                    stopAll()
                }
            }

            ACTION_HANG_UP -> {
                _actions.tryEmit(LiveCallServiceAction.HANG_UP)
                stopAll()
            }

            ACTION_STOP -> {
                stopAll()
            }

            else -> {
                stopAll()
            }
        }

        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Microphone foreground service timed out (fgsType=$fgsType)")
        _actions.tryEmit(LiveCallServiceAction.HANG_UP)
        stopAll()
    }

    override fun onDestroy() {
        _isRunning.value = false
        if (isForeground) {
            runCatching {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            }
            isForeground = false
        }
        super.onDestroy()
    }

    private fun applyExtras(intent: Intent, resetMissingToDefaults: Boolean) {
        fun resolveStringExtra(key: String, current: String, default: String): String {
            val provided = intent.getStringExtra(key)?.takeIf { it.isNotBlank() }
            return when {
                provided != null -> provided
                resetMissingToDefaults -> default
                else -> current
            }
        }

        currentTitle = resolveStringExtra(EXTRA_TITLE, currentTitle, DEFAULT_TITLE)
        currentContent = resolveStringExtra(EXTRA_CONTENT, currentContent, DEFAULT_CONTENT)
        currentMuteActionLabel = resolveStringExtra(
            EXTRA_MUTE_ACTION_LABEL,
            currentMuteActionLabel,
            DEFAULT_MUTE_ACTION_LABEL,
        )
        currentUnmuteActionLabel = resolveStringExtra(
            EXTRA_UNMUTE_ACTION_LABEL,
            currentUnmuteActionLabel,
            DEFAULT_UNMUTE_ACTION_LABEL,
        )
        currentHangUpActionLabel = resolveStringExtra(
            EXTRA_HANG_UP_ACTION_LABEL,
            currentHangUpActionLabel,
            DEFAULT_HANG_UP_ACTION_LABEL,
        )
        currentChannelName = resolveStringExtra(
            EXTRA_CHANNEL_NAME,
            currentChannelName,
            DEFAULT_CHANNEL_NAME,
        )

        if (intent.hasExtra(EXTRA_IS_MUTED)) {
            currentIsMuted = intent.getBooleanExtra(EXTRA_IS_MUTED, false)
        } else if (resetMissingToDefaults) {
            currentIsMuted = false
        }

        if (intent.hasExtra(EXTRA_CONVERSATION_ID)) {
            currentConversationId = intent.getStringExtra(EXTRA_CONVERSATION_ID)
        } else if (resetMissingToDefaults) {
            currentConversationId = null
        }
    }

    private fun ensureNotificationChannel() {
        val notificationManager = NotificationManagerCompat.from(this)
        val channel = NotificationChannelCompat
            .Builder(NOTIFICATION_CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(currentChannelName)
            .setVibrationEnabled(false)
            .setShowBadge(false)
            .build()
        notificationManager.createNotificationChannel(channel)
    }

    @SuppressLint("MissingPermission")
    private fun updateOrStartForegroundNotification(): Boolean {
        val notification = buildNotification()
        if (isForeground) {
            runCatching {
                ensureNotificationChannel()
                NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification)
            }.onFailure {
                Log.w(TAG, "Failed to refresh live call notification while in foreground", it)
            }
            return true
        }
        return startForegroundCompat(notification)
    }

    private fun startForegroundCompat(notification: Notification): Boolean {
        if (!hasRecordAudioPermission(this)) {
            return false
        }
        return try {
            ensureNotificationChannel()
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
            isForeground = true
            _isRunning.value = true
            true
        } catch (t: Throwable) {
            Log.e(TAG, "startForegroundCompat(microphone) failed: ${t.message}", t)
            false
        }
    }

    private fun stopAll() {
        _isRunning.value = false
        if (isForeground) {
            runCatching {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            }
            isForeground = false
        }
        runCatching {
            NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID)
        }
        stopSelf()
    }

    private fun buildNotification(): Notification {
        val muteButtonLabel = if (currentIsMuted) {
            currentUnmuteActionLabel
        } else {
            currentMuteActionLabel
        }
        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(currentTitle)
            .setContentText(currentContent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(contentPendingIntent())
            .addAction(
                0,
                muteButtonLabel,
                serviceActionPendingIntent(ACTION_TOGGLE_MUTE, REQUEST_CODE_TOGGLE_MUTE),
            )
            .addAction(
                0,
                currentHangUpActionLabel,
                serviceActionPendingIntent(ACTION_HANG_UP, REQUEST_CODE_HANG_UP),
            )
            .build()
    }

    private fun contentPendingIntent(): PendingIntent {
        val intent = Intent(this, RouteActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            currentConversationId?.let { putExtra(EXTRA_CONVERSATION_ID, it) }
        }
        return PendingIntent.getActivity(
            this,
            REQUEST_CODE_OPEN_APP,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun serviceActionPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, LiveCallForegroundService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    companion object {
        const val NOTIFICATION_CHANNEL_ID = "live_voice_call"
        const val NOTIFICATION_ID = 0x4C56 // "LV"

        const val ACTION_START = "me.rerere.rikkahub.action.LIVE_CALL_START"
        const val ACTION_UPDATE = "me.rerere.rikkahub.action.LIVE_CALL_UPDATE"
        const val ACTION_STOP = "me.rerere.rikkahub.action.LIVE_CALL_STOP"
        const val ACTION_TOGGLE_MUTE = "me.rerere.rikkahub.action.LIVE_CALL_TOGGLE_MUTE"
        const val ACTION_HANG_UP = "me.rerere.rikkahub.action.LIVE_CALL_HANG_UP"

        const val EXTRA_TITLE = "live_call_title"
        const val EXTRA_CONTENT = "live_call_content"
        const val EXTRA_IS_MUTED = "live_call_is_muted"
        const val EXTRA_MUTE_ACTION_LABEL = "live_call_mute_action_label"
        const val EXTRA_UNMUTE_ACTION_LABEL = "live_call_unmute_action_label"
        const val EXTRA_HANG_UP_ACTION_LABEL = "live_call_hang_up_action_label"
        const val EXTRA_CHANNEL_NAME = "live_call_channel_name"
        const val EXTRA_CONVERSATION_ID = "live_call_conversation_id"

        private const val DEFAULT_TITLE = "Voice Call"
        private const val DEFAULT_CONTENT = "Connected"
        private const val DEFAULT_MUTE_ACTION_LABEL = "Mute"
        private const val DEFAULT_UNMUTE_ACTION_LABEL = "Unmute"
        private const val DEFAULT_HANG_UP_ACTION_LABEL = "Hang up"
        private const val DEFAULT_CHANNEL_NAME = "Live Voice Call"

        private const val REQUEST_CODE_OPEN_APP = 0x4C5601
        private const val REQUEST_CODE_TOGGLE_MUTE = 0x4C5602
        private const val REQUEST_CODE_HANG_UP = 0x4C5603

        private val _actions = MutableSharedFlow<LiveCallServiceAction>(
            extraBufferCapacity = 16,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )

        /** Stream of notification button actions observed by the live session coordinator. */
        val actions: SharedFlow<LiveCallServiceAction> = _actions.asSharedFlow()

        private val _isRunning = MutableStateFlow(false)

        /** True while the microphone foreground service is actively running in the foreground. */
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        fun hasRecordAudioPermission(context: Context): Boolean {
            return ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
        }

        /**
         * Starts the microphone foreground service if `RECORD_AUDIO` permission is granted.
         * Returns `true` if the start request was dispatched, `false` if permission is missing or start failed.
         */
        fun start(
            context: Context,
            title: String = DEFAULT_TITLE,
            content: String = DEFAULT_CONTENT,
            isMuted: Boolean = false,
            muteActionLabel: String = DEFAULT_MUTE_ACTION_LABEL,
            unmuteActionLabel: String = DEFAULT_UNMUTE_ACTION_LABEL,
            hangUpActionLabel: String = DEFAULT_HANG_UP_ACTION_LABEL,
            channelName: String = DEFAULT_CHANNEL_NAME,
            conversationId: String? = null,
        ): Boolean {
            if (!hasRecordAudioPermission(context)) {
                Log.w(TAG, "Cannot start LiveCallForegroundService without RECORD_AUDIO permission")
                return false
            }
            val intent = Intent(context, LiveCallForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_CONTENT, content)
                putExtra(EXTRA_IS_MUTED, isMuted)
                putExtra(EXTRA_MUTE_ACTION_LABEL, muteActionLabel)
                putExtra(EXTRA_UNMUTE_ACTION_LABEL, unmuteActionLabel)
                putExtra(EXTRA_HANG_UP_ACTION_LABEL, hangUpActionLabel)
                putExtra(EXTRA_CHANNEL_NAME, channelName)
                if (conversationId != null) {
                    putExtra(EXTRA_CONVERSATION_ID, conversationId)
                }
            }
            return runCatching {
                ContextCompat.startForegroundService(context, intent)
                true
            }.onFailure {
                Log.e(TAG, "Failed to start LiveCallForegroundService", it)
            }.getOrDefault(false)
        }

        /**
         * Updates the ongoing live call notification when the service is active.
         */
        fun update(
            context: Context,
            title: String? = null,
            content: String? = null,
            isMuted: Boolean? = null,
            muteActionLabel: String? = null,
            unmuteActionLabel: String? = null,
            hangUpActionLabel: String? = null,
            channelName: String? = null,
            conversationId: String? = null,
        ) {
            if (!_isRunning.value || !hasRecordAudioPermission(context)) return
            val intent = Intent(context, LiveCallForegroundService::class.java).apply {
                action = ACTION_UPDATE
                if (title != null) putExtra(EXTRA_TITLE, title)
                if (content != null) putExtra(EXTRA_CONTENT, content)
                if (isMuted != null) putExtra(EXTRA_IS_MUTED, isMuted)
                if (muteActionLabel != null) putExtra(EXTRA_MUTE_ACTION_LABEL, muteActionLabel)
                if (unmuteActionLabel != null) putExtra(EXTRA_UNMUTE_ACTION_LABEL, unmuteActionLabel)
                if (hangUpActionLabel != null) putExtra(EXTRA_HANG_UP_ACTION_LABEL, hangUpActionLabel)
                if (channelName != null) putExtra(EXTRA_CHANNEL_NAME, channelName)
                if (conversationId != null) putExtra(EXTRA_CONVERSATION_ID, conversationId)
            }
            runCatching {
                context.startService(intent)
            }.onFailure {
                Log.w(TAG, "Failed to update LiveCallForegroundService", it)
            }
        }

        /**
         * Stops the microphone foreground service safely from either foreground or background.
         */
        fun stop(context: Context) {
            val stopIntent = Intent(context, LiveCallForegroundService::class.java)
                .setAction(ACTION_STOP)
            val sent = runCatching {
                context.startService(stopIntent)
                true
            }.getOrDefault(false)
            if (!sent) {
                runCatching {
                    context.stopService(Intent(context, LiveCallForegroundService::class.java))
                }
            }
        }
    }
}
