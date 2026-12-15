package pk.nagare.app.platform.cloud

import pk.nagare.app.data.ActiveBackendCredentials

/**
 * [CloudVaultBackend] adapter wrapping the existing 3-agent-verified Cloudflare Sync Worker client.
 */
class WorkerCloudBackend(
    private val client: CloudBackupClient,
) : CloudVaultBackend {

    override suspend fun verifyConnectionAndFetchUsage(
        credentials: ActiveBackendCredentials,
    ): CloudHttpResult<CloudConnectionProbeResult> {
        val worker = requireWorker(credentials)
            ?: return CloudHttpResult.NonRetryableError(400, "Expected Cloudflare Sync Worker credentials")
        return when (val res = client.fetchUsage(worker.workerUrl, worker.syncToken)) {
            is CloudHttpResult.Success -> CloudHttpResult.Success(CloudConnectionProbeResult(usage = res.data))
            is CloudHttpResult.NonRetryableError -> res
            is CloudHttpResult.RetryableError -> res
        }
    }

    override suspend fun fetchUsage(
        credentials: ActiveBackendCredentials,
    ): CloudHttpResult<CloudUsageResponse> {
        val worker = requireWorker(credentials)
            ?: return CloudHttpResult.NonRetryableError(400, "Expected Cloudflare Sync Worker credentials")
        return client.fetchUsage(worker.workerUrl, worker.syncToken)
    }

    override suspend fun listBackups(
        credentials: ActiveBackendCredentials,
    ): CloudHttpResult<List<CloudBackupMetadata>> {
        val worker = requireWorker(credentials)
            ?: return CloudHttpResult.NonRetryableError(400, "Expected Cloudflare Sync Worker credentials")
        return client.listBackups(worker.workerUrl, worker.syncToken)
    }

    override suspend fun uploadBackup(
        credentials: ActiveBackendCredentials,
        request: CloudUploadRequest,
    ): CloudHttpResult<CloudPutResponse> {
        val worker = requireWorker(credentials)
            ?: return CloudHttpResult.NonRetryableError(400, "Expected Cloudflare Sync Worker credentials")
        return client.uploadBackupFile(
            baseUrl = worker.workerUrl,
            syncToken = worker.syncToken,
            backupId = request.backupId,
            envelopeFile = request.envelopeFile,
            ciphertextSha256Hex = request.ciphertextSha256Hex,
            contentHmacHex = request.contentHmacHex,
            schemaVersion = request.schemaVersion,
            txnCount = request.txnCount,
            accountCount = request.accountCount,
        )
    }

    override suspend fun downloadBackup(
        credentials: ActiveBackendCredentials,
        backup: CloudBackupMetadata,
    ): CloudHttpResult<DownloadedCloudBackup> {
        val worker = requireWorker(credentials)
            ?: return CloudHttpResult.NonRetryableError(400, "Expected Cloudflare Sync Worker credentials")
        return client.downloadBackup(
            baseUrl = worker.workerUrl,
            syncToken = worker.syncToken,
            backupId = backup.id,
            expectedSha256Hex = backup.ciphertextSha256.takeIf { it.isNotBlank() },
        )
    }

    override suspend fun deleteBackup(
        credentials: ActiveBackendCredentials,
        backup: CloudBackupMetadata,
    ): CloudHttpResult<Unit> {
        val worker = requireWorker(credentials)
            ?: return CloudHttpResult.NonRetryableError(400, "Expected Cloudflare Sync Worker credentials")
        return client.deleteBackup(worker.workerUrl, worker.syncToken, backup.id)
    }

    private fun requireWorker(credentials: ActiveBackendCredentials): ActiveBackendCredentials.Worker? =
        credentials as? ActiveBackendCredentials.Worker
}
