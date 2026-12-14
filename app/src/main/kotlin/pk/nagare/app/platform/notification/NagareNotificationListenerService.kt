package pk.nagare.app.platform.notification

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import pk.nagare.app.app.NagareApplication
import pk.nagare.app.platform.sms.CaptureProcessingWorker
import pk.nagare.core.model.CaptureSource
import pk.nagare.core.sms.RawSmsInput

/**
 * Opt-in NotificationListenerService restricted strictly to Pakistani finance & banking apps
 * (Meezan, JazzCash, EasyPaisa, SadaPay, NayaPay, HBL, UBL, Alfalah, MCB, ABL, Faysal, SCB).
 * Personal messaging apps (WhatsApp, Telegram, etc.) are never inspected.
 */
class NagareNotificationListenerService : NotificationListenerService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        val pkg = sbn.packageName?.lowercase() ?: return
        if (!isAllowlistedFinancePackage(pkg)) return

        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
        val text = bigText ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val combined = listOf(title, text).filter { it.isNotEmpty() }.joinToString(" | ")
        if (combined.isBlank()) return

        val app = applicationContext as? NagareApplication ?: return
        serviceScope.launch {
            val rawId = app.appContainer.captureIngestionService.enqueueRawEvent(
                RawSmsInput(
                    sender = title.ifEmpty { pkg },
                    body = combined,
                    receivedAtEpochMs = sbn.postTime,
                    source = CaptureSource.NOTIFICATION,
                    packageName = pkg,
                ),
            )
            if (rawId != null) {
                CaptureProcessingWorker.enqueue(applicationContext)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    companion object {
        private val ALLOWLIST_FRAGMENTS = listOf(
            "meezan",
            "jazzcash",
            "mobilink",
            "easypaisa",
            "telenor.pk",
            "sadapay",
            "nayapay",
            "hblmobile",
            "hbl.android",
            "ubldigital",
            "alfalah",
            "mcb.mobile",
            "abl.mobile",
            "faysal",
            "sc.mobile",
            "raast",
        )

        fun isAllowlistedFinancePackage(packageName: String): Boolean {
            val lower = packageName.lowercase()
            return ALLOWLIST_FRAGMENTS.any { it in lower }
        }
    }
}
