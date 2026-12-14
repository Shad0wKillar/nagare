package pk.nagare.core.voice

/** Reserved future voice capture seam (Phase 2: Sherpa-ONNX + offline queue + Groq). */
interface VoiceCapturePort {
    val isAvailable: Boolean
}

object DisabledVoiceCapturePort : VoiceCapturePort {
    override val isAvailable: Boolean = false
}
