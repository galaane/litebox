package ai.id.vasperalabs.litebox.core.webview

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalIntentSanitizerTest {
    @Test
    fun isAllowedHttpRedirectFallback_httpAndHttpsOnly_rejectsDangerousSchemesAndPlayWhenChecked() {
        assertTrue(ExternalIntentSanitizer.isAllowedHttpRedirectFallback("https://fallback.example/a"))
        assertTrue(ExternalIntentSanitizer.isAllowedHttpRedirectFallback("http://example.com"))
        assertTrue(ExternalIntentSanitizer.isAllowedHttpRedirectFallback("https://play.google.com/store/apps/details?id=com.foo"))

        assertFalse(ExternalIntentSanitizer.isAllowedHttpRedirectFallback("https://play.google.com/store/apps/details?id=com.evil", allowPlayStore = false))
        assertFalse(ExternalIntentSanitizer.isAllowedHttpRedirectFallback("https://play.app.goo.gl/xyz", allowPlayStore = false))
        assertFalse(ExternalIntentSanitizer.isAllowedHttpRedirectFallback("about:config"))
        assertFalse(ExternalIntentSanitizer.isAllowedHttpRedirectFallback("intent://evil"))
        assertFalse(ExternalIntentSanitizer.isAllowedHttpRedirectFallback("file:///etc/hosts"))
        assertFalse(ExternalIntentSanitizer.isAllowedHttpRedirectFallback("content://x"))
        assertFalse(ExternalIntentSanitizer.isAllowedHttpRedirectFallback("javascript:alert(1)"))
        assertFalse(ExternalIntentSanitizer.isAllowedHttpRedirectFallback(""))
        assertFalse(ExternalIntentSanitizer.isAllowedHttpRedirectFallback("   "))
    }

    @Test
    fun unsafeSchemesAndLaunchableIntentGuard_rejectsAboutIntentSelfPackageAndPlayAbuse() {
        assertTrue("about" in ExternalIntentSanitizer.UNSAFE_SCHEMES)
        assertTrue("intent" in ExternalIntentSanitizer.UNSAFE_SCHEMES)
        assertTrue(ExternalIntentSanitizer.isUnsafeScheme("ABOUT"))
        assertTrue(ExternalIntentSanitizer.isUnsafeScheme("intent"))

        assertFalse(ExternalIntentSanitizer.isSafeLaunchableIntentUri("intent://x#Intent;scheme=about;end"))
        assertFalse(ExternalIntentSanitizer.isSafeLaunchableIntentUri("intent://x#Intent;scheme=intent;end"))
        assertFalse(ExternalIntentSanitizer.isSafeLaunchableIntentUri("intent://x#Intent;scheme=javascript;end"))
        assertFalse(
            ExternalIntentSanitizer.isSafeLaunchableIntentUri(
                rawUri = "intent://open#Intent;package=ai.id.vasperalabs.litebox.app;end",
                selfPackageName = "ai.id.vasperalabs.litebox.app",
            ),
        )
        assertFalse(
            ExternalIntentSanitizer.isSafeLaunchableIntentUri(
                rawUri = "intent://open#Intent;S.browser_fallback_url=https%3A%2F%2Fplay.google.com%2Fstore%2Fapps%2Fdetails%3Fid%3Dcom.evil;end",
                allowAppInstalls = false,
            ),
        )
        assertTrue(
            ExternalIntentSanitizer.isSafeLaunchableIntentUri(
                rawUri = "intent://open#Intent;scheme=myapp;package=com.example.other;S.browser_fallback_url=https%3A%2F%2Fexample.com%2Fopen;end",
                selfPackageName = "ai.id.vasperalabs.litebox.app",
                allowAppInstalls = false,
            ),
        )

        // Multiple #Intent; blocks must evaluate the trailing #Intent; block (matching Intent.parseUri's lastIndexOf('#'))
        assertFalse(
            ExternalIntentSanitizer.isSafeLaunchableIntentUri(
                rawUri = "intent://home.example/#Intent;scheme=https;end;#Intent;scheme=javascript;end",
            ),
        )
        assertFalse(
            ExternalIntentSanitizer.isSafeLaunchableIntentUri(
                rawUri = "intent://home.example/#Intent;scheme=https;end;#Intent;package=ai.id.vasperalabs.litebox.app;end",
                selfPackageName = "ai.id.vasperalabs.litebox.app",
            ),
        )
        assertFalse(
            ExternalIntentSanitizer.isSafeLaunchableIntentUri(
                rawUri = "intent://home.example/#Intent;scheme=https;end;#Intent;scheme=market;package=com.android.vending;end",
                allowAppInstalls = false,
            ),
        )
        assertFalse(
            ExternalIntentSanitizer.isSafeLaunchableIntentUri(
                rawUri = "intent://home.example/#Intent;scheme=https;end;#Intent;S.browser_fallback_url=https%3A%2F%2Fplay.google.com%2Fstore%2Fapps%2Fdetails%3Fid%3Dcom.evil;end",
                allowAppInstalls = false,
            ),
        )
    }
}
