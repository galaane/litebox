package com.galaane.litebox.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiteAppValidatorsTest {
    @Test
    fun isAllowedHttpsOrLoopbackUrl_enforcesHttpsAndLoopbackHttpOnly() {
        assertTrue(LiteAppValidators.isAllowedHttpsOrLoopbackUrl("https://example.com/a"))
        assertTrue(LiteAppValidators.isAllowedHttpsOrLoopbackUrl("http://localhost/a"))
        assertTrue(LiteAppValidators.isAllowedHttpsOrLoopbackUrl("http://127.0.0.1:8080/a"))
        assertTrue(LiteAppValidators.isAllowedHttpsOrLoopbackUrl("http://[::1]:9000/a"))
        assertTrue(LiteAppValidators.isAllowedHttpsOrLoopbackUrl("http://[0:0:0:0:0:0:0:1]:9000/a"))

        assertFalse(LiteAppValidators.isAllowedHttpsOrLoopbackUrl("http://example.com/a"))
        assertFalse(LiteAppValidators.isAllowedHttpsOrLoopbackUrl("http://192.168.1.1/a"))
        assertFalse(LiteAppValidators.isAllowedHttpsOrLoopbackUrl(" https://example.com/a"))
        assertFalse(LiteAppValidators.isAllowedHttpsOrLoopbackUrl("https://u:p@example.com/a"))
        assertFalse(LiteAppValidators.isAllowedHttpsOrLoopbackUrl("ftp://localhost/a"))
        assertFalse(LiteAppValidators.isAllowedHttpsOrLoopbackUrl("javascript:alert(1)"))
        assertFalse(LiteAppValidators.isAllowedHttpsOrLoopbackUrl("jar:https://example.com/"))
    }

    @Test
    fun normalizeThemeColorHex_expandsRgbAndRejectsInvalidHex() {
        assertEquals("#AABBCC", LiteAppValidators.normalizeThemeColorHex("#abc"))
        assertEquals("#007FEF", LiteAppValidators.normalizeThemeColorHex("  #007fef  "))
        assertEquals("#FF00AA", LiteAppValidators.normalizeThemeColorHex("#F0a"))

        assertNull(LiteAppValidators.normalizeThemeColorHex(null))
        assertNull(LiteAppValidators.normalizeThemeColorHex(""))
        assertNull(LiteAppValidators.normalizeThemeColorHex("   "))
        assertNull(LiteAppValidators.normalizeThemeColorHex("123456"))
        assertNull(LiteAppValidators.normalizeThemeColorHex("#1234"))
        assertNull(LiteAppValidators.normalizeThemeColorHex("#11223344"))
        assertNull(LiteAppValidators.normalizeThemeColorHex("#ZZZZZZ"))
        assertNull(LiteAppValidators.normalizeThemeColorHex("rgb(1, 2, 3)"))
    }

    @Test
    fun validateTagName_respectsDefault64AndCustom40MaxLengths() {
        assertEquals(64, LiteAppValidators.MAX_TAG_LENGTH)
        assertEquals(
            LiteAppValidators.TagValidationResult.Valid("News"),
            LiteAppValidators.validateTagName("  News  "),
        )
        assertEquals(
            LiteAppValidators.TagValidationResult.Valid("T".repeat(64)),
            LiteAppValidators.validateTagName("T".repeat(64)),
        )
        assertEquals(
            LiteAppValidators.TagValidationResult.Invalid(LiteAppValidators.TagValidationFailure.TOO_LONG),
            LiteAppValidators.validateTagName("T".repeat(65)),
        )
        assertEquals(
            LiteAppValidators.TagValidationResult.Valid("T".repeat(40)),
            LiteAppValidators.validateTagName("T".repeat(40), maxLength = 40),
        )
        assertEquals(
            LiteAppValidators.TagValidationResult.Invalid(LiteAppValidators.TagValidationFailure.TOO_LONG),
            LiteAppValidators.validateTagName("T".repeat(41), maxLength = 40),
        )
        assertEquals(
            LiteAppValidators.TagValidationResult.Invalid(LiteAppValidators.TagValidationFailure.BLANK),
            LiteAppValidators.validateTagName("   "),
        )
        assertEquals(
            LiteAppValidators.TagValidationResult.Invalid(LiteAppValidators.TagValidationFailure.CONTROL_CHARS),
            LiteAppValidators.validateTagName("Bad\u0007Tag"),
        )
    }

    @Test
    fun validateFolderName_trimsValidAndRejectsBlankTooLongAndControlChars() {
        assertEquals(40, LiteAppValidators.MAX_FOLDER_LENGTH)
        assertEquals(
            LiteAppValidators.FolderValidationResult.Valid("Social"),
            LiteAppValidators.validateFolderName("  Social  "),
        )
        assertEquals(
            LiteAppValidators.FolderValidationResult.Valid("F".repeat(40)),
            LiteAppValidators.validateFolderName("F".repeat(40)),
        )
        assertEquals(
            LiteAppValidators.FolderValidationResult.Invalid(LiteAppValidators.FolderValidationFailure.TOO_LONG),
            LiteAppValidators.validateFolderName("F".repeat(41)),
        )
        assertEquals(
            LiteAppValidators.FolderValidationResult.Invalid(LiteAppValidators.FolderValidationFailure.BLANK),
            LiteAppValidators.validateFolderName(""),
        )
        assertEquals(
            LiteAppValidators.FolderValidationResult.Invalid(LiteAppValidators.FolderValidationFailure.BLANK),
            LiteAppValidators.validateFolderName("   "),
        )
        assertEquals(
            LiteAppValidators.FolderValidationResult.Invalid(LiteAppValidators.FolderValidationFailure.CONTROL_CHARS),
            LiteAppValidators.validateFolderName("Soc\u0000ial"),
        )
        assertEquals(
            LiteAppValidators.FolderValidationResult.Invalid(LiteAppValidators.FolderValidationFailure.CONTROL_CHARS),
            LiteAppValidators.validateFolderName("Soc\nial"),
        )
    }
}
