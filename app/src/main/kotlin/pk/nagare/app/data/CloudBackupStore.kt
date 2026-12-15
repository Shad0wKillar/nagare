package pk.nagare.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import pk.nagare.app.platform.cloud.R2ClientQuotaLedger
import pk.nagare.app.platform.cloud.R2LocalOpUsage
import pk.nagare.app.platform.cloud.R2QuotaReserveResult
import pk.nagare.core.sync.DerivedMasterKey
import pk.nagare.core.sync.NagareBackupCrypto
import pk.nagare.core.sync.R2SigV4Signer
import java.net.URI
import java.security.GeneralSecurityException
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import java.util.Base64
import java.util.Locale
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.nagareCloudDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "nagare_cloud_backup_prefs",
)

enum class CloudBackendMode {
    NONE,
    WORKER,
    DIRECT_R2,
}

@Serializable
data class R2Credentials(
    val accessKeyId: String,
    val secretAccessKey: String,
)

sealed interface ActiveBackendCredentials {
    data class Worker(
        val workerUrl: String,
        val syncToken: String,
    ) : ActiveBackendCredentials

    data class DirectR2(
        val endpointUrl: String,
        val bucketName: String,
        val accessKeyId: String,
        val secretAccessKey: String,
    ) : ActiveBackendCredentials
}

data class CloudBackupConfig(
    val backendMode: CloudBackendMode = CloudBackendMode.NONE,
    val workerUrl: String = "",
    val hasSyncToken: Boolean = false,
    val r2EndpointUrl: String = "",
    val r2BucketName: String = "",
    val hasR2Credentials: Boolean = false,
    val hasCachedMasterKey: Boolean = false,
    val autoBackupEnabled: Boolean = false,
    val wifiOnly: Boolean = true,
    val lastBackupEpochMs: Long? = null,
    val lastBackupExportedAtEpochMs: Long? = null,
    val lastBackupId: String? = null,
    val lastBackupSizeBytes: Long? = null,
    val lastBackupTxnCount: Int? = null,
    val lastError: String? = null,
    val restoreGeneration: Long = 0L,
    val keyNeedsReentry: Boolean = false,
) {
    val isWorkerConfigured: Boolean get() = workerUrl.isNotBlank() && hasSyncToken
    val isDirectR2Configured: Boolean
        get() = r2EndpointUrl.isNotBlank() && r2BucketName.isNotBlank() && hasR2Credentials

    val isEndpointConfigured: Boolean
        get() = when (backendMode) {
            CloudBackendMode.WORKER -> isWorkerConfigured
            CloudBackendMode.DIRECT_R2 -> isDirectR2Configured
            CloudBackendMode.NONE -> false
        }

    val isReadyForAutoBackup: Boolean
        get() = isEndpointConfigured && hasCachedMasterKey && !keyNeedsReentry && autoBackupEnabled

    val activeTargetDisplay: String
        get() = when (backendMode) {
            CloudBackendMode.WORKER -> workerUrl
            CloudBackendMode.DIRECT_R2 -> "R2 · $r2BucketName"
            CloudBackendMode.NONE -> ""
        }
}

sealed interface SecretUnwrapResult<out T> {
    data class Ok<T>(val value: T) : SecretUnwrapResult<T>
    data object NotConfigured : SecretUnwrapResult<Nothing>
    data class KeyInvalidated(val reason: String, val keyAliasInvalidated: Boolean = true) : SecretUnwrapResult<Nothing>
    data class TransientError(val reason: String) : SecretUnwrapResult<Nothing>
}

sealed interface BackendCredentialLookup {
    data class Ready(
        val credentials: ActiveBackendCredentials,
        val generation: Long,
    ) : BackendCredentialLookup
    data class NotConfigured(val reason: String) : BackendCredentialLookup
    data class PermanentFailure(val reason: String) : BackendCredentialLookup
    data class TransientFailure(val reason: String) : BackendCredentialLookup
}

sealed interface BackupCredentialSnapshot {
    data class Ready(
        val credentials: ActiveBackendCredentials,
        val derivedKey: DerivedMasterKey,
        val generationAtCredentialRead: Long,
    ) : BackupCredentialSnapshot
    data class NotConfigured(val reason: String) : BackupCredentialSnapshot
    data class PermanentFailure(val reason: String) : BackupCredentialSnapshot
    data class TransientFailure(val reason: String) : BackupCredentialSnapshot
}

private data class WrapOutcome(
    val encodedCiphertext: String,
    val rotatedDeadKeyAlias: Boolean,
    val createdFreshAlias: Boolean,
)

/**
 * Persists multi-backend cloud backup settings (Direct BYO Cloudflare R2 + Self-Hosted Sync Worker),
 * durable `restoreGeneration`/`configGeneration`, dedup HMAC, per-device R2 safeguard counters,
 * and Android Keystore-wrapped secrets inside Jetpack DataStore (zero deprecated `EncryptedSharedPreferences`).
 *
 * Security & Concurrency Invariants:
 * - All credential reads/writes/invalidations are serialized under [CREDENTIAL_MUTEX] -> [KEYSTORE_LOCK].
 * - Uses Android Keystore AES-256-GCM wrapping key with `setUserAuthenticationRequired(false)`
 *   so silent background `WorkManager` backups succeed while the device screen is locked.
 * - Transient Keystore daemon errors return [SecretUnwrapResult.TransientError] and NEVER wipe
 *   persisted secrets. Only permanent invalidation/missing key/corrupt ciphertext triggers recovery.
 * - When a dead Keystore alias is rotated or invalidated, ALL sibling Keystore-wrapped secrets
 *   (Worker sync token, R2 credentials blob, master key) are wiped cleanly together.
 * - Switching between Direct R2 and Self-Hosted Worker bumps `restoreGeneration`, clears stale
 *   dedup/last-backup metadata, and PRESERVES `WRAPPED_MASTER_KEY` so the user's passphrase keeps working.
 */
class CloudBackupStore(private val context: Context) : R2ClientQuotaLedger {

    private val json = Json { ignoreUnknownKeys = true }

