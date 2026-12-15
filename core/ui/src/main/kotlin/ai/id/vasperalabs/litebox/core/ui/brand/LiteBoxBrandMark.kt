package ai.id.vasperalabs.litebox.core.ui.brand

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.ui.theme.liteBoxColors
import kotlin.math.min

/** Visual styles for [LiteBoxBrandMark]. */
enum class LiteBoxBrandMarkStyle {
    /** Full coral-crimson diagonal gradient rounded-square tile with white logo geometry. */
    GradientTile,

    /** Transparent background with tonal primary outer frame, L-anchor, and floating core tile. */
    MinimalTonal,
}

private const val LOGO_VIEWPORT = 108f
private const val TILE_CORNER_RATIO = 0.24f
private const val OUTER_FRAME_RATIO = 43f / LOGO_VIEWPORT
private const val OUTER_RADIUS_RATIO = 9.5f / LOGO_VIEWPORT
private const val OUTER_STROKE_RATIO = 7f / LOGO_VIEWPORT
private const val CORE_TILE_RATIO = 23f / LOGO_VIEWPORT
private const val CORE_RADIUS_RATIO = 5.8f / LOGO_VIEWPORT

private val OuterFrameTranslucentWhite = Color(0x59FFFFFF)
private val RadialHighlightStart = Color(0x22FFFFFF)
private val RadialHighlightEnd = Color(0x00FFFFFF)

/**
 * Vector-exact Canvas brand mark matching LiteBox's adaptive launcher icon topology
 * (`108x108` outer frame, flush bottom-left L-anchor, and centered floating core tile).
 */
@Composable
fun LiteBoxBrandMark(
    size: Dp = 32.dp,
    style: LiteBoxBrandMarkStyle = LiteBoxBrandMarkStyle.GradientTile,
    modifier: Modifier = Modifier,
) {
    val brandColors = MaterialTheme.liteBoxColors
    val primaryColor = MaterialTheme.colorScheme.primary
    val anchorPath = remember { Path() }

    Canvas(modifier = modifier.size(size)) {
        val side = min(this.size.width, this.size.height)
        if (side <= 0f) return@Canvas

        val originX = (this.size.width - side) / 2f
        val originY = (this.size.height - side) / 2f

        if (style == LiteBoxBrandMarkStyle.GradientTile) {
            val tileCorner = CornerRadius(side * TILE_CORNER_RATIO, side * TILE_CORNER_RATIO)
            val linearBrush = Brush.linearGradient(
                colorStops = arrayOf(
                    0.0f to brandColors.brandGradientStart,
                    0.45f to brandColors.brandGradientMid,
                    1.0f to brandColors.brandGradientEnd,
                ),
                start = Offset(
                    x = originX + side * (12f / LOGO_VIEWPORT),
                    y = originY + side * (8f / LOGO_VIEWPORT),
                ),
                end = Offset(
                    x = originX + side * (96f / LOGO_VIEWPORT),
                    y = originY + side * (100f / LOGO_VIEWPORT),
                ),
            )
            drawRoundRect(
                brush = linearBrush,
                topLeft = Offset(originX, originY),
                size = Size(side, side),
                cornerRadius = tileCorner,
            )

            val radialBrush = Brush.radialGradient(
                colors = listOf(RadialHighlightStart, RadialHighlightEnd),
                center = Offset(
                    x = originX + side * (44f / LOGO_VIEWPORT),
                    y = originY + side * (38f / LOGO_VIEWPORT),
                ),
                radius = side * (52f / LOGO_VIEWPORT),
            )
            drawRoundRect(
                brush = radialBrush,
                topLeft = Offset(originX, originY),
                size = Size(side, side),
                cornerRadius = tileCorner,
            )
        }

        val frameSize = side * OUTER_FRAME_RATIO
        val frameOffset = (side - frameSize) / 2f
        val frameLeft = originX + frameOffset
        val frameTop = originY + frameOffset
        val frameRadius = side * OUTER_RADIUS_RATIO
        val frameStroke = side * OUTER_STROKE_RATIO

        val outerFrameColor = when (style) {
            LiteBoxBrandMarkStyle.GradientTile -> OuterFrameTranslucentWhite
            LiteBoxBrandMarkStyle.MinimalTonal -> primaryColor.copy(alpha = 0.25f)
        }
        val foregroundColor = when (style) {
            LiteBoxBrandMarkStyle.GradientTile -> Color.White
            LiteBoxBrandMarkStyle.MinimalTonal -> primaryColor
        }

        val strokeStyle = Stroke(
            width = frameStroke,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        )

        // Outer translucent rounded-square container frame
        drawRoundRect(
            color = outerFrameColor,
            topLeft = Offset(frameLeft, frameTop),
            size = Size(frameSize, frameSize),
            cornerRadius = CornerRadius(frameRadius, frameRadius),
            style = strokeStyle,
        )

        // Flush solid L-anchor along left and bottom edges
        val frameRight = frameLeft + frameSize
        val frameBottom = frameTop + frameSize
        anchorPath.reset()
        anchorPath.apply {
            moveTo(frameLeft, frameTop + frameRadius)
            lineTo(frameLeft, frameBottom - frameRadius)
            arcTo(
                rect = Rect(
                    left = frameLeft,
                    top = frameBottom - 2f * frameRadius,
                    right = frameLeft + 2f * frameRadius,
                    bottom = frameBottom,
                ),
                startAngleDegrees = 180f,
                sweepAngleDegrees = -90f,
                forceMoveTo = false,
            )
            lineTo(frameRight - frameRadius, frameBottom)
        }
        drawPath(
            path = anchorPath,
            color = foregroundColor,
            style = strokeStyle,
        )

        // Centered floating core tile
        val coreSize = side * CORE_TILE_RATIO
        val coreOffset = (side - coreSize) / 2f
        val coreRadius = side * CORE_RADIUS_RATIO
        drawRoundRect(
            color = foregroundColor,
            topLeft = Offset(originX + coreOffset, originY + coreOffset),
            size = Size(coreSize, coreSize),
            cornerRadius = CornerRadius(coreRadius, coreRadius),
        )
    }
}

