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
import pk.nagare.app.bridge.NagareBridge
import pk.nagare.app.data.ThemeMode
import pk.nagare.app.data.UserPreferencesRepository
import pk.nagare.app.platform.capture.CaptureIngestionService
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
    val database: NagareDatabase = NagareDatabase.create(appContext)
    val ledgerRepository: NagareLedgerRepository = NagareLedgerRepository(database)
    val captureIngestionService: CaptureIngestionService =
        CaptureIngestionService(database, ledgerRepository)
    val syncGateway: SyncGateway = LocalOnlySyncGateway
    val voiceCapturePort: VoiceCapturePort = DisabledVoiceCapturePort
    val bridge: NagareBridge = NagareBridge(this)

    private val _isSeeded = MutableStateFlow(false)
    val isSeeded: StateFlow<Boolean> = _isSeeded.asStateFlow()

    init {
        appScope.launch(Dispatchers.IO) {
            ledgerRepository.ensureSeeded()
            _isSeeded.value = true
            // Sweep any raw SMS/notification events that arrived before process death
            runCatching { captureIngestionService.processPendingQueue() }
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