    private object Keys {
        val BACKEND_MODE = stringPreferencesKey("backend_mode")
        val WORKER_URL = stringPreferencesKey("worker_url")
        val WRAPPED_SYNC_TOKEN = stringPreferencesKey("wrapped_sync_token")
        val R2_ENDPOINT_URL = stringPreferencesKey("r2_endpoint_url")
        val R2_BUCKET_NAME = stringPreferencesKey("r2_bucket_name")
        val WRAPPED_R2_CREDENTIALS = stringPreferencesKey("wrapped_r2_credentials")
        val WRAPPED_MASTER_KEY = stringPreferencesKey("wrapped_master_key")
        val KDF_SALT_B64 = stringPreferencesKey("kdf_salt_b64")
        val KDF_ITERATIONS = intPreferencesKey("kdf_iterations")
        val AUTO_BACKUP_ENABLED = booleanPreferencesKey("auto_backup_enabled")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val LAST_BACKUP_EPOCH_MS = longPreferencesKey("last_backup_epoch_ms")
        val LAST_BACKUP_EXPORTED_AT_EPOCH_MS = longPreferencesKey("last_backup_exported_at_epoch_ms")
        val LAST_BACKUP_ID = stringPreferencesKey("last_backup_id")
        val LAST_BACKUP_SIZE_BYTES = longPreferencesKey("last_backup_size_bytes")
        val LAST_BACKUP_TXN_COUNT = intPreferencesKey("last_backup_txn_count")
        val LAST_ERROR = stringPreferencesKey("last_error")
        val LAST_UPLOADED_CONTENT_HMAC = stringPreferencesKey("last_uploaded_content_hmac")
        val RESTORE_GENERATION = longPreferencesKey("restore_generation")
        val KEY_NEEDS_REENTRY = booleanPreferencesKey("key_needs_reentry")

        // Per-device UTC monthly Direct R2 safeguard counters
        val R2_COUNTER_MONTH = stringPreferencesKey("r2_counter_month")
        val R2_CLASS_A_OPS = longPreferencesKey("r2_class_a_ops")
        val R2_CLASS_B_OPS = longPreferencesKey("r2_class_b_ops")
        val R2_DELETE_OPS = longPreferencesKey("r2_delete_ops")
    }

    val configFlow: Flow<CloudBackupConfig> = context.nagareCloudDataStore.data.map { prefs ->
        prefs.toCloudBackupConfig()
    }

    suspend fun getConfig(): CloudBackupConfig = configFlow.first()

    suspend fun getRestoreGeneration(): Long =
        context.nagareCloudDataStore.data.first()[Keys.RESTORE_GENERATION] ?: 0L

    suspend fun getLastUploadedContentHmac(): String? =
        context.nagareCloudDataStore.data.first()[Keys.LAST_UPLOADED_CONTENT_HMAC]

    /**
     * Validates and saves Self-Hosted Cloudflare Sync Worker URL & Keystore-wrapped API token.
     * Switches active mode to [CloudBackendMode.WORKER] while preserving `WRAPPED_MASTER_KEY`.
     */
    suspend fun saveEndpointAndToken(rawWorkerUrl: String, rawSyncToken: String) = withContext(Dispatchers.IO) {
        val normalizedUrl = normalizeAndValidateHttpsUrl(rawWorkerUrl)
        val trimmedToken = rawSyncToken.trim()
        require(trimmedToken.length in 32..256 && trimmedToken.all { it.code in 0x21..0x7E }) {
            "Sync API token must be 32–256 printable ASCII characters"
        }

        CREDENTIAL_MUTEX.withLock {
            val tokenBytes = trimmedToken.toByteArray(Charsets.UTF_8)
            val wrap = try {
                wrapWithKeystore(tokenBytes)
            } finally {
                tokenBytes.fill(0)
            }

            context.nagareCloudDataStore.edit { prefs ->
                val prevMode = resolveBackendMode(prefs)
                val previousUrl = prefs[Keys.WORKER_URL]
                prefs[Keys.BACKEND_MODE] = CloudBackendMode.WORKER.name
                prefs[Keys.WORKER_URL] = normalizedUrl
                prefs[Keys.WRAPPED_SYNC_TOKEN] = wrap.encodedCiphertext
                // Bump durable generation to fence any in-flight uploads
                prefs[Keys.RESTORE_GENERATION] = (prefs[Keys.RESTORE_GENERATION] ?: 0L) + 1L

                val hasExistingSibling = !prefs[Keys.WRAPPED_R2_CREDENTIALS].isNullOrBlank() ||
                    !prefs[Keys.WRAPPED_MASTER_KEY].isNullOrBlank()
                if (wrap.rotatedDeadKeyAlias || (wrap.createdFreshAlias && hasExistingSibling)) {
                    // All sibling secrets encrypted under the vanished/dead Keystore alias must be cleared together
                    prefs.remove(Keys.WRAPPED_R2_CREDENTIALS)
                    prefs.remove(Keys.WRAPPED_MASTER_KEY)
                    prefs.remove(Keys.KDF_SALT_B64)
                    prefs.remove(Keys.KDF_ITERATIONS)
                    prefs[Keys.KEY_NEEDS_REENTRY] = true
                    prefs[Keys.LAST_ERROR] = "Keystore reset; please re-enter your Sync Passphrase"
                } else {
                    if (!prefs[Keys.WRAPPED_MASTER_KEY].isNullOrBlank() || prefs[Keys.KEY_NEEDS_REENTRY] != true) {
                        prefs[Keys.KEY_NEEDS_REENTRY] = false
                        prefs.remove(Keys.LAST_ERROR)
                    }
                }

                if (prevMode != CloudBackendMode.WORKER || previousUrl != normalizedUrl) {
                    clearLastBackupMetadata(prefs)
                }
            }
        }
    }

