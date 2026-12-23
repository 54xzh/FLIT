package me.rerere.rikkahub.data.migration

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val TAG = "AppStartupGate"

/**
 * Represents the startup migration readiness state observed by UI and background startup jobs.
 */
sealed interface StartupState {
    /** Checking persisted migration completion flag on IO. */
    data object Checking : StartupState

    /** Running one-time skill UUID-to-name migration on IO. */
    data object Migrating : StartupState

    /** Startup migration is complete; settings, database, and UI may proceed. */
    data object Ready : StartupState

    /** Startup migration failed; caller/UI can invoke [AppStartupGate.retry] to resume from the last checkpoint. */
    data class Failed(val error: Throwable) : StartupState
}

/**
 * Coordinates one-time startup migration off the main thread and gates dependent background jobs
 * and UI rendering until migration completes.
 *
 * When [isMigrationDone] returns `true` on [ioDispatcher], this gate transitions directly to
 * [StartupState.Ready] without invoking [runMigration], avoiding eager resolution of
 * [SkillUuidMigration] and Room [me.rerere.rikkahub.data.db.AppDatabase].
 */
class AppStartupGate(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val isMigrationDone: () -> Boolean,
    private val runMigration: suspend () -> Unit,
) {
    private val _state = MutableStateFlow<StartupState>(StartupState.Checking)
    val state: StateFlow<StartupState> = _state.asStateFlow()

    private val readyDeferred = CompletableDeferred<Unit>()
    private val runMutex = Mutex()

    /**
     * Starts the asynchronous migration check/execution on [ioDispatcher].
     * Safe to call multiple times; subsequent calls are no-ops once completed or already running.
     */
    fun start() {
        if (readyDeferred.isCompleted) return
        scope.launch(ioDispatcher) {
            runCheckAndMigrate()
        }
    }

    /**
     * Retries a failed startup migration from its last persisted checkpoint on [ioDispatcher].
     */
    fun retry() {
        if (_state.value !is StartupState.Failed) return
        scope.launch(ioDispatcher) {
            runCheckAndMigrate()
        }
    }

    /**
     * Suspends until startup migration has succeeded (or returns immediately if already ready).
     */
    suspend fun awaitReady() {
        readyDeferred.await()
    }

    private suspend fun runCheckAndMigrate() {
        runMutex.withLock {
            if (readyDeferred.isCompleted) return
            try {
                if (isMigrationDone()) {
                    _state.value = StartupState.Ready
                    readyDeferred.complete(Unit)
                    return
                }
                _state.value = StartupState.Migrating
                runMigration()
                _state.value = StartupState.Ready
                readyDeferred.complete(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                runCatching { Log.e(TAG, "Skill UUID→name migration failed", e) }
                _state.value = StartupState.Failed(e)
            }
        }
    }
}
