package ai.id.vasperalabs.litebox.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShareTemplateFormatterTest {
    @Test
    fun expandShareTemplate_allPlaceholders_encodesUtf8AndStripsUrlForTitle() {
        val rawText = "Check out https://example.com/a?x=1&y=2 now!"
        val extractedUrl = "https://example.com/a?x=1&y=2"
        val parsed = ShareTemplateFormatter.parseShareText(rawText, extractedUrl)

        assertEquals(rawText, parsed.rawText)
        assertEquals(extractedUrl, parsed.extractedUrl)
        assertEquals("Check out now!", parsed.remainingText)

        val expanded = ShareTemplateFormatter.expandShareTemplate(
            templateUrl = "https://share.test/new?all=%s&url=%u&title=%t",
            payload = parsed,
        )

        assertEquals(
            "https://share.test/new?all=" +
                "Check%20out%20https%3A%2F%2Fexample.com%2Fa%3Fx%3D1%26y%3D2%20now%21" +
                "&url=https%3A%2F%2Fexample.com%2Fa%3Fx%3D1%26y%3D2" +
                "&title=Check%20out%20now%21",
            expanded,
        )
    }

    @Test
    fun expandShareTemplate_urlContainingPercentTokens_doesNotDoubleSubstitute() {
        val rawText = "Read https://example.com/path/%s/%t"
        val extractedUrl = "https://example.com/path/%s/%t"
        val parsed = ShareTemplateFormatter.parseShareText(rawText, extractedUrl)

        val expanded = ShareTemplateFormatter.expandShareTemplate(
            templateUrl = "https://share.test/?u=%u&t=%t",
            payload = parsed,
        )

        assertEquals(
            "https://share.test/?u=https%3A%2F%2Fexample.com%2Fpath%2F%25s%2F%25t&t=Read",
            expanded,
        )
    }

    @Test
    fun expandShareTemplate_plainTextWithoutUrl_skipsUrlOnlyTemplateButAllowsTextTemplate() {
        val parsed = ShareTemplateFormatter.parseShareText("Hello world!", extractedUrl = null)

        assertNull(parsed.extractedUrl)
        assertEquals("Hello world!", parsed.remainingText)

        assertNull(
            ShareTemplateFormatter.expandShareTemplate(
                templateUrl = "https://share.test/?u=%u",
                payload = parsed,
            )
        )
        assertEquals(
            "https://share.test/?q=Hello%20world%21",
            ShareTemplateFormatter.expandShareTemplate(
                templateUrl = "https://share.test/?q=%s",
                payload = parsed,
            ),
        )
        assertEquals(
            "https://share.test/?t=Hello%20world%21",
            ShareTemplateFormatter.expandShareTemplate(
                templateUrl = "https://share.test/?t=%t",
                payload = parsed,
            ),
        )
    }

    @Test
    fun expandShareTemplate_unsafeSchemeOrMalformedResult_returnsNull() {
        val parsed = ShareTemplateFormatter.parseShareText("alert(1)", extractedUrl = null)

        assertNull(ShareTemplateFormatter.expandShareTemplate("javascript:alert(%s)", parsed))
        assertNull(ShareTemplateFormatter.expandShareTemplate("", parsed))
        assertNull(ShareTemplateFormatter.expandShareTemplate("file:///tmp/%s", parsed))
    }
}