    /**
     * Validates and saves Direct BYO Cloudflare R2 endpoint, bucket name, and atomic Keystore-wrapped
     * S3 Access Key ID + Secret Access Key. Switches active mode to [CloudBackendMode.DIRECT_R2]
     * while preserving `WRAPPED_MASTER_KEY`.
     */
    suspend fun saveDirectR2Config(
        rawEndpointOrAccountId: String,
        rawBucketName: String,
        rawAccessKeyId: String,
        rawSecretAccessKey: String,
    ) = withContext(Dispatchers.IO) {
        val normalizedEndpoint = R2SigV4Signer.normalizeAndValidateR2Endpoint(rawEndpointOrAccountId)
        val normalizedBucket = R2SigV4Signer.normalizeAndValidateR2BucketName(rawBucketName)
        val accessKeyId = rawAccessKeyId.trim()
        val secretAccessKey = rawSecretAccessKey.trim()
        require(accessKeyId.length in 16..128 && accessKeyId.all { it.code in 0x21..0x7E } &&
            !accessKeyId.contains('/') && !accessKeyId.contains(',')) {
            "R2 Access Key ID must be 16–128 printable ASCII characters"
        }
        require(secretAccessKey.length in 32..256 && secretAccessKey.all { it.code in 0x21..0x7E }) {
            "R2 Secret Access Key must be 32–256 printable ASCII characters"
        }

        CREDENTIAL_MUTEX.withLock {
            val payloadBytes = json.encodeToString(
                R2Credentials(accessKeyId = accessKeyId, secretAccessKey = secretAccessKey),
            ).toByteArray(Charsets.UTF_8)
            val wrap = try {
                wrapWithKeystore(payloadBytes)
            } finally {
                payloadBytes.fill(0)
            }

            context.nagareCloudDataStore.edit { prefs ->
                val prevMode = resolveBackendMode(prefs)
                val prevEndpoint = prefs[Keys.R2_ENDPOINT_URL]
                val prevBucket = prefs[Keys.R2_BUCKET_NAME]
                prefs[Keys.BACKEND_MODE] = CloudBackendMode.DIRECT_R2.name
                prefs[Keys.R2_ENDPOINT_URL] = normalizedEndpoint
                prefs[Keys.R2_BUCKET_NAME] = normalizedBucket
                prefs[Keys.WRAPPED_R2_CREDENTIALS] = wrap.encodedCiphertext
                // Bump durable generation to fence any in-flight uploads
                prefs[Keys.RESTORE_GENERATION] = (prefs[Keys.RESTORE_GENERATION] ?: 0L) + 1L

                val hasExistingSibling = !prefs[Keys.WRAPPED_SYNC_TOKEN].isNullOrBlank() ||
                    !prefs[Keys.WRAPPED_MASTER_KEY].isNullOrBlank()
                if (wrap.rotatedDeadKeyAlias || (wrap.createdFreshAlias && hasExistingSibling)) {
                    prefs.remove(Keys.WRAPPED_SYNC_TOKEN)
                    prefs.remove(Keys.WRAPPED_MASTER_KEY)
                    prefs.remove(Keys.KDF_SALT_B64)
                    prefs.remove(Keys.KDF_ITERATIONS)
                    prefs[Keys.KEY_NEEDS_REENTRY] = true
                    prefs[Keys.LAST_ERROR] = "Keystore reset; please re-enter your Sync Passphrase"
                } else {
                    if (!prefs[Keys.WRAPPED_MASTER_KEY].isNullOrBlank() || prefs[Keys.KEY_NEEDS_REENTRY] != true) {
                        prefs[Keys.KEY_NEEDS_REENTRY] = false
                        prefs.remove(Keys.LAST_ERROR)
                    }
                }

                if (prevMode != CloudBackendMode.DIRECT_R2 ||
                    prevEndpoint != normalizedEndpoint ||
                    prevBucket != normalizedBucket
                ) {
                    clearLastBackupMetadata(prefs)
                }
            }
        }
    }

    /**
     * Wraps a freshly derived or rotated master key in Android Keystore and persists its
     * matching KDF salt + iterations. Clears `lastUploadedContentHmac` so passphrase setup
     * or rotation immediately uploads a fresh snapshot under the new key.
     */
    suspend fun saveMasterKey(derived: DerivedMasterKey) = withContext(Dispatchers.IO) {
        CREDENTIAL_MUTEX.withLock {
            val mk = derived.masterKey
            val salt = derived.kdfSalt
            val wrap = try {
                wrapWithKeystore(mk)
            } finally {
                mk.fill(0)
            }
            val saltB64 = Base64.getEncoder().encodeToString(salt)
            salt.fill(0)

            context.nagareCloudDataStore.edit { prefs ->
                prefs[Keys.WRAPPED_MASTER_KEY] = wrap.encodedCiphertext
                prefs[Keys.KDF_SALT_B64] = saltB64
                prefs[Keys.KDF_ITERATIONS] = derived.iterations
                // Bump durable generation on passphrase setup/rotation to fence pre-rotation uploads
                prefs[Keys.RESTORE_GENERATION] = (prefs[Keys.RESTORE_GENERATION] ?: 0L) + 1L
                val hasExistingSibling = !prefs[Keys.WRAPPED_SYNC_TOKEN].isNullOrBlank() ||
                    !prefs[Keys.WRAPPED_R2_CREDENTIALS].isNullOrBlank()
                if (wrap.rotatedDeadKeyAlias || (wrap.createdFreshAlias && hasExistingSibling)) {
                    // All sibling credentials encrypted under the vanished/dead Keystore alias must be cleared
                    prefs.remove(Keys.WRAPPED_SYNC_TOKEN)
                    prefs.remove(Keys.WRAPPED_R2_CREDENTIALS)
                    prefs[Keys.KEY_NEEDS_REENTRY] = true
                    prefs[Keys.LAST_ERROR] = "Keystore reset; please reconnect your Cloudflare vault"
                } else {
                    val cfg = prefs.toCloudBackupConfig()
                    if (cfg.isEndpointConfigured || cfg.backendMode == CloudBackendMode.NONE) {
                        prefs[Keys.KEY_NEEDS_REENTRY] = false
                        prefs.remove(Keys.LAST_ERROR)
                    }
                }
                prefs.remove(Keys.LAST_UPLOADED_CONTENT_HMAC)
            }
        }
    }

