package pk.nagare.app.platform.cloud

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import pk.nagare.app.app.NagareApplication
import pk.nagare.app.data.ActiveBackendCredentials
import pk.nagare.app.data.BackendCredentialLookup
import pk.nagare.app.data.BackupCredentialSnapshot
import pk.nagare.app.data.CloudBackupStore
import pk.nagare.app.data.SecretUnwrapResult
import pk.nagare.app.feature.settings.BackupManager
import pk.nagare.app.feature.settings.BackupPreview
import pk.nagare.app.platform.NagareWorkNames
import pk.nagare.core.database.NagareDatabase
import pk.nagare.core.sync.NagareBackupCrypto
import pk.nagare.core.sync.NagareCryptoException
import pk.nagare.core.sync.R2SigV4Signer
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

sealed interface CloudBackupRunOutcome {
    data class Uploaded(
        val backupId: String,
        val sizeBytes: Long,
        val txnCount: Int,
        val pruned: Int,
    ) : CloudBackupRunOutcome

    data object SkippedUnchanged : CloudBackupRunOutcome
    data object SkippedStaleGeneration : CloudBackupRunOutcome
    data class NonRetryableFailure(val reason: String) : CloudBackupRunOutcome
    data class RetryableFailure(val reason: String) : CloudBackupRunOutcome
}

sealed interface CloudRestoreFetchOutcome {
    data class Ready(val preview: BackupPreview, val backupId: String) : CloudRestoreFetchOutcome
    data class NeedsPassphrase(val backupId: String, val reason: String) : CloudRestoreFetchOutcome
    data class Failed(val reason: String) : CloudRestoreFetchOutcome
}

/**
 * Coordinates zero-knowledge encrypted cloud backup, restore, and WorkManager scheduling
 * across both pluggable backends:
 * - [DirectR2CloudBackend] (Direct BYO Cloudflare R2 via AWS SigV4)
 * - [WorkerCloudBackend] (Self-Hosted Cloudflare Sync Worker)
 *
 * Concurrency & Free-Tier Invariants:
 * - [backupRunMutex] serializes complete backup runs strictly OUTSIDE [BackupManager.backupRestoreMutex].
 * - [BackupManager.backupRestoreMutex] is held ONLY while reading durable `restoreGeneration` and
 *   capturing the consistent Room snapshot — released before compression, encryption, or HTTP I/O.
 * - Skips upload completely (0 network requests, 0 R2 ops) when keyed HMAC matches
 *   `lastUploadedContentHmac` (unless `forceUpload = true`).
 * - Re-checks `restoreGeneration` before upload AND atomically inside `recordBackupSuccessIfGenerationMatches`.
 */
