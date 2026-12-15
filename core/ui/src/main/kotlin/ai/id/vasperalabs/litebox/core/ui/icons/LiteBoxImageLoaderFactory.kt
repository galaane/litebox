package ai.id.vasperalabs.litebox.core.ui.icons

import android.content.Context
import coil3.ImageLoader
import coil3.disk.DiskCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.CachePolicy
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath
import java.io.File

/** Creates process-configured Coil 3 [ImageLoader] instances with OkHttp, AndroidSVG, and optional disk cache. */
object LiteBoxImageLoaderFactory {
    const val DEFAULT_DISK_CACHE_MAX_BYTES: Long = 25L * 1024L * 1024L

    /** Builds a Coil 3 [ImageLoader]; disables disk caching when [diskCacheDir] is `null` (e.g., Incognito). */
    fun create(
        context: Context,
        okHttpClient: OkHttpClient,
        diskCacheDir: File?,
    ): ImageLoader {
        val builder = ImageLoader.Builder(context.applicationContext)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { okHttpClient }))
                add(AndroidSvgDecoder.Factory())
            }

        if (diskCacheDir != null) {
            builder.diskCache {
                DiskCache.Builder()
                    .directory(diskCacheDir.toOkioPath())
                    .maxSizeBytes(DEFAULT_DISK_CACHE_MAX_BYTES)
                    .build()
            }
        } else {
            builder
                .diskCache(null)
                .diskCachePolicy(CachePolicy.DISABLED)
        }

        return builder.build()
    }
}