    suspend fun unwrapMasterKey(): SecretUnwrapResult<DerivedMasterKey> = withContext(Dispatchers.IO) {
        CREDENTIAL_MUTEX.withLock {
            val prefs = context.nagareCloudDataStore.data.first()
            unwrapMasterKeyLocked(prefs)
        }
    }

    suspend fun setAutoBackupSettings(enabled: Boolean, wifiOnly: Boolean): CloudBackupConfig {
        var updated = CloudBackupConfig()
        context.nagareCloudDataStore.edit { prefs ->
            prefs[Keys.AUTO_BACKUP_ENABLED] = enabled
            prefs[Keys.WIFI_ONLY] = wifiOnly
            updated = prefs.toCloudBackupConfig()
        }
        return updated
    }

    /**
     * Atomically reads active backend credentials (Worker or Direct R2) and durable generation
     * under [CREDENTIAL_MUTEX] for list/usage/download operations.
     */
    suspend fun readActiveBackendCredentials(): BackendCredentialLookup = withContext(Dispatchers.IO) {
        CREDENTIAL_MUTEX.withLock {
            val prefs = context.nagareCloudDataStore.data.first()
            readActiveBackendCredentialsLocked(prefs)
        }
    }

    /**
     * Atomically captures active backend credentials (Worker or Direct R2), unwrapped Master Key,
     * and durable generation under [CREDENTIAL_MUTEX] so concurrent backend/key edits can never
     * mix stale settings with new keys.
     */
    suspend fun readBackupExecutionSnapshot(): BackupCredentialSnapshot = withContext(Dispatchers.IO) {
        CREDENTIAL_MUTEX.withLock {
            val prefs = context.nagareCloudDataStore.data.first()
            val backend = when (val res = readActiveBackendCredentialsLocked(prefs)) {
                is BackendCredentialLookup.Ready -> res
                is BackendCredentialLookup.NotConfigured ->
                    return@withLock BackupCredentialSnapshot.NotConfigured(res.reason)
                is BackendCredentialLookup.PermanentFailure ->
                    return@withLock BackupCredentialSnapshot.PermanentFailure(res.reason)
                is BackendCredentialLookup.TransientFailure ->
                    return@withLock BackupCredentialSnapshot.TransientFailure(res.reason)
            }

            val derived = when (val mkRes = unwrapMasterKeyLocked(prefs)) {
                is SecretUnwrapResult.Ok -> mkRes.value
                is SecretUnwrapResult.NotConfigured ->
                    return@withLock BackupCredentialSnapshot.NotConfigured("Sync Passphrase is not configured")
                is SecretUnwrapResult.KeyInvalidated ->
                    return@withLock BackupCredentialSnapshot.PermanentFailure(mkRes.reason)
                is SecretUnwrapResult.TransientError ->
                    return@withLock BackupCredentialSnapshot.TransientFailure(mkRes.reason)
            }

            BackupCredentialSnapshot.Ready(
                credentials = backend.credentials,
                derivedKey = derived,
                generationAtCredentialRead = backend.generation,
            )
        }
    }

    /**
     * Records a successful upload ONLY if `restoreGeneration` still equals `expectedGeneration`,
     * preventing a pre-restore or pre-switch background upload from poisoning post-restore state.
     */
    suspend fun recordBackupSuccessIfGenerationMatches(
        expectedGeneration: Long,
        backupId: String,
        contentHmac: String,
        sizeBytes: Long,
        txnCount: Int,
        completedAtEpochMs: Long = System.currentTimeMillis(),
        exportedAtEpochMs: Long = completedAtEpochMs,
    ): Boolean {
        var recorded = false
        context.nagareCloudDataStore.edit { prefs ->
            val currentGen = prefs[Keys.RESTORE_GENERATION] ?: 0L
            if (currentGen == expectedGeneration) {
                prefs[Keys.LAST_BACKUP_ID] = backupId
                prefs[Keys.LAST_UPLOADED_CONTENT_HMAC] = contentHmac
                prefs[Keys.LAST_BACKUP_SIZE_BYTES] = sizeBytes
                prefs[Keys.LAST_BACKUP_TXN_COUNT] = txnCount
                prefs[Keys.LAST_BACKUP_EPOCH_MS] = completedAtEpochMs
                prefs[Keys.LAST_BACKUP_EXPORTED_AT_EPOCH_MS] = exportedAtEpochMs
                prefs.remove(Keys.LAST_ERROR)
                recorded = true
            }
        }
        return recorded
    }

    suspend fun recordBackupErrorIfGenerationMatches(expectedGeneration: Long, error: String): Boolean {
        var recorded = false
        context.nagareCloudDataStore.edit { prefs ->
            val currentGen = prefs[Keys.RESTORE_GENERATION] ?: 0L
            if (currentGen == expectedGeneration) {
                prefs[Keys.LAST_ERROR] = error.take(300)
                recorded = true
            }
        }
        return recorded
    }

    /**
     * Bumps durable `restoreGeneration` (survives process death) and clears
     * `lastUploadedContentHmac`. Must be called during restore so in-flight pre-restore
     * uploads cannot record success against post-restore ledger state.
     */
    suspend fun onRestoreCompleted(): Long {
        var newGen = 0L
        context.nagareCloudDataStore.edit { prefs ->
            newGen = (prefs[Keys.RESTORE_GENERATION] ?: 0L) + 1L
            prefs[Keys.RESTORE_GENERATION] = newGen
            prefs.remove(Keys.LAST_UPLOADED_CONTENT_HMAC)
            prefs.remove(Keys.LAST_ERROR)
        }
        return newGen
    }

