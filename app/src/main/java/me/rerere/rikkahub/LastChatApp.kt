package me.rerere.rikkahub

import android.app.Application
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationManagerCompat
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import coil3.svg.SvgDecoder
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import com.google.firebase.remoteconfig.remoteConfigSettings
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.common.android.appTempFolder
import me.rerere.rikkahub.di.appModule
import me.rerere.rikkahub.di.dataSourceModule
import me.rerere.rikkahub.di.repositoryModule
import me.rerere.rikkahub.di.viewModelModule
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.ModelCapabilityRepository
import me.rerere.rikkahub.data.repository.MemoryConsolidationScheduler
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.data.backup.BackupCoordinator
import me.rerere.rikkahub.data.datastore.ChatReadPositionStore
import me.rerere.rikkahub.data.migration.AppStartupGate
import me.rerere.rikkahub.data.migration.WorkspaceMigration
import me.rerere.rikkahub.data.localai.LocalModelRepository
import me.rerere.rikkahub.data.localai.LocalRuntimeManager
import me.rerere.rikkahub.utils.DatabaseUtil
import org.koin.android.ext.android.get
import org.koin.android.ext.koin.androidContext
import org.koin.android.ext.koin.androidLogger
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.combine
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.utils.applyAppLanguage
import me.rerere.rikkahub.utils.appLanguageUpdateGate
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.lifecycle.ProcessLifecycleOwner
import me.rerere.rikkahub.service.MemoryConsolidationWorker
import me.rerere.rikkahub.service.SpontaneousWorker
import me.rerere.rikkahub.service.AutoBackupScheduler
import me.rerere.rikkahub.service.scheduledtask.ScheduledTaskRescheduleWorker
import me.rerere.rikkahub.service.WebServerService
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath
import java.util.concurrent.TimeUnit
import org.koin.androidx.workmanager.koin.workManagerFactory
import org.koin.core.context.startKoin

private const val TAG = "LastChatApp"

const val CHAT_COMPLETED_NOTIFICATION_CHANNEL_ID = "chat_completed"
const val CHAT_LIVE_UPDATE_NOTIFICATION_CHANNEL_ID = "chat_live_update"
const val WEB_SERVER_NOTIFICATION_CHANNEL_ID = "web_server"
const val MEDIA_CREATION_NOTIFICATION_CHANNEL_ID = "media_creation"

