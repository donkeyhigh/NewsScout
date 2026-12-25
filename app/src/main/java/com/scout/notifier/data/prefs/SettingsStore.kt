package com.scout.notifier.data.prefs

import android.content.Context
import android.content.SharedPreferences
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.scout.notifier.data.gemini.GeminiModelCatalog
import com.scout.notifier.data.gemini.GeminiModelOption
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import java.time.LocalTime

private val Context.scoutDataStore: DataStore<Preferences> by preferencesDataStore(name = "scout_settings")

data class AppSettings(
    val globalPause: Boolean = false,
    val quietHoursEnabled: Boolean = true,
    val quietStartHour: Int = 23,
    val quietStartMinute: Int = 0,
    val quietEndHour: Int = 7,
    val quietEndMinute: Int = 0,
    val digestEnabled: Boolean = false,
    val digestHour: Int = 8,
    val digestMinute: Int = 0,
    val autoSelectModel: Boolean = true,
    val preferredModel: String = SettingsStore.DEFAULT_CHECK_MODEL,
    val liteModel: String = SettingsStore.DEFAULT_LITE_MODEL,
    val availableModels: List<GeminiModelOption> = GeminiModelCatalog.FALLBACK_OPTIONS,
    val totalPromptTokens: Long = 0L,
    val totalCandidateTokens: Long = 0L,
    val totalTokensUsed: Long = 0L,
    val totalChecksCount: Long = 0L,
    val hasApiKey: Boolean = false,
    val hasGithubGistToken: Boolean = false,
    val rssGistId: String = "",
    val rssGistOwner: String = "",
    val rssGistMasterUrl: String = "",
    val rssLastSyncedAt: Long = 0L,
    val voiceLanguageCode: String = DEFAULT_VOICE_LANGUAGE
) {
    companion object {
        const val DEFAULT_VOICE_LANGUAGE = "nb-NO"
    }
    fun isWithinQuietHours(now: LocalTime = LocalTime.now()): Boolean {
        if (!quietHoursEnabled) return false
        val start = LocalTime.of(quietStartHour.coerceIn(0, 23), quietStartMinute.coerceIn(0, 59))
        val end = LocalTime.of(quietEndHour.coerceIn(0, 23), quietEndMinute.coerceIn(0, 59))
        if (start == end) return false
        return if (start.isBefore(end)) {
            !now.isBefore(start) && now.isBefore(end)
        } else {
            // Overnight range (e.g. 23:00 -> 07:00)
            !now.isBefore(start) || now.isBefore(end)
        }
    }
}

class SettingsStore(private val context: Context) {

    private val encryptedPrefs: SharedPreferences by lazy {
        createEncryptedPrefs(context.applicationContext)
    }

    private val hasApiKeyState = MutableStateFlow(readApiKeyInternal().isNotBlank())
    private val hasGithubTokenState = MutableStateFlow(readGithubGistTokenInternal().isNotBlank())

