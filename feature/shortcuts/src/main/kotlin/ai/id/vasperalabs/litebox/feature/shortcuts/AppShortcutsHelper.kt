package ai.id.vasperalabs.litebox.feature.shortcuts

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.core.ui.icons.LiteAppIconStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Supplies the target launch [Intent] embedded into launcher shortcuts for a [LiteApp]. */
fun interface ShortcutLaunchIntentProvider {
    fun createLaunchIntent(liteApp: LiteApp): Intent
}

/** Outcome of requesting a pinned home-screen shortcut from the active launcher. */
sealed interface PinShortcutResult {
    data object Requested : PinShortcutResult
    data object Unsupported : PinShortcutResult
    data class Failed(val cause: Throwable) : PinShortcutResult
}

/** Builds [ShortcutInfoCompat] payloads and pins or returns launcher shortcut intents for [LiteApp]s. */
class AppShortcutsHelper(
    private val iconGenerator: ShortcutIconGenerator,
    private val launchIntentProvider: ShortcutLaunchIntentProvider,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    /** Builds the [ShortcutInfoCompat] and circular legacy fallback [Bitmap] for [liteApp]. */
    suspend fun buildShortcutInfo(
        context: Context,
        liteApp: LiteApp,
    ): Pair<ShortcutInfoCompat, Bitmap> {
        val iconFile = resolveExistingIconFile(context.filesDir, liteApp.key)
        val icons = iconGenerator.generate(context, liteApp, iconFile)
        val label = resolveLabel(liteApp)
        val launchIntent = launchIntentProvider.createLaunchIntent(liteApp)

        val shortcutInfo = ShortcutInfoCompat.Builder(context, liteApp.key)
            .setShortLabel(label)
            .setLongLabel(label)
            .setIcon(icons.adaptiveIcon)
            .setIntent(launchIntent)
            .build()

        return shortcutInfo to icons.legacyCircularBitmap
    }

    /** Creates an `ACTION_CREATE_SHORTCUT` result [Intent] with adaptive info and legacy bitmap extra. */
    suspend fun createShortcutResultIntent(
        context: Context,
        liteApp: LiteApp,
    ): Intent {
        val (shortcutInfo, legacyBitmap) = buildShortcutInfo(context, liteApp)
        val resultIntent = ShortcutManagerCompat.createShortcutResultIntent(context, shortcutInfo)
        @Suppress("DEPRECATION")
        resultIntent.putExtra(Intent.EXTRA_SHORTCUT_ICON, legacyBitmap)
        return resultIntent
    }

    /** Requests pinning [liteApp] to the launcher, returning [PinShortcutResult.Unsupported] if unsupported. */
    suspend fun requestPinShortcut(
        context: Context,
        liteApp: LiteApp,
    ): PinShortcutResult {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) {
            return PinShortcutResult.Unsupported
        }
        return try {
            val (shortcutInfo, legacyBitmap) = buildShortcutInfo(context, liteApp)
            val accepted = try {
                ShortcutManagerCompat.requestPinShortcut(context, shortcutInfo, null)
            } finally {
                if (!legacyBitmap.isRecycled) {
                    legacyBitmap.recycle()
                }
            }
            if (accepted) PinShortcutResult.Requested else PinShortcutResult.Unsupported
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            PinShortcutResult.Failed(t)
        }
    }

    internal suspend fun resolveExistingIconFile(filesDir: File, liteAppKey: String): File? =
        withContext(ioDispatcher) {
            LiteAppIconStore.existingIconFileOrNull(filesDir, liteAppKey)
        }

    internal fun resolveLabel(liteApp: LiteApp): String =
        liteApp.name.trim()
            .ifEmpty { liteApp.startUrl.trim() }
            .ifEmpty { liteApp.key.trim() }
            .ifEmpty { DEFAULT_SHORTCUT_LABEL }

    private companion object {
        const val DEFAULT_SHORTCUT_LABEL: String = "Lite App"
    }
}
