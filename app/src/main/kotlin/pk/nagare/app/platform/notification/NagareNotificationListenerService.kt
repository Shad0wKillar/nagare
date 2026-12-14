package pk.nagare.app.platform.notification

import android.app.Notification
import android.content.ComponentName
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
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

    override fun onListenerConnected() {
        super.onListenerConnected()
        runCatching {
            activeNotifications?.forEach { sbn -> processStatusBarNotification(sbn) }
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        runCatching {
            requestRebind(ComponentName(this, NagareNotificationListenerService::class.java))
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        processStatusBarNotification(sbn)
    }

    private fun processStatusBarNotification(sbn: StatusBarNotification) {
        val pkg = sbn.packageName?.lowercase() ?: return
        if (!isAllowlistedFinancePackage(pkg)) return

        val notification = sbn.notification ?: return
        val flags = notification.flags
        if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if ((flags and Notification.FLAG_ONGOING_EVENT) != 0) return

        val extras = notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
        val text = bigText ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val combined = listOf(title, text).filter { it.isNotEmpty() }.joinToString(" | ")
        if (combined.isBlank()) return

        val app = applicationContext as? NagareApplication ?: return
        app.appContainer.appScope.launch {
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

    companion object {
        private val ALLOWLIST_FRAGMENTS = listOf(
            "meezan",
            "jazzcash",
            "mobilink",
            "easypaisa",
            "telenor.pk",
            "telenor.phoenix",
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
