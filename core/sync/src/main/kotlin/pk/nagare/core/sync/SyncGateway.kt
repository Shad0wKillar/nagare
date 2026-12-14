package pk.nagare.core.sync

/** Future sync gateway seam (local-only in Phase 1; swappable for Cloudflare/VPS in Phase 2). */
interface SyncGateway {
    val isEnabled: Boolean
    val providerName: String
}

object LocalOnlySyncGateway : SyncGateway {
    override val isEnabled: Boolean = false
    override val providerName: String = "Local-only"
}
