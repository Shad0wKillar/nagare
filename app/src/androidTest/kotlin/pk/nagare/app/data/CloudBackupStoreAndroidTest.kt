package pk.nagare.app.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import pk.nagare.app.platform.cloud.R2QuotaReserveResult
import pk.nagare.core.sync.NagareBackupCrypto
import java.security.KeyStore

/**
 * Physical-device instrumentation tests exercising REAL Android Keystore hardware-backed
 * AES-256-GCM wrapping, Jetpack DataStore persistence, multi-backend switching (Direct R2 <-> Worker),
 * external Keystore alias deletion recovery, and monotonic R2 monthly safeguard counters.
 */
@RunWith(AndroidJUnit4::class)
class CloudBackupStoreAndroidTest {

    private lateinit var store: CloudBackupStore

    @Before
    fun setUp() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        store = CloudBackupStore(ctx)
        store.clearAllCloudConfig()
    }

    @After
    fun tearDown() = runBlocking {
        store.clearAllCloudConfig()
    }

    @Test
    fun directR2AndWorkerModeSwitchPreservesMasterKeyAndFencesGeneration() = runBlocking {
        val accountId = "0123456789abcdef0123456789abcdef"
        val r2Access = "R2ACCESSKEY1234567890"
        val r2Secret = "R2SECRETKEY0123456789abcdef0123456789abcdef"

        // 1. Save Direct R2 config + Master Key
        store.saveDirectR2Config(accountId, "nagare-backups-test", r2Access, r2Secret)
        val derived = NagareBackupCrypto.deriveMasterKey("test-passphrase-12345", enforceMinLength = true)
        val expectedRecoveryKey = NagareBackupCrypto.formatRecoveryKey(derived.masterKey)
        try {
            store.saveMasterKey(derived)
        } finally {
            derived.wipe()
        }

        val cfgR2 = store.getConfig()
        assertEquals(CloudBackendMode.DIRECT_R2, cfgR2.backendMode)
        assertEquals("https://$accountId.r2.cloudflarestorage.com", cfgR2.r2EndpointUrl)
        assertEquals("nagare-backups-test", cfgR2.r2BucketName)
        assertTrue(cfgR2.isDirectR2Configured)
        assertTrue(cfgR2.isEndpointConfigured)
        assertTrue(cfgR2.hasCachedMasterKey)
        assertFalse(cfgR2.keyNeedsReentry)

        // Atomic backup execution snapshot returns DirectR2 + exact Master Key
        val snapR2 = store.readBackupExecutionSnapshot()
        assertTrue(snapR2 is BackupCredentialSnapshot.Ready)
        val readyR2 = snapR2 as BackupCredentialSnapshot.Ready
        try {
            val creds = readyR2.credentials as ActiveBackendCredentials.DirectR2
            assertEquals("https://$accountId.r2.cloudflarestorage.com", creds.endpointUrl)
            assertEquals("nagare-backups-test", creds.bucketName)
            assertEquals(r2Access, creds.accessKeyId)
            assertEquals(r2Secret, creds.secretAccessKey)
            assertEquals(expectedRecoveryKey, NagareBackupCrypto.formatRecoveryKey(readyR2.derivedKey.masterKey))
        } finally {
            readyR2.derivedKey.wipe()
        }

        // Record backup metadata & verify generation check
        val genBeforeSwitch = readyR2.generationAtCredentialRead
        assertTrue(
            store.recordBackupSuccessIfGenerationMatches(
                expectedGeneration = genBeforeSwitch,
                backupId = "550e8400-e29b-41d4-a716-446655440000",
                contentHmac = "a".repeat(64),
                sizeBytes = 2048L,
                txnCount = 7,
                completedAtEpochMs = 1_797_280_005_000L,
                exportedAtEpochMs = 1_797_280_000_000L,
            ),
        )
        assertEquals(1_797_280_000_000L, store.getConfig().lastBackupExportedAtEpochMs)

        // 2. Switch to Worker mode -> MUST preserve WRAPPED_MASTER_KEY, bump generation, clear stale backup metadata
        val workerToken = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        store.saveEndpointAndToken("https://nagare-sync-worker.example.workers.dev", workerToken)

        val cfgWorker = store.getConfig()
        assertEquals(CloudBackendMode.WORKER, cfgWorker.backendMode)
        assertTrue(cfgWorker.isWorkerConfigured)
        assertTrue(cfgWorker.hasCachedMasterKey) // Master key preserved!
        assertNull(cfgWorker.lastBackupId)
        assertNull(cfgWorker.lastBackupExportedAtEpochMs)
        assertNull(store.getLastUploadedContentHmac())
        assertTrue(cfgWorker.restoreGeneration > genBeforeSwitch)

        // Stale pre-switch generation cannot overwrite post-switch metadata
        assertFalse(
            store.recordBackupSuccessIfGenerationMatches(
                expectedGeneration = genBeforeSwitch,
                backupId = "stale-id",
                contentHmac = "b".repeat(64),
                sizeBytes = 100L,
                txnCount = 1,
            ),
        )

        val snapWorker = store.readBackupExecutionSnapshot()
        assertTrue(snapWorker is BackupCredentialSnapshot.Ready)
        val readyWorker = snapWorker as BackupCredentialSnapshot.Ready
        try {
            val creds = readyWorker.credentials as ActiveBackendCredentials.Worker
            assertEquals("https://nagare-sync-worker.example.workers.dev", creds.workerUrl)
            assertEquals(workerToken, creds.syncToken)
            assertEquals(expectedRecoveryKey, NagareBackupCrypto.formatRecoveryKey(readyWorker.derivedKey.masterKey))
        } finally {
            readyWorker.derivedKey.wipe()
        }
    }

    @Test
    fun externalKeystoreAliasDeletionWipesSiblingMasterKeyAndFlagsReentry() = runBlocking {
        val accountId = "0123456789abcdef0123456789abcdef"
        val r2Access = "R2ACCESSKEY1234567890"
        val r2Secret = "R2SECRETKEY0123456789abcdef0123456789abcdef"

        store.saveDirectR2Config(accountId, "nagare-backups-test", r2Access, r2Secret)
        val derived = NagareBackupCrypto.deriveMasterKey("keystore-reset-test-99", enforceMinLength = true)
        try {
            store.saveMasterKey(derived)
        } finally {
            derived.wipe()
        }
        assertTrue(store.getConfig().hasCachedMasterKey)

        // Simulate OS/OEM externally wiping the Android Keystore alias while DataStore remains
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (ks.containsAlias("nagare_cloud_wrap_v1")) {
            ks.deleteEntry("nagare_cloud_wrap_v1")
        }

        // Saving fresh Direct R2 credentials recreates the alias -> MUST wipe unreadable sibling master key!
        store.saveDirectR2Config(accountId, "nagare-backups-test", r2Access, r2Secret)
        val after = store.getConfig()
        assertTrue(after.isDirectR2Configured)
        assertFalse(after.hasCachedMasterKey)
        assertTrue(after.keyNeedsReentry)
    }

    @Test
    fun monotonicMonthlyR2CountersResistClockRollbackAndSurviveDisconnect() = runBlocking {
        // Pick a strictly newer month relative to any persisted test state so repeat runs stay idempotent
        val baseline = store.readUsageSnapshot("2000-01")
        val baseYear = baseline.monthUtc.substring(0, 4).toIntOrNull()?.coerceAtLeast(2090) ?: 2090
        val currentMonth = "${baseYear + 1}-05"
        val earlierMonth = "${baseYear + 1}-04"
        val nextMonth = "${baseYear + 1}-06"

        val r1 = store.tryReserveClassA(currentMonth, 3L)
        assertTrue(r1 is R2QuotaReserveResult.Allowed)
        assertEquals(3L, (r1 as R2QuotaReserveResult.Allowed).usage.classAUsed)

        // Backward clock rollback to earlier month MUST NOT reset counters
        val rBack = store.tryReserveClassA(earlierMonth, 2L)
        assertTrue(rBack is R2QuotaReserveResult.Allowed)
        assertEquals(currentMonth, (rBack as R2QuotaReserveResult.Allowed).usage.monthUtc)
        assertEquals(5L, rBack.usage.classAUsed)

        // Disconnect clears config but preserves monthly safeguard counters
        store.clearAllCloudConfig()
        val afterClear = store.readUsageSnapshot(currentMonth)
        assertEquals(5L, afterClear.classAUsed)

        // Forward progression to newer month resets cleanly
        val rForward = store.tryReserveClassA(nextMonth, 1L)
        assertTrue(rForward is R2QuotaReserveResult.Allowed)
        assertEquals(nextMonth, (rForward as R2QuotaReserveResult.Allowed).usage.monthUtc)
        assertEquals(1L, rForward.usage.classAUsed)
    }
}
