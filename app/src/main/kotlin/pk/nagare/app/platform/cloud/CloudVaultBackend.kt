package pk.nagare.app.platform.cloud

import pk.nagare.app.data.ActiveBackendCredentials
import java.io.File

data class CloudConnectionProbeResult(
    val usage: CloudUsageResponse,
    val warnings: List<String> = emptyList(),
)

data class CloudUploadRequest(
    val backupId: String,
    val exportedAtEpochMs: Long,
    val envelopeFile: File,
    val ciphertextSha256Hex: String,
    val contentHmacHex: String,
    val schemaVersion: Int,
    val txnCount: Int,
    val accountCount: Int,
)

data class R2LocalOpUsage(
    val monthUtc: String,
    val classAUsed: Long,
    val classACap: Long,
    val classBUsed: Long,
    val classBCap: Long,
    val deleteOps: Long,
)

sealed interface R2QuotaReserveResult {
    data class Allowed(val usage: R2LocalOpUsage) : R2QuotaReserveResult
    data class CapExceeded(val message: String, val usage: R2LocalOpUsage) : R2QuotaReserveResult
}

/**
 * Per-device UTC monthly Class A / Class B safeguard ledger for Direct BYO Cloudflare R2 mode.
 * Implemented by [pk.nagare.app.data.CloudBackupStore] on Android and by an in-memory fake in JVM tests.
 */
interface R2ClientQuotaLedger {
    suspend fun tryReserveClassA(monthUtc: String, count: Long = 1L): R2QuotaReserveResult
    suspend fun tryReserveClassB(monthUtc: String, count: Long = 1L): R2QuotaReserveResult
    suspend fun recordDeleteOp(monthUtc: String, count: Long = 1L)
    suspend fun readUsageSnapshot(monthUtc: String): R2LocalOpUsage
}

/**
 * Pluggable cloud vault transport seam supporting both:
 * 1. [DirectR2CloudBackend] — Direct BYO Cloudflare R2 via Pure-JVM AWS SigV4 (zero Worker deploy)
 * 2. [WorkerCloudBackend] — Self-Hosted Cloudflare Sync Worker with server-side D1 5% caps
 */
interface CloudVaultBackend {
    suspend fun verifyConnectionAndFetchUsage(
        credentials: ActiveBackendCredentials,
    ): CloudHttpResult<CloudConnectionProbeResult>

    suspend fun fetchUsage(
        credentials: ActiveBackendCredentials,
    ): CloudHttpResult<CloudUsageResponse>

    suspend fun listBackups(
        credentials: ActiveBackendCredentials,
    ): CloudHttpResult<List<CloudBackupMetadata>>

    suspend fun uploadBackup(
        credentials: ActiveBackendCredentials,
        request: CloudUploadRequest,
    ): CloudHttpResult<CloudPutResponse>

    suspend fun downloadBackup(
        credentials: ActiveBackendCredentials,
        backup: CloudBackupMetadata,
    ): CloudHttpResult<DownloadedCloudBackup>

    suspend fun deleteBackup(
        credentials: ActiveBackendCredentials,
        backup: CloudBackupMetadata,
    ): CloudHttpResult<Unit>
}
