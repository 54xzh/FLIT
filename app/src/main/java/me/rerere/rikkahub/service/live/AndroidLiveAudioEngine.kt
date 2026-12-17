package me.rerere.rikkahub.service.live

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

private const val TAG = "AndroidLiveAudioEngine"

/**
 * Android API 31+ full-duplex real-time PCM audio engine for Gemini Live voice calls.
 *
 * Uses [MediaRecorder.AudioSource.VOICE_COMMUNICATION] + hardware [AcousticEchoCanceler] &
 * [NoiseSuppressor] for capture, [AudioTrack] (`USAGE_VOICE_COMMUNICATION`, low-latency when
 * supported) for 24 kHz playback, and [AudioManager.setCommunicationDevice] for speaker routing.
 */
class AndroidLiveAudioEngine(
    context: Context,
    override val config: LiveAudioConfig = LiveAudioConfig.Default,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : LiveAudioEngine {

    private val appContext: Context = context.applicationContext
    private val audioManager: AudioManager? = appContext.getSystemService(AudioManager::class.java)

    private val _state = MutableStateFlow(LiveAudioEngineState())
    override val state: StateFlow<LiveAudioEngineState> = _state.asStateFlow()

    private val lifecycleMutex = Mutex()
    private val sessionLock = Any()
    private val startEpoch = AtomicLong(0L)
    private val isMutedRef = AtomicBoolean(false)
    private val desiredSpeakerphoneRef = AtomicBoolean(false)

    @Volatile
    private var activeSession: ActiveAudioSession? = null

    @Volatile
    private var pendingTeardownJob: Job? = null

    private val cleanupScope = CoroutineScope(
        SupervisorJob() + ioDispatcher + CoroutineName("LiveAudioCleanup")
    )

    private val directExecutor = Executor { runnable -> runnable.run() }

    private val communicationDeviceListener =
        AudioManager.OnCommunicationDeviceChangedListener { device ->
            syncRouteStateFromDevice(device)
        }

    override suspend fun start(onAudioCaptured: suspend (ByteArray) -> Unit) {
        verifyRecordAudioPermission()

        val expectedEpoch = startEpoch.incrementAndGet()
        lifecycleMutex.withLock {
            if (startEpoch.get() != expectedEpoch) {
                throw CancellationException("Live audio start cancelled or superseded before lock")
            }
            // Ensure any previous session is fully torn down before opening hardware again,
            // without advancing startEpoch (which would invalidate expectedEpoch).
            if (activeSession != null) {
                stopInternal(advanceEpoch = false)
            }
            pendingTeardownJob?.let { job ->
                runCatching { job.join() }
            }
            if (startEpoch.get() != expectedEpoch) {
                throw CancellationException("Live audio start cancelled or superseded during teardown")
            }

            withContext(ioDispatcher) {
                startLocked(expectedEpoch, onAudioCaptured)
            }
        }
    }

    override suspend fun enqueuePlaybackPcm(pcm24k: ByteArray): Boolean {
        val session = activeSession ?: return false
        if (session.isStopped.get() || pcm24k.isEmpty()) return false
        return session.playbackQueue.enqueue(pcm24k)
    }

    override fun tryEnqueuePlaybackPcm(pcm24k: ByteArray): Boolean {
        val session = activeSession ?: return false
        if (session.isStopped.get() || pcm24k.isEmpty()) return false
        return session.playbackQueue.tryEnqueue(pcm24k)
    }

    override fun flushPlayback() {
        val session = activeSession
        if (session != null && !session.isStopped.get()) {
            session.playbackQueue.flush()
            session.flushAudioTrack()
        }
        _state.update { it.copy(outputLevel = 0f) }
    }

    override fun setMuted(muted: Boolean) {
        isMutedRef.set(muted)
        _state.update { current ->
            current.copy(
                isMuted = muted,
                inputLevel = if (muted) 0f else current.inputLevel,
            )
        }
    }

    override fun setSpeakerphone(enabled: Boolean) {
        desiredSpeakerphoneRef.set(enabled)
        if (activeSession != null) {
            applySpeakerphoneRouting(enabled)
        } else {
            _state.update { current ->
                current.copy(
                    isSpeakerphoneOn = enabled,
                    audioRoute = if (enabled) LiveAudioRoute.SPEAKER else LiveAudioRoute.EARPIECE,
                )
            }
        }
    }

    override fun stop() {
        stopInternal()
    }

    override fun release() {
        stopInternal()
    }

    /**
     * Suspends until any in-flight native teardown from [stop] has completed.
     */
    suspend fun awaitStopped() {
        pendingTeardownJob?.let { job ->
            runCatching { job.join() }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun startLocked(
        expectedEpoch: Long,
        onAudioCaptured: suspend (ByteArray) -> Unit,
    ) {
        verifyRecordAudioPermission()
        if (startEpoch.get() != expectedEpoch || !coroutineContext.isActive) {
            throw CancellationException("Live audio start cancelled before hardware init")
        }

        var focusRequest: AudioFocusRequest? = null
        var audioFocusGranted = false
        var communicationListenerRegistered = false
        var audioRecord: AudioRecord? = null
        var echoCanceler: AcousticEchoCanceler? = null
        var noiseSuppressor: NoiseSuppressor? = null
        var audioTrack: AudioTrack? = null

        try {
            val voiceAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()

            val manager = audioManager
            if (manager != null) {
                val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                    .setAudioAttributes(voiceAttributes)
                    .setWillPauseWhenDucked(false)
                    .setOnAudioFocusChangeListener { focusChange ->
                        handleAudioFocusChange(focusChange)
                    }
                    .build()
                focusRequest = request
                val result = runCatching { manager.requestAudioFocus(request) }.getOrDefault(
                    AudioManager.AUDIOFOCUS_REQUEST_FAILED
                )
                audioFocusGranted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                if (!audioFocusGranted) {
                    Log.w(TAG, "Audio focus request was not granted (result=$result)")
                }

                runCatching {
                    manager.mode = AudioManager.MODE_IN_COMMUNICATION
                }.onFailure {
                    Log.w(TAG, "Failed to switch AudioManager to MODE_IN_COMMUNICATION", it)
                }

                runCatching {
                    manager.addOnCommunicationDeviceChangedListener(
                        directExecutor,
                        communicationDeviceListener,
                    )
                    communicationListenerRegistered = true
                }.onFailure {
                    Log.w(TAG, "Failed to register communication device listener", it)
                }

                applySpeakerphoneRouting(desiredSpeakerphoneRef.get())
            }

            audioRecord = createAudioRecord()
            val sessionId = audioRecord.audioSessionId

            if (config.enableAcousticEchoCanceler && AcousticEchoCanceler.isAvailable()) {
                echoCanceler = runCatching {
                    AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
                }.onFailure {
                    Log.w(TAG, "Failed to attach AcousticEchoCanceler", it)
                }.getOrNull()
            }

            if (config.enableNoiseSuppressor && NoiseSuppressor.isAvailable()) {
                noiseSuppressor = runCatching {
                    NoiseSuppressor.create(sessionId)?.apply { enabled = true }
                }.onFailure {
                    Log.w(TAG, "Failed to attach NoiseSuppressor", it)
                }.getOrNull()
            }

            audioTrack = createAudioTrack(voiceAttributes)

            val playbackQueue = LivePlaybackQueue(capacity = config.playbackQueueCapacity)
            val sessionScope = CoroutineScope(
                SupervisorJob() + ioDispatcher + CoroutineName("LiveAudioSession")
            )

            val session = ActiveAudioSession(
                audioRecord = audioRecord,
                echoCanceler = echoCanceler,
                noiseSuppressor = noiseSuppressor,
                audioTrack = audioTrack,
                playbackQueue = playbackQueue,
                audioFocusRequest = focusRequest,
                communicationListenerRegistered = communicationListenerRegistered,
                sessionScope = sessionScope,
            )

            // Start hardware before launching loops.
            audioRecord.startRecording()
            if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw LiveAudioInitializationException(
                    "AudioRecord failed to enter RECORDSTATE_RECORDING (state=${audioRecord.recordingState})"
                )
            }
            audioTrack.play()

            val currentDevice = runCatching { manager?.communicationDevice }.getOrNull()
            val initialRoute = mapDeviceToRoute(
                device = currentDevice,
                fallbackSpeakerphone = desiredSpeakerphoneRef.get(),
            )
            val initialSpeaker = initialRoute == LiveAudioRoute.SPEAKER

            synchronized(sessionLock) {
                if (startEpoch.get() != expectedEpoch || !coroutineContext.isActive) {
                    throw CancellationException("Live audio start cancelled or superseded by stop()")
                }
                activeSession = session
                _state.update {
                    LiveAudioEngineState(
                        isRunning = true,
                        isMuted = isMutedRef.get(),
                        isSpeakerphoneOn = initialSpeaker,
                        inputLevel = 0f,
                        outputLevel = 0f,
                        audioRoute = initialRoute,
                        hasAudioFocus = audioFocusGranted,
                        echoCancelerActive = echoCanceler?.enabled == true,
                        noiseSuppressorActive = noiseSuppressor?.enabled == true,
                    )
                }
                session.captureJob = sessionScope.launch {
                    runCaptureLoop(session, onAudioCaptured)
                }
                session.playbackJob = sessionScope.launch {
                    runPlaybackLoop(session)
                }
            }
        } catch (t: Throwable) {
            // Roll back any partially acquired resources cleanly.
            runCatching { echoCanceler?.release() }
            runCatching { noiseSuppressor?.release() }
            runCatching { audioRecord?.stop() }
            runCatching { audioRecord?.release() }
            runCatching { audioTrack?.pause() }
            runCatching { audioTrack?.flush() }
            runCatching { audioTrack?.stop() }
            runCatching { audioTrack?.release() }
            restoreSystemAudioState(
                focusRequest = focusRequest,
                unregisterDeviceListener = communicationListenerRegistered,
            )
            if (t is CancellationException || t is LiveAudioPermissionException || t is LiveAudioInitializationException) {
                throw t
            }
            throw LiveAudioInitializationException("Failed to initialize live audio engine: ${t.message}", t)
        }
    }

    private suspend fun runCaptureLoop(
        session: ActiveAudioSession,
        onAudioCaptured: suspend (ByteArray) -> Unit,
    ) {
        val chunkSize = config.inputChunkSizeBytes
        val frameBuffer = ByteArray(chunkSize)
        var offset = 0

        try {
            while (session.sessionScope.isActive && !session.isStopped.get()) {
                val read = session.audioRecord.read(
                    frameBuffer,
                    offset,
                    chunkSize - offset,
                    AudioRecord.READ_BLOCKING,
                )
                if (read < 0) {
                    if (!session.isStopped.get()) {
                        Log.w(TAG, "AudioRecord.read returned error=$read")
                    }
                    break
                }
                if (read == 0) continue

                offset += read
                if (offset < chunkSize) continue
                offset = 0

                if (session.isStopped.get()) break

                if (isMutedRef.get()) {
                    updateInputLevel(0f)
                    if (config.emitSilenceWhenMuted) {
                        val silence = ByteArray(chunkSize)
                        try {
                            onAudioCaptured(silence)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            Log.w(TAG, "onAudioCaptured threw while sending muted silence", t)
                        }
                    }
                } else {
                    val rms = PcmAudioMath.calculateNormalizedRmsPcm16Le(frameBuffer, chunkSize)
                    updateInputLevel(rms)
                    val chunkCopy = frameBuffer.copyOf()
                    try {
                        onAudioCaptured(chunkCopy)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        Log.w(TAG, "onAudioCaptured callback threw", t)
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (!session.isStopped.get()) {
                Log.e(TAG, "Capture loop failed unexpectedly", t)
            }
        } finally {
            markUnexpectedExit(session)
            session.releaseCaptureHardware()
            updateInputLevel(0f)
        }
    }

    private fun markUnexpectedExit(session: ActiveAudioSession) {
        synchronized(sessionLock) {
            if (activeSession === session && !session.isStopped.get()) {
                _state.update { it.copy(isRunning = false) }
            }
        }
    }

    private suspend fun runPlaybackLoop(session: ActiveAudioSession) {
        try {
            while (session.sessionScope.isActive && !session.isStopped.get()) {
                val chunk = session.playbackQueue.receiveNext() ?: break
                if (session.isStopped.get()) break
                if (!session.playbackQueue.isCurrentGeneration(chunk.generation)) continue

                val rms = PcmAudioMath.calculateNormalizedRmsPcm16Le(chunk.pcm)
                updateOutputLevel(rms)

                var offset = 0
                var lastProgress = System.nanoTime()
                while (offset < chunk.pcm.size && session.sessionScope.isActive && !session.isStopped.get()) {
                    if (!session.playbackQueue.isCurrentGeneration(chunk.generation)) {
                        break
                    }
                    val toWrite = minOf(PLAYBACK_WRITE_SLICE_BYTES, chunk.pcm.size - offset)
                    val written = session.writeAudioTrackNonBlocking(
                        buffer = chunk.pcm,
                        offset = offset,
                        length = toWrite,
                        expectedGeneration = chunk.generation,
                    )
                    when {
                        written > 0 -> {
                            offset += written
                            lastProgress = System.nanoTime()
                        }
                        written == 0 -> {
                            if (System.nanoTime() - lastProgress >= 2_000_000_000L) {
                                Log.w(TAG, "AudioTrack stalled for two seconds")
                                return
                            }
                            delay(PLAYBACK_BACKPRESSURE_DELAY_MS)
                        }
                        written == WRITE_ABORTED_STALE -> break
                        else -> {
                            if (!session.isStopped.get()) {
                                Log.w(TAG, "AudioTrack.write returned error=$written")
                            }
                            return
                        }
                    }
                }

                if (session.playbackQueue.isEmpty || !session.playbackQueue.isCurrentGeneration(chunk.generation)) {
                    updateOutputLevel(0f)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (!session.isStopped.get()) {
                Log.e(TAG, "Playback loop failed unexpectedly", t)
            }
        } finally {
            markUnexpectedExit(session)
            session.releasePlaybackHardware()
            updateOutputLevel(0f)
        }
    }

    private fun stopInternal(advanceEpoch: Boolean = true) {
        val session = synchronized(sessionLock) {
            if (advanceEpoch) {
                startEpoch.incrementAndGet()
            }
            val current = activeSession
            activeSession = null
            current
        }

        if (session == null) {
            _state.update { current ->
                current.copy(
                    isRunning = false,
                    inputLevel = 0f,
                    outputLevel = 0f,
                    hasAudioFocus = false,
                    echoCancelerActive = false,
                    noiseSuppressorActive = false,
                )
            }
            return
        }

        session.isStopped.set(true)
        session.playbackQueue.close()
        session.unblockHardwareForStop()
        session.sessionScope.cancel()

        restoreSystemAudioState(
            focusRequest = session.audioFocusRequest,
            unregisterDeviceListener = session.communicationListenerRegistered,
        )

        _state.update { current ->
            current.copy(
                isRunning = false,
                inputLevel = 0f,
                outputLevel = 0f,
                hasAudioFocus = false,
                echoCancelerActive = false,
                noiseSuppressorActive = false,
            )
        }

        pendingTeardownJob = cleanupScope.launch {
            runCatching { session.captureJob?.join() }
            runCatching { session.playbackJob?.join() }
            session.releaseCaptureHardware()
            session.releasePlaybackHardware()
        }
    }

    private fun verifyRecordAudioPermission() {
        val granted = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            throw LiveAudioPermissionException()
        }
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(): AudioRecord {
        val minBufferSize = AudioRecord.getMinBufferSize(
            config.inputSampleRateHz,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBufferSize <= 0) {
            throw LiveAudioInitializationException(
                "Unsupported AudioRecord parameters (sampleRate=${config.inputSampleRateHz}, minBufferSize=$minBufferSize)"
            )
        }
        val bufferSize = maxOf(minBufferSize, config.inputChunkSizeBytes * 4)
        val record = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(config.inputSampleRateHz)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(bufferSize)
            .build()

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { record.release() }
            throw LiveAudioInitializationException(
                "AudioRecord failed to initialize (state=${record.state})"
            )
        }
        return record
    }

    private fun createAudioTrack(attributes: AudioAttributes): AudioTrack {
        val minBufferSize = AudioTrack.getMinBufferSize(
            config.outputSampleRateHz,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBufferSize <= 0) {
            throw LiveAudioInitializationException(
                "Unsupported AudioTrack parameters (sampleRate=${config.outputSampleRateHz}, minBufferSize=$minBufferSize)"
            )
        }
        val hundredMsBytes = (config.outputSampleRateHz * config.outputBytesPerSample) / 10
        val bufferSize = maxOf(minBufferSize * 2, hundredMsBytes)

        val format = AudioFormat.Builder()
            .setSampleRate(config.outputSampleRateHz)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build()

        fun buildWithMode(performanceMode: Int): AudioTrack = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(format)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(bufferSize)
            .setPerformanceMode(performanceMode)
            .build()

        val lowLatencyTrack = runCatching {
            buildWithMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        }.getOrNull()

        if (lowLatencyTrack != null && lowLatencyTrack.state == AudioTrack.STATE_INITIALIZED) {
            return lowLatencyTrack
        }
        runCatching { lowLatencyTrack?.release() }

        val standardTrack = buildWithMode(AudioTrack.PERFORMANCE_MODE_NONE)
        if (standardTrack.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { standardTrack.release() }
            throw LiveAudioInitializationException(
                "AudioTrack failed to initialize (state=${standardTrack.state})"
            )
        }
        return standardTrack
    }

    private fun applySpeakerphoneRouting(enabled: Boolean) {
        val manager = audioManager ?: return
        runCatching {
            val devices = manager.availableCommunicationDevices
            if (enabled) {
                val speaker = devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                if (speaker != null) {
                    val ok = manager.setCommunicationDevice(speaker)
                    if (!ok) {
                        Log.w(TAG, "AudioManager.setCommunicationDevice(SPEAKER) returned false")
                    }
                }
            } else {
                val preferredNonSpeaker = findPreferredNonSpeakerDevice(devices)
                if (preferredNonSpeaker != null) {
                    val ok = manager.setCommunicationDevice(preferredNonSpeaker)
                    if (!ok) {
                        manager.clearCommunicationDevice()
                    }
                } else {
                    manager.clearCommunicationDevice()
                }
            }
            syncRouteStateFromDevice(manager.communicationDevice)
        }.onFailure {
            Log.w(TAG, "Failed to update communication audio route (speaker=$enabled)", it)
            _state.update { current ->
                current.copy(
                    isSpeakerphoneOn = enabled,
                    audioRoute = if (enabled) LiveAudioRoute.SPEAKER else LiveAudioRoute.EARPIECE,
                )
            }
        }
    }

    private fun findPreferredNonSpeakerDevice(devices: List<AudioDeviceInfo>): AudioDeviceInfo? {
        val priorityTypes = intArrayOf(
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
        )
        for (targetType in priorityTypes) {
            val match = devices.firstOrNull { it.type == targetType }
            if (match != null) return match
        }
        return null
    }

    private fun syncRouteStateFromDevice(device: AudioDeviceInfo?) {
        val route = mapDeviceToRoute(
            device = device,
            fallbackSpeakerphone = desiredSpeakerphoneRef.get(),
        )
        _state.update { current ->
            current.copy(
                audioRoute = route,
                isSpeakerphoneOn = route == LiveAudioRoute.SPEAKER,
            )
        }
    }

    private fun mapDeviceToRoute(
        device: AudioDeviceInfo?,
        fallbackSpeakerphone: Boolean,
    ): LiveAudioRoute {
        if (device == null) {
            return if (fallbackSpeakerphone) LiveAudioRoute.SPEAKER else LiveAudioRoute.EARPIECE
        }
        return when (device.type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> LiveAudioRoute.SPEAKER
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> LiveAudioRoute.EARPIECE
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_HEARING_AID -> LiveAudioRoute.BLUETOOTH
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE -> LiveAudioRoute.WIRED_HEADSET
            else -> LiveAudioRoute.UNKNOWN
        }
    }

    private fun handleAudioFocusChange(focusChange: Int) {
        val hasFocus = focusChange == AudioManager.AUDIOFOCUS_GAIN
        _state.update { it.copy(hasAudioFocus = hasFocus) }
    }

    private fun restoreSystemAudioState(
        focusRequest: AudioFocusRequest?,
        unregisterDeviceListener: Boolean,
    ) {
        val manager = audioManager ?: return
        if (unregisterDeviceListener) {
            runCatching {
                manager.removeOnCommunicationDeviceChangedListener(communicationDeviceListener)
            }
        }
        if (focusRequest != null) {
            runCatching {
                manager.abandonAudioFocusRequest(focusRequest)
            }
        }
        runCatching {
            manager.clearCommunicationDevice()
        }
        runCatching {
            manager.mode = AudioManager.MODE_NORMAL
        }
    }

    private fun updateInputLevel(rawLevel: Float) {
        _state.update { current ->
            val smoothed = if (rawLevel <= 0f) {
                0f
            } else {
                PcmAudioMath.smoothLevel(current.inputLevel, rawLevel)
            }
            current.copy(inputLevel = smoothed)
        }
    }

    private fun updateOutputLevel(rawLevel: Float) {
        _state.update { current ->
            val smoothed = if (rawLevel <= 0f) {
                0f
            } else {
                PcmAudioMath.smoothLevel(current.outputLevel, rawLevel)
            }
            current.copy(outputLevel = smoothed)
        }
    }

    private class ActiveAudioSession(
        val audioRecord: AudioRecord,
        val echoCanceler: AcousticEchoCanceler?,
        val noiseSuppressor: NoiseSuppressor?,
        val audioTrack: AudioTrack,
        val playbackQueue: LivePlaybackQueue,
        val audioFocusRequest: AudioFocusRequest?,
        val communicationListenerRegistered: Boolean,
        val sessionScope: CoroutineScope,
    ) {
        val isStopped = AtomicBoolean(false)
        private val captureReleased = AtomicBoolean(false)
        private val playbackReleased = AtomicBoolean(false)
        private val trackLock = Any()

        @Volatile
        var captureJob: Job? = null

        @Volatile
        var playbackJob: Job? = null

        fun writeAudioTrackNonBlocking(
            buffer: ByteArray,
            offset: Int,
            length: Int,
            expectedGeneration: Long,
        ): Int = synchronized(trackLock) {
            if (isStopped.get() || playbackReleased.get()) return@synchronized WRITE_ABORTED_STALE
            if (!playbackQueue.isCurrentGeneration(expectedGeneration)) return@synchronized WRITE_ABORTED_STALE

            if (audioTrack.playState != AudioTrack.PLAYSTATE_PLAYING) {
                runCatching { audioTrack.play() }
            }
            audioTrack.write(buffer, offset, length, AudioTrack.WRITE_NON_BLOCKING)
        }

        fun flushAudioTrack() {
            synchronized(trackLock) {
                if (isStopped.get() || playbackReleased.get()) return
                runCatching {
                    audioTrack.pause()
                    audioTrack.flush()
                    audioTrack.play()
                }.onFailure {
                    Log.w(TAG, "Failed to flush AudioTrack", it)
                }
            }
        }

        fun unblockHardwareForStop() {
            runCatching {
                if (audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    audioRecord.stop()
                }
            }
            synchronized(trackLock) {
                if (!playbackReleased.get()) {
                    runCatching {
                        audioTrack.pause()
                        audioTrack.flush()
                        audioTrack.stop()
                    }
                }
            }
        }

        fun releaseCaptureHardware() {
            if (!captureReleased.compareAndSet(false, true)) return
            runCatching {
                if (audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    audioRecord.stop()
                }
            }
            runCatching { echoCanceler?.release() }
            runCatching { noiseSuppressor?.release() }
            runCatching { audioRecord.release() }
        }

        fun releasePlaybackHardware() {
            synchronized(trackLock) {
                if (!playbackReleased.compareAndSet(false, true)) return
                runCatching { audioTrack.pause() }
                runCatching { audioTrack.flush() }
                runCatching { audioTrack.stop() }
                runCatching { audioTrack.release() }
            }
        }
    }

    private companion object {
        // 960 bytes = 20 ms at 24 kHz mono 16-bit PCM
        const val PLAYBACK_WRITE_SLICE_BYTES = 960
        const val PLAYBACK_BACKPRESSURE_DELAY_MS = 8L
        const val WRITE_ABORTED_STALE = -10_000
    }
}
