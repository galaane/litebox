package ai.id.vasperalabs.litebox.feature.browser.ui

import android.net.http.SslError
import ai.id.vasperalabs.litebox.feature.browser.BrowserDialogState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SslWarningFormatTest {
    @Test
    fun primaryError_knownAndUnknownSslErrorCodes_mapsDistinctReasons() {
        val knownCodes = listOf(
            SslError.SSL_NOTYETVALID, // 0
            SslError.SSL_EXPIRED,     // 1
            SslError.SSL_IDMISMATCH,  // 2
            SslError.SSL_UNTRUSTED,   // 3
            SslError.SSL_DATE_INVALID,// 4
            SslError.SSL_INVALID,     // 5
        )
        assertEquals(listOf(0, 1, 2, 3, 4, 5), knownCodes)

        val knownReasons = knownCodes.map { SslWarningFormatter.primaryErrorTitleKey(it) }
        assertTrue(knownReasons.all { it.isNotBlank() })
        assertEquals(6, knownReasons.toSet().size)

        val unknownNegative = SslWarningFormatter.primaryErrorTitleKey(-1)
        val unknownMax = SslWarningFormatter.primaryErrorTitleKey(6)
        val unknownArbitrary = SslWarningFormatter.primaryErrorTitleKey(99)

        assertTrue(unknownNegative.isNotBlank())
        assertEquals(unknownNegative, unknownMax)
        assertEquals(unknownNegative, unknownArbitrary)
        assertFalse(unknownNegative in knownReasons)
    }

    @Test
    fun formatSpkiFingerprint_valid64HexAndNull_formatsColonHexOrUnavailable() {
        val rawHex = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val expected =
            "01:23:45:67:89:AB:CD:EF:01:23:45:67:89:AB:CD:EF:" +
                "01:23:45:67:89:AB:CD:EF:01:23:45:67:89:AB:CD:EF"

        assertEquals(expected, SslWarningFormatter.formatSpkiFingerprint(rawHex))
        assertEquals(expected, SslWarningFormatter.formatSpkiFingerprint("  ${rawHex.uppercase()}  "))

        val unavailable = SslWarningFormatter.formatSpkiFingerprint(null)
        assertTrue(unavailable.isNotBlank())
        assertEquals(SslWarningFormatter.UNAVAILABLE_FINGERPRINT, unavailable)
        assertEquals(unavailable, SslWarningFormatter.formatSpkiFingerprint(""))
        assertEquals(unavailable, SslWarningFormatter.formatSpkiFingerprint("   "))
        assertEquals(unavailable, SslWarningFormatter.formatSpkiFingerprint("short"))
        assertEquals(unavailable, SslWarningFormatter.formatSpkiFingerprint("z".repeat(64)))
    }

    @Test
    fun allowedTtlSeconds_excludesPermanentAndContainsExpectedOptions() {
        val ttls = SslWarningFormatter.ALLOWED_TTL_SECONDS
        assertFalse(-1L in ttls)
        assertFalse(0L in ttls)
        assertTrue(BrowserDialogState.SslWarning.DEFAULT_TTL_SECONDS in ttls)
        assertEquals(10_800L, BrowserDialogState.SslWarning.DEFAULT_TTL_SECONDS)
        assertEquals(
            listOf(900L, 1_800L, 3_600L, 10_800L, 21_600L, 86_400L, 604_800L),
            ttls,
        )
        assertEquals(7, ttls.size)
        assertEquals(BrowserDialogState.SslWarning.ALLOWED_TTL_SECONDS, ttls)
    }
}
