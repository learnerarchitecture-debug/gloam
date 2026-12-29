package app.gloam.browser

import android.app.Activity
import android.os.Bundle

/**
 * Gloam branded shell — v1.1 foundations.
 *
 * This is the branded foundation screen. The browser engine (Chromium-based,
 * engine-adapter contract from docs/GLOAM_SPEC.md §2) lands in the next
 * milestone; this activity will then host the tab strip, omnibox and webview
 * surface with the Blue Hour theme.
 *
 * Developed by Ayush Gupta · © 2026 Ayush Gupta
 */
class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
    }
}