    suspend fun clearAllCloudConfig() = withContext(Dispatchers.IO) {
        CREDENTIAL_MUTEX.withLock {
            context.nagareCloudDataStore.edit { prefs ->
                val preservedGen = prefs[Keys.RESTORE_GENERATION] ?: 0L
                val preservedMonth = prefs[Keys.R2_COUNTER_MONTH]
                val preservedClassA = prefs[Keys.R2_CLASS_A_OPS]
                val preservedClassB = prefs[Keys.R2_CLASS_B_OPS]
                val preservedDeletes = prefs[Keys.R2_DELETE_OPS]
                prefs.clear()
                prefs[Keys.RESTORE_GENERATION] = preservedGen + 1L
                // Preserve monthly device op safeguard counters across disconnect/reconnect
                if (preservedMonth != null) {
                    prefs[Keys.R2_COUNTER_MONTH] = preservedMonth
                    if (preservedClassA != null) prefs[Keys.R2_CLASS_A_OPS] = preservedClassA
                    if (preservedClassB != null) prefs[Keys.R2_CLASS_B_OPS] = preservedClassB
                    if (preservedDeletes != null) prefs[Keys.R2_DELETE_OPS] = preservedDeletes
                }
            }
            deleteKeystoreAliasBestEffort()
        }
    }

    // ==================== R2ClientQuotaLedger (Per-Device Monthly Safeguard) ====================

    override suspend fun tryReserveClassA(monthUtc: String, count: Long): R2QuotaReserveResult {
        require(count > 0L) { "Reserve count must be positive" }
        var result: R2QuotaReserveResult? = null
        context.nagareCloudDataStore.edit { prefs ->
            val current = readAndResetMonthlyCountersIfNeeded(prefs, monthUtc)
            val next = current.classAUsed + count
            if (next > R2_CLASS_A_MONTHLY_CAP) {
                result = R2QuotaReserveResult.CapExceeded(
                    message = "Device 5% free-tier Class A safeguard reached (${current.classAUsed}/$R2_CLASS_A_MONTHLY_CAP ops in ${current.monthUtc})",
                    usage = current,
                )
            } else {
                prefs[Keys.R2_CLASS_A_OPS] = next
                result = R2QuotaReserveResult.Allowed(current.copy(classAUsed = next))
            }
        }
        return result!!
    }

    override suspend fun tryReserveClassB(monthUtc: String, count: Long): R2QuotaReserveResult {
        require(count > 0L) { "Reserve count must be positive" }
        var result: R2QuotaReserveResult? = null
        context.nagareCloudDataStore.edit { prefs ->
            val current = readAndResetMonthlyCountersIfNeeded(prefs, monthUtc)
            val next = current.classBUsed + count
            if (next > R2_CLASS_B_MONTHLY_CAP) {
                result = R2QuotaReserveResult.CapExceeded(
                    message = "Device 5% free-tier Class B safeguard reached (${current.classBUsed}/$R2_CLASS_B_MONTHLY_CAP ops in ${current.monthUtc})",
                    usage = current,
                )
            } else {
                prefs[Keys.R2_CLASS_B_OPS] = next
                result = R2QuotaReserveResult.Allowed(current.copy(classBUsed = next))
            }
        }
        return result!!
    }

    override suspend fun recordDeleteOp(monthUtc: String, count: Long) {
        if (count <= 0L) return
        context.nagareCloudDataStore.edit { prefs ->
            val current = readAndResetMonthlyCountersIfNeeded(prefs, monthUtc)
            prefs[Keys.R2_DELETE_OPS] = current.deleteOps + count
        }
    }

    override suspend fun readUsageSnapshot(monthUtc: String): R2LocalOpUsage {
        val prefs = context.nagareCloudDataStore.data.first()
        val storedMonth = prefs[Keys.R2_COUNTER_MONTH]
        // Monotonic forward-only month progression: never reset counters when clock rolls backward
        return if (storedMonth != null && monthUtc <= storedMonth) {
            R2LocalOpUsage(
                monthUtc = storedMonth,
                classAUsed = prefs[Keys.R2_CLASS_A_OPS] ?: 0L,
                classACap = R2_CLASS_A_MONTHLY_CAP,
                classBUsed = prefs[Keys.R2_CLASS_B_OPS] ?: 0L,
                classBCap = R2_CLASS_B_MONTHLY_CAP,
                deleteOps = prefs[Keys.R2_DELETE_OPS] ?: 0L,
            )
        } else {
            R2LocalOpUsage(
                monthUtc = monthUtc,
                classAUsed = 0L,
                classACap = R2_CLASS_A_MONTHLY_CAP,
                classBUsed = 0L,
                classBCap = R2_CLASS_B_MONTHLY_CAP,
                deleteOps = 0L,
            )
        }
    }

    private fun readAndResetMonthlyCountersIfNeeded(
        prefs: androidx.datastore.preferences.core.MutablePreferences,
        monthUtc: String,
    ): R2LocalOpUsage {
        val storedMonth = prefs[Keys.R2_COUNTER_MONTH]
        // Only reset counters when advancing strictly forward to a newer UTC YYYY-MM month.
        // Backward clock skew or rollback preserves the existing counters so limits cannot be reset.
        if (storedMonth == null || monthUtc > storedMonth) {
            prefs[Keys.R2_COUNTER_MONTH] = monthUtc
            prefs[Keys.R2_CLASS_A_OPS] = 0L
            prefs[Keys.R2_CLASS_B_OPS] = 0L
            prefs[Keys.R2_DELETE_OPS] = 0L
        }
        val effectiveMonth = prefs[Keys.R2_COUNTER_MONTH] ?: monthUtc
        return R2LocalOpUsage(
            monthUtc = effectiveMonth,
            classAUsed = prefs[Keys.R2_CLASS_A_OPS] ?: 0L,
            classACap = R2_CLASS_A_MONTHLY_CAP,
            classBUsed = prefs[Keys.R2_CLASS_B_OPS] ?: 0L,
            classBCap = R2_CLASS_B_MONTHLY_CAP,
            deleteOps = prefs[Keys.R2_DELETE_OPS] ?: 0L,
        )
    }

    // ==================== Internal Locked Credential Helpers ====================

