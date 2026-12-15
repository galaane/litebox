package ai.id.vasperalabs.litebox.core.ui

import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf

/**
 * Host-level gate controlling whether in-window Compose modal sheets and dialogs may register
 * active `BackHandler` callbacks. `BrowserActivity` provides `false` while the sandbox lock
 * shield is visible so hardware Back routes through the lock shield instead of dismissing modals.
 */
val LocalInWindowModalBackEnabled: ProvidableCompositionLocal<Boolean> = compositionLocalOf { true }

/** Returns `true` only when both [explicitEnabled] and [hostAllowsModalBack] are enabled. */
fun resolveModalBackHandlerEnabled(
    explicitEnabled: Boolean,
    hostAllowsModalBack: Boolean,
): Boolean = explicitEnabled && hostAllowsModalBack
