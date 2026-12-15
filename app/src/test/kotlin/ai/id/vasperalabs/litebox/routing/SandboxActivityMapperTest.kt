package ai.id.vasperalabs.litebox.routing

import ai.id.vasperalabs.litebox.AdminActivity
import ai.id.vasperalabs.litebox.BrowserActivity
import ai.id.vasperalabs.litebox.BrowserActivityAmber
import ai.id.vasperalabs.litebox.BrowserActivityAquamarine
import ai.id.vasperalabs.litebox.BrowserActivityBlue
import ai.id.vasperalabs.litebox.BrowserActivityBrick
import ai.id.vasperalabs.litebox.BrowserActivityBrown
import ai.id.vasperalabs.litebox.BrowserActivityCrimson
import ai.id.vasperalabs.litebox.BrowserActivityCyan
import ai.id.vasperalabs.litebox.BrowserActivityGreen
import ai.id.vasperalabs.litebox.BrowserActivityIndigo
import ai.id.vasperalabs.litebox.BrowserActivityLavender
import ai.id.vasperalabs.litebox.BrowserActivityLime
import ai.id.vasperalabs.litebox.BrowserActivityOlive
import ai.id.vasperalabs.litebox.BrowserActivityOrange
import ai.id.vasperalabs.litebox.BrowserActivityPink
import ai.id.vasperalabs.litebox.BrowserActivityPurple
import ai.id.vasperalabs.litebox.BrowserActivityRed
import ai.id.vasperalabs.litebox.BrowserActivityTangerine
import ai.id.vasperalabs.litebox.BrowserActivityTeal
import ai.id.vasperalabs.litebox.BrowserActivityViolet
import ai.id.vasperalabs.litebox.BrowserActivityYellow
import ai.id.vasperalabs.litebox.IncognitoActivity
import ai.id.vasperalabs.litebox.ShareActivity
import ai.id.vasperalabs.litebox.WebActivity
import ai.id.vasperalabs.litebox.WidgetConfigActivity
import ai.id.vasperalabs.litebox.core.model.LaunchIntentExtras
import ai.id.vasperalabs.litebox.core.model.Sandbox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SandboxActivityMapperTest {
    @Test
    fun activityClassFor_all22Sandboxes_mapsBijectivelyToDistinctActivities() {
        assertEquals(22, Sandbox.entries.size)

        val expectedMapping: Map<Sandbox, Class<out BrowserActivity>> = mapOf(
            Sandbox.DEFAULT to BrowserActivity::class.java,
            Sandbox.INCOGNITO to IncognitoActivity::class.java,
            Sandbox.RED to BrowserActivityRed::class.java,
            Sandbox.GREEN to BrowserActivityGreen::class.java,
            Sandbox.BLUE to BrowserActivityBlue::class.java,
            Sandbox.PURPLE to BrowserActivityPurple::class.java,
            Sandbox.YELLOW to BrowserActivityYellow::class.java,
            Sandbox.PINK to BrowserActivityPink::class.java,
            Sandbox.ORANGE to BrowserActivityOrange::class.java,
            Sandbox.BROWN to BrowserActivityBrown::class.java,
            Sandbox.LIME to BrowserActivityLime::class.java,
            Sandbox.CYAN to BrowserActivityCyan::class.java,
            Sandbox.CRIMSON to BrowserActivityCrimson::class.java,
            Sandbox.VIOLET to BrowserActivityViolet::class.java,
            Sandbox.LAVENDER to BrowserActivityLavender::class.java,
            Sandbox.OLIVE to BrowserActivityOlive::class.java,
            Sandbox.INDIGO to BrowserActivityIndigo::class.java,
            Sandbox.TEAL to BrowserActivityTeal::class.java,
            Sandbox.AQUAMARINE to BrowserActivityAquamarine::class.java,
            Sandbox.BRICK to BrowserActivityBrick::class.java,
            Sandbox.AMBER to BrowserActivityAmber::class.java,
            Sandbox.TANGERINE to BrowserActivityTangerine::class.java,
        )

        val mappedClasses = Sandbox.entries.map { sandbox ->
            val mapped = SandboxActivityMapper.activityClassFor(sandbox)
            assertEquals(expectedMapping[sandbox], mapped)
            assertEquals(sandbox, SandboxActivityMapper.sandboxForActivityClassName(mapped.name))
            mapped
        }

        assertEquals(22, mappedClasses.toSet().size)
        assertNull(SandboxActivityMapper.sandboxForActivityClassName(null))
        assertNull(SandboxActivityMapper.sandboxForActivityClassName(AdminActivity::class.java.name))
        assertNull(SandboxActivityMapper.sandboxForActivityClassName("ai.id.vasperalabs.litebox.UnknownActivity"))
    }

    @Test
    fun isBrowserTaskComponent_ignoredAndBrowserClasses_classifiesAccurately() {
        val expectedIgnored = setOf(
            AdminActivity::class.java.name,
            WidgetConfigActivity::class.java.name,
            ShareActivity::class.java.name,
            WebActivity::class.java.name,
        )
        assertEquals(expectedIgnored, SandboxActivityMapper.IGNORED_NON_BROWSER_ACTIVITIES)

        for (ignoredClass in expectedIgnored) {
            assertFalse(
                "Ignored activity must not be classified as browser task: $ignoredClass",
                SandboxActivityMapper.isBrowserTaskComponent(ignoredClass),
            )
        }
        assertFalse(SandboxActivityMapper.isBrowserTaskComponent(null))
        assertFalse(SandboxActivityMapper.isBrowserTaskComponent(""))
        assertFalse(SandboxActivityMapper.isBrowserTaskComponent("com.example.ThirdPartyActivity"))

        for (sandbox in Sandbox.entries) {
            val className = SandboxActivityMapper.activityClassFor(sandbox).name
            assertTrue(
                "Sandbox $sandbox activity must be classified as browser task: $className",
                SandboxActivityMapper.isBrowserTaskComponent(className),
            )
        }
    }

    @Test
    fun buildActiveTasksSnapshot_countsPerSandboxAndIgnoresNonBrowserActivities() {
        val componentClassNames = listOf(
            BrowserActivity::class.java.name,
            BrowserActivity::class.java.name,
            IncognitoActivity::class.java.name,
            BrowserActivityRed::class.java.name,
            BrowserActivityBlue::class.java.name,
            BrowserActivityBlue::class.java.name,
            BrowserActivityBlue::class.java.name,
            AdminActivity::class.java.name,
            WebActivity::class.java.name,
            ShareActivity::class.java.name,
            WidgetConfigActivity::class.java.name,
            "com.example.ThirdPartyActivity",
            null,
            "",
        )

        val snapshot = SandboxActivityMapper.buildActiveTasksSnapshot(componentClassNames)

        assertEquals(
            mapOf(
                Sandbox.DEFAULT to 2,
                Sandbox.INCOGNITO to 1,
                Sandbox.RED to 1,
                Sandbox.BLUE to 3,
            ),
            snapshot,
        )
        assertEquals(7, snapshot.values.sum())
    }

    @Test
    fun extractTaskSandboxKeyAndCustomProfileScoping_separatesDefaultCustomAndAdminTasks() {
        assertNull(SandboxActivityMapper.extractTaskSandboxKey(emptySet()))
        assertNull(SandboxActivityMapper.extractTaskSandboxKey(setOf("news-app", "android.intent.category.BROWSABLE")))
        assertEquals(
            "profile.work",
            SandboxActivityMapper.extractTaskSandboxKey(
                setOf("news-app", "${LaunchIntentExtras.SANDBOX_CATEGORY_PREFIX}profile.work"),
            ),
        )
        assertEquals(
            "sandbox.red",
            SandboxActivityMapper.extractTaskSandboxKey(
                setOf("${LaunchIntentExtras.SANDBOX_CATEGORY_PREFIX}sandbox.red"),
            ),
        )

        val tasks = listOf(
            BrowserActivity::class.java.name to setOf("${LaunchIntentExtras.SANDBOX_CATEGORY_PREFIX}default"),
            BrowserActivity::class.java.name to emptySet(),
            BrowserActivity::class.java.name to setOf("${LaunchIntentExtras.SANDBOX_CATEGORY_PREFIX}profile.work"),
            BrowserActivity::class.java.name to setOf("${LaunchIntentExtras.SANDBOX_CATEGORY_PREFIX}profile.work"),
            BrowserActivity::class.java.name to setOf("${LaunchIntentExtras.SANDBOX_CATEGORY_PREFIX}profile.personal"),
            BrowserActivityRed::class.java.name to setOf("${LaunchIntentExtras.SANDBOX_CATEGORY_PREFIX}sandbox.red"),
            IncognitoActivity::class.java.name to setOf("${LaunchIntentExtras.SANDBOX_CATEGORY_PREFIX}incognito"),
            AdminActivity::class.java.name to setOf("${LaunchIntentExtras.SANDBOX_CATEGORY_PREFIX}profile.work"),
        )

        val builtInSnapshot = SandboxActivityMapper.buildActiveTasksSnapshotWithCategories(tasks)
        assertEquals(
            mapOf(
                Sandbox.DEFAULT to 2,
                Sandbox.RED to 1,
                Sandbox.INCOGNITO to 1,
            ),
            builtInSnapshot,
        )
        assertEquals(2, SandboxActivityMapper.countCustomProfileTasks(tasks, "profile.work"))
        assertEquals(1, SandboxActivityMapper.countCustomProfileTasks(tasks, "profile.personal"))
        assertEquals(0, SandboxActivityMapper.countCustomProfileTasks(tasks, "profile.missing"))
        assertEquals(2, SandboxActivityMapper.countSandboxTasks(tasks, Sandbox.DEFAULT))
        assertEquals(1, SandboxActivityMapper.countSandboxTasks(tasks, Sandbox.RED))
        assertEquals(1, SandboxActivityMapper.countSandboxTasks(tasks, Sandbox.INCOGNITO))

        // Closing DEFAULT closes untagged/default BrowserActivity tasks, never CustomProfiles or AdminActivity.
        assertTrue(
            SandboxActivityMapper.shouldCloseTaskForSandbox(
                className = BrowserActivity::class.java.name,
                categories = setOf("${LaunchIntentExtras.SANDBOX_CATEGORY_PREFIX}default"),
                targetSandbox = Sandbox.DEFAULT,
            ),
        )
        assertTrue(
            SandboxActivityMapper.shouldCloseTaskForSandbox(
                className = BrowserActivity::class.java.name,
                categories = emptySet(),
                targetSandbox = Sandbox.DEFAULT,
            ),
        )
        assertFalse(
            SandboxActivityMapper.shouldCloseTaskForSandbox(
                className = BrowserActivity::class.java.name,
                categories = setOf("${LaunchIntentExtras.SANDBOX_CATEGORY_PREFIX}profile.work"),
                targetSandbox = Sandbox.DEFAULT,
            ),
        )
        assertFalse(
            SandboxActivityMapper.shouldCloseTaskForSandbox(
                className = AdminActivity::class.java.name,
                categories = setOf("${LaunchIntentExtras.SANDBOX_CATEGORY_PREFIX}default"),
                targetSandbox = Sandbox.DEFAULT,
            ),
        )

        // Closing a specific CustomProfile closes only matching BrowserActivity tasks, never DEFAULT, other profiles, or AdminActivity.
        assertTrue(
            SandboxActivityMapper.shouldCloseTaskForCustomProfile(
                className = BrowserActivity::class.java.name,
                categories = setOf("${LaunchIntentExtras.SANDBOX_CATEGORY_PREFIX}profile.work"),
                profileId = "profile.work",
            ),
        )
        assertFalse(
            SandboxActivityMapper.shouldCloseTaskForCustomProfile(
                className = BrowserActivity::class.java.name,
                categories = setOf("${LaunchIntentExtras.SANDBOX_CATEGORY_PREFIX}profile.personal"),
                profileId = "profile.work",
            ),
        )
        assertFalse(
            SandboxActivityMapper.shouldCloseTaskForCustomProfile(
                className = BrowserActivity::class.java.name,
                categories = setOf("${LaunchIntentExtras.SANDBOX_CATEGORY_PREFIX}default"),
                profileId = "profile.work",
            ),
        )
        assertFalse(
            SandboxActivityMapper.shouldCloseTaskForCustomProfile(
                className = AdminActivity::class.java.name,
                categories = setOf("${LaunchIntentExtras.SANDBOX_CATEGORY_PREFIX}profile.work"),
                profileId = "profile.work",
            ),
        )
    }
}
