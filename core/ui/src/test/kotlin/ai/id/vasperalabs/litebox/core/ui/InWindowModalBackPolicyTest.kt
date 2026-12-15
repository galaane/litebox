package ai.id.vasperalabs.litebox.core.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InWindowModalBackPolicyTest {
    @Test
    fun resolveModalBackHandlerEnabled_requiresBothExplicitEnabledAndHostAllowingModalBack() {
        assertFalse(resolveModalBackHandlerEnabled(explicitEnabled = true, hostAllowsModalBack = false))
        assertTrue(resolveModalBackHandlerEnabled(explicitEnabled = true, hostAllowsModalBack = true))
        assertFalse(resolveModalBackHandlerEnabled(explicitEnabled = false, hostAllowsModalBack = true))
        assertFalse(resolveModalBackHandlerEnabled(explicitEnabled = false, hostAllowsModalBack = false))
    }
}
