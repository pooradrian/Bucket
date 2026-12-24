package com.bucket

import android.app.Application
import android.content.Context
import com.bucket.chat.Endpoint
import com.bucket.chat.GenerationEngine
import com.bucket.chat.GenerationService
import com.bucket.chat.ReplyNotifier
import com.bucket.data.chat.ChatRepository
import com.bucket.data.crash.CrashBackups
import com.bucket.data.crash.CrashManager
import com.bucket.data.crash.CrashReport
import com.bucket.data.crash.EventLogger
import com.bucket.data.crypto.SecretStore
import com.bucket.debug.UsbDebugBridge
import com.bucket.data.db.KvEntity
import com.bucket.data.prompt.MacroVarStore
import com.bucket.data.prompt.PromptConfigStore
import com.bucket.data.prompt.PromptKv
import com.bucket.data.prompt.RegexScriptStore
import com.bucket.data.providers.ProviderRepository
import com.bucket.data.rag.Embedder
import com.bucket.data.rag.EmbeddingRuntime
import com.bucket.data.rag.LocalEmbeddings
import com.bucket.data.rag.MemoryRepository
import com.bucket.data.rag.ModelFiles
import com.bucket.data.rag.Summarizer
import com.bucket.data.security.AppLockManager
import com.bucket.data.settings.SettingsStore
import com.bucket.ui.theme.IconHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import com.bucket.data.crypto.DbKeyStore
import com.bucket.data.crypto.FieldCrypto
import com.bucket.data.db.BucketDatabase
import com.bucket.data.home.HomeRepository
import com.bucket.data.library.LibraryRepository
import com.bucket.data.settings.AppSettings
import com.bucket.data.transfer.TransferRepository
import com.bucket.data.worldinfo.WorldInfoChatStateStore
import com.bucket.data.worldinfo.WorldInfoRepository
import com.bucket.legacy.LegacyMigrator
import com.bucket.legacy.MigrationOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

class AppContainer(
    val appContext: Context,
    val db: BucketDatabase,
    val crypto: FieldCrypto,
    val migration: MigrationOutcome,
) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val events = EventLogger(appContext.filesDir, db.kvDao(), appScope)
    val crashBackups = CrashBackups(appContext.filesDir)
    private val _crashCleanupCount = MutableStateFlow<Int?>(null)
    val crashCleanupCount: StateFlow<Int?> = _crashCleanupCount
    private val _showSysStats = MutableStateFlow(false)
    val showSysStats: StateFlow<Boolean> = _showSysStats
    val home = HomeRepository(db, crypto)
    val chats = ChatRepository(db, crypto, appContext.filesDir)
    val library = LibraryRepository(db, crypto, chats)
    val transfer = TransferRepository(db, crypto, appContext.filesDir)
    val providers = ProviderRepository(appContext, db.kvDao(), SecretStore(appContext))
    val prompts = PromptConfigStore(
        object : PromptKv {
            override suspend fun get(key: String) = db.kvDao().get(key)
            override suspend fun set(key: String, value: String) = db.kvDao().put(KvEntity(key, value))
        },
        providerKey = { id -> providers.getKey(id) },
    )
    val attachments = chats.attachmentStore
    val regexScripts = RegexScriptStore(db.kvDao())
    val endpoint = Endpoint(attachments)
    val embeddingRuntime = EmbeddingRuntime(appContext.filesDir)
    val modelFiles = ModelFiles(appContext.filesDir)
    val localEmbeddings = LocalEmbeddings(embeddingRuntime, modelFiles)
    val embedder = Embedder(endpoint, localEmbeddings)
    val memories = MemoryRepository(db, crypto, embedder, endpoint, attachments)
    val worldInfo = WorldInfoRepository(db, crypto)
    val worldChat = WorldInfoChatStateStore(db.kvDao())
    val macroVars = MacroVarStore(db.kvDao())
    val summarizer = Summarizer(chats, endpoint, attachments)
    val settingsStore = SettingsStore(db.kvDao(), onLog = { type, stats -> events.log(type, stats) })
    val appLock = AppLockManager(appContext)
    val notifier = ReplyNotifier(appContext)
    val generation = GenerationEngine(
        appScope, chats, providers, prompts, regexScripts, endpoint, embedder, memories, summarizer, worldInfo, worldChat, macroVars,
        onReplySaved = { appScope.launch { notifier.notifyReply(settingsStore.load()) } },
        onLog = { type, stats -> events.log(type, stats) },
    )
    val settings: Flow<AppSettings> =
        db.kvDao().observe("settings").map(AppSettings::parse).distinctUntilChanged()

    init {
        appScope.launch {
            settings.collect { s ->
                events.setEnabled(s.debugLogging)
            }
        }
        appScope.launch {
            val s = settingsStore.load()
            if (s.dynamicIcon) IconHelper.setLauncherIcon(appContext, s.themeMode)
        }
        appScope.launch(Dispatchers.Main.immediate) {
            combine(generation.runs, generation.background) { runs, background -> runs.isNotEmpty() || background > 0 }
                .distinctUntilChanged().collect { active ->
                    if (active) GenerationService.start(appContext) else GenerationService.stop(appContext)
                }
        }
    }

    fun runAutoCrashBackup(report: CrashReport, cacheDir: File) {
        appScope.launch {
            val count = crashBackups.autoBackupIfNeeded(transfer, cacheDir, report, events)
            if (count >= CrashBackups.WARN_COUNT) _crashCleanupCount.value = count
        }
    }

    fun dismissCrashCleanup() {
        _crashCleanupCount.value = null
    }

    fun toggleSysStats() {
        _showSysStats.value = !_showSysStats.value
    }

    fun closeSysStats() {
        _showSysStats.value = false
    }
}

