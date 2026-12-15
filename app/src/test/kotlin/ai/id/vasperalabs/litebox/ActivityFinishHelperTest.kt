package ai.id.vasperalabs.litebox

import org.junit.Assert.assertEquals
import org.junit.Test

class ActivityFinishHelperTest {
    @Test
    fun finishActivityRespectingTaskRoot_whenTaskRoot_callsFinishAndRemoveTaskOnly() {
        var removeTaskCount = 0
        var finishCount = 0

        finishActivityRespectingTaskRoot(
            isTaskRoot = true,
            finishAndRemoveTask = { removeTaskCount++ },
            finish = { finishCount++ },
        )

        assertEquals(1, removeTaskCount)
        assertEquals(0, finishCount)
    }

    @Test
    fun finishActivityRespectingTaskRoot_whenNotTaskRoot_callsFinishOnly() {
        var removeTaskCount = 0
        var finishCount = 0

        finishActivityRespectingTaskRoot(
            isTaskRoot = false,
            finishAndRemoveTask = { removeTaskCount++ },
            finish = { finishCount++ },
        )

        assertEquals(0, removeTaskCount)
        assertEquals(1, finishCount)
    }
}