class CloudBackupCoordinator(
    private val appContext: Context,
    private val db: NagareDatabase,
    private val store: CloudBackupStore,
    private val workerBackend: CloudVaultBackend,
    private val directR2Backend: CloudVaultBackend,
) {
    private val backupRunMutex = Mutex()
    private val scheduleMutex = Mutex()

    private fun backendFor(credentials: ActiveBackendCredentials): CloudVaultBackend = when (credentials) {
        is ActiveBackendCredentials.Worker -> workerBackend
        is ActiveBackendCredentials.DirectR2 -> directR2Backend
    }

    /**
     * Tests Self-Hosted Worker credentials in-memory BEFORE saving.
     */
    suspend fun testEndpointCredentials(
        rawWorkerUrl: String,
        rawSyncToken: String,
    ): CloudHttpResult<CloudUsageResponse> {
        val normalizedUrl = try {
            CloudBackupStore.normalizeAndValidateHttpsUrl(rawWorkerUrl)
        } catch (e: IllegalArgumentException) {
            return CloudHttpResult.NonRetryableError(400, e.message ?: "Invalid Worker URL")
        }
        val trimmedToken = rawSyncToken.trim()
        if (trimmedToken.length !in 32..256 || !trimmedToken.all { it.code in 0x21..0x7E }) {
            return CloudHttpResult.NonRetryableError(400, "Sync API token must be 32–256 printable ASCII characters")
        }
        val creds = ActiveBackendCredentials.Worker(normalizedUrl, trimmedToken)
        return workerBackend.fetchUsage(creds)
    }

    /**
     * Tests Direct BYO Cloudflare R2 credentials in-memory BEFORE saving:
     * runs `ListObjectsV2`, tiny write+delete probe (`backups/v1/.nagare_probe_<uuid>`),
     * and non-blocking `ListBuckets` scope hygiene check.
     */
    suspend fun testDirectR2Credentials(
        rawEndpointOrAccountId: String,
        rawBucketName: String,
        rawAccessKeyId: String,
        rawSecretAccessKey: String,
    ): CloudHttpResult<CloudConnectionProbeResult> {
        val normalizedEndpoint = try {
            R2SigV4Signer.normalizeAndValidateR2Endpoint(rawEndpointOrAccountId)
        } catch (e: IllegalArgumentException) {
            return CloudHttpResult.NonRetryableError(400, e.message ?: "Invalid Cloudflare R2 endpoint")
        }
        val normalizedBucket = try {
            R2SigV4Signer.normalizeAndValidateR2BucketName(rawBucketName)
        } catch (e: IllegalArgumentException) {
            return CloudHttpResult.NonRetryableError(400, e.message ?: "Invalid R2 bucket name")
        }
        val ak = rawAccessKeyId.trim()
        val sk = rawSecretAccessKey.trim()
        if (ak.length !in 16..128 || !ak.all { it.code in 0x21..0x7E } || ak.contains('/') || ak.contains(',')) {
            return CloudHttpResult.NonRetryableError(400, "R2 Access Key ID must be 16–128 printable ASCII characters")
        }
        if (sk.length !in 32..256 || !sk.all { it.code in 0x21..0x7E }) {
            return CloudHttpResult.NonRetryableError(400, "R2 Secret Access Key must be 32–256 printable ASCII characters")
        }
        val creds = ActiveBackendCredentials.DirectR2(
            endpointUrl = normalizedEndpoint,
            bucketName = normalizedBucket,
            accessKeyId = ak,
            secretAccessKey = sk,
        )
        return directR2Backend.verifyConnectionAndFetchUsage(creds)
    }

    /**
     * Tests Worker credentials in-memory, persists on success, and cancels stale pending one-time work.
     */
    suspend fun verifyAndSaveWorkerEndpoint(
        rawWorkerUrl: String,
        rawSyncToken: String,
    ): CloudHttpResult<CloudUsageResponse> {
        val usage = when (val res = testEndpointCredentials(rawWorkerUrl, rawSyncToken)) {
            is CloudHttpResult.Success -> res.data
            is CloudHttpResult.NonRetryableError -> return res
            is CloudHttpResult.RetryableError -> return res
        }
        scheduleMutex.withLock {
            store.saveEndpointAndToken(rawWorkerUrl, rawSyncToken)
            val cfg = store.getConfig()
            applyScheduleFromConfig(cfg.autoBackupEnabled, cfg.wifiOnly, reconcileOneTime = true)
        }
        return CloudHttpResult.Success(usage)
    }

    /**
     * Tests Direct BYO R2 credentials in-memory (read + write/delete probe + scope check),
     * persists on success, and cancels stale pending one-time work.
     */
    suspend fun verifyAndSaveDirectR2(
        rawEndpointOrAccountId: String,
        rawBucketName: String,
        rawAccessKeyId: String,
        rawSecretAccessKey: String,
    ): CloudHttpResult<CloudConnectionProbeResult> {
        val probe = when (
            val res = testDirectR2Credentials(
                rawEndpointOrAccountId = rawEndpointOrAccountId,
                rawBucketName = rawBucketName,
                rawAccessKeyId = rawAccessKeyId,
                rawSecretAccessKey = rawSecretAccessKey,
            )
        ) {
            is CloudHttpResult.Success -> res.data
            is CloudHttpResult.NonRetryableError -> return res
            is CloudHttpResult.RetryableError -> return res
        }
        scheduleMutex.withLock {
            store.saveDirectR2Config(
                rawEndpointOrAccountId = rawEndpointOrAccountId,
                rawBucketName = rawBucketName,
                rawAccessKeyId = rawAccessKeyId,
                rawSecretAccessKey = rawSecretAccessKey,
            )
            val cfg = store.getConfig()
            applyScheduleFromConfig(cfg.autoBackupEnabled, cfg.wifiOnly, reconcileOneTime = true)
        }
        return CloudHttpResult.Success(probe)
    }

    suspend fun testConnectionAndFetchUsage(): CloudHttpResult<CloudUsageResponse> {
        val creds = when (val lookup = store.readActiveBackendCredentials()) {
            is BackendCredentialLookup.Ready -> lookup.credentials
            is BackendCredentialLookup.NotConfigured ->
                return CloudHttpResult.NonRetryableError(400, lookup.reason)
            is BackendCredentialLookup.PermanentFailure ->
                return CloudHttpResult.NonRetryableError(401, lookup.reason)
            is BackendCredentialLookup.TransientFailure ->
                return CloudHttpResult.RetryableError(null, lookup.reason)
        }
        return backendFor(creds).fetchUsage(creds)
    }

    suspend fun listCloudBackups(): CloudHttpResult<List<CloudBackupMetadata>> {
        val creds = when (val lookup = store.readActiveBackendCredentials()) {
            is BackendCredentialLookup.Ready -> lookup.credentials
            is BackendCredentialLookup.NotConfigured ->
                return CloudHttpResult.NonRetryableError(400, lookup.reason)
            is BackendCredentialLookup.PermanentFailure ->
                return CloudHttpResult.NonRetryableError(401, lookup.reason)
            is BackendCredentialLookup.TransientFailure ->
                return CloudHttpResult.RetryableError(null, lookup.reason)
        }
        return backendFor(creds).listBackups(creds)
    }

    suspend fun backupNow(forceUpload: Boolean = false): CloudBackupRunOutcome = withContext(Dispatchers.IO) {
        backupRunMutex.withLock {
            val credSnap = when (val snap = store.readBackupExecutionSnapshot()) {
                is BackupCredentialSnapshot.Ready -> snap
                is BackupCredentialSnapshot.NotConfigured ->
                    return@withLock CloudBackupRunOutcome.NonRetryableFailure(snap.reason)
                is BackupCredentialSnapshot.PermanentFailure ->
                    return@withLock CloudBackupRunOutcome.NonRetryableFailure(snap.reason)
                is BackupCredentialSnapshot.TransientFailure ->
                    return@withLock CloudBackupRunOutcome.RetryableFailure(snap.reason)
            }
            val credentials = credSnap.credentials
            val derivedKey = credSnap.derivedKey

            // Sweep any orphaned temp files left behind by an earlier abrupt process kill
            val tmpDir = File(appContext.cacheDir, "cloud_tmp").apply { mkdirs() }
            tmpDir.listFiles { f -> f.name.startsWith("upload_") && f.name.endsWith(".enc") }
                ?.forEach { runCatching { it.delete() } }

            var tempFile: File? = null
            var canonicalBytes: ByteArray? = null
            var cloudJsonBytes: ByteArray? = null
            try {
                // Step 1: Hold shared restore mutex ONLY for consistent DB snapshot + reading generation
                val (genBefore, snapshot) = BackupManager.backupRestoreMutex.withLock {
                    val gen = store.getRestoreGeneration()
                    if (gen != credSnap.generationAtCredentialRead) {
                        return@withLock gen to null
                    }
                    val snap = BackupManager.createSnapshotLocked(db)
                    gen to snap
                }
                if (snapshot == null) {
                    return@withLock CloudBackupRunOutcome.SkippedStaleGeneration
                }

                // Step 2: Zero-knowledge dedup check (0 network calls, 0 R2 ops if unchanged!)
                canonicalBytes = BackupManager.encodeCanonicalSnapshotBytes(snapshot)
                val mk = derivedKey.masterKey
                val kdfSalt = derivedKey.kdfSalt
                val contentHmac = try {
                    NagareBackupCrypto.computeContentHmacHex(mk, canonicalBytes, kdfSalt)
                } finally {
                    mk.fill(0)
                    kdfSalt.fill(0)
                }

                if (!forceUpload && contentHmac == store.getLastUploadedContentHmac()) {
                    return@withLock CloudBackupRunOutcome.SkippedUnchanged
                }

                // Step 3: Compact JSON -> GZIP -> AES-256-GCM off-lock
                cloudJsonBytes = try {
                    BackupManager.encodeCloudSnapshotBytes(snapshot)
                } catch (e: IllegalArgumentException) {
                    val msg = e.message ?: "Backup exceeds 25 MB limit"
                    recordErrorIfGenerationMatches(genBefore, msg)
                    return@withLock CloudBackupRunOutcome.NonRetryableFailure(msg)
                }

                val encrypted = try {
                    NagareBackupCrypto.encryptSnapshot(
                        plaintextJsonUtf8 = cloudJsonBytes,
                        keyMaterial = derivedKey,
                        schemaVersion = snapshot.schemaVersion,
                        createdAtEpochMs = snapshot.exportedAtEpochMs,
                    )
                } catch (e: NagareCryptoException) {
                    val msg = e.message ?: "Backup encryption failed"
                    recordErrorIfGenerationMatches(genBefore, msg)
                    return@withLock CloudBackupRunOutcome.NonRetryableFailure(msg)
                }

                // Check generation before hitting the network so a restore/switch aborts cleanly at 0 R2 ops
                if (store.getRestoreGeneration() != genBefore) {
                    return@withLock CloudBackupRunOutcome.SkippedStaleGeneration
                }

                val backupId = UUID.randomUUID().toString().lowercase(Locale.ROOT)
                tempFile = File(tmpDir, "upload_$backupId.enc")
                tempFile.writeBytes(encrypted.envelopeBytes)

                val txnCount = snapshot.transactions.count { it.deletedAtEpochMs == null && !it.isSandbox }
                val accountCount = snapshot.accounts.count { it.deletedAtEpochMs == null && !it.isArchived }

                // Step 4: Upload via active backend (Worker or Direct BYO R2)
                val uploadReq = CloudUploadRequest(
                    backupId = backupId,
                    exportedAtEpochMs = snapshot.exportedAtEpochMs,
                    envelopeFile = tempFile,
                    ciphertextSha256Hex = encrypted.ciphertextSha256Hex,
                    contentHmacHex = contentHmac,
                    schemaVersion = snapshot.schemaVersion,
                    txnCount = txnCount,
                    accountCount = accountCount,
                )

                when (val res = backendFor(credentials).uploadBackup(credentials, uploadReq)) {
                    is CloudHttpResult.Success -> {
                        val recorded = withContext(NonCancellable) {
                            store.recordBackupSuccessIfGenerationMatches(
                                expectedGeneration = genBefore,
                                backupId = backupId,
                                contentHmac = contentHmac,
                                sizeBytes = encrypted.envelopeBytes.size.toLong(),
                                txnCount = txnCount,
                                exportedAtEpochMs = snapshot.exportedAtEpochMs,
                            )
                        }
                        if (!recorded) {
                            CloudBackupRunOutcome.SkippedStaleGeneration
                        } else {
                            CloudBackupRunOutcome.Uploaded(
                                backupId = backupId,
                                sizeBytes = encrypted.envelopeBytes.size.toLong(),
                                txnCount = txnCount,
                                pruned = res.data.pruned,
                            )
                        }
                    }
                    is CloudHttpResult.NonRetryableError -> {
                        recordErrorIfGenerationMatches(genBefore, res.message)
                        CloudBackupRunOutcome.NonRetryableFailure(res.message)
                    }
                    is CloudHttpResult.RetryableError -> {
                        recordErrorIfGenerationMatches(genBefore, res.message)
                        CloudBackupRunOutcome.RetryableFailure(res.message)
                    }
                }
            } finally {
                derivedKey.wipe()
                canonicalBytes?.fill(0)
                cloudJsonBytes?.fill(0)
                tempFile?.let { runCatching { it.delete() } }
            }
        }
    }

    private suspend fun recordErrorIfGenerationMatches(expectedGeneration: Long, message: String) {
        withContext(NonCancellable) {
            store.recordBackupErrorIfGenerationMatches(expectedGeneration, message)
        }
    }

    /**
     * Downloads, authenticates (AES-256-GCM AAD), bounded-decompresses (25 MiB cap), and validates
     * a cloud backup snapshot for restore preview.
     */
    suspend fun downloadAndDecryptBackup(
        backup: CloudBackupMetadata,
        explicitPassphrase: String? = null,
        explicitRecoveryKey: String? = null,
    ): CloudRestoreFetchOutcome = withContext(Dispatchers.IO) {
        val creds = when (val lookup = store.readActiveBackendCredentials()) {
            is BackendCredentialLookup.Ready -> lookup.credentials
            is BackendCredentialLookup.NotConfigured ->
                return@withContext CloudRestoreFetchOutcome.Failed(lookup.reason)
            is BackendCredentialLookup.PermanentFailure ->
                return@withContext CloudRestoreFetchOutcome.Failed(lookup.reason)
            is BackendCredentialLookup.TransientFailure ->
                return@withContext CloudRestoreFetchOutcome.Failed(lookup.reason)
        }

        val downloaded = when (val res = backendFor(creds).downloadBackup(creds, backup)) {
            is CloudHttpResult.Success -> res.data
            is CloudHttpResult.NonRetryableError -> return@withContext CloudRestoreFetchOutcome.Failed(res.message)
            is CloudHttpResult.RetryableError -> return@withContext CloudRestoreFetchOutcome.Failed(res.message)
        }

        val plaintextJson = try {
            when {
                !explicitRecoveryKey.isNullOrBlank() -> {
                    val masterKey = NagareBackupCrypto.parseRecoveryKey(explicitRecoveryKey)
                    try {
                        withContext(Dispatchers.Default) {
                            NagareBackupCrypto.decryptWithMasterKey(downloaded.envelopeBytes, masterKey)
                        }
                    } finally {
                        masterKey.fill(0)
                    }
                }
                !explicitPassphrase.isNullOrEmpty() -> {
                    withContext(Dispatchers.Default) {
                        NagareBackupCrypto.decryptWithPassphrase(downloaded.envelopeBytes, explicitPassphrase)
                    }
                }
                else -> {
                    when (val cached = store.unwrapMasterKey()) {
                        is SecretUnwrapResult.Ok -> {
                            val mk = cached.value.masterKey
                            try {
                                withContext(Dispatchers.Default) {
                                    NagareBackupCrypto.decryptWithMasterKey(downloaded.envelopeBytes, mk)
                                }
                            } finally {
                                mk.fill(0)
                                cached.value.wipe()
                            }
                        }
                        is SecretUnwrapResult.NotConfigured -> {
                            return@withContext CloudRestoreFetchOutcome.NeedsPassphrase(
                                backupId = backup.id,
                                reason = "Enter your backup password or recovery code to unlock this backup",
                            )
                        }
                        is SecretUnwrapResult.KeyInvalidated -> {
                            return@withContext CloudRestoreFetchOutcome.NeedsPassphrase(
                                backupId = backup.id,
                                reason = cached.reason,
                            )
                        }
                        is SecretUnwrapResult.TransientError -> {
                            return@withContext CloudRestoreFetchOutcome.Failed(cached.reason)
                        }
                    }
                }
            }
        } catch (e: NagareCryptoException.DecryptionFailed) {
            return@withContext CloudRestoreFetchOutcome.NeedsPassphrase(
                backupId = backup.id,
                reason = "Wrong password or recovery code, or this backup uses an earlier password",
            )
        } catch (e: NagareCryptoException.InvalidRecoveryKey) {
            return@withContext CloudRestoreFetchOutcome.NeedsPassphrase(
                backupId = backup.id,
                reason = "That recovery code doesn't look right. Double-check all characters and try again.",
            )
        } catch (e: NagareCryptoException) {
            android.util.Log.e("CloudBackup", "Backup decryption failed", e)
            return@withContext CloudRestoreFetchOutcome.Failed("Couldn't unlock this backup. Please check your password and try again.")
        }

        try {
            val preview = BackupManager.parseAndValidateSnapshotBytes(plaintextJson)
            CloudRestoreFetchOutcome.Ready(preview = preview, backupId = backup.id)
        } catch (e: Exception) {
            android.util.Log.e("CloudBackup", "Backup validation failed", e)
            CloudRestoreFetchOutcome.Failed("This backup couldn't be read. Please choose another backup.")
        } finally {
            plaintextJson.fill(0)
        }
    }

    suspend fun restoreFromPreview(preview: BackupPreview) {
        BackupManager.restoreAtomic(appContext, db, preview.snapshot, store)
    }

    suspend fun saveAndReconcileAutoBackupSettings(enabled: Boolean, wifiOnly: Boolean) {
        scheduleMutex.withLock {
            val committed = store.setAutoBackupSettings(enabled, wifiOnly)
            applyScheduleFromConfig(committed.autoBackupEnabled, committed.wifiOnly, reconcileOneTime = true)
        }
    }

    /**
     * Clears persisted cloud configuration FIRST and cancels all scheduled WorkManager jobs
     * under [scheduleMutex], so concurrent outbox events cannot re-enqueue after cancellation.
     */
    suspend fun clearAllCloudConfigAndCancelWork() {
        scheduleMutex.withLock {
            store.clearAllCloudConfig()
            applyScheduleFromConfig(enabled = false, wifiOnly = true, reconcileOneTime = true)
        }
    }

    private fun applyScheduleFromConfig(enabled: Boolean, wifiOnly: Boolean, reconcileOneTime: Boolean) {
        val wm = WorkManager.getInstance(appContext)
        if (!enabled) {
            wm.cancelUniqueWork(NagareWorkNames.CLOUD_BACKUP_PERIODIC)
            wm.cancelUniqueWork(NagareWorkNames.CLOUD_BACKUP_ONETIME)
            return
        }

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()

        val periodicRequest = PeriodicWorkRequestBuilder<CloudBackupWorker>(24, TimeUnit.HOURS)
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .build()

        wm.enqueueUniquePeriodicWork(
            NagareWorkNames.CLOUD_BACKUP_PERIODIC,
            ExistingPeriodicWorkPolicy.UPDATE,
            periodicRequest,
        )

        if (reconcileOneTime) {
            wm.cancelUniqueWork(NagareWorkNames.CLOUD_BACKUP_ONETIME)
        }
    }

    suspend fun scheduleDebouncedBackupIfEnabled() {
        scheduleMutex.withLock {
            val cfg = store.getConfig()
            if (!cfg.isReadyForAutoBackup) return

            val constraints = Constraints.Builder()
                .setRequiredNetworkType(if (cfg.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()

            val oneTime = OneTimeWorkRequestBuilder<CloudBackupWorker>()
                .setInitialDelay(60, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                .build()

            WorkManager.getInstance(appContext).enqueueUniqueWork(
                NagareWorkNames.CLOUD_BACKUP_ONETIME,
                ExistingWorkPolicy.KEEP,
                oneTime,
            )
        }
    }
}

class CloudBackupWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? NagareApplication ?: return Result.failure()
        val coordinator = app.appContainer.cloudBackupCoordinator
        return try {
            when (coordinator.backupNow(forceUpload = false)) {
                is CloudBackupRunOutcome.Uploaded,
                CloudBackupRunOutcome.SkippedUnchanged,
                CloudBackupRunOutcome.SkippedStaleGeneration -> Result.success()
                is CloudBackupRunOutcome.NonRetryableFailure -> Result.failure()
                is CloudBackupRunOutcome.RetryableFailure -> {
                    if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
        }
    }

    companion object {
        private const val MAX_RETRY_ATTEMPTS = 5
    }
}
