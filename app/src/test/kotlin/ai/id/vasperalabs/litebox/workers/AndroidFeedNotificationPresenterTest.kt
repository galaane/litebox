package ai.id.vasperalabs.litebox.workers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class AndroidFeedNotificationPresenterTest {
    @Test
    fun buildContentIntentIdentifier_includesEndpointUrlAndDistinguishesSharedTargetSummary() {
        val idOne = AndroidFeedNotificationPresenter.buildContentIntentIdentifier(
            targetUrl = "https://site.example/",
            endpointUrl = "https://site.example/feed-a.xml",
            liteAppKey = "site-key",
            notificationId = 0,
        )
        val idTwo = AndroidFeedNotificationPresenter.buildContentIntentIdentifier(
            targetUrl = "https://site.example/",
            endpointUrl = "https://site.example/feed-b.xml",
            liteAppKey = "site-key",
            notificationId = 0,
        )

        assertEquals("https://site.example/#https://site.example/feed-a.xml#site-key#0", idOne)
        assertEquals("https://site.example/#https://site.example/feed-b.xml#site-key#0", idTwo)
        assertNotEquals(idOne, idTwo)

        val nullTargetId = AndroidFeedNotificationPresenter.buildContentIntentIdentifier(
            targetUrl = null,
            endpointUrl = "https://site.example/feed-a.xml",
            liteAppKey = "site-key",
            notificationId = 42,
        )
        assertEquals("#https://site.example/feed-a.xml#site-key#42", nullTargetId)
    }
}
