package app.gloam.browser

/**
 * Gloam private window.
 *
 * Runs in its own task (see AndroidManifest's taskAffinity and the
 * FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_MULTIPLE_TASK launch flags): opening
 * private mode from the normal window creates a separate entry in Recents
 * instead of adding a private tab to the normal window. Everything inside is
 * private — no history, no bookmarks prompt, no autofill, no sync.
 *
 * Developed by Ayush Gupta · © 2026 Ayush Gupta
 */
class PrivateWindowActivity : MainActivity() {
    override val privateWindow: Boolean get() = true
}
