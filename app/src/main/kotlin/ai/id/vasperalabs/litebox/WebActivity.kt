package ai.id.vasperalabs.litebox

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import ai.id.vasperalabs.litebox.core.rustbridge.ProcessGuard
import ai.id.vasperalabs.litebox.routing.WebIntentParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Translucent Intent trampoline routing external/shortcut/notification launches into isolated browser tasks. */
class WebActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (ProcessGuard.isCurrentProcessPhoenix()) {
            finish()
            return
        }

        val appContainer = (application as? LiteBoxApplication)?.appContainer ?: run {
            finish()
            return
        }

        val parsedIntent = WebIntentParser.parse(intent)
        lifecycleScope.launch {
            try {
                appContainer.createActivityRouter(this@WebActivity)
                    .routeExternalIntent(parsedIntent)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Best-effort guard: ensure malformed intents never crash the translucent router window.
            } finally {
                finishOwnTaskOnly()
            }
        }
    }
}
