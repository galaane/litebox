package com.galaane.litebox.feature.browser.navigation

import com.galaane.litebox.core.model.EndpointRole
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserRoutesTest {
    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun allRoutes_useOnlyPrimitiveNavArgumentDescriptors() {
        val serializers: List<KSerializer<out BrowserRoute>> = listOf(
            BrowserRoute.Web.serializer(),
            BrowserRoute.Reader.serializer(),
            BrowserRoute.MainSettings.serializer(),
            BrowserRoute.BehaviorSettings.serializer(),
            BrowserRoute.PrivacySettings.serializer(),
            BrowserRoute.ThemeSettings.serializer(),
            BrowserRoute.UserAgentSettings.serializer(),
            BrowserRoute.TagsSettings.serializer(),
            BrowserRoute.EndpointsSettings.serializer(),
            BrowserRoute.ContentBlockerSettings.serializer(),
            BrowserRoute.MaterialYouColors.serializer(),
        )

        serializers.forEach { serializer ->
            val descriptor = serializer.descriptor
            for (i in 0 until descriptor.elementsCount) {
                val elementDescriptor = descriptor.getElementDescriptor(i)
                assertTrue(
                    "Expected primitive nav argument for ${descriptor.serialName}.${descriptor.getElementName(i)}, got ${elementDescriptor.kind}",
                    elementDescriptor.kind is PrimitiveKind,
                )
            }
        }
    }

    @Test
    fun isSettingsRoute_distinguishesWebAndReaderFromAll9SettingsRoutes() {
        assertFalse(BrowserRoute.Web.isSettingsRoute)
        assertFalse(BrowserRoute.Reader("https://a.test").isSettingsRoute)

        val settingsRoutes = listOf(
            BrowserRoute.MainSettings,
            BrowserRoute.BehaviorSettings,
            BrowserRoute.PrivacySettings,
            BrowserRoute.ThemeSettings,
            BrowserRoute.UserAgentSettings,
            BrowserRoute.TagsSettings,
            BrowserRoute.EndpointsSettings(EndpointRole.MONITOR),
            BrowserRoute.ContentBlockerSettings,
            BrowserRoute.MaterialYouColors,
        )

        assertEquals(9, settingsRoutes.size)
        settingsRoutes.forEach { route ->
            assertTrue("Expected $route to be a settings route", route.isSettingsRoute)
        }

        val feedRoute: BrowserRoute = BrowserRoute.EndpointsSettings(EndpointRole.FEED)
        val encoded = Json.encodeToString(feedRoute)
        val decoded = Json.decodeFromString<BrowserRoute>(encoded)
        assertEquals(feedRoute, decoded)
        assertTrue(decoded.isSettingsRoute)
    }

    @Test
    fun endpointsSettings_roundTripsAllRolesAndFallsBackOnUnknownRoleName() {
        EndpointRole.entries.forEach { role ->
            val route = BrowserRoute.EndpointsSettings(role)
            assertEquals(role.name, route.roleName)
            assertEquals(role, route.role)

            val encoded = Json.encodeToString<BrowserRoute>(route)
            val decoded = Json.decodeFromString<BrowserRoute>(encoded)
            assertEquals(route, decoded)
            assertEquals(role, (decoded as BrowserRoute.EndpointsSettings).role)
        }

        val unknown = BrowserRoute.EndpointsSettings("UNKNOWN_ROLE")
        assertEquals(EndpointRole.BOOKMARK, unknown.role)
    }

    @Test
    fun shouldAnimateBrowserRoute_disablesTransitionOnlyForWebRoute() {
        assertFalse(com.galaane.litebox.feature.browser.ui.shouldAnimateBrowserRoute(BrowserRoute.Web))
        assertTrue(com.galaane.litebox.feature.browser.ui.shouldAnimateBrowserRoute(BrowserRoute.Reader("https://a.test")))
        assertTrue(com.galaane.litebox.feature.browser.ui.shouldAnimateBrowserRoute(BrowserRoute.MainSettings))
        assertTrue(com.galaane.litebox.feature.browser.ui.shouldAnimateBrowserRoute(BrowserRoute.BehaviorSettings))
        assertTrue(com.galaane.litebox.feature.browser.ui.shouldAnimateBrowserRoute(BrowserRoute.PrivacySettings))
        assertTrue(com.galaane.litebox.feature.browser.ui.shouldAnimateBrowserRoute(BrowserRoute.ThemeSettings))
        assertTrue(com.galaane.litebox.feature.browser.ui.shouldAnimateBrowserRoute(BrowserRoute.UserAgentSettings))
        assertTrue(com.galaane.litebox.feature.browser.ui.shouldAnimateBrowserRoute(BrowserRoute.TagsSettings))
        assertTrue(
            com.galaane.litebox.feature.browser.ui.shouldAnimateBrowserRoute(
                BrowserRoute.EndpointsSettings(EndpointRole.BOOKMARK),
            ),
        )
        assertTrue(com.galaane.litebox.feature.browser.ui.shouldAnimateBrowserRoute(BrowserRoute.ContentBlockerSettings))
        assertTrue(com.galaane.litebox.feature.browser.ui.shouldAnimateBrowserRoute(BrowserRoute.MaterialYouColors))
    }

    @Test
    fun resolveNestedOverlayBackEnabled_requiresHostAllowanceAndNoActiveBrowserDialog() {
        assertTrue(
            com.galaane.litebox.feature.browser.ui.resolveNestedOverlayBackEnabled(
                hostAllowsModalBack = true,
                hasActiveBrowserDialog = false,
            ),
        )
        assertFalse(
            com.galaane.litebox.feature.browser.ui.resolveNestedOverlayBackEnabled(
                hostAllowsModalBack = true,
                hasActiveBrowserDialog = true,
            ),
        )
        assertFalse(
            com.galaane.litebox.feature.browser.ui.resolveNestedOverlayBackEnabled(
                hostAllowsModalBack = false,
                hasActiveBrowserDialog = false,
            ),
        )
        assertFalse(
            com.galaane.litebox.feature.browser.ui.resolveNestedOverlayBackEnabled(
                hostAllowsModalBack = false,
                hasActiveBrowserDialog = true,
            ),
        )
    }

    @Test
    fun shouldIsolateReaderBackground_tracksFontPickerVisibility() {
        assertFalse(
            com.galaane.litebox.feature.browser.reader.shouldIsolateReaderBackground(
                showFontPicker = false,
            ),
        )
        assertTrue(
            com.galaane.litebox.feature.browser.reader.shouldIsolateReaderBackground(
                showFontPicker = true,
            ),
        )
    }
}
