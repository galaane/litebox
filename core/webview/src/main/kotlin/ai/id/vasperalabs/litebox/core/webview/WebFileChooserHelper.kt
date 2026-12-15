package ai.id.vasperalabs.litebox.core.webview

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.WebChromeClient
import androidx.core.content.FileProvider
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Chooser payload bundling the OS chooser [chooserIntent] and scoped temporary camera grant metadata. */
data class FileChooserPayload(
    val chooserIntent: Intent,
    val pendingCameraUri: Uri?,
    val grantedPackages: List<String>,
)

/** Normalizes `<input type="file">` accept MIME filters and manages scoped `FileProvider` camera URI grants. */
object WebFileChooserHelper {
    private const val CAMERA_URI_GRANT_FLAGS: Int =
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    private val CAMERA_TIMESTAMP_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm.ss", Locale.US).withZone(ZoneOffset.UTC)

    private val IMAGE_EXTENSIONS: Set<String> = setOf(
        ".png", ".jpg", ".jpeg", ".gif", ".webp", ".bmp", ".svg", ".ico", ".heic", ".heif", ".avif",
    )
    private val VIDEO_EXTENSIONS: Set<String> = setOf(
        ".mp4", ".webm", ".mov", ".mkv", ".avi", ".3gp", ".m4v",
    )

    /** Simplifies [acceptTypes] to `image` or `video` wildcard MIME types when homogeneous, or catch-all MIME otherwise. */
    fun normalizeAcceptMimeType(acceptTypes: Array<String>?): String {
        if (acceptTypes == null || acceptTypes.isEmpty()) {
            return "*/*"
        }
        val tokens = acceptTypes
            .flatMap { it.split(',') }
            .map { it.trim().lowercase(Locale.US) }
            .filter { it.isNotEmpty() }

        if (tokens.isEmpty()) {
            return "*/*"
        }
        if (tokens.all { it.startsWith("image/") || it in IMAGE_EXTENSIONS }) {
            return "image/*"
        }
        if (tokens.all { it.startsWith("video/") || it in VIDEO_EXTENSIONS }) {
            return "video/*"
        }
        return "*/*"
    }

    /** Builds a file chooser [Intent] with optional `ACTION_IMAGE_CAPTURE` `FileProvider` grants and API 33+ photo picker. */
    fun buildChooserPayload(
        context: Context,
        fileChooserParams: WebChromeClient.FileChooserParams?,
        nowMs: Long = System.currentTimeMillis(),
        includeCameraCapture: Boolean = true,
    ): FileChooserPayload {
        val normalizedMime = normalizeAcceptMimeType(fileChooserParams?.acceptTypes)
        val allowMultiple = fileChooserParams?.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE

        val initialIntents = mutableListOf<Intent>()
        var pendingCameraUri: Uri? = null
        val grantedPackages = mutableListOf<String>()

        if (includeCameraCapture && normalizedMime != "video/*") {
            val cameraTarget = createCameraCaptureUri(context, nowMs)
            if (cameraTarget != null) {
                pendingCameraUri = cameraTarget
                val captureIntent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                    putExtra(MediaStore.EXTRA_OUTPUT, cameraTarget)
                    addFlags(CAMERA_URI_GRANT_FLAGS)
                }
                val resolvedPackages = queryCameraPackages(context, captureIntent)
                for (packageName in resolvedPackages) {
                    try {
                        context.grantUriPermission(packageName, cameraTarget, CAMERA_URI_GRANT_FLAGS)
                        grantedPackages.add(packageName)
                    } catch (_: Throwable) {
                    }
                }
                initialIntents.add(captureIntent)
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && normalizedMime == "image/*") {
            val pickImagesIntent = Intent(MediaStore.ACTION_PICK_IMAGES).apply {
                type = "image/*"
                if (allowMultiple) {
                    putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, MediaStore.getPickImagesMaxLimit())
                }
            }
            initialIntents.add(pickImagesIntent)
        }

        val contentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = normalizedMime
            if (allowMultiple) {
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
        }

        val chooserIntent = Intent.createChooser(contentIntent, null).apply {
            if (initialIntents.isNotEmpty()) {
                putExtra(Intent.EXTRA_INITIAL_INTENTS, initialIntents.toTypedArray())
            }
        }

        return FileChooserPayload(
            chooserIntent = chooserIntent,
            pendingCameraUri = pendingCameraUri,
            grantedPackages = grantedPackages,
        )
    }

    /** Extracts selected URIs from an Activity result, falling back to [pendingCameraUri] for camera capture. */
    fun extractSelectedUris(
        resultCode: Int,
        data: Intent?,
        pendingCameraUri: Uri?,
    ): Array<Uri>? {
        if (resultCode != Activity.RESULT_OK) {
            return null
        }
        val clipData = data?.clipData
        if (clipData != null && clipData.itemCount > 0) {
            val uris = buildList {
                for (index in 0 until clipData.itemCount) {
                    clipData.getItemAt(index).uri?.let(::add)
                }
            }
            if (uris.isNotEmpty()) {
                return uris.toTypedArray()
            }
        }
        data?.data?.let { return arrayOf(it) }
        if (pendingCameraUri != null) {
            return arrayOf(pendingCameraUri)
        }
        return null
    }

    /** Unconditionally revokes temporary `FileProvider` read/write grants on [pendingCameraUri]. */
    fun revokeCameraUriPermission(
        context: Context,
        pendingCameraUri: Uri?,
        grantedPackages: List<String> = emptyList(),
    ) {
        if (pendingCameraUri == null) return
        for (packageName in grantedPackages) {
            try {
                context.revokeUriPermission(packageName, pendingCameraUri, CAMERA_URI_GRANT_FLAGS)
            } catch (_: Throwable) {
            }
        }
        try {
            context.revokeUriPermission(pendingCameraUri, CAMERA_URI_GRANT_FLAGS)
        } catch (_: Throwable) {
        }
    }

    private fun createCameraCaptureUri(context: Context, nowMs: Long): Uri? {
        val picturesDir = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: return null
        val cameraDir = File(picturesDir, "Camera")
        if (!cameraDir.exists() && !cameraDir.mkdirs()) {
            return null
        }
        val timestamp = CAMERA_TIMESTAMP_FORMATTER.format(Instant.ofEpochMilli(nowMs))
        val targetFile = File(cameraDir, "photo-$timestamp.jpg")
        val authority = "${context.packageName}.provider"
        return runCatching {
            FileProvider.getUriForFile(context, authority, targetFile)
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun queryCameraPackages(context: Context, captureIntent: Intent): List<String> {
        val resolveInfos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.queryIntentActivities(
                captureIntent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()),
            )
        } else {
            context.packageManager.queryIntentActivities(captureIntent, PackageManager.MATCH_DEFAULT_ONLY)
        }
        return resolveInfos.mapNotNull { it.activityInfo?.packageName }.distinct()
    }
}
