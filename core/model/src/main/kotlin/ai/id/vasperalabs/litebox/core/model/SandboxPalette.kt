package ai.id.vasperalabs.litebox.core.model

/** Pure-Kotlin ARGB color palette for the 22 isolation sandboxes and Lite-App theme defaults. */
object SandboxPalette {
    const val DEFAULT_LITE_APP_COLOR_ARGB: Int = 0xFF007FEF.toInt()
    const val DEFAULT_MONOGRAM_NEUTRAL_ARGB: Int = 0xFF666666.toInt()
    const val APP_THEME_ACCENT_ARGB: Int = 0xFFEB5757.toInt()

    /** Returns the ARGB accent color for [sandbox], or `null` for [Sandbox.DEFAULT] and [Sandbox.INCOGNITO]. */
    fun colorArgb(sandbox: Sandbox): Int? = when (sandbox) {
        Sandbox.DEFAULT, Sandbox.INCOGNITO -> null
        Sandbox.RED -> 0xFFFF1744.toInt()
        Sandbox.GREEN -> 0xFF388E3C.toInt()
        Sandbox.BLUE -> 0xFF2979FF.toInt()
        Sandbox.PURPLE -> 0xFF4A148C.toInt()
        Sandbox.YELLOW -> 0xFFFFEA00.toInt()
        Sandbox.PINK -> 0xFFFF80AB.toInt()
        Sandbox.ORANGE -> 0xFFFF9100.toInt()
        Sandbox.BROWN -> 0xFF6D4C41.toInt()
        Sandbox.LIME -> 0xFFC6FF00.toInt()
        Sandbox.CYAN -> 0xFF84FFFF.toInt()
        Sandbox.CRIMSON -> 0xFFB71C1C.toInt()
        Sandbox.VIOLET -> 0xFF8E24AA.toInt()
        Sandbox.LAVENDER -> 0xFF7986CB.toInt()
        Sandbox.OLIVE -> 0xFF9E9D24.toInt()
        Sandbox.INDIGO -> 0xFF3F51B5.toInt()
        Sandbox.TEAL -> 0xFF00695C.toInt()
        Sandbox.AQUAMARINE -> 0xFF26A69A.toInt()
        Sandbox.BRICK -> 0xFFBF360C.toInt()
        Sandbox.AMBER -> 0xFFFFCA28.toInt()
        Sandbox.TANGERINE -> 0xFFE65100.toInt()
    }

    /** Parses `#RGB`, `#ARGB`, `#RRGGBB`, or `#AARRGGBB` into ARGB, returning [fallbackArgb] when invalid. */
    fun parseThemeColorOrDefault(
        hexColor: String?,
        fallbackArgb: Int = DEFAULT_LITE_APP_COLOR_ARGB,
    ): Int {
        val trimmed = hexColor?.trim() ?: return fallbackArgb
        if (!trimmed.startsWith('#')) return fallbackArgb
        val hex = trimmed.substring(1)
        if (hex.length !in VALID_HEX_LENGTHS) return fallbackArgb
        if (!hex.all { it.isHexDigit() }) return fallbackArgb

        return when (hex.length) {
            3 -> {
                val r = expandNibble(hex[0])
                val g = expandNibble(hex[1])
                val b = expandNibble(hex[2])
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            4 -> {
                val a = expandNibble(hex[0])
                val r = expandNibble(hex[1])
                val g = expandNibble(hex[2])
                val b = expandNibble(hex[3])
                (a shl 24) or (r shl 16) or (g shl 8) or b
            }
            6 -> (0xFF000000L or hex.toLong(16)).toInt()
            8 -> hex.toLong(16).toInt()
            else -> fallbackArgb
        }
    }

    private fun Char.isHexDigit(): Boolean =
        this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    private fun expandNibble(ch: Char): Int {
        val v = ch.digitToInt(16)
        return (v shl 4) or v
    }

    private val VALID_HEX_LENGTHS = setOf(3, 4, 6, 8)
}
