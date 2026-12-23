package me.rerere.rikkahub.di

import androidx.room.Room
import io.ktor.http.HttpHeaders
import io.pebbletemplates.pebble.PebbleEngine
import kotlinx.serialization.json.Json
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.provider.providers.google.live.GeminiLiveClient
import me.rerere.ai.provider.providers.openai.OpenRouterModelCapabilityProvider
import me.rerere.ai.provider.providers.codex.CodexProtocolClient
import me.rerere.rikkahub.data.ai.codex.AndroidCodexCredentialStore
import me.rerere.rikkahub.data.ai.codex.CodexAuthService
import me.rerere.rikkahub.data.ai.codex.CodexCredentialStore
import me.rerere.rikkahub.data.ai.codex.CodexCredentialTransactionGate
import me.rerere.rikkahub.data.localai.LocalModelProvider
import me.rerere.rikkahub.data.localai.LocalModelCatalogRepository
import me.rerere.rikkahub.data.localai.LocalModelDownloadManager
import me.rerere.rikkahub.data.localai.LocalModelRepository
import me.rerere.rikkahub.data.localai.LocalRuntimeManager
import me.rerere.rikkahub.data.localai.RuntimeDownloadManager
import me.rerere.rikkahub.data.localai.RuntimePackageInstaller
import me.rerere.common.http.AcceptLanguageBuilder
import me.rerere.rikkahub.BuildConfig
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.ai.AIRequestInterceptor
import me.rerere.rikkahub.data.ai.transformers.AssistantTemplateLoader
import me.rerere.rikkahub.data.ai.GenerationHandler
import me.rerere.rikkahub.data.ai.transformers.TemplateTransformer
import me.rerere.rikkahub.data.api.LastChatAPI
import me.rerere.rikkahub.data.api.SponsorAPI
import me.rerere.rikkahub.data.datastore.ChatReadPositionStore
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.ModelCapabilityStore
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.Migration_6_7
import me.rerere.rikkahub.data.ai.mcp.McpManager
import me.rerere.rikkahub.data.event.AppEventBus
import me.rerere.rikkahub.data.sync.ObjectStorageSync
import me.rerere.rikkahub.data.sync.WebdavSync
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import org.koin.dsl.module
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.Locale
import java.util.concurrent.TimeUnit

internal const val DEFAULT_OKHTTP_PING_INTERVAL_SECONDS = 30L
internal const val DEFAULT_OKHTTP_CONNECTION_POOL_MAX_IDLE = 8
internal const val DEFAULT_OKHTTP_CONNECTION_POOL_KEEP_ALIVE_SECONDS = 45L
internal const val DEFAULT_OKHTTP_MAX_REQUESTS = 64
internal const val DEFAULT_OKHTTP_MAX_REQUESTS_PER_HOST = 16

internal fun OkHttpClient.Builder.applyAppNetworkDefaults(): OkHttpClient.Builder {
    return connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.MINUTES)
        .writeTimeout(120, TimeUnit.SECONDS)
        // 缩短空闲连接保活时间（默认 5 分钟），避开 Cloudflare/Nginx/代理 60 秒左右的静默回收窗口，
        // 降低多轮工具调用等待间隙后复用半开死连接触发 Connection reset 的概率。
        .connectionPool(
            ConnectionPool(
                DEFAULT_OKHTTP_CONNECTION_POOL_MAX_IDLE,
                DEFAULT_OKHTTP_CONNECTION_POOL_KEEP_ALIVE_SECONDS,
                TimeUnit.SECONDS,
            )
        )
        // HTTP/2 心跳保活：底层 TCP 半断开/假死时可快速感知并踢出连接池，避免后续重试复用死连接；
        // 30 秒间隔兼顾检活与部分代理/后台节流时的容忍度。
        .pingInterval(DEFAULT_OKHTTP_PING_INTERVAL_SECONDS, TimeUnit.SECONDS)
        // 提高单域名并发上限（默认 5），避免取消后尚未彻底退出的旧流或并发请求堵住同一域名的新请求。
        .dispatcher(
            Dispatcher().apply {
                maxRequests = DEFAULT_OKHTTP_MAX_REQUESTS
                maxRequestsPerHost = DEFAULT_OKHTTP_MAX_REQUESTS_PER_HOST
            }
        )
        .followSslRedirects(true)
        .followRedirects(true)
        .retryOnConnectionFailure(true)
}