/**
 * Draws a single rounded bottom-left L-anchor stroke along the focal container's corner,
 * echoing LiteBox's structural grounding motif.
 */
fun Modifier.liteBoxLCornerAccent(
    color: Color,
    cornerRadius: Dp = 20.dp,
    strokeWidth: Dp = 2.5.dp,
    armFraction: Float = 0.28f,
): Modifier = drawWithCache {
    val width = size.width
    val height = size.height
    val strokePx = strokeWidth.toPx().coerceAtLeast(0f)
    val fraction = armFraction.coerceIn(0f, 1f)

    if (width <= 0f || height <= 0f || strokePx <= 0f || fraction <= 0f) {
        return@drawWithCache onDrawWithContent { drawContent() }
    }

    val halfStroke = strokePx / 2f
    val maxOuterRadius = (min(width, height) / 2f).coerceAtLeast(halfStroke)
    val outerRadius = cornerRadius.toPx().coerceIn(0f, maxOuterRadius)
    val innerArcRadius = (outerRadius - halfStroke).coerceAtLeast(0f)

    val leftX = halfStroke
    val bottomY = (height - halfStroke).coerceAtLeast(halfStroke)
    val arcStartY = (bottomY - innerArcRadius).coerceAtLeast(halfStroke)
    val arcEndX = (leftX + innerArcRadius).coerceAtMost(width - halfStroke)

    val verticalTopY = (height - height * fraction).coerceIn(halfStroke, arcStartY)
    val horizontalEndX = (width * fraction).coerceIn(arcEndX, (width - halfStroke).coerceAtLeast(arcEndX))

    val path = Path().apply {
        moveTo(leftX, verticalTopY)
        if (verticalTopY < arcStartY) {
            lineTo(leftX, arcStartY)
        }
        if (innerArcRadius > 0f) {
            arcTo(
                rect = Rect(
                    left = leftX,
                    top = bottomY - 2f * innerArcRadius,
                    right = leftX + 2f * innerArcRadius,
                    bottom = bottomY,
                ),
                startAngleDegrees = 180f,
                sweepAngleDegrees = -90f,
                forceMoveTo = false,
            )
        } else {
            lineTo(leftX, bottomY)
        }
        if (horizontalEndX > arcEndX) {
            lineTo(horizontalEndX, bottomY)
        }
    }

    val strokeStyle = Stroke(
        width = strokePx,
        cap = StrokeCap.Round,
        join = StrokeJoin.Round,
    )

    onDrawWithContent {
        drawContent()
        drawPath(
            path = path,
            color = color,
            style = strokeStyle,
        )
    }
}
