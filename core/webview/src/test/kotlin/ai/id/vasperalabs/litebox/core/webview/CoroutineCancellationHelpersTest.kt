package ai.id.vasperalabs.litebox.core.webview

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class CoroutineCancellationHelpersTest {
    @Test
    fun resolveOpenAfterDownloading_returnsPreferenceFallsBackOnFailureAndRethrowsCancellation() = runTest {
        val falsePrefs = object : WebDownloadPreferenceProvider {
            override suspend fun isOpenAfterDownloading(): Boolean = false
        }
        assertFalse(WebDownloadManager.resolveOpenAfterDownloading(falsePrefs))

        val failingPrefs = object : WebDownloadPreferenceProvider {
            override suspend fun isOpenAfterDownloading(): Boolean = throw IOException("prefs unavailable")
        }
        assertTrue(WebDownloadManager.resolveOpenAfterDownloading(failingPrefs))

        val cancellingPrefs = object : WebDownloadPreferenceProvider {
            override suspend fun isOpenAfterDownloading(): Boolean = throw CancellationException("scope cancelled")
        }
        var caughtCancellation = false
        try {
            WebDownloadManager.resolveOpenAfterDownloading(cancellingPrefs)
        } catch (_: CancellationException) {
            caughtCancellation = true
        }
        assertTrue("CancellationException must propagate from resolveOpenAfterDownloading", caughtCancellation)
    }

    @Test
    fun warmUpOAuthAllowlist_swallowsIoErrorAndRethrowsCancellation() = runTest {
        var warmed = false
        val healthy = object : OAuthAllowlistEvaluator {
            override suspend fun warmUp() {
                warmed = true
            }

            override fun isOAuthUrlImmediate(url: String): Boolean = false
        }
        CoreWebView.warmUpOAuthAllowlist(healthy)
        assertTrue(warmed)

        val failing = object : OAuthAllowlistEvaluator {
            override suspend fun warmUp() = throw IOException("network error")
            override fun isOAuthUrlImmediate(url: String): Boolean = false
        }
        CoreWebView.warmUpOAuthAllowlist(failing)

        val cancelling = object : OAuthAllowlistEvaluator {
            override suspend fun warmUp() = throw CancellationException("scope cancelled")
            override fun isOAuthUrlImmediate(url: String): Boolean = false
        }
        var caughtCancellation = false
        try {
            CoreWebView.warmUpOAuthAllowlist(cancelling)
        } catch (_: CancellationException) {
            caughtCancellation = true
        }
        assertTrue("CancellationException must propagate from warmUpOAuthAllowlist", caughtCancellation)
    }
}
