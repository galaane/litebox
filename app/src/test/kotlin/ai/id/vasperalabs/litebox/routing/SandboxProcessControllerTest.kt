package ai.id.vasperalabs.litebox.routing

import android.app.ActivityManager
import ai.id.vasperalabs.litebox.core.model.Sandbox
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SandboxProcessControllerTest {
    @Test
    fun sandboxForProcessName_mapsMainIncognitoColoredAndRejectsOthers() {
        val pkg = "ai.id.vasperalabs.litebox"

        assertEquals(Sandbox.DEFAULT, SandboxProcessController.sandboxForProcessName(pkg, pkg))
        assertEquals(Sandbox.INCOGNITO, SandboxProcessController.sandboxForProcessName("$pkg:incognito", pkg))
        assertEquals(Sandbox.RED, SandboxProcessController.sandboxForProcessName("$pkg:sandbox.red", pkg))
        assertEquals(Sandbox.TANGERINE, SandboxProcessController.sandboxForProcessName("$pkg:sandbox.tangerine", pkg))

        assertNull(SandboxProcessController.sandboxForProcessName("$pkg:phoenix", pkg))
        assertNull(SandboxProcessController.sandboxForProcessName("$pkg:sandbox.unknown", pkg))
        assertNull(SandboxProcessController.sandboxForProcessName("com.android.webview:sandboxed_process0", pkg))
        assertNull(SandboxProcessController.sandboxForProcessName("com.other.app", pkg))
        assertNull(SandboxProcessController.sandboxForProcessName("com.other.app:sandbox.red", pkg))
        assertNull(SandboxProcessController.sandboxForProcessName(null, pkg))
        assertNull(SandboxProcessController.sandboxForProcessName("", pkg))
    }

    @Test
    fun parseProcStatusVmRssBytes_parsesTabSpacesZeroMissingAndMalformed() {
        val sampleStatus = """
            Name:	sandbox.red
            State:	S (sleeping)
            Pid:	4242
            VmRSS:	   84200 kB
            VmSwap:	       0 kB
        """.trimIndent()
        assertEquals(86_220_800L, SandboxProcessController.parseProcStatusVmRssBytes(sampleStatus))

        assertEquals(
            1_024_000L,
            SandboxProcessController.parseProcStatusVmRssBytes("VmRSS: 1000 kB\n"),
        )
        assertEquals(
            0L,
            SandboxProcessController.parseProcStatusVmRssBytes("VmRSS:\t     0 kB\n"),
        )
        assertNull(SandboxProcessController.parseProcStatusVmRssBytes("Name: main\nVmSize: 1234 kB"))
        assertNull(SandboxProcessController.parseProcStatusVmRssBytes("VmRSS: unknown kB"))
        assertNull(SandboxProcessController.parseProcStatusVmRssBytes(""))
    }

    @Test
    fun snapshotRunningProcesses_filtersToMyUidMarksForegroundAndFallsBackToPss() {
        val pkg = "ai.id.vasperalabs.litebox"
        val myUid = 10_250
        val processes = listOf(
            SandboxProcessController.RunningProcessRecord(
                pid = 100,
                uid = myUid,
                processName = pkg,
                importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
            ),
            SandboxProcessController.RunningProcessRecord(
                pid = 101,
                uid = myUid,
                processName = "$pkg:sandbox.red",
                importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE,
            ),
            SandboxProcessController.RunningProcessRecord(
                pid = 102,
                uid = myUid,
                processName = "$pkg:sandbox.blue",
                importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED,
            ),
            SandboxProcessController.RunningProcessRecord(
                pid = 103,
                uid = myUid + 1,
                processName = "$pkg:sandbox.green",
                importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED,
            ),
            SandboxProcessController.RunningProcessRecord(
                pid = 104,
                uid = myUid,
                processName = "$pkg:phoenix",
                importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED,
            ),
            SandboxProcessController.RunningProcessRecord(
                pid = 105,
                uid = myUid,
                processName = "com.android.webview:sandboxed_process0",
                importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE,
            ),
        )

        val controller = SandboxProcessController(
            packageName = pkg,
            myUidProvider = { myUid },
            myPidProvider = { 100 },
            runningProcessesProvider = { processes },
            readProcStatusFn = { pid ->
                when (pid) {
                    100 -> "VmRSS:\t 1000 kB\n"
                    101 -> "VmRSS:\t 2000 kB\n"
                    else -> null
                }
            },
            pssKbFallbackFn = { pid ->
                when (pid) {
                    102 -> 4096
                    else -> null
                }
            },
            closeSandboxTasksFn = { 0 },
            killPidFn = {},
        )

        val snapshot = controller.snapshotRunningProcesses()
        assertEquals(setOf(Sandbox.DEFAULT, Sandbox.RED, Sandbox.BLUE), snapshot.keys)

        val defaultInfo = snapshot.getValue(Sandbox.DEFAULT)
        assertEquals(100, defaultInfo.pid)
        assertTrue(defaultInfo.isForeground)
        assertEquals(1000L * 1024L, defaultInfo.rssBytes)

        val redInfo = snapshot.getValue(Sandbox.RED)
        assertEquals(101, redInfo.pid)
        assertTrue(redInfo.isForeground)
        assertEquals(2000L * 1024L, redInfo.rssBytes)

        val blueInfo = snapshot.getValue(Sandbox.BLUE)
        assertEquals(102, blueInfo.pid)
        assertFalse(blueInfo.isForeground)
        assertEquals(4096L * 1024L, blueInfo.rssBytes)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun terminateIsolatedSandboxProcess_refusesDefaultKillsMatchingPidOnceAndExitsCleanly() = runTest {
        val pkg = "ai.id.vasperalabs.litebox"
        val myUid = 10_250
        val killedPids = mutableListOf<Int>()
        val closedSandboxes = mutableListOf<Sandbox>()
        var nowMs = 0L
        var pollCount = 0

        val activeProcesses = mutableListOf(
            SandboxProcessController.RunningProcessRecord(
                pid = 100,
                uid = myUid,
                processName = pkg,
                importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
            ),
            SandboxProcessController.RunningProcessRecord(
                pid = 201,
                uid = myUid,
                processName = "$pkg:sandbox.red",
                importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED,
            ),
            SandboxProcessController.RunningProcessRecord(
                pid = 202,
                uid = myUid,
                processName = "$pkg:sandbox.blue",
                importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED,
            ),
        )

        val controller = SandboxProcessController(
            packageName = pkg,
            myUidProvider = { myUid },
            myPidProvider = { 100 },
            runningProcessesProvider = {
                pollCount++
                // Process 201 exits after 2 poll checks once signaled.
                if (201 in killedPids && pollCount >= 4) {
                    activeProcesses.filterNot { it.pid == 201 }
                } else {
                    activeProcesses.toList()
                }
            },
            readProcStatusFn = { null },
            pssKbFallbackFn = { null },
            closeSandboxTasksFn = { sandbox ->
                closedSandboxes += sandbox
                1
            },
            killPidFn = { pid -> killedPids += pid },
            clockMs = { nowMs },
            delayFn = { ms -> nowMs += ms },
        )

        // Default sandbox is refused immediately without closing tasks or killing any PID.
        assertEquals(
            ProcessTerminationResult.NotRunning,
            controller.terminateIsolatedSandboxProcess(Sandbox.DEFAULT),
        )
        assertTrue(closedSandboxes.isEmpty())
        assertTrue(killedPids.isEmpty())

        // Terminating RED closes RED tasks and kills only PID 201.
        val result = controller.terminateIsolatedSandboxProcess(
            sandbox = Sandbox.RED,
            timeoutMs = 500L,
            pollIntervalMs = 50L,
        )
        assertEquals(listOf(Sandbox.RED), closedSandboxes)
        assertEquals(listOf(201), killedPids)
        assertEquals(ProcessTerminationResult.Terminated(listOf(201)), result)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun terminateIsolatedSandboxProcess_resignalsOnceAtHalfTimeoutAndReturnsTimedOutIfStillAlive() = runTest {
        val pkg = "ai.id.vasperalabs.litebox"
        val myUid = 10_250
        val killedPids = mutableListOf<Int>()
        var nowMs = 0L

        val persistentProcesses = listOf(
            SandboxProcessController.RunningProcessRecord(
                pid = 100,
                uid = myUid,
                processName = pkg,
                importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
            ),
            SandboxProcessController.RunningProcessRecord(
                pid = 301,
                uid = myUid,
                processName = "$pkg:sandbox.green",
                importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED,
            ),
        )

        val controller = SandboxProcessController(
            packageName = pkg,
            myUidProvider = { myUid },
            myPidProvider = { 100 },
            runningProcessesProvider = { persistentProcesses },
            readProcStatusFn = { null },
            pssKbFallbackFn = { null },
            closeSandboxTasksFn = { 1 },
            killPidFn = { pid -> killedPids += pid },
            clockMs = { nowMs },
            delayFn = { ms -> nowMs += ms },
        )

        val result = controller.terminateIsolatedSandboxProcess(
            sandbox = Sandbox.GREEN,
            timeoutMs = 200L,
            pollIntervalMs = 50L,
        )

        assertEquals(ProcessTerminationResult.TimedOut(listOf(301)), result)
        // Initial signal + single re-signal at timeoutMs / 2.
        assertEquals(listOf(301, 301), killedPids)
        assertEquals(200L, nowMs)
    }
}
