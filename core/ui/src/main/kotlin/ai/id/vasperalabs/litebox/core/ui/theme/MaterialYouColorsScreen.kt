package ai.id.vasperalabs.litebox.core.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.ui.R
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxTopBar
import ai.id.vasperalabs.litebox.core.ui.sandbox.pickBadgeContentColorArgb
import java.util.Locale

/** Display representation of a single Material 3 [ColorScheme] token. */
@Immutable
data class MaterialColorTokenUi(
    val name: String,
    val hexLabel: String,
    val color: Color,
)

internal fun formatColorHexArgb(argb: Int): String {
    val alpha = (argb ushr 24) and 0xFF
    return if (alpha != 0xFF) {
        String.format(Locale.US, "#%08X", argb)
    } else {
        String.format(Locale.US, "#%06X", argb and 0x00FFFFFF)
    }
}

internal fun collectMaterialYouColorTokens(scheme: ColorScheme): List<MaterialColorTokenUi> {
    fun token(name: String, color: Color): MaterialColorTokenUi = MaterialColorTokenUi(
        name = name,
        hexLabel = formatColorHexArgb(color.toArgb()),
        color = color,
    )

    return listOf(
        // Primary (5)
        token("Primary", scheme.primary),
        token("On Primary", scheme.onPrimary),
        token("Primary Container", scheme.primaryContainer),
        token("On Primary Container", scheme.onPrimaryContainer),
        token("Inverse Primary", scheme.inversePrimary),
        // Secondary (4)
        token("Secondary", scheme.secondary),
        token("On Secondary", scheme.onSecondary),
        token("Secondary Container", scheme.secondaryContainer),
        token("On Secondary Container", scheme.onSecondaryContainer),
        // Tertiary (4)
        token("Tertiary", scheme.tertiary),
        token("On Tertiary", scheme.onTertiary),
        token("Tertiary Container", scheme.tertiaryContainer),
        token("On Tertiary Container", scheme.onTertiaryContainer),
        // Background & Surface (9)
        token("Background", scheme.background),
        token("On Background", scheme.onBackground),
        token("Surface", scheme.surface),
        token("On Surface", scheme.onSurface),
        token("Surface Variant", scheme.surfaceVariant),
        token("On Surface Variant", scheme.onSurfaceVariant),
        token("Surface Tint", scheme.surfaceTint),
        token("Inverse Surface", scheme.inverseSurface),
        token("Inverse On Surface", scheme.inverseOnSurface),
        // Error (4)
        token("Error", scheme.error),
        token("On Error", scheme.onError),
        token("Error Container", scheme.errorContainer),
        token("On Error Container", scheme.onErrorContainer),
        // Outline & Scrim (3)
        token("Outline", scheme.outline),
        token("Outline Variant", scheme.outlineVariant),
        token("Scrim", scheme.scrim),
        // Surface Container Roles (7)
        token("Surface Dim", scheme.surfaceDim),
        token("Surface Bright", scheme.surfaceBright),
        token("Surface Container Lowest", scheme.surfaceContainerLowest),
        token("Surface Container Low", scheme.surfaceContainerLow),
        token("Surface Container", scheme.surfaceContainer),
        token("Surface Container High", scheme.surfaceContainerHigh),
        token("Surface Container Highest", scheme.surfaceContainerHighest),
    )
}

/** Displays all 36 active Material 3 [ColorScheme] tokens with accessible foreground ink and optional tap-to-copy. */
@Composable
fun MaterialYouColorsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onCopyHex: ((String) -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val tokens = remember(scheme) { collectMaterialYouColorTokens(scheme) }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            LiteBoxTopBar(
                title = stringResource(R.string.material_you_colors_title),
                onBack = onBack,
            )
        },
    ) { innerPadding ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 156.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(
                key = "subtitle",
                span = { GridItemSpan(maxLineSpan) },
            ) {
                Text(
                    text = stringResource(R.string.material_you_colors_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
            items(
                items = tokens,
                key = { it.name },
            ) { token ->
                MaterialColorTokenCard(
                    token = token,
                    onCopyHex = onCopyHex,
                )
            }
        }
    }
}

@Composable
private fun MaterialColorTokenCard(
    token: MaterialColorTokenUi,
    onCopyHex: ((String) -> Unit)?,
) {
    val contentColor = remember(token.color) {
        pickBadgeContentColorArgb(token.color.toArgb()).toComposeColor()
    }
    val shape = remember { RoundedCornerShape(20.dp) }
    val copyLabel = if (onCopyHex != null) {
        stringResource(R.string.material_you_copy_cd, token.name, token.hexLabel)
    } else {
        null
    }

    val interactionModifier = if (onCopyHex != null) {
        Modifier
            .clip(shape)
            .clickable(
                role = Role.Button,
                onClickLabel = copyLabel,
                onClick = { onCopyHex(token.hexLabel) },
            )
    } else {
        Modifier.semantics(mergeDescendants = true) {}
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 84.dp)
            .then(interactionModifier),
        shape = shape,
        color = token.color,
        contentColor = contentColor,
        border = BorderStroke(0.75.dp, MaterialTheme.liteBoxColors.frostedBorder),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = token.name,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = token.hexLabel,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