    val settingsFlow: Flow<AppSettings> = combine(
        context.scoutDataStore.data,
        hasApiKeyState,
        hasGithubTokenState
    ) { prefs, hasKey, hasGistToken ->
        val cachedModels = GeminiModelCatalog.decodeCachedList(
            prefs[KEY_CACHED_MODELS_JSON].orEmpty()
        )
        val bestDefault = cachedModels.firstOrNull()?.id ?: DEFAULT_CHECK_MODEL

        val savedPreferred = prefs[KEY_PREFERRED_MODEL]?.trim().orEmpty()
        val savedLite = prefs[KEY_LITE_MODEL]?.trim().orEmpty()

        // Automatically migrate retired legacy defaults (e.g. gemini-2.5-flash) to modern live models
        val resolvedPreferred = if (GeminiModelCatalog.isRetiredLegacyModel(savedPreferred)) {
            bestDefault
        } else {
            savedPreferred.removePrefix("models/")
        }

        val resolvedLite = if (GeminiModelCatalog.isRetiredLegacyModel(savedLite)) {
            resolvedPreferred
        } else {
            savedLite.removePrefix("models/")
        }

        AppSettings(
            globalPause = prefs[KEY_GLOBAL_PAUSE] ?: false,
            quietHoursEnabled = prefs[KEY_QUIET_ENABLED] ?: true,
            quietStartHour = prefs[KEY_QUIET_START_HOUR] ?: 23,
            quietStartMinute = prefs[KEY_QUIET_START_MINUTE] ?: 0,
            quietEndHour = prefs[KEY_QUIET_END_HOUR] ?: 7,
            quietEndMinute = prefs[KEY_QUIET_END_MINUTE] ?: 0,
            digestEnabled = prefs[KEY_DIGEST_ENABLED] ?: false,
            digestHour = prefs[KEY_DIGEST_HOUR] ?: 8,
            digestMinute = prefs[KEY_DIGEST_MINUTE] ?: 0,
            autoSelectModel = prefs[KEY_AUTO_SELECT_MODEL] ?: true,
            preferredModel = resolvedPreferred,
            liteModel = resolvedLite,
            availableModels = cachedModels,
            totalPromptTokens = prefs[KEY_PROMPT_TOKENS] ?: 0L,
            totalCandidateTokens = prefs[KEY_CANDIDATE_TOKENS] ?: 0L,
            totalTokensUsed = prefs[KEY_TOTAL_TOKENS] ?: 0L,
            totalChecksCount = prefs[KEY_TOTAL_CHECKS] ?: 0L,
            hasApiKey = hasKey,
            hasGithubGistToken = hasGistToken,
            rssGistId = prefs[KEY_RSS_GIST_ID].orEmpty(),
            rssGistOwner = prefs[KEY_RSS_GIST_OWNER].orEmpty(),
            rssGistMasterUrl = prefs[KEY_RSS_GIST_MASTER_URL].orEmpty(),
            rssLastSyncedAt = prefs[KEY_RSS_LAST_SYNCED_AT] ?: 0L,
            voiceLanguageCode = prefs[KEY_VOICE_LANGUAGE]?.trim()?.ifEmpty { AppSettings.DEFAULT_VOICE_LANGUAGE }
                ?: AppSettings.DEFAULT_VOICE_LANGUAGE
        )
    }

    suspend fun getSnapshot(): AppSettings = settingsFlow.first()

    fun getApiKey(): String = readApiKeyInternal()

    fun setApiKey(apiKey: String) {
        val cleaned = apiKey.trim()
        encryptedPrefs.edit().putString(SECRET_GEMINI_API_KEY, cleaned).apply()
        hasApiKeyState.value = cleaned.isNotBlank()
    }

    fun getGithubGistToken(): String = readGithubGistTokenInternal()

    fun setGithubGistToken(token: String) {
        val cleaned = token.trim()
        encryptedPrefs.edit().putString(SECRET_GITHUB_GIST_TOKEN, cleaned).apply()
        hasGithubTokenState.value = cleaned.isNotBlank()
    }

    suspend fun saveRssGistMetadata(
        gistId: String,
        owner: String,
        masterRawUrl: String,
        syncedAt: Long = System.currentTimeMillis()
    ) {
        context.scoutDataStore.edit { prefs ->
            prefs[KEY_RSS_GIST_ID] = gistId.trim()
            prefs[KEY_RSS_GIST_OWNER] = owner.trim()
            prefs[KEY_RSS_GIST_MASTER_URL] = masterRawUrl.trim()
            prefs[KEY_RSS_LAST_SYNCED_AT] = syncedAt
        }
    }

    suspend fun clearRssGistMetadata() {
        context.scoutDataStore.edit { prefs ->
            prefs.remove(KEY_RSS_GIST_ID)
            prefs.remove(KEY_RSS_GIST_OWNER)
            prefs.remove(KEY_RSS_GIST_MASTER_URL)
            prefs.remove(KEY_RSS_LAST_SYNCED_AT)
        }
    }

    suspend fun setGlobalPause(paused: Boolean) {
        context.scoutDataStore.edit { it[KEY_GLOBAL_PAUSE] = paused }
    }

    suspend fun setVoiceLanguage(languageCode: String) {
        val cleaned = languageCode.trim().ifEmpty { AppSettings.DEFAULT_VOICE_LANGUAGE }
        context.scoutDataStore.edit { prefs ->
            prefs[KEY_VOICE_LANGUAGE] = cleaned
        }
    }

