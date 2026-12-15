package ai.id.vasperalabs.litebox.routing

import ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile
import ai.id.vasperalabs.litebox.core.model.OutboundContainmentMode
import ai.id.vasperalabs.litebox.core.model.ProxyScheme
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxAuthTimeout
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxPolicy
import ai.id.vasperalabs.litebox.core.model.SandboxProxyConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class StartupPolicySnapshotStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun writeAtomicallyAndReadOrNull_roundTripsPoliciesProfilesAndAssignments() {
        val filesDir = tempFolder.newFolder("files-roundtrip")
        val redId = SandboxId.BuiltIn(Sandbox.RED)
        val workId = SandboxId.CustomProfile("profile.work")
        val snapshot = StartupPolicySnapshot(
            policies = mapOf(
                redId.storageKey to SandboxPolicy(
                    sandboxId = redId,
                    proxy = SandboxProxyConfig(ProxyScheme.HTTP, "127.0.0.1", 8080),
                    ephemeral = true,
                    flagSecure = true,
                    requireAuth = true,
                    authTimeout = SandboxAuthTimeout.FIVE_MINUTES,
                    outboundMode = OutboundContainmentMode.ROUTE_TO_INCOGNITO,
                ),
            ),
            customProfiles = mapOf(
                "profile.work" to CustomSandboxProfile(
                    profileId = "profile.work",
                    displayName = "Work",
                    colorHex = "#336699",
                    enabled = true,
                ),
            ),
            liteAppSandboxes = mapOf("mail-key" to Sandbox.RED.suffix),
        )

        StartupPolicySnapshotStore.writeAtomically(filesDir, snapshot)
        val loaded = StartupPolicySnapshotStore.readOrNull(filesDir)
        assertNotNull(loaded)
        assertEquals(snapshot, loaded)
        assertTrue(loaded!!.isEphemeral(Sandbox.RED))
        assertTrue(loaded.isEphemeral(Sandbox.INCOGNITO))
        assertFalse(loaded.isEphemeral(Sandbox.BLUE))
        assertEquals(true, loaded.policyFor(redId).flagSecure)
        assertEquals("Work", loaded.customProfileFor(workId)?.displayName)
        assertNull(loaded.customProfileFor(redId))
        assertEquals(Sandbox.RED.suffix, loaded.sandboxForLiteApp("mail-key"))
        assertNull(loaded.sandboxForLiteApp("missing"))
        assertFalse(loaded.policyFor(SandboxId.BuiltIn(Sandbox.GREEN)).ephemeral)
    }

    @Test
    fun readOrNull_rejectsMissingCorruptSchemaMismatchAndSymlinks() {
        val filesDir = tempFolder.newFolder("files-invalid")
        assertNull(StartupPolicySnapshotStore.readOrNull(filesDir))

        val target = StartupPolicySnapshotStore.snapshotFile(filesDir)
        target.writeText("{not-json")
        assertNull(StartupPolicySnapshotStore.readOrNull(filesDir))

        target.writeText("""{"schema_version":99,"policies":{}}""")
        assertNull(StartupPolicySnapshotStore.readOrNull(filesDir))

        target.delete()
        val outside = File(tempFolder.root, "outside.json").apply {
            writeText("""{"schema_version":1}""")
        }
        Files.createSymbolicLink(target.toPath(), outside.toPath())
        assertNull(StartupPolicySnapshotStore.readOrNull(filesDir))
    }
}
