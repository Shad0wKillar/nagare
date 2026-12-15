package pk.nagare.app.platform

/**
 * Centralized WorkManager unique work names so restore & lifecycle coordination
 * can cancel all background writers without duplicated string constants.
 */
object NagareWorkNames {
    const val CAPTURE_PROCESS = "nagare_capture_process"
    const val CLOUD_BACKUP_ONETIME = "nagare_cloud_backup_onetime"
    const val CLOUD_BACKUP_PERIODIC = "nagare_cloud_backup_periodic"
}
