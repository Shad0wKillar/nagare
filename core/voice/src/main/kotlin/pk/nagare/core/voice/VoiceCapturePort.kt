package pk.nagare.core.voice

import kotlinx.serialization.Serializable

@Serializable
data class PendingVoiceJobSpec(
    val jobId: String,
    val relativeAudioPath: String,
    val mimeType: String,
    val durationMs: Long,
    val byteLength: Long,
    val sha256Checksum: String,
    val capturedAtEpochMs: Long,
)

/**
 * Reserved Phase 2 voice capture seam (Sherpa-ONNX wake word + Speaker ID + offline audio queue + Groq).
 * Phase 1 ships zero microphone permissions or ONNX runtime bloat.
 */
interface VoiceCapturePort {
    val isAvailable: Boolean
    suspend fun enqueueAudioClip(spec: PendingVoiceJobSpec): Result<String>
}

object DisabledVoiceCapturePort : VoiceCapturePort {
    override val isAvailable: Boolean = false
    override suspend fun enqueueAudioClip(spec: PendingVoiceJobSpec): Result<String> =
        Result.failure(UnsupportedOperationException("Voice capture is disabled in Phase 1"))
}
