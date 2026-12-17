package pk.nagare.app.app

import android.app.Application
import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import pk.nagare.app.BuildConfig
import pk.nagare.app.bridge.NagareBridge
import pk.nagare.app.data.CloudBackupStore
import pk.nagare.app.data.ThemeMode
import pk.nagare.app.data.UserPreferencesRepository
import pk.nagare.app.platform.capture.CaptureIngestionService
import pk.nagare.app.platform.cloud.CloudBackupClient
import pk.nagare.app.platform.cloud.CloudBackupCoordinator
import pk.nagare.app.platform.cloud.DirectR2CloudBackend
import pk.nagare.app.platform.cloud.WorkerCloudBackend
import pk.nagare.core.database.NagareDatabase
import pk.nagare.core.database.repository.NagareLedgerRepository
import pk.nagare.core.sync.LocalOnlySyncGateway
import pk.nagare.core.sync.SyncGateway
import pk.nagare.core.voice.DisabledVoiceCapturePort
import pk.nagare.core.voice.VoiceCapturePort

/**
 * Manual DI container for Nagare. Keeps cold-start instant without heavy DI frameworks.
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val userPreferencesRepository: UserPreferencesRepository =
        UserPreferencesRepository(appContext)
    val cloudBackupStore: CloudBackupStore =
        CloudBackupStore(appContext)
    val database: NagareDatabase = NagareDatabase.create(appContext)
    val ledgerRepository: NagareLedgerRepository = NagareLedgerRepository(database)
    val captureIngestionService: CaptureIngestionService =
        CaptureIngestionService(database, ledgerRepository)
    val cloudBackupClient: CloudBackupClient = CloudBackupClient()
    val workerCloudBackend: WorkerCloudBackend = WorkerCloudBackend(cloudBackupClient)
    val directR2CloudBackend: DirectR2CloudBackend = DirectR2CloudBackend(quotaLedger = cloudBackupStore)
    val cloudBackupCoordinator: CloudBackupCoordinator = CloudBackupCoordinator(
        appContext = appContext,
        db = database,
        store = cloudBackupStore,
        workerBackend = workerCloudBackend,
        directR2Backend = directR2CloudBackend,
    )
    val syncGateway: SyncGateway = LocalOnlySyncGateway
    val voiceCapturePort: VoiceCapturePort = DisabledVoiceCapturePort
    val bridge: NagareBridge = NagareBridge(this)

    private val _isSeeded = MutableStateFlow(false)
    val isSeeded: StateFlow<Boolean> = _isSeeded.asStateFlow()

    init {
        appScope.launch(Dispatchers.IO) {
            ledgerRepository.ensureSeeded()
            runCatching { ledgerRepository.ensureBillCycles() }
            _isSeeded.value = true
            // Sweep any raw SMS/notification events that arrived before process death
            if (BuildConfig.AUTO_CAPTURE_ENABLED) {
                runCatching { captureIngestionService.processPendingQueue() }
            }
        }
        // Automatically debounce cloud backup (60m, KEEP policy) whenever new ledger mutations arrive
        appScope.launch(Dispatchers.IO) {
            var lastCount = -1
            database.syncOutboxDao().observePendingCount().collect { count ->
                if (lastCount >= 0 && count > lastCount) {
                    runCatching { cloudBackupCoordinator.scheduleDebouncedBackupIfEnabled() }
                }
                lastCount = count
            }
        }
    }
}

class NagareApplication : Application() {
    lateinit var appContainer: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        applySavedNightMode(this)
        appContainer = AppContainer(this)
    }

    companion object {
        private const val BOOT_PREFS = "nagare_boot_prefs"
        private const val KEY_THEME = "theme_mode"
        private const val KEY_PRIVACY_ON_LAUNCH = "privacy_on_launch"

        @JvmStatic
        fun saveBootThemeMode(context: Context, mode: ThemeMode) {
            context.getSharedPreferences(BOOT_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_THEME, mode.name)
                .apply()
            applyNightMode(mode)
        }

        @JvmStatic
        fun saveBootPrivacyOnLaunch(context: Context, enabled: Boolean) {
            context.getSharedPreferences(BOOT_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_PRIVACY_ON_LAUNCH, enabled)
                .apply()
        }

        @JvmStatic
        fun readBootPrivacyOnLaunch(context: Context): Boolean =
            context.getSharedPreferences(BOOT_PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_PRIVACY_ON_LAUNCH, false)

        @JvmStatic
        fun applySavedNightMode(context: Context) {
            val raw = context.getSharedPreferences(BOOT_PREFS, Context.MODE_PRIVATE)
                .getString(KEY_THEME, ThemeMode.DARK.name)
            val mode = runCatching { ThemeMode.valueOf(raw ?: ThemeMode.DARK.name) }
                .getOrDefault(ThemeMode.DARK)
            applyNightMode(mode)
        }

        @JvmStatic
        fun applyNightMode(mode: ThemeMode) {
            val nightMode = when (mode) {
                ThemeMode.DARK -> AppCompatDelegate.MODE_NIGHT_YES
                ThemeMode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                ThemeMode.SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
            if (AppCompatDelegate.getDefaultNightMode() != nightMode) {
                AppCompatDelegate.setDefaultNightMode(nightMode)
            }
        }
    }
}
