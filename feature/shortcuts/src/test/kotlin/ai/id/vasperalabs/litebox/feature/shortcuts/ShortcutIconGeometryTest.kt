package ai.id.vasperalabs.litebox.feature.shortcuts

import org.junit.Assert.assertEquals
import org.junit.Test

class ShortcutIconGeometryTest {
    @Test
    fun computeGeometry_standardDensities_scales72And108And18AndLegacyRatio() {
        assertEquals(
            ShortcutIconGeometry(
                adaptiveSizePx = 108,
                contentSizePx = 72,
                paddingPx = 18,
                legacySizePx = 72,
            ),
            ShortcutIconGenerator.computeGeometry(1f),
        )
        assertEquals(
            ShortcutIconGeometry(
                adaptiveSizePx = 216,
                contentSizePx = 144,
                paddingPx = 36,
                legacySizePx = 144,
            ),
            ShortcutIconGenerator.computeGeometry(2f),
        )
        assertEquals(
            ShortcutIconGeometry(
                adaptiveSizePx = 324,
                contentSizePx = 216,
                paddingPx = 54,
                legacySizePx = 216,
            ),
            ShortcutIconGenerator.computeGeometry(3f),
        )

        val fallback = ShortcutIconGenerator.computeGeometry(1f)
        assertEquals(fallback, ShortcutIconGenerator.computeGeometry(0f))
        assertEquals(fallback, ShortcutIconGenerator.computeGeometry(-2f))
        assertEquals(fallback, ShortcutIconGenerator.computeGeometry(Float.NaN))
    }
}
