package com.galaane.litebox.core.model

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreWebViewSettingsTest {
    @OptIn(ExperimentalSerializationApi::class)
    private val json = Json {
        prettyPrint = false
        ignoreUnknownKeys = true
        isLenient = true
        decodeEnumsCaseInsensitive = true
        encodeDefaults = false
    }

    @Test
    fun coreWebViewSettings_defaults_matchExpected16Fields() {
        val settings = CoreWebViewSettings()

        assertEquals(DayNightMode.SYSTEM, settings.dayNightMode)
        assertTrue(settings.allowDarkening)
        assertTrue(settings.loadImages)
        assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, settings.userAgent)
        assertEquals("mobile", settings.userAgent)
        assertEquals("desktop", CoreWebViewSettings.USER_AGENT_DESKTOP)
        assertEquals(100, settings.textZoom)
        assertFalse(settings.saveData)
        assertTrue(settings.javascript)
        assertTrue(settings.blockMalware)
        assertFalse(settings.blockPopups)
        assertFalse(settings.blockThirdPartyCookies)
        assertTrue(settings.allowAppLaunches)
        assertTrue(settings.allowAppInstalls)
        assertFalse(settings.fullScreen)
        assertFalse(settings.frameless)
        assertFalse(settings.pullToRefresh)
        assertEquals(OpenLinksMode.IN_APP, settings.openLinks)
        assertFalse(settings.desktopMode)
        assertFalse(settings.isDesktopModeActive)
    }

    @Test
    fun coreWebViewSettings_jsonRoundtripAndLegacyEmptyOpenLinks_preservesFields() {
        val custom = CoreWebViewSettings(
            dayNightMode = DayNightMode.NIGHT,
            allowDarkening = false,
            loadImages = false,
            userAgent = CoreWebViewSettings.USER_AGENT_DESKTOP,
            textZoom = 125,
            saveData = true,
            javascript = false,
            blockMalware = false,
            blockPopups = true,
            blockThirdPartyCookies = true,
            allowAppLaunches = false,
            allowAppInstalls = false,
            fullScreen = true,
            frameless = true,
            pullToRefresh = true,
            openLinks = OpenLinksMode.BROWSER,
        )

        val encoded = json.encodeToString(custom)
        assertTrue(encoded.contains("\"day_night_mode\":\"night\""))
        assertTrue(encoded.contains("\"allow_darkening\":false"))
        assertTrue(encoded.contains("\"load_images\":false"))
        assertTrue(encoded.contains("\"user_agent\":\"desktop\""))
        assertTrue(encoded.contains("\"text_zoom\":125"))
        assertTrue(encoded.contains("\"save_data\":true"))
        assertTrue(encoded.contains("\"javascript\":false"))
        assertTrue(encoded.contains("\"block_malware\":false"))
        assertTrue(encoded.contains("\"block_popups\":true"))
        assertTrue(encoded.contains("\"block_third_party_cookies\":true"))
        assertTrue(encoded.contains("\"allow_app_launches\":false"))
        assertTrue(encoded.contains("\"allow_app_installs\":false"))
        assertTrue(encoded.contains("\"full_screen\":true"))
        assertTrue(encoded.contains("\"frameless\":true"))
        assertTrue(encoded.contains("\"pull_to_refresh\":true"))
        assertTrue(encoded.contains("\"open_links\":\"browser\""))

        val decoded = json.decodeFromString<CoreWebViewSettings>(encoded)
        assertEquals(custom, decoded)

        val legacyDecoded = json.decodeFromString<CoreWebViewSettings>("""{"open_links":""}""")
        assertEquals(OpenLinksMode.IN_APP, legacyDecoded.openLinks)
        assertFalse(legacyDecoded.desktopMode)

        val browserDecoded = json.decodeFromString<CoreWebViewSettings>("""{"open_links":"browser"}""")
        assertEquals(OpenLinksMode.BROWSER, browserDecoded.openLinks)
    }

    @Test
    fun desktopMode_jsonEncoding_omitsDefaultFalseAndRoundtripsTrue() {
        val defaultEncoded = json.encodeToString(CoreWebViewSettings())
        assertFalse(defaultEncoded.contains("desktop_mode"))

        val enabled = CoreWebViewSettings(desktopMode = true)
        val enabledEncoded = json.encodeToString(enabled)
        assertTrue(enabledEncoded.contains("\"desktop_mode\":true"))
        assertEquals(enabled, json.decodeFromString<CoreWebViewSettings>(enabledEncoded))
    }

    @Test
    fun desktopMode_transitionsPreserveCustomUaMigrateLegacyDesktopAndClearOnSelect() {
        val customMobile = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0) Mobile Safari/604.1"
        val base = CoreWebViewSettings(userAgent = customMobile)
        assertFalse(base.desktopMode)
        assertFalse(base.isDesktopModeActive)

        // Toggle ON then OFF preserves custom UA verbatim
        val forcedDesktop = base.withDesktopMode(true)
        assertTrue(forcedDesktop.desktopMode)
        assertTrue(forcedDesktop.isDesktopModeActive)
        assertEquals(customMobile, forcedDesktop.userAgent)

        val restored = forcedDesktop.withDesktopMode(false)
        assertFalse(restored.desktopMode)
        assertFalse(restored.isDesktopModeActive)
        assertEquals(customMobile, restored.userAgent)

        // Legacy v1.0.0 userAgent="desktop" reports active and migrates to "mobile" on OFF
        val legacyDesktop = json.decodeFromString<CoreWebViewSettings>("""{"user_agent":"desktop"}""")
        assertFalse(legacyDesktop.desktopMode)
        assertTrue(legacyDesktop.isDesktopModeActive)
        val legacyOff = legacyDesktop.withDesktopMode(false)
        assertFalse(legacyOff.desktopMode)
        assertFalse(legacyOff.isDesktopModeActive)
        assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, legacyOff.userAgent)

        // Explicit selection clears desktopMode and sanitizes CRLF/control chars/blank
        val selected = forcedDesktop.withSelectedUserAgent("  Custom\r\nAgent/1.0  ")
        assertFalse(selected.desktopMode)
        assertEquals("Custom Agent/1.0", selected.userAgent)

        val controlSanitized = forcedDesktop.withSelectedUserAgent("  Custom\u0000\u0007Agent/2.0  ")
        assertFalse(controlSanitized.desktopMode)
        assertEquals("Custom Agent/2.0", controlSanitized.userAgent)

        val blankSelected = forcedDesktop.withSelectedUserAgent("  ")
        assertFalse(blankSelected.desktopMode)
        assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, blankSelected.userAgent)

        val controlOnlySelected = forcedDesktop.withSelectedUserAgent("\r\n\t\u0000")
        assertFalse(controlOnlySelected.desktopMode)
        assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, controlOnlySelected.userAgent)
    }

    @Test
    fun permissionsAndManifest_jsonRoundtrip_preservesValues() {
        val defaults = Permissions()
        assertEquals(PermissionState.UNKNOWN, defaults.location)
        assertEquals(PermissionState.UNKNOWN, defaults.files)
        assertEquals(PermissionState.UNKNOWN, defaults.cameraMic)

        val customPermissions = Permissions(
            location = PermissionState.GRANTED,
            files = PermissionState.DENIED,
            cameraMic = PermissionState.GRANTED,
        )
        val encodedPermissions = json.encodeToString(customPermissions)
        assertTrue(encodedPermissions.contains("\"camera_mic\""))
        assertEquals(customPermissions, json.decodeFromString<Permissions>(encodedPermissions))

        val scriptRef = UserScriptRef(fileName = "dark-mode.user.js")
        val encodedScriptRef = json.encodeToString(scriptRef)
        assertTrue(encodedScriptRef.contains("\"file_name\":\"dark-mode.user.js\""))
        assertEquals(scriptRef, json.decodeFromString<UserScriptRef>(encodedScriptRef))

        val manifest = LiteBoxManifest(
            manifestVersion = 5,
            key = "example.com-a1b2c3d4",
            name = "Example App",
            startUrl = "https://example.com/",
            sandbox = "sandbox.blue",
            themeColor = "#336699",
            displayOrder = 2,
            icons = listOf(ManifestIcon(src = "icon.png", sizes = "192x192", type = "image/png")),
            tags = listOf("News", "Tech"),
            display = "standalone",
            userScripts = setOf(scriptRef),
            settings = CoreWebViewSettings(dayNightMode = DayNightMode.DAY),
            permissions = customPermissions,
            bookmarks = listOf(ManifestEndpoint(name = "Home", url = "https://example.com/home", displayOrder = 0)),
            feeds = listOf(ManifestEndpoint(name = "RSS", url = "https://example.com/feed.xml", enabled = true)),
            monitors = listOf(ManifestEndpoint(name = "Main", url = "https://example.com/", selector = "main")),
            search = listOf(ManifestEndpoint(name = "Search", url = "https://example.com/search?q=%s")),
            share = listOf(ManifestEndpoint(name = "Share", url = "https://example.com/share?u=%s")),
        )

        val encodedManifest = json.encodeToString(manifest)
        assertTrue(encodedManifest.contains("\"manifest_version\":5"))
        assertTrue(encodedManifest.contains("\"start_url\":\"https://example.com/\""))
        assertTrue(encodedManifest.contains("\"theme_color\":\"#336699\""))
        assertTrue(encodedManifest.contains("\"display_order\":2"))
        assertTrue(encodedManifest.contains("\"user_scripts\""))
        assertEquals(manifest, json.decodeFromString<LiteBoxManifest>(encodedManifest))
    }

    @Test
    fun sslOverride_legacyJsonWithoutSandboxDefaultsToDefaultAndScopedRoundTrips() {
        val legacyJson = """{"host":"a.example","spki_sha256":"deadbeef","expires_at_ms":123}"""
        val decodedLegacy = json.decodeFromString<SslOverride>(legacyJson)
        assertEquals("a.example", decodedLegacy.host)
        assertEquals("deadbeef", decodedLegacy.spkiSha256)
        assertEquals(123L, decodedLegacy.expiresAtMs)
        assertEquals(Sandbox.DEFAULT.suffix, decodedLegacy.sandbox)
        assertEquals("", decodedLegacy.sandbox)

        val scoped = SslOverride(
            host = "a.example",
            spkiSha256 = "deadbeef",
            expiresAtMs = 123L,
            sandbox = Sandbox.RED.suffix,
        )
        val encodedScoped = json.encodeToString(scoped)
        assertTrue(encodedScoped.contains("\"sandbox\":\"sandbox.red\""))
        assertEquals(scoped, json.decodeFromString<SslOverride>(encodedScoped))
    }

    @Test
    fun liteBoxManifest_v6SandboxMetadataAndPolicies_serializesAndOmitsWhenNullOrEmpty() {
        val withMetadata = LiteBoxManifest(
            key = "work.example-1234",
            name = "Work",
            sandbox = Sandbox.BLUE.suffix,
            sandboxMetadata = ManifestSandboxMetadata(label = "Work", enabled = false),
        )
        val encodedWithMetadata = json.encodeToString(withMetadata)
        assertTrue(encodedWithMetadata.contains("\"manifest_version\":6"))
        assertTrue(encodedWithMetadata.contains("\"sandbox_metadata\":{\"label\":\"Work\",\"enabled\":false}"))
        assertEquals(withMetadata, json.decodeFromString<LiteBoxManifest>(encodedWithMetadata))

        val withoutMetadata = LiteBoxManifest(
            key = "work.example-1234",
            name = "Work",
            sandbox = Sandbox.BLUE.suffix,
            sandboxMetadata = null,
        )
        val encodedWithoutMetadata = json.encodeToString(withoutMetadata)
        assertTrue(encodedWithoutMetadata.contains("\"manifest_version\":6"))
        assertFalse(encodedWithoutMetadata.contains("sandbox_metadata"))
        assertFalse(encodedWithoutMetadata.contains("custom_sandbox_profile"))
        assertFalse(encodedWithoutMetadata.contains("sandbox_policy"))
        assertFalse(encodedWithoutMetadata.contains("sandbox_domain_rules"))
        assertEquals(withoutMetadata, json.decodeFromString<LiteBoxManifest>(encodedWithoutMetadata))

        val v6Full = LiteBoxManifest(
            key = "work.example-5678",
            name = "Work App",
            sandbox = "profile.work-1",
            customSandboxProfile = ManifestCustomSandboxProfile(
                profileId = "profile.work-1",
                displayName = "Work",
                colorHex = "#2979FF",
                enabled = true,
            ),
            sandboxPolicy = ManifestSandboxPolicy(
                proxyScheme = ProxyScheme.SOCKS5,
                proxyHost = "127.0.0.1",
                proxyPort = 9050,
                proxyBypassRules = listOf("<local>"),
                proxyReverseBypass = true,
                ephemeral = true,
                flagSecure = true,
                requireAuth = true,
                authTimeoutSec = 900,
                outboundMode = OutboundContainmentMode.ROUTE_EXTERNAL_BROWSER,
            ),
            sandboxDomainRules = listOf("corp.example.com", "*.corp.example.com"),
        )
        val encodedV6 = json.encodeToString(v6Full)
        assertTrue(encodedV6.contains("\"manifest_version\":6"))
        assertTrue(encodedV6.contains("\"custom_sandbox_profile\""))
        assertTrue(encodedV6.contains("\"sandbox_policy\""))
        assertTrue(encodedV6.contains("\"sandbox_domain_rules\""))
        assertEquals(v6Full, json.decodeFromString<LiteBoxManifest>(encodedV6))
        assertEquals(6, LiteBoxManifest.CURRENT_MANIFEST_VERSION)
        assertEquals(3, LiteBoxManifest.MIN_SUPPORTED_VERSION)
    }

    @Test
    fun liteBoxManifest_serializesOptionalFolderAndOmitsWhenNullWhileKeepingV6() {
        val withFolder = LiteBoxManifest(
            key = "social.example-1234",
            name = "Social App",
            folder = "Social",
        )
        val encodedWithFolder = json.encodeToString(withFolder)
        assertTrue(encodedWithFolder.contains("\"manifest_version\":6"))
        assertTrue(encodedWithFolder.contains("\"folder\":\"Social\""))
        assertEquals(withFolder, json.decodeFromString<LiteBoxManifest>(encodedWithFolder))

        val withoutFolder = LiteBoxManifest(
            key = "social.example-5678",
            name = "Loose App",
            folder = null,
        )
        val encodedWithoutFolder = json.encodeToString(withoutFolder)
        assertTrue(encodedWithoutFolder.contains("\"manifest_version\":6"))
        assertFalse(encodedWithoutFolder.contains("\"folder\""))
        assertEquals(withoutFolder, json.decodeFromString<LiteBoxManifest>(encodedWithoutFolder))
    }
}
