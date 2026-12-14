package pk.nagare.app.app

import android.app.Application
import android.content.Context
import pk.nagare.app.data.UserPreferencesRepository
import pk.nagare.core.sync.LocalOnlySyncGateway
import pk.nagare.core.sync.SyncGateway
import pk.nagare.core.voice.DisabledVoiceCapturePort
import pk.nagare.core.voice.VoiceCapturePort

/**
 * Manual DI container for Nagare. Keeps build times fast without extra DI codegen
 * and makes swapping gateways/repositories in tests trivial.
 */
class AppContainer(context: Context) {
    val userPreferencesRepository: UserPreferencesRepository =
        UserPreferencesRepository(context.applicationContext)
    val syncGateway: SyncGateway = LocalOnlySyncGateway
    val voiceCapturePort: VoiceCapturePort = DisabledVoiceCapturePort
}

class NagareApplication : Application() {
    lateinit var appContainer: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        appContainer = AppContainer(this)
    }
}