    suspend fun setQuietHours(
        enabled: Boolean,
        startHour: Int,
        startMinute: Int,
        endHour: Int,
        endMinute: Int
    ) {
        context.scoutDataStore.edit { prefs ->
            prefs[KEY_QUIET_ENABLED] = enabled
            prefs[KEY_QUIET_START_HOUR] = startHour.coerceIn(0, 23)
            prefs[KEY_QUIET_START_MINUTE] = startMinute.coerceIn(0, 59)
            prefs[KEY_QUIET_END_HOUR] = endHour.coerceIn(0, 23)
            prefs[KEY_QUIET_END_MINUTE] = endMinute.coerceIn(0, 59)
        }
    }

    suspend fun setDigestSettings(enabled: Boolean, hour: Int, minute: Int) {
        context.scoutDataStore.edit { prefs ->
            prefs[KEY_DIGEST_ENABLED] = enabled
            prefs[KEY_DIGEST_HOUR] = hour.coerceIn(0, 23)
            prefs[KEY_DIGEST_MINUTE] = minute.coerceIn(0, 59)
        }
    }

    suspend fun setAutoSelectModel(autoSelect: Boolean) {
        context.scoutDataStore.edit { prefs ->
            prefs[KEY_AUTO_SELECT_MODEL] = autoSelect
            if (autoSelect) {
                val cached = GeminiModelCatalog.decodeCachedList(
                    prefs[KEY_CACHED_MODELS_JSON].orEmpty()
                )
                val topModel = cached.firstOrNull()?.id ?: DEFAULT_CHECK_MODEL
                val currentPref = prefs[KEY_PREFERRED_MODEL]
                if (GeminiModelCatalog.isRetiredLegacyModel(currentPref)) {
                    prefs[KEY_PREFERRED_MODEL] = topModel
                    prefs[KEY_LITE_MODEL] = topModel
                }
            }
        }
    }

    suspend fun setModels(
        preferredModel: String,
        liteModel: String = preferredModel,
        autoSelect: Boolean? = null
    ) {
        val cleanPreferred = preferredModel.trim().removePrefix("models/").ifEmpty { DEFAULT_CHECK_MODEL }
        val cleanLite = liteModel.trim().removePrefix("models/").ifEmpty { cleanPreferred }
        context.scoutDataStore.edit { prefs ->
            prefs[KEY_PREFERRED_MODEL] = cleanPreferred
            prefs[KEY_LITE_MODEL] = cleanLite
            if (autoSelect != null) {
                prefs[KEY_AUTO_SELECT_MODEL] = autoSelect
            }
        }
    }

    suspend fun saveDiscoveredModels(
        models: List<GeminiModelOption>,
        verifiedActiveModel: String? = null,
        forceApplyActiveModel: Boolean = false
    ) {
        context.scoutDataStore.edit { prefs ->
            if (models.isNotEmpty()) {
                prefs[KEY_CACHED_MODELS_JSON] = GeminiModelCatalog.encodeCachedList(models)
            }
            val isAuto = prefs[KEY_AUTO_SELECT_MODEL] ?: true
            val currentPref = prefs[KEY_PREFERRED_MODEL]
            val candidateActive = verifiedActiveModel?.trim()?.removePrefix("models/")
                ?.takeIf { it.isNotEmpty() }

            if (candidateActive != null &&
                (forceApplyActiveModel || isAuto || GeminiModelCatalog.isRetiredLegacyModel(currentPref))
            ) {
                prefs[KEY_PREFERRED_MODEL] = candidateActive
                prefs[KEY_LITE_MODEL] = candidateActive
            }
        }
    }

    suspend fun recordTokenUsage(
        promptTokens: Int,
        candidateTokens: Int,
        totalTokens: Int,
        incrementCheckCount: Boolean = false
    ) {
        context.scoutDataStore.edit { prefs ->
            prefs[KEY_PROMPT_TOKENS] = (prefs[KEY_PROMPT_TOKENS] ?: 0L) + promptTokens.coerceAtLeast(0)
            prefs[KEY_CANDIDATE_TOKENS] = (prefs[KEY_CANDIDATE_TOKENS] ?: 0L) + candidateTokens.coerceAtLeast(0)
            val resolvedTotal = if (totalTokens > 0) totalTokens else (promptTokens + candidateTokens)
            prefs[KEY_TOTAL_TOKENS] = (prefs[KEY_TOTAL_TOKENS] ?: 0L) + resolvedTotal.coerceAtLeast(0)
            if (incrementCheckCount) {
                prefs[KEY_TOTAL_CHECKS] = (prefs[KEY_TOTAL_CHECKS] ?: 0L) + 1L
            }
        }
    }

