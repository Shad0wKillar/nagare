package pk.nagare.core.sync

import kotlinx.serialization.Serializable

@Serializable
data class SyncMutationPayload(
    val mutationId: String,
    val aggregateType: String,
    val aggregateId: String,
    val aggregateRevision: Long,
    val operation: String,
    val schemaVersion: Int,
    val payloadJson: String,
    val createdAtEpochMs: Long,
)

sealed interface SyncPushOutcome {
    data object GatewayDisabled : SyncPushOutcome
    data class BatchResult(
        val ackedIds: List<String>,
        val conflictIds: List<String>,
        val retryableError: String? = null,
    ) : SyncPushOutcome
}

/**
 * Extensible sync contract.
 * Phase 1 uses [LocalOnlySyncGateway]; Phase 2 swaps in CloudflareWorkerSyncGateway or VpsSyncGateway.
 */
interface SyncGateway {
    val isEnabled: Boolean
    val providerName: String
    suspend fun pushMutations(batch: List<SyncMutationPayload>): SyncPushOutcome
}

object LocalOnlySyncGateway : SyncGateway {
    override val isEnabled: Boolean = false
    override val providerName: String = "Local-only"

    override suspend fun pushMutations(batch: List<SyncMutationPayload>): SyncPushOutcome =
        SyncPushOutcome.GatewayDisabled
}
