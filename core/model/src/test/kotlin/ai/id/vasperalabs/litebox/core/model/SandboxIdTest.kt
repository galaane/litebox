package ai.id.vasperalabs.litebox.core.model

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SandboxIdTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    @Test
    fun parse_mapsBuiltInsAndValidCustomProfiles() {
        assertEquals(SandboxId.BuiltIn(Sandbox.DEFAULT), SandboxId.parse(""))
        assertEquals(SandboxId.BuiltIn(Sandbox.DEFAULT), SandboxId.parse("default"))
        assertEquals(SandboxId.BuiltIn(Sandbox.DEFAULT), SandboxId.parse("DEFAULT"))
        assertEquals(SandboxId.BuiltIn(Sandbox.INCOGNITO), SandboxId.parse("incognito"))
        assertEquals(SandboxId.BuiltIn(Sandbox.RED), SandboxId.parse("sandbox.red"))
        assertEquals(SandboxId.BuiltIn(Sandbox.TANGERINE), SandboxId.parse("sandbox.tangerine"))
        assertEquals(SandboxId.CustomProfile("profile.work-1"), SandboxId.parse("profile.work-1"))
        assertEquals(SandboxId.CustomProfile("profile.ab"), SandboxId.parse("profile.ab"))
        assertEquals(SandboxId.CustomProfile("profile.0_test"), SandboxId.parse("profile.0_test"))

        val maxSlug = "a" + "b".repeat(31)
        assertEquals(32, maxSlug.length)
        assertEquals(
            SandboxId.CustomProfile("profile.$maxSlug"),
            SandboxId.parse("profile.$maxSlug"),
        )
    }

    @Test
    fun parse_rejectsInvalidCustomProfileIdsAndUnknownStrings() {
        val invalidInputs = listOf(
            null,
            "   ",
            "default ",
            " default",
            "Default",
            "profile.",
            "profile.a",
            "profile.${"a".repeat(33)}",
            "profile.Default",
            "profile.DEFAULT",
            "profile.Work",
            "profile.a/../b",
            "profile.a/b",
            "profile.a\\b",
            "profile.a.b",
            "profile.-bad",
            "profile._bad",
            "profile.bad space",
            "profile.bad\u0000",
            "profile.bad\n",
            "SANDBOX.RED",
            "INCOGNITO",
            "sandbox.unknown",
            "unknown",
        )

        for (raw in invalidInputs) {
            assertNull("Expected null for <$raw>", SandboxId.parse(raw))
        }
    }

    @Test
    fun parseOrDefault_fallsBackToDefaultOnInvalidInput() {
        assertEquals(SandboxId.BuiltIn(Sandbox.DEFAULT), SandboxId.parseOrDefault(null))
        assertEquals(SandboxId.BuiltIn(Sandbox.DEFAULT), SandboxId.parseOrDefault("profile.Default"))
        assertEquals(SandboxId.BuiltIn(Sandbox.DEFAULT), SandboxId.parseOrDefault("bad"))
        assertEquals(SandboxId.BuiltIn(Sandbox.BLUE), SandboxId.parseOrDefault("sandbox.blue"))
        assertEquals(SandboxId.CustomProfile("profile.work-1"), SandboxId.parseOrDefault("profile.work-1"))
    }

    @Test
    fun storageKeyRouteKeyAndFlags_matchContract() {
        val defaultId = SandboxId.fromBuiltIn(Sandbox.DEFAULT)
        assertEquals("", defaultId.storageKey)
        assertEquals("default", defaultId.routeKey)
        assertTrue(defaultId.isBuiltIn)
        assertFalse(defaultId.isCustomProfile)

        val incognitoId = SandboxId.BuiltIn(Sandbox.INCOGNITO)
        assertEquals("incognito", incognitoId.storageKey)
        assertEquals("incognito", incognitoId.routeKey)
        assertTrue(incognitoId.isBuiltIn)
        assertFalse(incognitoId.isCustomProfile)

        val redId = SandboxId.BuiltIn(Sandbox.RED)
        assertEquals("sandbox.red", redId.storageKey)
        assertEquals("sandbox.red", redId.routeKey)
        assertTrue(redId.isBuiltIn)
        assertFalse(redId.isCustomProfile)

        val customId = SandboxId.CustomProfile("profile.work-1")
        assertEquals("profile.work-1", customId.storageKey)
        assertEquals("profile.work-1", customId.routeKey)
        assertFalse(customId.isBuiltIn)
        assertTrue(customId.isCustomProfile)

        assertEquals(64, SandboxId.MAX_CUSTOM_PROFILES)
        assertEquals("default", SandboxId.DEFAULT_ROUTE_KEY)
        assertEquals("profile.", SandboxId.CUSTOM_PROFILE_PREFIX)
    }

    @Test
    fun customProfileConstructor_rejectsInvalidProfileId() {
        assertThrows(IllegalArgumentException::class.java) {
            SandboxId.CustomProfile("profile.Default")
        }
        assertThrows(IllegalArgumentException::class.java) {
            SandboxId.CustomProfile("profile.a/../b")
        }
    }

    @Test
    fun sandboxId_jsonRoundTripsBuiltInAndCustomProfile() {
        val builtIn = SandboxId.BuiltIn(Sandbox.GREEN)
        val encodedBuiltIn = json.encodeToString<SandboxId>(builtIn)
        assertEquals(builtIn, json.decodeFromString<SandboxId>(encodedBuiltIn))

        val custom = SandboxId.CustomProfile("profile.work-1")
        val encodedCustom = json.encodeToString<SandboxId>(custom)
        assertEquals(custom, json.decodeFromString<SandboxId>(encodedCustom))
    }
}
