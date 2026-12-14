package pk.nagare.app.app

import android.app.Application
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import pk.nagare.app.data.UserPreferencesRepository
import pk.nagare.core.database.NagareDatabase
import pk.nagare.core.database.repository.NagareLedgerRepository
import pk.nagare.core.sync.LocalOnlySyncGateway
import pk.nagare.core.sync.SyncGateway
import pk.nagare.core.voice.DisabledVoiceCapturePort
import pk.nagare.core.voice.VoiceCapturePort

/**
 * Manual DI container for Nagare. Keeps build times fast without extra DI codegen
 * and makes swapping gateways/repositories in tests trivial.
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val userPreferencesRepository: UserPreferencesRepository =
        UserPreferencesRepository(appContext)
    val database: NagareDatabase = NagareDatabase.create(appContext)
    val ledgerRepository: NagareLedgerRepository = NagareLedgerRepository(database)
    val syncGateway: SyncGateway = LocalOnlySyncGateway
    val voiceCapturePort: VoiceCapturePort = DisabledVoiceCapturePort

    init {
        appScope.launch(Dispatchers.IO) {
            ledgerRepository.ensureSeeded()
        }
    }
}

class NagareApplication : Application() {
    lateinit var appContainer: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        appContainer = AppContainer(this)
    }
}
