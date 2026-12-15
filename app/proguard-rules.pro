# Keep Kotlinx Serialization DTOs & companion serializers for R8 Release builds
-keepattributes *Annotation*, InnerClasses, Signature
-dontnote kotlinx.serialization.AnnotationsKt

-keep,includedescriptorclasses class pk.nagare.app.feature.settings.**$$serializer { *; }
-keepclassmembers class pk.nagare.app.feature.settings.** {
    *** Companion;
}
-keepclasseswithmembers class pk.nagare.app.feature.settings.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep,includedescriptorclasses class pk.nagare.app.platform.capture.**$$serializer { *; }
-keepclassmembers class pk.nagare.app.platform.capture.** {
    *** Companion;
}
-keepclasseswithmembers class pk.nagare.app.platform.capture.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class pk.nagare.app.data.**$$serializer { *; }
-keepclassmembers class pk.nagare.app.data.** {
    *** Companion;
}
-keepclasseswithmembers class pk.nagare.app.data.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep,includedescriptorclasses class pk.nagare.app.platform.cloud.**$$serializer { *; }
-keepclassmembers class pk.nagare.app.platform.cloud.** {
    *** Companion;
}
-keepclasseswithmembers class pk.nagare.app.platform.cloud.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class pk.nagare.core.database.**$$serializer { *; }
-keepclassmembers class pk.nagare.core.database.** {
    *** Companion;
}
-keep,includedescriptorclasses class pk.nagare.core.sync.**$$serializer { *; }
-keepclassmembers class pk.nagare.core.sync.** {
    *** Companion;
}
-keepclasseswithmembers class pk.nagare.core.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep Room database & WorkManager workers
-keep class * extends androidx.room.RoomDatabase
-keep class pk.nagare.app.platform.sms.CaptureProcessingWorker { *; }
-keep class pk.nagare.app.platform.cloud.CloudBackupWorker { *; }
-keep class pk.nagare.app.platform.sms.NagareSmsReceiver { *; }
-keep class pk.nagare.app.platform.notification.NagareNotificationListenerService { *; }