    private suspend fun readActiveBackendCredentialsLocked(prefs: Preferences): BackendCredentialLookup {
        val mode = resolveBackendMode(prefs)
        val gen = prefs[Keys.RESTORE_GENERATION] ?: 0L
        return when (mode) {
            CloudBackendMode.NONE -> BackendCredentialLookup.NotConfigured("Cloud backup is not configured")
            CloudBackendMode.WORKER -> {
                val url = prefs[Keys.WORKER_URL].orEmpty()
                if (url.isBlank()) {
                    return BackendCredentialLookup.NotConfigured("Cloud Worker URL is not configured")
                }
                val wrapped = prefs[Keys.WRAPPED_SYNC_TOKEN]
                    ?: return BackendCredentialLookup.NotConfigured("Sync API Token is not configured")
                when (val raw = unwrapWithKeystore(wrapped)) {
                    is SecretUnwrapResult.Ok -> {
                        val b = raw.value
                        val token = try {
                            String(b, Charsets.UTF_8)
                        } finally {
                            b.fill(0)
                        }
                        BackendCredentialLookup.Ready(ActiveBackendCredentials.Worker(url, token), gen)
                    }
                    is SecretUnwrapResult.NotConfigured ->
                        BackendCredentialLookup.NotConfigured("Sync API Token is not configured")
                    is SecretUnwrapResult.TransientError ->
                        BackendCredentialLookup.TransientFailure(raw.reason)
                    is SecretUnwrapResult.KeyInvalidated -> {
                        markKeyInvalidated(
                            clearWorkerToken = true,
                            clearR2Credentials = raw.keyAliasInvalidated,
                            clearMasterKey = raw.keyAliasInvalidated,
                            deleteDeadAlias = raw.keyAliasInvalidated,
                            reason = raw.reason,
                        )
                        BackendCredentialLookup.PermanentFailure(raw.reason)
                    }
                }
            }
            CloudBackendMode.DIRECT_R2 -> {
                val endpoint = prefs[Keys.R2_ENDPOINT_URL].orEmpty()
                val bucket = prefs[Keys.R2_BUCKET_NAME].orEmpty()
                if (endpoint.isBlank() || bucket.isBlank()) {
                    return BackendCredentialLookup.NotConfigured("Cloudflare R2 endpoint or bucket is not configured")
                }
                val wrapped = prefs[Keys.WRAPPED_R2_CREDENTIALS]
                    ?: return BackendCredentialLookup.NotConfigured("Cloudflare R2 API keys are not configured")
                when (val raw = unwrapWithKeystore(wrapped)) {
                    is SecretUnwrapResult.Ok -> {
                        val b = raw.value
                        val creds = try {
                            json.decodeFromString<R2Credentials>(String(b, Charsets.UTF_8))
                        } catch (_: Exception) {
                            markKeyInvalidated(
                                clearWorkerToken = false,
                                clearR2Credentials = true,
                                clearMasterKey = false,
                                deleteDeadAlias = false,
                                reason = "Stored R2 credentials corrupted; please reconnect Cloudflare R2",
                            )
                            return BackendCredentialLookup.PermanentFailure(
                                "Stored R2 credentials corrupted; please reconnect Cloudflare R2",
                            )
                        } finally {
                            b.fill(0)
                        }
                        BackendCredentialLookup.Ready(
                            ActiveBackendCredentials.DirectR2(
                                endpointUrl = endpoint,
                                bucketName = bucket,
                                accessKeyId = creds.accessKeyId,
                                secretAccessKey = creds.secretAccessKey,
                            ),
                            gen,
                        )
                    }
                    is SecretUnwrapResult.NotConfigured ->
                        BackendCredentialLookup.NotConfigured("Cloudflare R2 API keys are not configured")
                    is SecretUnwrapResult.TransientError ->
                        BackendCredentialLookup.TransientFailure(raw.reason)
                    is SecretUnwrapResult.KeyInvalidated -> {
                        markKeyInvalidated(
                            clearWorkerToken = raw.keyAliasInvalidated,
                            clearR2Credentials = true,
                            clearMasterKey = raw.keyAliasInvalidated,
                            deleteDeadAlias = raw.keyAliasInvalidated,
                            reason = raw.reason,
                        )
                        BackendCredentialLookup.PermanentFailure(raw.reason)
                    }
                }
            }
        }
    }

    private suspend fun unwrapMasterKeyLocked(prefs: Preferences): SecretUnwrapResult<DerivedMasterKey> {
        val wrapped = prefs[Keys.WRAPPED_MASTER_KEY] ?: return SecretUnwrapResult.NotConfigured
        val saltB64 = prefs[Keys.KDF_SALT_B64] ?: return SecretUnwrapResult.NotConfigured
        val iterations = prefs[Keys.KDF_ITERATIONS] ?: NagareBackupCrypto.DEFAULT_KDF_ITERATIONS

        if (iterations !in NagareBackupCrypto.MIN_KDF_ITERATIONS..NagareBackupCrypto.MAX_KDF_ITERATIONS) {
            markKeyInvalidated(
                clearWorkerToken = false,
                clearR2Credentials = false,
                clearMasterKey = true,
                deleteDeadAlias = false,
                reason = "Invalid local KDF iteration count; re-enter passphrase",
            )
            return SecretUnwrapResult.KeyInvalidated(
                "Invalid local KDF iteration count; re-enter passphrase",
                keyAliasInvalidated = false,
            )
        }

        val salt = runCatching { Base64.getDecoder().decode(saltB64) }.getOrNull()
        if (salt == null || salt.size != NagareBackupCrypto.KDF_SALT_BYTES) {
            markKeyInvalidated(
                clearWorkerToken = false,
                clearR2Credentials = false,
                clearMasterKey = true,
                deleteDeadAlias = false,
                reason = "Corrupted local KDF salt; re-enter passphrase",
            )
            return SecretUnwrapResult.KeyInvalidated(
                "Corrupted local KDF salt; re-enter passphrase",
                keyAliasInvalidated = false,
            )
        }

        return when (val raw = unwrapWithKeystore(wrapped)) {
            is SecretUnwrapResult.Ok -> {
                val bytes = raw.value
                try {
                    if (bytes.size != NagareBackupCrypto.MASTER_KEY_BYTES) {
                        markKeyInvalidated(
                            clearWorkerToken = false,
                            clearR2Credentials = false,
                            clearMasterKey = true,
                            deleteDeadAlias = false,
                            reason = "Invalid cached key; re-enter passphrase",
                        )
                        SecretUnwrapResult.KeyInvalidated(
                            "Invalid cached key; re-enter passphrase",
                            keyAliasInvalidated = false,
                        )
                    } else {
                        SecretUnwrapResult.Ok(DerivedMasterKey(bytes, salt, iterations))
                    }
                } finally {
                    bytes.fill(0)
                    salt.fill(0)
                }
            }
            is SecretUnwrapResult.NotConfigured -> {
                salt.fill(0)
                SecretUnwrapResult.NotConfigured
            }
            is SecretUnwrapResult.TransientError -> {
                salt.fill(0)
                raw
            }
            is SecretUnwrapResult.KeyInvalidated -> {
                salt.fill(0)
                markKeyInvalidated(
                    clearWorkerToken = raw.keyAliasInvalidated,
                    clearR2Credentials = raw.keyAliasInvalidated,
                    clearMasterKey = true,
                    deleteDeadAlias = raw.keyAliasInvalidated,
                    reason = raw.reason,
                )
                raw
            }
        }
    }

