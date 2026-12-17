# Auto-SMS edition only: keep SMS/Notification capture components for R8 Release builds
-keep class pk.nagare.app.platform.sms.CaptureProcessingWorker { *; }
-keep class pk.nagare.app.platform.sms.NagareSmsReceiver { *; }
-keep class pk.nagare.app.platform.notification.NagareNotificationListenerService { *; }
