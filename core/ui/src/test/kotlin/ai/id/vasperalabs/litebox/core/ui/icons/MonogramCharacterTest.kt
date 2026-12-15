package ai.id.vasperalabs.litebox.core.ui.icons

import org.junit.Assert.assertEquals
import org.junit.Test

class MonogramCharacterTest {
    @Test
    fun monogramCharacter_asciiUnicodeWhitespaceAndEmpty_returnsExpectedUppercaseChar() {
        assertEquals("G", MonogramBitmapRenderer.monogramCharacter("github"))
        assertEquals("1", MonogramBitmapRenderer.monogramCharacter("  123app"))
        assertEquals("Ü", MonogramBitmapRenderer.monogramCharacter("über"))
        assertEquals("?", MonogramBitmapRenderer.monogramCharacter("   "))
        assertEquals("?", MonogramBitmapRenderer.monogramCharacter(""))
    }
}