class LastChatApp : Application(), SingletonImageLoader.Factory {
    companion object {
        lateinit var instance: LastChatApp
            private set
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        val okHttpClient = runCatching { get<OkHttpClient>() }
            .getOrElse { OkHttpClient.Builder().build() }

        return ImageLoader.Builder(context)
            .crossfade(true)
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, 0.25)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(context.filesDir.resolve("icon_cache").toOkioPath())
                    .maxSizeBytes(50L * 1024 * 1024)
                    .build()
            }
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { okHttpClient }))
                add(SvgDecoder.Factory(scaleToDensity = true))
            }
            .build()
    }

    override fun onCreate() {
        super.onCreate()
        if (android.os.Process.isIsolated()) return
        instance = this
        startKoin {
            androidLogger()
            androidContext(this@LastChatApp)
            workManagerFactory()
            modules(appModule, viewModelModule, dataSourceModule, repositoryModule)
        }
        val appScope = get<AppScope>()
        val startupGate = get<AppStartupGate>()
        // 异步启动门禁：在 Dispatchers.IO 检查迁移标记并按需执行一次性技能迁移，
        // 避免阻塞主线程与在已迁移冷启动时提前构造 AppDatabase。
        startupGate.start()

        registerComponentCallbacks(get<LocalRuntimeManager>())
        ProcessLifecycleOwner.get().lifecycle.addObserver(get<LocalRuntimeManager>())
        appScope.launch(Dispatchers.IO) {
            startupGate.awaitReady()
            get<LocalModelRepository>().reconcile()
        }

        this.createNotificationChannel()

        // 门禁放行后预加载阅读位置到内存，避免早于技能迁移触发 SettingsStore 初始化
        appScope.launch(Dispatchers.IO) {
            startupGate.awaitReady()
            get<ChatReadPositionStore>()
        }

        // Foreground-only auto backup scheduler (resolve dependencies off main thread after gate)
        appScope.launch(Dispatchers.IO) {
            startupGate.awaitReady()
            get<BackupCoordinator>()
            withContext(Dispatchers.Main.immediate) {
                get<AutoBackupScheduler>()
            }
        }

        // set cursor window size
        DatabaseUtil.setCursorWindowSize(16 * 1024 * 1024)

        // delete temp files
        deleteTempFiles()

        // Init remote config
        get<FirebaseRemoteConfig>().apply {
            setConfigSettingsAsync(remoteConfigSettings {
                minimumFetchIntervalInSeconds = 1800
            })
            setDefaultsAsync(R.xml.remote_config_defaults)
            fetchAndActivate()
        }

        // Schedule Spontaneous Worker
        appScope.launch(Dispatchers.IO) {
            startupGate.awaitReady()
            WorkManager.getInstance(this@LastChatApp).enqueueUniquePeriodicWork(
                "spontaneous_notification",
                ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<SpontaneousWorker>(30, TimeUnit.MINUTES)
                    .setConstraints(
                        Constraints.Builder()
                            .setRequiredNetworkType(NetworkType.CONNECTED)
                            .build()
                    )
                    .build()
            )
        }

        // Cancel anonymous pre-cancellation jobs once, then restore exactly one
        // periodic worker from the current settings.
        appScope.launch {
            startupGate.awaitReady()
            val settingsStore = get<SettingsStore>()
            runCatching {
                MemoryConsolidationScheduler(this@LastChatApp)
                    .cancelLegacyConsolidationWorkIfNeeded(settingsStore)
            }.onFailure { error ->
                Log.e(TAG, "Failed to cancel legacy memory consolidation work", error)
            }

            settingsStore.settingsFlow
                .map { it.consolidationWorkerIntervalMinutes to it.consolidationRequiresDeviceIdle }
                .distinctUntilChanged()
                .collect { (interval, idle) ->
                    val constraints = Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .apply {
                            if (idle) setRequiresDeviceIdle(true)
                        }
                        .build()

                    WorkManager.getInstance(this@LastChatApp).enqueueUniquePeriodicWork(
                        "memory_consolidation",
                        ExistingPeriodicWorkPolicy.UPDATE,
                        PeriodicWorkRequestBuilder<MemoryConsolidationWorker>(
                            interval.toLong().coerceAtLeast(15), TimeUnit.MINUTES
                        )
                            .setConstraints(constraints)
                            .build()
                    )
                }
        }

        // Reschedule scheduled tasks on app start (covers restore/update edge cases)
        appScope.launch(Dispatchers.IO) {
            startupGate.awaitReady()
            WorkManager.getInstance(this@LastChatApp).enqueueUniqueWork(
                "scheduled_task_reschedule",
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<ScheduledTaskRescheduleWorker>().build()
            )
        }

        // Update app shortcuts when recently used assistants change
        val appShortcutManager = me.rerere.rikkahub.utils.AppShortcutManager(this)
        appScope.launch {
            startupGate.awaitReady()
            get<SettingsStore>().settingsFlow
                .map { Triple(it.recentlyUsedAssistants, it.assistants, it.init) }
                .distinctUntilChanged()
                .collect { (recentlyUsed, assistants, isInit) ->
                    if (!isInit) {
                        appShortcutManager.updateAssistantShortcuts(recentlyUsed, assistants)
                    }
                }
        }

        // Auto-start web server if it was enabled before the app was killed
        appScope.launch {
            startupGate.awaitReady()
            val settings = get<SettingsStore>().settingsFlowRaw.first()
            if (settings.webServerEnabled) {
                WebServerService.start(this@LastChatApp, settings.webServerPort)
            }
        }

        // 一次性：尽快应用已保存的界面语言，减少 API 31-32 冷启动闪一下的可能
        // （API 33+ 由系统侧持久化按应用语言，冷启动零代码即正确）
        appScope.launch {
            startupGate.awaitReady()
            val settings = get<SettingsStore>().settingsFlowRaw.first()
            appLanguageUpdateGate.applyIfUpdatesAllowed {
                applyAppLanguage(settings.displaySetting.appLanguage)
            }
        }

        // 常驻：保持 DataStore 与系统语言一致（应用内切换、恢复后均会触发，幂等）
        appScope.launch {
            startupGate.awaitReady()
            val settingsStore = get<SettingsStore>()
            combine(
                settingsStore.settingsFlow
                    .map { it.displaySetting.appLanguage }
                    .distinctUntilChanged(),
                appLanguageUpdateGate.isDeferredUntilRestart,
            ) { language, deferred -> language to deferred }
                .distinctUntilChanged()
                .collect {
                    appLanguageUpdateGate.applyIfUpdatesAllowed {
                        applyAppLanguage(settingsStore.settingsFlow.value.displaySetting.appLanguage)
                    }
                }
        }

        // One-time migration: populate DailyActivityEntity from existing conversation dates
        // This preserves existing streaks when upgrading to the new persistent activity tracking
        appScope.launch(Dispatchers.IO) {
            startupGate.awaitReady()
            val prefs = getSharedPreferences("app_migrations", MODE_PRIVATE)
            if (!prefs.getBoolean("daily_activity_migrated_v1", false)) {
                try {
                    val conversationRepo = get<ConversationRepository>()
                    conversationRepo.migrateConversationDatesToActivity()
                    prefs.edit().putBoolean("daily_activity_migrated_v1", true).apply()
                    Log.d(TAG, "Daily activity migration completed successfully")
                } catch (e: Exception) {
                    Log.e(TAG, "Daily activity migration failed", e)
                }
            }
        }

        // Keep sidebar search limited to titles and visible chat text for existing conversations.
        appScope.launch(Dispatchers.IO) {
            startupGate.awaitReady()
            try {
                get<ConversationRepository>().backfillConversationSearchTextIfNeeded()
            } catch (e: Exception) {
                Log.e(TAG, "Conversation search text backfill failed", e)
            }
        }

        // 工作区完整性检查：清理 SAF 授权失效的工作区记录并解绑相关助手
        appScope.launch(Dispatchers.IO) {
            startupGate.awaitReady()
            try {
                get<WorkspaceRepository>().checkIntegrity()
            } catch (e: Exception) {
                Log.e(TAG, "Workspace integrity check failed", e)
            }
        }

        // 一次性迁移：旧会话级工作区数据 → 助手级工作区
        appScope.launch(Dispatchers.IO) {
            startupGate.awaitReady()
            val prefs = getSharedPreferences("app_migrations", MODE_PRIVATE)
            try {
                get<WorkspaceMigration>().migrateIfNeeded(prefs)
            } catch (e: Exception) {
                Log.e(TAG, "Workspace v2 migration failed", e)
            }
        }

        appScope.launch(Dispatchers.IO) {
            startupGate.awaitReady()
            get<ModelCapabilityRepository>().refreshOpenRouterIfStale(force = false)
        }

        appScope.launch(Dispatchers.IO) {
            startupGate.awaitReady()
            get<me.rerere.rikkahub.service.MediaCreationService>().resumePending()
        }
    }

    private fun deleteTempFiles() {
        get<AppScope>().launch(Dispatchers.IO) {
            val dir = appTempFolder
            if (dir.exists()) {
                dir.deleteRecursively()
            }
        }
    }

    private fun createNotificationChannel() {
        val notificationManager = NotificationManagerCompat.from(this)
        val chatCompletedChannel = NotificationChannelCompat
            .Builder(
                CHAT_COMPLETED_NOTIFICATION_CHANNEL_ID,
                NotificationManagerCompat.IMPORTANCE_HIGH
            )
            .setName(getString(R.string.notification_channel_chat_completed))
            .setVibrationEnabled(true)
            .build()
        val chatLiveUpdateChannel = NotificationChannelCompat
            .Builder(
                CHAT_LIVE_UPDATE_NOTIFICATION_CHANNEL_ID,
                NotificationManagerCompat.IMPORTANCE_LOW
            )
            .setName(getString(R.string.notification_channel_chat_live_update))
            .setVibrationEnabled(false)
            .build()
        val webServerChannel = NotificationChannelCompat
            .Builder(WEB_SERVER_NOTIFICATION_CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(getString(R.string.notification_channel_web_server))
            .setVibrationEnabled(false)
            .build()
        val mediaCreationChannel = NotificationChannelCompat
            .Builder(MEDIA_CREATION_NOTIFICATION_CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_DEFAULT)
            .setName(getString(R.string.media_creation_title))
            .setVibrationEnabled(true)
            .build()
        notificationManager.createNotificationChannel(chatCompletedChannel)
        notificationManager.createNotificationChannel(chatLiveUpdateChannel)
        notificationManager.createNotificationChannel(webServerChannel)
        notificationManager.createNotificationChannel(mediaCreationChannel)
    }

    override fun onTerminate() {
        super.onTerminate()
        get<AppScope>().cancel()
    }
}

class AppScope : CoroutineScope by CoroutineScope(
    SupervisorJob()
        + Dispatchers.Default
        + CoroutineName("AppScope")
        + CoroutineExceptionHandler { _, e ->
            Log.e(TAG, "AppScope exception", e)
        }
)