sealed interface Startup {
    data object Loading : Startup
    data class Ready(val container: AppContainer, val pendingCrash: CrashReport? = null) : Startup
    data class Failed(val message: String, val pendingCrash: CrashReport? = null) : Startup
}

const val STARTUP_STEPS = 4

class BucketApp : Application() {
    private val lock = Mutex()
    @Volatile private var container: AppContainer? = null

    fun containerOrNull(): AppContainer? = container
    val db: BucketDatabase by lazy { BucketDatabase.open(this) }

    override fun onCreate() {
        super.onCreate()
        CrashManager.install(this) { container?.events }
        UsbDebugBridge.install(this)
    }

    suspend fun start(onStep: (Int, String) -> Unit = { _, _ -> }): Startup = lock.withLock {
        container?.let { return Startup.Ready(it) }
        withContext(Dispatchers.IO) {
            onStep(1, "Checking previous session")
            val version = CrashManager.appVersion(this@BucketApp)
            val pendingCrash = CrashManager.readPendingCrash(filesDir, version)
            try {
                onStep(2, "Opening database")
                db.openHelper.writableDatabase
                onStep(3, "Loading your data")
                val keyStore = DbKeyStore(this@BucketApp)
                val outcome = LegacyMigrator(this@BucketApp, db, keyStore).run()
                if (outcome is MigrationOutcome.Failed) {
                    val report = pendingCrash ?: CrashManager.reportRoadblock(filesDir, IllegalStateException(outcome.message), "Migration", version)
                    return@withContext Startup.Failed(outcome.message, report)
                }
                onStep(4, "Starting app")
                val c = AppContainer(this@BucketApp, db, FieldCrypto(keyStore.load()), outcome)
                container = c
                if (pendingCrash?.kind == "crash") {
                    c.runAutoCrashBackup(pendingCrash, cacheDir)
                }
                Startup.Ready(c, pendingCrash)
            } catch (e: Exception) {
                android.util.Log.e("BucketStartup", "Startup failed", e)
                val report = pendingCrash ?: CrashManager.reportRoadblock(filesDir, e, "Startup", version)
                Startup.Failed(e.toString(), report)
            }
        }
    }
}
