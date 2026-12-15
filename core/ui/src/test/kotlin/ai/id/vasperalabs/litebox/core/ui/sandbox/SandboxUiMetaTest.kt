package ai.id.vasperalabs.litebox.core.ui.sandbox

import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxPalette
import ai.id.vasperalabs.litebox.core.ui.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SandboxUiMetaTest {
    @Test
    fun infoFor_all22Sandboxes_mapsUniqueLabelsAndExpectedIcons() {
        assertEquals(22, Sandbox.entries.size)

        val labelIds = mutableSetOf<Int>()
        for (sandbox in Sandbox.entries) {
            val info = SandboxUiMeta.infoFor(sandbox)
            assertEquals(sandbox, info.sandbox)
            assertNotEquals(0, info.labelRes)
            assertNotEquals(0, info.iconRes)
            labelIds.add(info.labelRes)

            val expectedIcon = if (sandbox == Sandbox.INCOGNITO) {
                R.drawable.ic_litebox_incognito
            } else {
                R.drawable.ic_litebox_sandbox_circle
            }
            assertEquals(expectedIcon, info.iconRes)
            assertEquals(SandboxPalette.colorArgb(sandbox), info.colorArgb)
        }
        assertEquals(22, labelIds.size)
    }
}
