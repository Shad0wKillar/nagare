package pk.nagare.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import pk.nagare.core.model.NumberGroupingStyle

private val Context.nagarePrefsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "nagare_ui_prefs",
)

enum class ThemeMode {
    DARK,
    LIGHT,
    SYSTEM,
}

data class UserPreferences(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val privacyOnLaunch: Boolean = false,
    val groupingStyle: NumberGroupingStyle = NumberGroupingStyle.STANDARD,
    val showZeroDecimalsOnSummary: Boolean = true,
    val onboardingCompleted: Boolean = false,
    val onboardingAutoPrompted: Boolean = false,
)

class UserPreferencesRepository(private val context: Context) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val PRIVACY_ON_LAUNCH = booleanPreferencesKey("privacy_on_launch")
        val GROUPING_STYLE = stringPreferencesKey("grouping_style")
        val SHOW_ZERO_DECIMALS = booleanPreferencesKey("show_zero_decimals")
        val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        val ONBOARDING_AUTO_PROMPTED = booleanPreferencesKey("onboarding_auto_prompted")
    }

    val preferences: Flow<UserPreferences> = context.nagarePrefsDataStore.data.map { prefs ->
        UserPreferences(
            themeMode = prefs[Keys.THEME_MODE]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() }
                ?: ThemeMode.DARK,
            privacyOnLaunch = prefs[Keys.PRIVACY_ON_LAUNCH] ?: false,
            groupingStyle = prefs[Keys.GROUPING_STYLE]?.let {
                runCatching { NumberGroupingStyle.valueOf(it) }.getOrNull()
            } ?: NumberGroupingStyle.STANDARD,
            showZeroDecimalsOnSummary = prefs[Keys.SHOW_ZERO_DECIMALS] ?: true,
            onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: false,
            onboardingAutoPrompted = prefs[Keys.ONBOARDING_AUTO_PROMPTED] ?: false,
        )
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.nagarePrefsDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setPrivacyOnLaunch(enabled: Boolean) {
        context.nagarePrefsDataStore.edit { it[Keys.PRIVACY_ON_LAUNCH] = enabled }
    }

    suspend fun setGroupingStyle(style: NumberGroupingStyle) {
        context.nagarePrefsDataStore.edit { it[Keys.GROUPING_STYLE] = style.name }
    }

    suspend fun setShowZeroDecimalsOnSummary(show: Boolean) {
        context.nagarePrefsDataStore.edit { it[Keys.SHOW_ZERO_DECIMALS] = show }
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        context.nagarePrefsDataStore.edit {
            it[Keys.ONBOARDING_COMPLETED] = completed
            if (completed) {
                it[Keys.ONBOARDING_AUTO_PROMPTED] = true
            }
        }
    }

    suspend fun setOnboardingAutoPrompted(prompted: Boolean) {
        context.nagarePrefsDataStore.edit { it[Keys.ONBOARDING_AUTO_PROMPTED] = prompted }
    }
}
