package com.surgemusic.app.ui.back

import androidx.compose.runtime.Composable

/**
 * Desktop has no system back gesture, so the seam stays a no-op (plan Task 5). Escape as
 * desktop's back key (quality pass D5) is NOT wired here — it is handled at the window
 * level in desktopMain Main.kt (onPreviewKeyEvent), which routes into App's back state
 * (close the details overlay, dismiss the login overlay) the same way the Cmd/Ctrl+K
 * focus-search shortcut is routed. A seam-level desktop back handler would need the
 * CMP ui-backhandler module (not on the desktop compile classpath in CMP 1.12); the
 * window-level wiring needs no dependency and keeps the back precedence in the shell.
 */
@Composable
actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) {
    // no-op
}
