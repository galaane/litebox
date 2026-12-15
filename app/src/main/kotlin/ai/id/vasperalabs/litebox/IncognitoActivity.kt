package ai.id.vasperalabs.litebox

/** Process-isolated (`:incognito`) browser host enforcing session-only storage and teardown cleanup. */
class IncognitoActivity : BrowserActivity() {
    override val isIncognitoActivity: Boolean = true
}
