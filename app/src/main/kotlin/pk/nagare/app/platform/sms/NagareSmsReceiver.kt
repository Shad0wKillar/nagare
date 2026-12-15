package pk.nagare.app.platform.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import pk.nagare.app.app.NagareApplication
import pk.nagare.app.platform.NagareWorkNames
import pk.nagare.core.model.CaptureSource
import pk.nagare.core.sms.RawSmsInput

/**
 * Manifest-registered SMS receiver. Reassembles multipart PDUs, persists raw event
 * quickly via goAsync() with a strict timeout, and delegates parsing/posting to WorkManager.
 */
class NagareSmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (messages.isNullOrEmpty()) return

        // Reassemble multipart SMS by sender
        val grouped = messages.groupBy { it.displayOriginatingAddress ?: "UNKNOWN" }
        val pendingResult = goAsync()
        val app = context.applicationContext as? NagareApplication
        if (app == null) {
            pendingResult.finish()
            return
        }

        CoroutineScope(Dispatchers.IO).launch {
            try {
                withTimeout(7_000L) {
                    val ingestion = app.appContainer.captureIngestionService
                    var enqueuedAny = false
                    for ((sender, parts) in grouped) {
                        val fullBody = parts.joinToString(separator = "") { it.displayMessageBody.orEmpty() }
                        val timestamp = parts.firstOrNull()?.timestampMillis ?: System.currentTimeMillis()
                        if (fullBody.isNotBlank()) {
                            val rawId = ingestion.enqueueRawEvent(
                                RawSmsInput(
                                    sender = sender,
                                    body = fullBody,
                                    receivedAtEpochMs = timestamp,
                                    source = CaptureSource.SMS,
                                ),
                            )
                            if (rawId != null) enqueuedAny = true
                        }
                    }
                    if (enqueuedAny) {
                        CaptureProcessingWorker.enqueue(context.applicationContext)
                    }
                }
            } catch (_: Throwable) {
                // Best-effort fast enqueue; startup sweep catches anything left pending.
            } finally {
                pendingResult.finish()
            }
        }
    }
}

class CaptureProcessingWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? NagareApplication ?: return Result.failure()
        return try {
            app.appContainer.captureIngestionService.processPendingQueue()
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }

    companion object {
        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<CaptureProcessingWorker>().build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                NagareWorkNames.CAPTURE_PROCESS,
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                request,
            )
        }
    }
}
