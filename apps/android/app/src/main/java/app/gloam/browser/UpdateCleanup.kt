package app.gloam.browser

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.io.File

/**
 * Removes a downloaded Gloam update APK once the update has actually been
 * installed, so the package never lingers in the app's storage after a
 * successful update.
 *
 * Two paths cover every case:
 *  - The system broadcasts `MY_PACKAGE_REPLACED` to [UpdateCleanupReceiver]
 *    right after the new version replaces this one; it clears the updates
 *    folder (APK, partial downloads and leftovers).
 *  - If that broadcast is missed (some OEMs), the next app start compares the
 *    version recorded when the installer was opened with the running version
 *    and clears the folder when they differ.
 *
 * If the user cancels the system install dialog, neither condition holds and
 * the APK is kept so the install can be retried.
 *
 * Developed by Ayush Gupta · © 2026 Ayush Gupta
 */
object UpdateCleanup {

    private const val PREFS = "gloam-updates"
    private const val KEY_FROM_VERSION = "pending_from_version"
    private const val KEY_APK_NAME = "pending_apk"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Internal folder that holds downloaded update packages. */
    fun updatesDir(context: Context): File =
        File(context.applicationContext.filesDir, "updates")

    /** Remember which version launched the installer for [apk]. */
    fun markPendingInstall(context: Context, currentVersion: String, apk: File) {
        prefs(context).edit()
            .putString(KEY_FROM_VERSION, currentVersion)
            .putString(KEY_APK_NAME, apk.name)
            .apply()
    }

    /** Delete every downloaded update package, partial file and left-over. */
    fun clearDownloads(context: Context) {
        val files = updatesDir(context).listFiles() ?: return
        for (entry in files) {
            runCatching { entry.deleteRecursively() }
        }
    }

    /**
     * Called when the app starts. If an update APK was handed to the system
     * installer and a different version is now running, the install succeeded:
     * delete the downloaded package and forget the pending marker.
     *
     * @return true when a completed update's download was cleaned up.
     */
    fun cleanupIfInstalled(context: Context, currentVersion: String): Boolean {
        val sp = prefs(context)
        val from = sp.getString(KEY_FROM_VERSION, "") ?: ""
        if (from.isBlank() || from == currentVersion) return false
        clearDownloads(context)
        sp.edit().clear().apply()
        return true
    }

    /** True when an update package was handed to the installer and is pending. */
    fun hasPendingInstall(context: Context): Boolean =
        !(prefs(context).getString(KEY_FROM_VERSION, "") ?: "").isBlank()

    /** `MY_PACKAGE_REPLACED` fired: the new version is installed, clean up. */
    fun onPackageReplaced(context: Context) {
        clearDownloads(context)
        prefs(context).edit().clear().apply()
    }
}

/** Receives the post-update broadcast and deletes the downloaded APK. */
class UpdateCleanupReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            UpdateCleanup.onPackageReplaced(context)
        }
    }
}
