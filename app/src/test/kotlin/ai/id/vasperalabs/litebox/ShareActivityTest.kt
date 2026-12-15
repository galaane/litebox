package ai.id.vasperalabs.litebox

import android.content.Intent
import ai.id.vasperalabs.litebox.core.model.BrowserDestination
import ai.id.vasperalabs.litebox.core.model.LiteAppLaunchRequest
import ai.id.vasperalabs.litebox.feature.shortcuts.share.ShareEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ShareActivityTest {
    private val testDispatcher = StandardTestDispatcher()

    @Test
    fun validateSharePayload_validTextPlainAndInvalidInputs_filtersCorrectly() {
        assertEquals(
            "Check https://example.com/article",
            ShareActivity.validateSharePayload(
                action = Intent.ACTION_SEND,
                mimeType = "text/plain",
                extraText = "Check https://example.com/article",
            ),
        )
        assertEquals(
            "Hello world",
            ShareActivity.validateSharePayload(
                action = Intent.ACTION_SEND,
                mimeType = "TEXT/PLAIN; charset=utf-8",
                extraText = "Hello world",
            ),
        )

        assertNull(
            ShareActivity.validateSharePayload(
                action = Intent.ACTION_VIEW,
                mimeType = "text/plain",
                extraText = "https://example.com",
            ),
        )
        assertNull(
            ShareActivity.validateSharePayload(
                action = Intent.ACTION_SEND,
                mimeType = "image/png",
                extraText = "https://example.com",
            ),
        )
        assertNull(
            ShareActivity.validateSharePayload(
                action = Intent.ACTION_SEND,
                mimeType = null,
                extraText = "https://example.com",
            ),
        )
        assertNull(
            ShareActivity.validateSharePayload(
                action = Intent.ACTION_SEND,
                mimeType = "text/plain",
                extraText = "   \n\t ",
            ),
        )
        assertNull(
            ShareActivity.validateSharePayload(
                action = Intent.ACTION_SEND,
                mimeType = "text/plain",
                extraText = null,
            ),
        )
    }

    @Test
    fun executeEffect_launchRequestCancellation_rethrowsWithoutClearingOrFinishing() = runTest(testDispatcher) {
        var cleared = 0
        var finished = 0
        var rethrown = false
        val request = LiteAppLaunchRequest(
            url = "https://example.com",
            destination = BrowserDestination.WEB,
            forceIncognito = false,
        )

        try {
            ShareActivity.executeEffect(
                effect = ShareEffect.LaunchRequest(request),
                canFinish = { true },
                routeLaunchRequest = { throw CancellationException("rotation") },
                launchSystemShare = {},
                clearPendingEffect = { cleared++ },
                finishSafely = { finished++ },
            )
        } catch (_: CancellationException) {
            rethrown = true
        }

        assertTrue(rethrown)
        assertEquals(0, cleared)
        assertEquals(0, finished)
    }

    @Test
    fun executeEffect_launchRequestCompletionAndException_clearsAndFinishes() = runTest(testDispatcher) {
        var cleared = 0
        var finished = 0
        val request = LiteAppLaunchRequest(
            url = "https://example.com",
            destination = BrowserDestination.READER,
            forceIncognito = false,
        )

        ShareActivity.executeEffect(
            effect = ShareEffect.LaunchRequest(request),
            canFinish = { true },
            routeLaunchRequest = {},
            launchSystemShare = {},
            clearPendingEffect = { cleared++ },
            finishSafely = { finished++ },
        )
        assertEquals(1, cleared)
        assertEquals(1, finished)

        ShareActivity.executeEffect(
            effect = ShareEffect.LaunchRequest(request),
            canFinish = { true },
            routeLaunchRequest = { throw IllegalStateException("router failed") },
            launchSystemShare = {},
            clearPendingEffect = { cleared++ },
            finishSafely = { finished++ },
        )
        assertEquals(2, cleared)
        assertEquals(2, finished)
    }

    @Test
    fun executeEffect_launchRequestWhenRotatingMidFlight_skipsClearAndFinish() = runTest(testDispatcher) {
        var cleared = 0
        var finished = 0
        var canFinish = true
        val request = LiteAppLaunchRequest(
            url = "https://example.com",
            destination = BrowserDestination.WEB,
            forceIncognito = false,
        )

        ShareActivity.executeEffect(
            effect = ShareEffect.LaunchRequest(request),
            canFinish = { canFinish },
            routeLaunchRequest = { canFinish = false },
            launchSystemShare = {},
            clearPendingEffect = { cleared++ },
            finishSafely = { finished++ },
        )

        assertEquals(0, cleared)
        assertEquals(0, finished)
    }

    @Test
    fun executeEffect_launchSystemShareAndFinish_clearPendingAndFinish() = runTest(testDispatcher) {
        var sharedText: String? = null
        var cleared = 0
        var finished = 0

        ShareActivity.executeEffect(
            effect = ShareEffect.LaunchSystemShare("hello"),
            canFinish = { true },
            routeLaunchRequest = {},
            launchSystemShare = { sharedText = it },
            clearPendingEffect = { cleared++ },
            finishSafely = { finished++ },
        )
        assertEquals("hello", sharedText)
        assertEquals(1, cleared)
        assertEquals(1, finished)

        ShareActivity.executeEffect(
            effect = ShareEffect.Finish,
            canFinish = { true },
            routeLaunchRequest = {},
            launchSystemShare = {},
            clearPendingEffect = { cleared++ },
            finishSafely = { finished++ },
        )
        assertEquals(2, cleared)
        assertEquals(2, finished)
        assertFalse(ShareActivity.canFinishSafely(isFinishing = false, isDestroyed = false, isChangingConfigurations = true))
        assertTrue(ShareActivity.canFinishSafely(isFinishing = false, isDestroyed = false, isChangingConfigurations = false))
    }
}