    private fun resolveBackendMode(prefs: Preferences): CloudBackendMode {
        val raw = prefs[Keys.BACKEND_MODE]
        if (!raw.isNullOrBlank()) {
            return runCatching { CloudBackendMode.valueOf(raw) }.getOrDefault(CloudBackendMode.NONE)
        }
        // Backward-compatibility migration for devices upgraded from Step 2A.4 (Worker-only)
        val hasWorker = !prefs[Keys.WORKER_URL].isNullOrBlank() && !prefs[Keys.WRAPPED_SYNC_TOKEN].isNullOrBlank()
        return if (hasWorker) CloudBackendMode.WORKER else CloudBackendMode.NONE
    }

    private fun Preferences.toCloudBackupConfig(): CloudBackupConfig = CloudBackupConfig(
        backendMode = resolveBackendMode(this),
        workerUrl = this[Keys.WORKER_URL].orEmpty(),
        hasSyncToken = !this[Keys.WRAPPED_SYNC_TOKEN].isNullOrBlank(),
        r2EndpointUrl = this[Keys.R2_ENDPOINT_URL].orEmpty(),
        r2BucketName = this[Keys.R2_BUCKET_NAME].orEmpty(),
        hasR2Credentials = !this[Keys.WRAPPED_R2_CREDENTIALS].isNullOrBlank(),
        hasCachedMasterKey = !this[Keys.WRAPPED_MASTER_KEY].isNullOrBlank() &&
            !this[Keys.KDF_SALT_B64].isNullOrBlank(),
        autoBackupEnabled = this[Keys.AUTO_BACKUP_ENABLED] ?: false,
        wifiOnly = this[Keys.WIFI_ONLY] ?: true,
        lastBackupEpochMs = this[Keys.LAST_BACKUP_EPOCH_MS],
        lastBackupExportedAtEpochMs = this[Keys.LAST_BACKUP_EXPORTED_AT_EPOCH_MS],
        lastBackupId = this[Keys.LAST_BACKUP_ID],
        lastBackupSizeBytes = this[Keys.LAST_BACKUP_SIZE_BYTES],
        lastBackupTxnCount = this[Keys.LAST_BACKUP_TXN_COUNT],
        lastError = this[Keys.LAST_ERROR],
        restoreGeneration = this[Keys.RESTORE_GENERATION] ?: 0L,
        keyNeedsReentry = this[Keys.KEY_NEEDS_REENTRY] ?: false,
    )

    private fun clearLastBackupMetadata(prefs: androidx.datastore.preferences.core.MutablePreferences) {
        prefs.remove(Keys.LAST_UPLOADED_CONTENT_HMAC)
        prefs.remove(Keys.LAST_BACKUP_ID)
        prefs.remove(Keys.LAST_BACKUP_EPOCH_MS)
        prefs.remove(Keys.LAST_BACKUP_EXPORTED_AT_EPOCH_MS)
        prefs.remove(Keys.LAST_BACKUP_SIZE_BYTES)
        prefs.remove(Keys.LAST_BACKUP_TXN_COUNT)
    }

    private suspend fun markKeyInvalidated(
        clearWorkerToken: Boolean,
        clearR2Credentials: Boolean,
        clearMasterKey: Boolean,
        deleteDeadAlias: Boolean,
        reason: String,
    ) {
        if (deleteDeadAlias) {
            deleteKeystoreAliasBestEffort()
        }
        context.nagareCloudDataStore.edit { prefs ->
            if (clearWorkerToken) prefs.remove(Keys.WRAPPED_SYNC_TOKEN)
            if (clearR2Credentials) prefs.remove(Keys.WRAPPED_R2_CREDENTIALS)
            if (clearMasterKey) {
                prefs.remove(Keys.WRAPPED_MASTER_KEY)
                prefs.remove(Keys.KDF_SALT_B64)
                prefs.remove(Keys.KDF_ITERATIONS)
            }
            prefs[Keys.KEY_NEEDS_REENTRY] = true
            prefs[Keys.LAST_ERROR] = reason.take(300)
            // Bump durable generation atomically so pre-invalidation runs cannot clear LAST_ERROR
            prefs[Keys.RESTORE_GENERATION] = (prefs[Keys.RESTORE_GENERATION] ?: 0L) + 1L
        }
    }

    private fun deleteKeystoreAliasBestEffort() {
        synchronized(KEYSTORE_LOCK) {
            runCatching {
                val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                if (ks.containsAlias(KEYSTORE_ALIAS)) {
                    ks.deleteEntry(KEYSTORE_ALIAS)
                }
            }
        }
    }

    private fun generateFreshKeystoreKeyLocked(): SecretKey {
        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEYSTORE_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            // Must remain false so silent background WorkManager backups succeed while screen is locked
            .setUserAuthenticationRequired(false)
            .build()
        keyGen.init(spec)
        return keyGen.generateKey()
    }