val dataSourceModule = module {
    single { me.rerere.rikkahub.data.interactive.InteractiveScriptRunner(get()) }
    single { get<AppDatabase>().interactiveComponentStateDao() }
    single { me.rerere.rikkahub.data.interactive.InteractiveStateRepository(get(), get()) }

    single {
        SettingsStore(context = get(), scope = get())
    }

    // createdAtStart: 启动时就加载阅读位置到内存，保证进聊天页时可同步读取
    single(createdAtStart = true) {
        ChatReadPositionStore(context = get(), settingsStore = get(), scope = get())
    }

    single {
        ModelCapabilityStore(context = get())
    }

    single {
        Room.databaseBuilder(get(), AppDatabase::class.java, "rikka_hub")
            .addMigrations(
                Migration_6_7,
                AppDatabase.MIGRATION_11_12,
                AppDatabase.MIGRATION_12_13,
                AppDatabase.MIGRATION_14_16,
                AppDatabase.MIGRATION_34_35,
                AppDatabase.MIGRATION_35_36,
                AppDatabase.MIGRATION_36_37,
                AppDatabase.MIGRATION_37_38,
                AppDatabase.MIGRATION_38_39,
                AppDatabase.MIGRATION_39_40,
                AppDatabase.MIGRATION_40_41,
                AppDatabase.MIGRATION_41_42,
                AppDatabase.MIGRATION_42_43,
                AppDatabase.MIGRATION_43_44,
                AppDatabase.MIGRATION_44_45,
                AppDatabase.MIGRATION_45_46,
                AppDatabase.MIGRATION_46_47,
                AppDatabase.MIGRATION_47_48,
                AppDatabase.MIGRATION_48_49,
                AppDatabase.MIGRATION_49_50,
                AppDatabase.MIGRATION_50_51,
                AppDatabase.MIGRATION_51_52,
                AppDatabase.MIGRATION_52_53,
                AppDatabase.MIGRATION_53_54,
                AppDatabase.MIGRATION_54_55,
                AppDatabase.MIGRATION_55_56,
                AppDatabase.MIGRATION_56_57,
                AppDatabase.MIGRATION_57_58,
                AppDatabase.MIGRATION_58_59,
                AppDatabase.MIGRATION_59_60,
            )
            .build()
    }

    single {
        AssistantTemplateLoader(settingsStore = get())
    }

    single {
        PebbleEngine.Builder()
            .loader(get<AssistantTemplateLoader>())
            .defaultLocale(Locale.getDefault())
            .autoEscaping(false)
            .build()
    }

    single { TemplateTransformer(engine = get(), settingsStore = get()) }

    single {
        get<AppDatabase>().projectDao()
    }

    single {
        get<AppDatabase>().conversationDao()
    }

    single {
        get<AppDatabase>().memoryDao()
    }

    single {
        get<AppDatabase>().genMediaDao()
    }

    single {
        get<AppDatabase>().chatEpisodeDao()
    }

    single {
        get<AppDatabase>().embeddingCacheDao()
    }

    single {
        get<AppDatabase>().toolResultArchiveDao()
    }

    single {
        get<AppDatabase>().toolResultArchiveChunkDao()
    }

    single {
        get<AppDatabase>().aiRequestLogDao()
    }

    single {
        get<AppDatabase>().backupLogDao()
    }

    single {
        get<AppDatabase>().scheduledTaskDao()
    }

    single {
        get<AppDatabase>().scheduledTaskRunDao()
    }

    single {
        get<AppDatabase>().dailyActivityDao()
    }

    single {
        get<AppDatabase>().lorebookEntryRevisionDao()
    }

    single {
        get<AppDatabase>().usageStatsDao()
    }

    single {
        get<AppDatabase>().modelQuotaUsageDao()
    }

    single {
        get<AppDatabase>().workspaceDao()
    }

    single {
        get<AppDatabase>().memorySummaryDao()
    }

    single {
        get<AppDatabase>().memoryConsolidationDao()
    }

    single {
        get<AppDatabase>().localModelDao()
    }

    single {
        get<AppDatabase>().mediaCreationDao()
    }

    single {
        me.rerere.mediagen.provider.MediaGenerationManager(client = get())
    }

    single { LocalRuntimeManager(context = get(), appScope = get<AppScope>()) }

    single { RuntimePackageInstaller(context = get()) }

    single { RuntimeDownloadManager(context = get()) }

    single {
        LocalModelRepository(
            context = get(),
            dao = get(),
            settingsStore = get(),
        )
    }

    single { LocalModelCatalogRepository(client = get()) }

    single { LocalModelDownloadManager(context = get(), repository = get()) }

    single { LocalModelProvider(repository = get(), runtime = get()) }

    single { AppEventBus() }

    single {
        McpManager(
            settingsStore = get(),
            appScope = get(),
            appEventBus = get(),
            workspaceRepository = get(),
            sandboxWorkspaceManager = get(),
            sandboxProcessLauncher = get(),
            sandboxProcessCoordinator = get(),
        )
    }

    single {
        GenerationHandler(
            context = get(),
            providerManager = get(),
            json = get(),
            memoryRepo = get(),
            conversationRepo = get(),
            toolResultArchiveRepository = get(),
            aiLoggingManager = get(),
            requestLogManager = get(),
            embeddingService = get(),
        )
    }

    single<OkHttpClient> {
        val acceptLang = AcceptLanguageBuilder.fromAndroid(get())
            .build()
        OkHttpClient.Builder()
            .applyAppNetworkDefaults()
            .addInterceptor { chain ->
                val original = chain.request()
                val builder = original.newBuilder()
                    .addHeader(HttpHeaders.AcceptLanguage, acceptLang)
                if (original.header(HttpHeaders.UserAgent) == null) {
                    builder.addHeader(HttpHeaders.UserAgent, "LastChat-Android/${BuildConfig.VERSION_NAME}")
                }
                val request = builder.build()
                chain.proceed(request)
            }
            .addInterceptor(AIRequestInterceptor(remoteConfig = get()))
            .addInterceptor(HttpLoggingInterceptor().apply {
                // 发布版关闭网络日志；调试版也要脱敏鉴权信息，避免 API Key 被写进系统日志
                // （Gemini 的 key 挂在 URL query 上，所以还需要 redactQueryParams）
                level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.HEADERS else HttpLoggingInterceptor.Level.NONE
                redactHeader("Authorization")
                redactHeader("x-api-key")
                redactHeader("ChatGPT-Account-ID")
                redactQueryParams("key")
            })
            .build()
    }

    single {
        SponsorAPI.create(get())
    }

    single { CodexCredentialTransactionGate() }

    single<CodexCredentialStore> {
        AndroidCodexCredentialStore(context = get())
    }

    single {
        CodexProtocolClient(client = get())
    }

    single {
        CodexAuthService(
            credentialStore = get(),
            credentialTransactionGate = get(),
            protocolClient = get(),
        )
    }

    single {
        GeminiLiveClient(baseHttpClient = get())
    }

    single {
        ProviderManager(
            client = get(),
            openRouterModelCapabilityProvider = runCatching {
                get<OpenRouterModelCapabilityProvider>()
            }.getOrNull(),
            codexSessionProvider = get<CodexAuthService>(),
            localProvider = get<LocalModelProvider>(),
        )
    }

    single {
        WebdavSync(
            settingsStore = get(),
            readPositionStore = get(),
            json = get(),
            context = get(),
            database = get(),
            skillUuidMigration = get(),
            interactiveStateRepo = get(),
            codexCredentialStore = get(),
            codexCredentialTransactionGate = get(),
        )
    }

    single {
        ObjectStorageSync(context = get(), webdavSync = get())
    }

    single<Retrofit> {
        Retrofit.Builder()
            .baseUrl("https://api.rikka-ai.com")
            .addConverterFactory(get<Json>().asConverterFactory("application/json; charset=UTF8".toMediaType()))
            .build()
    }

    single<LastChatAPI> {
        get<Retrofit>().create(LastChatAPI::class.java)
    }
}
