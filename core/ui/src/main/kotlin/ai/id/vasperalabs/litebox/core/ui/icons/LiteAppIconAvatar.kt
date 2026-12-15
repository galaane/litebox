package ai.id.vasperalabs.litebox.core.ui.icons

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import ai.id.vasperalabs.litebox.core.model.ColorContrast
import ai.id.vasperalabs.litebox.core.model.SandboxPalette
import ai.id.vasperalabs.litebox.core.ui.theme.liteBoxColors
import ai.id.vasperalabs.litebox.core.ui.theme.toComposeColor
import java.io.File

internal const val AVATAR_CORNER_PERCENT: Int = 25
private const val FRAMED_OUTER_CORNER_PERCENT: Int = 26

internal fun resolveAvatarFramePaddingDp(avatarSizeDp: Float): Float =
    if (avatarSizeDp.isFinite() && avatarSizeDp > 0f) (avatarSizeDp * 0.12f).coerceAtLeast(3f) else 0f

/**
 * Logo-concentric rounded-square Lite-App icon avatar loaded via Coil 3 when [iconFile] is present,
 * falling back to an inline monogram tile on missing or failed image loads.
 * Set [framed] to `true` to nest the core tile inside an outer frosted container box.
 */
@Composable
fun LiteAppIconAvatar(
    name: String,
    themeColorHex: String?,
    iconFile: File?,
    size: Dp = 48.dp,
    modifier: Modifier = Modifier,
    iconVersion: Long = 0L,
    framed: Boolean = false,
) {
    val borderColor = MaterialTheme.liteBoxColors.frostedBorder
    val avatarShape = remember { RoundedCornerShape(percent = AVATAR_CORNER_PERCENT) }

    val coreAvatar: @Composable (Modifier) -> Unit = { coreModifier ->
        LiteAppAvatarCore(
            name = name,
            themeColorHex = themeColorHex,
            iconFile = iconFile,
            size = size,
            iconVersion = iconVersion,
            avatarShape = avatarShape,
            borderColor = borderColor,
            modifier = coreModifier,
        )
    }

    if (framed) {
        val outerShape = remember { RoundedCornerShape(percent = FRAMED_OUTER_CORNER_PERCENT) }
        val framePadding = resolveAvatarFramePaddingDp(size.value).dp
        Box(
            modifier = modifier
                .clip(outerShape)
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .border(width = 0.75.dp, color = borderColor, shape = outerShape)
                .padding(framePadding),
            contentAlignment = Alignment.Center,
        ) {
            coreAvatar(Modifier)
        }
    } else {
        coreAvatar(modifier)
    }
}

@Composable
private fun LiteAppAvatarCore(
    name: String,
    themeColorHex: String?,
    iconFile: File?,
    size: Dp,
    iconVersion: Long,
    avatarShape: RoundedCornerShape,
    borderColor: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
) {
    var loadFailed by remember(iconFile, iconVersion) { mutableStateOf(false) }

    if (iconFile != null && !loadFailed) {
        val platformContext = LocalPlatformContext.current
        val request = remember(platformContext, iconFile, iconVersion) {
            ImageRequest.Builder(platformContext)
                .data(iconFile)
                .apply {
                    if (iconVersion > 0L) {
                        val versionKey = "${iconFile.path}:$iconVersion"
                        memoryCacheKey(versionKey)
                        diskCacheKey(versionKey)
                    }
                }
                .build()
        }
        AsyncImage(
            model = request,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            onError = { loadFailed = true },
            modifier = modifier
                .size(size)
                .clip(avatarShape)
                .border(width = 0.75.dp, color = borderColor, shape = avatarShape),
        )
    } else {
        val backgroundArgb = remember(themeColorHex) {
            SandboxPalette.parseThemeColorOrDefault(themeColorHex)
        }
        val inkColor = remember(backgroundArgb) {
            ColorContrast.pickHigherContrastForeground(backgroundArgb).toComposeColor()
        }
        val letter = remember(name) { MonogramBitmapRenderer.monogramCharacter(name) }
        val fontSize = with(LocalDensity.current) { (size * 0.48f).toSp() }

        Box(
            modifier = modifier
                .size(size)
                .clip(avatarShape)
                .background(backgroundArgb.toComposeColor())
                .border(width = 0.75.dp, color = borderColor, shape = avatarShape)
                .clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = letter,
                color = inkColor,
                fontSize = fontSize,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}