    private fun wrapWithKeystore(plaintext: ByteArray): WrapOutcome = synchronized(KEYSTORE_LOCK) {
        var rotated = false
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val aliasExisted = ks.containsAlias(KEYSTORE_ALIAS)
        val key = try {
            if (!aliasExisted) {
                generateFreshKeystoreKeyLocked()
            } else {
                val existing = ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey
                if (existing == null) {
                    rotated = true
                    deleteKeystoreAliasBestEffort()
                    generateFreshKeystoreKeyLocked()
                } else {
                    existing
                }
            }
        } catch (_: UnrecoverableKeyException) {
            deleteKeystoreAliasBestEffort()
            rotated = true
            generateFreshKeystoreKeyLocked()
        }

        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        try {
            cipher.init(Cipher.ENCRYPT_MODE, key)
        } catch (e: Exception) {
            if (e is KeyPermanentlyInvalidatedException || e is InvalidKeyException || e is UnrecoverableKeyException) {
                deleteKeystoreAliasBestEffort()
                rotated = true
                val freshKey = generateFreshKeystoreKeyLocked()
                cipher.init(Cipher.ENCRYPT_MODE, freshKey)
            } else {
                throw e
            }
        }

        val iv = cipher.iv
        require(iv.size == KEYSTORE_GCM_IV_BYTES) { "Unexpected Keystore GCM IV length: ${iv.size}" }
        val ciphertext = cipher.doFinal(plaintext)
        val combined = ByteArray(iv.size + ciphertext.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
        WrapOutcome(
            encodedCiphertext = Base64.getEncoder().encodeToString(combined),
            rotatedDeadKeyAlias = rotated,
            createdFreshAlias = !aliasExisted,
        )
    }

    private fun unwrapWithKeystore(encoded: String): SecretUnwrapResult<ByteArray> {
        val combined = try {
            Base64.getDecoder().decode(encoded)
        } catch (_: IllegalArgumentException) {
            return SecretUnwrapResult.KeyInvalidated(
                "Stored secret encoding is corrupted",
                keyAliasInvalidated = false,
            )
        }
        if (combined.size <= KEYSTORE_GCM_IV_BYTES + 16) {
            return SecretUnwrapResult.KeyInvalidated(
                "Stored secret payload is truncated",
                keyAliasInvalidated = false,
            )
        }

        return synchronized(KEYSTORE_LOCK) {
            val key: SecretKey = try {
                val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                if (!ks.containsAlias(KEYSTORE_ALIAS)) {
                    return@synchronized SecretUnwrapResult.KeyInvalidated(
                        "Keystore key missing; please re-enter credentials",
                        keyAliasInvalidated = true,
                    )
                }
                (ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey)
                    ?: return@synchronized SecretUnwrapResult.KeyInvalidated(
                        "Keystore key missing; please re-enter credentials",
                        keyAliasInvalidated = true,
                    )
            } catch (_: UnrecoverableKeyException) {
                return@synchronized SecretUnwrapResult.KeyInvalidated(
                    "Keystore key unrecoverable; please re-enter credentials",
                    keyAliasInvalidated = true,
                )
            } catch (e: ProviderException) {
                return@synchronized SecretUnwrapResult.TransientError(
                    "Android Keystore temporarily unavailable (${e.message ?: "provider error"})",
                )
            } catch (e: Exception) {
                return@synchronized SecretUnwrapResult.TransientError(
                    "Temporary Keystore error (${e.message ?: e::class.simpleName})",
                )
            }

            try {
                val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
                cipher.init(
                    Cipher.DECRYPT_MODE,
                    key,
                    GCMParameterSpec(128, combined, 0, KEYSTORE_GCM_IV_BYTES),
                )
                val plaintext = cipher.doFinal(
                    combined,
                    KEYSTORE_GCM_IV_BYTES,
                    combined.size - KEYSTORE_GCM_IV_BYTES,
                )
                SecretUnwrapResult.Ok(plaintext)
            } catch (_: KeyPermanentlyInvalidatedException) {
                SecretUnwrapResult.KeyInvalidated(
                    "Device security state changed; please re-enter credentials",
                    keyAliasInvalidated = true,
                )
            } catch (_: InvalidKeyException) {
                SecretUnwrapResult.KeyInvalidated(
                    "Keystore key invalidated; please re-enter credentials",
                    keyAliasInvalidated = true,
                )
            } catch (_: AEADBadTagException) {
                SecretUnwrapResult.KeyInvalidated(
                    "Stored secret failed integrity check; please re-enter credentials",
                    keyAliasInvalidated = false,
                )
            } catch (e: ProviderException) {
                SecretUnwrapResult.TransientError(
                    "Android Keystore temporarily unavailable (${e.message ?: "provider error"})",
                )
            } catch (e: GeneralSecurityException) {
                SecretUnwrapResult.TransientError(
                    "Temporary Keystore unlock failure (${e.message ?: e::class.simpleName})",
                )
            }
        }
    }

    companion object {
        const val R2_CLASS_A_MONTHLY_CAP = 50_000L // 5% of 1,000,000 free Class A ops
        const val R2_CLASS_B_MONTHLY_CAP = 500_000L // 5% of 10,000,000 free Class B ops

        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEYSTORE_ALIAS = "nagare_cloud_wrap_v1"
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEYSTORE_GCM_IV_BYTES = 12
        private val KEYSTORE_LOCK = Any()
        private val CREDENTIAL_MUTEX = Mutex()

        fun normalizeAndValidateHttpsUrl(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            require(trimmed.isNotEmpty()) { "Worker URL is required" }
            val uri = runCatching { URI(trimmed) }.getOrNull()
                ?: throw IllegalArgumentException("Invalid Worker URL format")
            require(uri.scheme.equals("https", ignoreCase = true)) {
                "Cloud endpoint MUST use https://"
            }
            val host = uri.host
            require(!host.isNullOrBlank()) { "Cloud endpoint must include a valid host" }
            require(uri.port == -1 || uri.port in 1..65535) {
                "Cloud endpoint port must be between 1 and 65535"
            }
            require(uri.userInfo == null && uri.query == null && uri.fragment == null) {
                "Cloud endpoint URL must not include credentials, query, or fragment"
            }
            val normalizedPath = (uri.rawPath ?: "").trimEnd('/')
            val portPart = if (uri.port != -1 && uri.port != 443) ":${uri.port}" else ""
            return "https://${host.lowercase(Locale.ROOT)}$portPart$normalizedPath"
        }
    }
}
