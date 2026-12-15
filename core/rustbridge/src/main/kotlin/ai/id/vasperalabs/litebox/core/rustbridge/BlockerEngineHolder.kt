package ai.id.vasperalabs.litebox.core.rustbridge

import android.content.Context
import uniffi.litebox_core.ContentBlockerEngine
import uniffi.litebox_core.LiteBoxCoreException

/** Manages the lazy per-process [ContentBlockerEngine] singleton outside `:phoenix`. */
object BlockerEngineHolder {
    internal const val PSL_ASSET_NAME = "public_suffix_list.dat"

    @Volatile
    private var instance: ContentBlockerEngine? = null
    private val lock = Any()

    /** Returns or initializes the shared [ContentBlockerEngine] from [context] assets; rejects `:phoenix`. */
    @Throws(LiteBoxCoreException::class)
    fun getOrInit(context: Context): ContentBlockerEngine {
        ProcessGuard.requireNonPhoenix("ContentBlockerEngine")
        instance?.let { return it }
        val assetContext = context.applicationContext ?: context
        return getOrInit {
            assetContext.assets.open(PSL_ASSET_NAME).use { it.readBytes() }
        }
    }

    /** Returns or initializes the shared [ContentBlockerEngine] using [pslBytesProvider]; rejects `:phoenix`. */
    @Throws(LiteBoxCoreException::class)
    fun getOrInit(pslBytesProvider: () -> ByteArray): ContentBlockerEngine {
        ProcessGuard.requireNonPhoenix("ContentBlockerEngine")
        instance?.let { return it }
        return synchronized(lock) {
            instance ?: ContentBlockerEngine(pslBytesProvider()).also {
                RustCoreBridge.onBlockerEngineReset()
                instance = it
            }
        }
    }

    /** Returns the initialized [ContentBlockerEngine] or `null` without loading assets; rejects `:phoenix`. */
    fun peekOrNull(): ContentBlockerEngine? {
        ProcessGuard.requireNonPhoenix("ContentBlockerEngine")
        return instance
    }

    internal fun resetForTests() {
        synchronized(lock) {
            val previous = instance
            instance = null
            RustCoreBridge.onBlockerEngineReset()
            previous?.close()
        }
    }
}
