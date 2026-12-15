package ai.id.vasperalabs.litebox.routing

import ai.id.vasperalabs.litebox.core.model.BrowserDestination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebIntentParserTest {
    @Test
    fun parseRaw_uriPriority_prefersDataThenPageThenUrl() {
        val dataWins = WebIntentParser.parseRaw(
            intentDataString = "https://data.example/1",
            pageExtra = "https://page.example/2",
            urlExtra = "https://url.example/3",
            explicitKeyExtra = "news-app",
            destinationExtra = BrowserDestination.READER.wireValue,
            hasAppBrowserCategory = false,
            feedSourceUrlExtra = null,
            entryIdsExtra = null,
            hasNotificationId = false,
            notificationIdExtra = 0,
        )
        assertEquals(WebUrlValidationResult.Valid("https://data.example/1"), dataWins.urlResult)
        assertEquals("https://url.example/3", dataWins.urlExtraFallback)
        assertEquals("news-app", dataWins.explicitKey)
        assertEquals(BrowserDestination.READER, dataWins.destination)

        val pageBeatsUrl = WebIntentParser.parseRaw(
            intentDataString = "   ",
            pageExtra = "https://page.example/2",
            urlExtra = "https://url.example/3",
            explicitKeyExtra = null,
            destinationExtra = BrowserDestination.LITE_APP_SETTINGS.wireValue,
            hasAppBrowserCategory = false,
            feedSourceUrlExtra = null,
            entryIdsExtra = null,
            hasNotificationId = false,
            notificationIdExtra = 0,
        )
        assertEquals(WebUrlValidationResult.Valid("https://page.example/2"), pageBeatsUrl.urlResult)
        assertEquals("https://url.example/3", pageBeatsUrl.urlExtraFallback)
        assertEquals(BrowserDestination.LITE_APP_SETTINGS, pageBeatsUrl.destination)

        val urlFallback = WebIntentParser.parseRaw(
            intentDataString = null,
            pageExtra = "",
            urlExtra = "  https://url.example/3  ",
            explicitKeyExtra = null,
            destinationExtra = "unknown",
            hasAppBrowserCategory = false,
            feedSourceUrlExtra = null,
            entryIdsExtra = null,
            hasNotificationId = false,
            notificationIdExtra = 0,
        )
        assertEquals(WebUrlValidationResult.Valid("https://url.example/3"), urlFallback.urlResult)
        assertEquals("https://url.example/3", urlFallback.urlExtraFallback)
        assertEquals(BrowserDestination.WEB, urlFallback.destination)
    }

    @Test
    fun parseRaw_unsafeSchemes_rejectsJavascriptFileContentDataBlob() {
        val unsafeUris = listOf(
            "javascript:alert(1)",
            "file:///etc/hosts",
            "content://a/b",
            "data:text/html,x",
            "blob:https://a/1",
            "ftp://a",
            "about:config",
        )
        for (unsafe in unsafeUris) {
            val parsed = parseSingleUri(unsafe)
            assertTrue(
                "Expected RejectedUnsafeScheme for $unsafe, got ${parsed.urlResult}",
                parsed.urlResult is WebUrlValidationResult.RejectedUnsafeScheme,
            )
            assertEquals(
                WebUrlValidationResult.RejectedUnsafeScheme(unsafe),
                parsed.urlResult,
            )
        }

        assertEquals(WebUrlValidationResult.Valid("http://a"), parseSingleUri("http://a").urlResult)
        assertEquals(WebUrlValidationResult.Valid("https://a"), parseSingleUri("https://a").urlResult)
        assertEquals(WebUrlValidationResult.Valid("about:blank"), parseSingleUri("ABOUT:BLANK").urlResult)
    }

    @Test
    fun parseRaw_emptyUriWithAppBrowserCategory_returnsOpenAdminHome() {
        val appBrowserEmpty = WebIntentParser.parseRaw(
            intentDataString = null,
            pageExtra = null,
            urlExtra = null,
            explicitKeyExtra = null,
            destinationExtra = null,
            hasAppBrowserCategory = true,
            feedSourceUrlExtra = null,
            entryIdsExtra = null,
            hasNotificationId = false,
            notificationIdExtra = 0,
        )
        assertEquals(WebUrlValidationResult.OpenAdminHome, appBrowserEmpty.urlResult)
        assertNull(appBrowserEmpty.explicitKey)

        val plainEmpty = WebIntentParser.parseRaw(
            intentDataString = null,
            pageExtra = null,
            urlExtra = null,
            explicitKeyExtra = null,
            destinationExtra = null,
            hasAppBrowserCategory = false,
            feedSourceUrlExtra = null,
            entryIdsExtra = null,
            hasNotificationId = false,
            notificationIdExtra = 0,
        )
        assertEquals(WebUrlValidationResult.Empty, plainEmpty.urlResult)

        val invalidKeyWithBrowserCategory = WebIntentParser.parseRaw(
            intentDataString = null,
            pageExtra = null,
            urlExtra = null,
            explicitKeyExtra = "../bad",
            destinationExtra = null,
            hasAppBrowserCategory = true,
            feedSourceUrlExtra = null,
            entryIdsExtra = null,
            hasNotificationId = false,
            notificationIdExtra = 0,
        )
        assertNull(invalidKeyWithBrowserCategory.explicitKey)
        assertEquals(WebUrlValidationResult.OpenAdminHome, invalidKeyWithBrowserCategory.urlResult)

        val reservedDefaultKey = WebIntentParser.parseRaw(
            intentDataString = null,
            pageExtra = null,
            urlExtra = null,
            explicitKeyExtra = "DEFAULT",
            destinationExtra = null,
            hasAppBrowserCategory = false,
            feedSourceUrlExtra = null,
            entryIdsExtra = null,
            hasNotificationId = false,
            notificationIdExtra = 0,
        )
        assertNull(reservedDefaultKey.explicitKey)
        assertEquals(WebUrlValidationResult.Empty, reservedDefaultKey.urlResult)

        val validKeyWithBrowserCategory = WebIntentParser.parseRaw(
            intentDataString = null,
            pageExtra = null,
            urlExtra = null,
            explicitKeyExtra = "news-app",
            destinationExtra = null,
            hasAppBrowserCategory = true,
            feedSourceUrlExtra = null,
            entryIdsExtra = null,
            hasNotificationId = false,
            notificationIdExtra = 0,
        )
        assertEquals("news-app", validKeyWithBrowserCategory.explicitKey)
        assertEquals(WebUrlValidationResult.Empty, validKeyWithBrowserCategory.urlResult)
    }

    @Test
    fun parseRaw_notificationAckExtras_filtersNonPositiveAndDeduplicatesIds() {
        val parsed = WebIntentParser.parseRaw(
            intentDataString = "https://news.example/story",
            pageExtra = null,
            urlExtra = null,
            explicitKeyExtra = "news-app",
            destinationExtra = null,
            hasAppBrowserCategory = false,
            feedSourceUrlExtra = "  https://news.example/rss.xml  ",
            entryIdsExtra = longArrayOf(-1L, 0L, 7L, 7L, 9L),
            hasNotificationId = true,
            notificationIdExtra = 7,
        )

        assertEquals(
            NotificationAckPayload(
                entryIds = listOf(7L, 9L),
                feedSourceUrl = "https://news.example/rss.xml",
                notificationId = 7,
            ),
            parsed.notificationAck,
        )

        val emptyIdsOnly = WebIntentParser.parseRaw(
            intentDataString = "https://news.example/story",
            pageExtra = null,
            urlExtra = null,
            explicitKeyExtra = null,
            destinationExtra = null,
            hasAppBrowserCategory = false,
            feedSourceUrlExtra = null,
            entryIdsExtra = longArrayOf(-1L, 0L),
            hasNotificationId = false,
            notificationIdExtra = 0,
        )
        assertNull(emptyIdsOnly.notificationAck)
    }

    private fun parseSingleUri(rawUri: String): ParsedWebIntent =
        WebIntentParser.parseRaw(
            intentDataString = rawUri,
            pageExtra = null,
            urlExtra = null,
            explicitKeyExtra = null,
            destinationExtra = null,
            hasAppBrowserCategory = false,
            feedSourceUrlExtra = null,
            entryIdsExtra = null,
            hasNotificationId = false,
            notificationIdExtra = 0,
        )
}