    suspend fun resetTokenCounters() {
        context.scoutDataStore.edit { prefs ->
            prefs[KEY_PROMPT_TOKENS] = 0L
            prefs[KEY_CANDIDATE_TOKENS] = 0L
            prefs[KEY_TOTAL_TOKENS] = 0L
            prefs[KEY_TOTAL_CHECKS] = 0L
        }
    }

    private fun readApiKeyInternal(): String {
        return encryptedPrefs.getString(SECRET_GEMINI_API_KEY, "")?.trim().orEmpty()
    }

    private fun readGithubGistTokenInternal(): String {
        return encryptedPrefs.getString(SECRET_GITHUB_GIST_TOKEN, "")?.trim().orEmpty()
    }

    private fun createEncryptedPrefs(appContext: Context): SharedPreferences {
        return try {
            buildEncryptedPrefs(appContext)
        } catch (_: Exception) {
            // Recover gracefully if Android Keystore key was invalidated after OS restore
            appContext.deleteSharedPreferences(ENCRYPTED_PREFS_FILE)
            buildEncryptedPrefs(appContext)
        }
    }

    private fun buildEncryptedPrefs(appContext: Context): SharedPreferences {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            appContext,
            ENCRYPTED_PREFS_FILE,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    companion object {
        const val DEFAULT_CHECK_MODEL = GeminiModelCatalog.DEFAULT_MODERN_MODEL
        const val DEFAULT_LITE_MODEL = GeminiModelCatalog.DEFAULT_MODERN_MODEL

        private const val ENCRYPTED_PREFS_FILE = "scout_secure_secrets"
        private const val SECRET_GEMINI_API_KEY = "gemini_api_key"
        private const val SECRET_GITHUB_GIST_TOKEN = "github_gist_token"

        private val KEY_GLOBAL_PAUSE = booleanPreferencesKey("global_pause")
        private val KEY_QUIET_ENABLED = booleanPreferencesKey("quiet_hours_enabled")
        private val KEY_QUIET_START_HOUR = intPreferencesKey("quiet_start_hour")
        private val KEY_QUIET_START_MINUTE = intPreferencesKey("quiet_start_minute")
        private val KEY_QUIET_END_HOUR = intPreferencesKey("quiet_end_hour")
        private val KEY_QUIET_END_MINUTE = intPreferencesKey("quiet_end_minute")
        private val KEY_DIGEST_ENABLED = booleanPreferencesKey("digest_enabled")
        private val KEY_DIGEST_HOUR = intPreferencesKey("digest_hour")
        private val KEY_DIGEST_MINUTE = intPreferencesKey("digest_minute")
        private val KEY_AUTO_SELECT_MODEL = booleanPreferencesKey("auto_select_model")
        private val KEY_PREFERRED_MODEL = stringPreferencesKey("preferred_model")
        private val KEY_LITE_MODEL = stringPreferencesKey("lite_model")
        private val KEY_CACHED_MODELS_JSON = stringPreferencesKey("cached_models_json")
        private val KEY_PROMPT_TOKENS = longPreferencesKey("total_prompt_tokens")
        private val KEY_CANDIDATE_TOKENS = longPreferencesKey("total_candidate_tokens")
        private val KEY_TOTAL_TOKENS = longPreferencesKey("total_tokens_used")
        private val KEY_TOTAL_CHECKS = longPreferencesKey("total_checks_count")
        private val KEY_RSS_GIST_ID = stringPreferencesKey("rss_gist_id")
        private val KEY_RSS_GIST_OWNER = stringPreferencesKey("rss_gist_owner")
        private val KEY_RSS_GIST_MASTER_URL = stringPreferencesKey("rss_gist_master_url")
        private val KEY_RSS_LAST_SYNCED_AT = longPreferencesKey("rss_last_synced_at")
        private val KEY_VOICE_LANGUAGE = stringPreferencesKey("voice_language_code")

        @Volatile
        private var INSTANCE: SettingsStore? = null

        fun getInstance(context: Context): SettingsStore {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: SettingsStore(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
