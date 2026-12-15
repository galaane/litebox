package ai.id.vasperalabs.litebox.core.ui.sandbox

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxPalette
import ai.id.vasperalabs.litebox.core.ui.R

/** UI presentation metadata for one of the 22 process-isolation sandboxes. */
data class SandboxUiInfo(
    val sandbox: Sandbox,
    val colorArgb: Int?,
    @StringRes val labelRes: Int,
    @DrawableRes val iconRes: Int,
)

/** Maps every [Sandbox] to its palette ARGB accent, string label resource, and icon drawable. */
object SandboxUiMeta {
    /** Returns the [SandboxUiInfo] for [sandbox]. */
    fun infoFor(sandbox: Sandbox): SandboxUiInfo {
        val labelRes = when (sandbox) {
            Sandbox.DEFAULT -> R.string.sandbox_default
            Sandbox.INCOGNITO -> R.string.sandbox_incognito
            Sandbox.RED -> R.string.sandbox_red
            Sandbox.GREEN -> R.string.sandbox_green
            Sandbox.BLUE -> R.string.sandbox_blue
            Sandbox.PURPLE -> R.string.sandbox_purple
            Sandbox.YELLOW -> R.string.sandbox_yellow
            Sandbox.PINK -> R.string.sandbox_pink
            Sandbox.ORANGE -> R.string.sandbox_orange
            Sandbox.BROWN -> R.string.sandbox_brown
            Sandbox.LIME -> R.string.sandbox_lime
            Sandbox.CYAN -> R.string.sandbox_cyan
            Sandbox.CRIMSON -> R.string.sandbox_crimson
            Sandbox.VIOLET -> R.string.sandbox_violet
            Sandbox.LAVENDER -> R.string.sandbox_lavender
            Sandbox.OLIVE -> R.string.sandbox_olive
            Sandbox.INDIGO -> R.string.sandbox_indigo
            Sandbox.TEAL -> R.string.sandbox_teal
            Sandbox.AQUAMARINE -> R.string.sandbox_aquamarine
            Sandbox.BRICK -> R.string.sandbox_brick
            Sandbox.AMBER -> R.string.sandbox_amber
            Sandbox.TANGERINE -> R.string.sandbox_tangerine
        }
        val iconRes = if (sandbox == Sandbox.INCOGNITO) {
            R.drawable.ic_litebox_incognito
        } else {
            R.drawable.ic_litebox_sandbox_circle
        }
        return SandboxUiInfo(
            sandbox = sandbox,
            colorArgb = SandboxPalette.colorArgb(sandbox),
            labelRes = labelRes,
            iconRes = iconRes,
        )
    }
}
