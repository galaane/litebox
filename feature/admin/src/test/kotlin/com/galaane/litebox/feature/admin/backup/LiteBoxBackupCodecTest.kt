package com.galaane.litebox.feature.admin.backup

import com.galaane.litebox.core.database.LiteAppExportBundle
import com.galaane.litebox.core.database.LiteAppRestoreBundle
import com.galaane.litebox.core.model.CoreWebViewSettings
import com.galaane.litebox.core.model.CustomSandboxProfile
import com.galaane.litebox.core.model.DayNightMode
import com.galaane.litebox.core.model.Endpoint
import com.galaane.litebox.core.model.EndpointRole
import com.galaane.litebox.core.model.LiteApp
import com.galaane.litebox.core.model.LiteAppValidators
import com.galaane.litebox.core.model.LiteBoxManifest
import com.galaane.litebox.core.model.ManifestCustomSandboxProfile
import com.galaane.litebox.core.model.ManifestSandboxMetadata
import com.galaane.litebox.core.model.ManifestSandboxPolicy
import com.galaane.litebox.core.model.OpenLinksMode
import com.galaane.litebox.core.model.OutboundContainmentMode
import com.galaane.litebox.core.model.PermissionState
import com.galaane.litebox.core.model.Permissions
import com.galaane.litebox.core.model.ProxyScheme
import com.galaane.litebox.core.model.Sandbox
import com.galaane.litebox.core.model.SandboxAuthTimeout
import com.galaane.litebox.core.model.SandboxDomainRule
import com.galaane.litebox.core.model.SandboxId
import com.galaane.litebox.core.model.SandboxMetadata
import com.galaane.litebox.core.model.SandboxPolicy
import com.galaane.litebox.core.model.SandboxProxyConfig
import com.galaane.litebox.core.model.UserScriptRef
import com.galaane.litebox.feature.admin.NamedArchivePayload
import com.galaane.litebox.feature.admin.ReadArchiveEntry
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.litebox_core.ArchiveExtractOptions
import uniffi.litebox_core.createLiteboxArchive
import uniffi.litebox_core.extractLiteboxArchive
import uniffi.litebox_core.generateLiteAppKey
import uniffi.litebox_core.sanitizeFilename

class LiteBoxBackupCodecTest {
    @Test
    fun isEncryptedLiteboxArchive_detectsMagicHeaderOnly() {
        val magicHeader = byteArrayOf(
            'L'.code.toByte(),
            'B'.code.toByte(),
            'E'.code.toByte(),
            'N'.code.toByte(),
            'C'.code.toByte(),
            '1'.code.toByte(),
            0,
            0,
        )

        assertTrue(LiteBoxBackupCodec.isEncryptedLiteboxArchive(magicHeader))
        assertTrue(LiteBoxBackupCodec.isEncryptedLiteboxArchive(magicHeader + byteArrayOf(1, 2, 3, 4)))

        assertFalse(LiteBoxBackupCodec.isEncryptedLiteboxArchive(byteArrayOf()))
        assertFalse(LiteBoxBackupCodec.isEncryptedLiteboxArchive(magicHeader.copyOfRange(0, 7)))
        assertFalse(
            LiteBoxBackupCodec.isEncryptedLiteboxArchive(
                "LBENC2\u0000\u0000".toByteArray(Charsets.US_ASCII),
            ),
        )
        assertFalse(LiteBoxBackupCodec.isEncryptedLiteboxArchive(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0, 0, 0, 0)))
    }

    @Test
    fun archiveGatewayDtoEquality_usesByteContentComparison() {
        val payloadA = NamedArchivePayload("app.litebox", byteArrayOf(1, 2, 3))
        val payloadB = NamedArchivePayload("app.litebox", byteArrayOf(1, 2, 3))
        val payloadC = NamedArchivePayload("app.litebox", byteArrayOf(1, 2, 4))
        assertEquals(payloadA, payloadB)
        assertEquals(payloadA.hashCode(), payloadB.hashCode())
        assertNotEquals(payloadA, payloadC)

        val readA = ReadArchiveEntry("app.litebox", byteArrayOf(4, 5, 6))
        val readB = ReadArchiveEntry("app.litebox", byteArrayOf(4, 5, 6))
        val readC = ReadArchiveEntry("other.litebox", byteArrayOf(4, 5, 6))
        assertEquals(readA, readB)
        assertEquals(readA.hashCode(), readB.hashCode())
        assertNotEquals(readA, readC)
    }

    @Test
    fun buildExportManifest_and_encodeManifestJson_emitV5SchemaAndFilterInvalidRefs() {
        val bundle = LiteAppExportBundle(
            liteApp = LiteApp(
                id = 42L,
                key = "news.example-12345678",
                name = "Example News",
                startUrl = "https://news.example/",
                sandbox = Sandbox.BLUE.suffix,
                themeColorHex = "#abc",
                displayOrder = 7L,
                settings = CoreWebViewSettings(
                    dayNightMode = DayNightMode.NIGHT,
                    openLinks = OpenLinksMode.BROWSER,
                ),
                permissions = Permissions(location = PermissionState.GRANTED),
            ),
            endpoints = listOf(
                Endpoint(
                    id = 1L,
                    liteAppKey = "news.example-12345678",
                    role = EndpointRole.BOOKMARK,
                    url = "https://news.example/saved",
                    enabled = true,
                    name = "Saved",
                    displayOrder = 0L,
                ),
                Endpoint(
                    id = 2L,
                    liteAppKey = "news.example-12345678",
                    role = EndpointRole.SEARCH,
                    url = "https://news.example/search?q=%s",
                    enabled = true,
                    name = "Search",
                ),
                Endpoint(
                    id = 3L,
                    liteAppKey = "news.example-12345678",
                    role = EndpointRole.FEED,
                    url = "https://news.example/rss.xml",
                    enabled = false,
                    name = "RSS",
                ),
                Endpoint(
                    id = 4L,
                    liteAppKey = "news.example-12345678",
                    role = EndpointRole.SHARE,
                    url = "https://news.example/share?u=%u&t=%t&s=%s",
                    enabled = true,
                    name = "Share",
                ),
                Endpoint(
                    id = 5L,
                    liteAppKey = "news.example-12345678",
                    role = EndpointRole.MONITOR,
                    url = "https://news.example/headlines",
                    enabled = true,
                    name = "Headlines",
                    selector = "article.top",
                ),
            ),
            tagNames = listOf("  News  ", "", "Bad\u0007Tag", "News", "Reading"),
            userScripts = listOf(
                UserScriptRef("night-reader.user.js"),
                UserScriptRef("../evil.user.js"),
                UserScriptRef("not-a-userscript.js"),
            ),
        )

        val manifest = LiteBoxBackupCodec.buildExportManifest(bundle)
        assertEquals(6, manifest.manifestVersion)
        assertTrue(manifest.icons.isEmpty())
        assertNull(manifest.displayOrder)
        assertNull(manifest.display)
        assertEquals("sandbox.blue", manifest.sandbox)
        assertEquals("#AABBCC", manifest.themeColor)
        assertEquals(listOf("News", "Reading"), manifest.tags)
        assertEquals(setOf(UserScriptRef("night-reader.user.js")), manifest.userScripts)
        assertEquals(1, manifest.bookmarks.size)
        assertEquals(1, manifest.search.size)
        assertEquals(1, manifest.feeds.size)
        assertEquals(1, manifest.share.size)
        assertEquals(1, manifest.monitors.size)
        assertEquals("article.top", manifest.monitors.single().selector)

        val defaultSandboxManifest = LiteBoxBackupCodec.buildExportManifest(
            bundle.copy(liteApp = bundle.liteApp.copy(sandbox = "")),
        )
        assertNull(defaultSandboxManifest.sandbox)

        val json = LiteBoxBackupCodec.encodeManifestJson(manifest)
        assertTrue(json.contains("\"manifest_version\": 6"))
        val topLevel = Json.parseToJsonElement(json).jsonObject
        assertEquals("6", topLevel["manifest_version"]?.jsonPrimitive?.content)
        assertFalse("display_order" in topLevel)
        assertFalse("display" in topLevel)
        assertFalse("icons" in topLevel)
        assertEquals(
            "0",
            topLevel["bookmarks"]?.jsonArray?.single()?.jsonObject?.get("display_order")?.jsonPrimitive?.content,
        )
        assertTrue(json.contains("night-reader.user.js"))
    }

    @Test
    fun buildExportFilename_sanitizesCaps128AndDeduplicatesCaseInsensitively() {
        val existing = mutableSetOf<String>()

        val first = LiteBoxBackupCodec.buildExportFilename(
            appName = "My: News / App.litebox",
            key = "news-1234",
            sanitizeFn = ::sanitizeFilename,
            existingNames = existing,
        )
        assertEquals("My News App.litebox", first)

        val second = LiteBoxBackupCodec.buildExportFilename(
            appName = "my: news / app",
            key = "news-5678",
            sanitizeFn = ::sanitizeFilename,
            existingNames = existing,
        )
        assertEquals("my news app-1.litebox", second)

        val keyFallback = LiteBoxBackupCodec.buildExportFilename(
            appName = "???",
            key = "fallback-key",
            sanitizeFn = ::sanitizeFilename,
            existingNames = existing,
        )
        assertEquals("fallback-key.litebox", keyFallback)

        val defaultFallback = LiteBoxBackupCodec.buildExportFilename(
            appName = "***",
            key = "///",
            sanitizeFn = ::sanitizeFilename,
            existingNames = existing,
        )
        assertEquals("liteapp.litebox", defaultFallback)

        val longName = "A".repeat(200)
        val longFirst = LiteBoxBackupCodec.buildExportFilename(
            appName = longName,
            key = "long-1",
            sanitizeFn = ::sanitizeFilename,
            existingNames = existing,
        )
        val longSecond = LiteBoxBackupCodec.buildExportFilename(
            appName = longName,
            key = "long-2",
            sanitizeFn = ::sanitizeFilename,
            existingNames = existing,
        )
        assertEquals(128, longFirst.length)
        assertEquals(128, longSecond.length)
        assertTrue(longFirst.endsWith(".litebox"))
        assertTrue(longSecond.endsWith("-1.litebox"))
    }

    @Test
    fun parseAndNormalizeRestoreManifest_supportsV3ToV6AndRejectsUnsafeInputs() {
        for (version in 3..6) {
            val validJson = """
                {
                  "manifest_version": $version,
                  "key": "example.com-abcdef12",
                  "name": "  Example App  ",
                  "start_url": "https://Example.COM/app",
                  "sandbox": "sandbox.teal",
                  "theme_color": "#0af"
                }
            """.trimIndent()
            val parsed = LiteBoxBackupCodec.parseAndNormalizeRestoreManifest(validJson).getOrThrow()
            assertEquals("example.com-abcdef12", parsed.bundle.liteApp.key)
            assertEquals("Example App", parsed.bundle.liteApp.name)
            assertEquals("https://example.com/app", parsed.bundle.liteApp.startUrl)
            assertEquals("sandbox.teal", parsed.bundle.liteApp.sandbox)
            assertEquals("#00AAFF", parsed.bundle.liteApp.themeColorHex)
        }

        val rejectedManifests = listOf(
            "",
            "{bad json",
            """{"name":"Missing Version","key":"k1","start_url":"https://example.com/"}""",
            """{"manifest_version":2,"key":"k1","name":"V2","start_url":"https://example.com/"}""",
            """{"manifest_version":7,"key":"k1","name":"V7","start_url":"https://example.com/"}""",
            """{"manifest_version":5,"key":"DEFAULT","name":"Default","start_url":"https://example.com/"}""",
            """{"manifest_version":5,"key":"default","name":"Default","start_url":"https://example.com/"}""",
            """{"manifest_version":5,"key":"../escape","name":"Bad Key","start_url":"https://example.com/"}""",
            """{"manifest_version":5,"key":".hidden","name":"Dot Key","start_url":"https://example.com/"}""",
            """{"manifest_version":5,"key":"a/b","name":"Slash Key","start_url":"https://example.com/"}""",
            """{"manifest_version":5,"key":"k1","name":"   ","start_url":"https://example.com/"}""",
            """{"manifest_version":5,"key":"k1","name":"Bad Url","start_url":"javascript:alert(1)"}""",
            """{"manifest_version":5,"key":"k1","name":"UserInfo","start_url":"https://u:p@example.com/"}""",
        )

        rejectedManifests.forEach { json ->
            assertTrue(
                "Expected manifest to be rejected: $json",
                LiteBoxBackupCodec.parseAndNormalizeRestoreManifest(json).isFailure,
            )
        }
    }

    @Test
    fun parseAndNormalizeRestoreManifest_normalizesRoleEndpointsAndTracksCounts() {
        val json = """
            {
              "manifest_version": 5,
              "key": "portal-11223344",
              "name": "Portal",
              "start_url": "https://portal.example/",
              "tags": ["News", "  ", "Bad\u0007Tag", "news", "Tech"],
              "user_scripts": [
                {"file_name": "reader.user.js"},
                {"file_name": "../evil.user.js"},
                {"file_name": "plain.js"}
              ],
              "bookmarks": [
                {"name": "Legacy HTTP", "url": "http://portal.example/docs", "selector": "ignored"},
                {"name": "Evil JS", "url": "javascript:alert(1)"}
              ],
              "search": [
                {"name": "Search HTTP", "url": "http://portal.example/search?q=%s"},
                {"name": "Bad Host", "url": "https://%s.portal.example/q"}
              ],
              "share": [
                {"name": "Share", "url": "https://portal.example/share?u=%u&t=%t&s=%s"},
                {"name": "Evil Content", "url": "content://com.galaane.litebox/%u"}
              ],
              "feeds": [
                {"name": "HTTPS Feed", "url": "https://portal.example/rss.xml"},
                {"name": "Loopback Feed", "url": "http://127.0.0.1:8080/rss.xml"},
                {"name": "Insecure External Feed", "url": "http://portal.example/rss.xml"}
              ],
              "monitors": [
                {"name": "Main", "url": "https://portal.example/news", "selector": "main > article"},
                {"name": "Insecure External Monitor", "url": "http://portal.example/news"}
              ]
            }
        """.trimIndent()

        val parsed = LiteBoxBackupCodec.parseAndNormalizeRestoreManifest(json).getOrThrow()
        assertEquals(5, parsed.rawTagCount)
        assertEquals(listOf("News", "Tech"), parsed.bundle.tagNames)
        assertEquals(listOf(UserScriptRef("reader.user.js")), parsed.bundle.userScripts)
        assertEquals(5, parsed.skippedEndpointCount)

        val endpoints = parsed.bundle.endpoints
        assertEquals(6, endpoints.size)

        val bookmark = endpoints.first { it.role == EndpointRole.BOOKMARK }
        assertEquals("http://portal.example/docs", bookmark.url)
        assertNull(bookmark.selector)

        val search = endpoints.first { it.role == EndpointRole.SEARCH }
        assertEquals("http://portal.example/search?q=%s", search.url)

        val share = endpoints.first { it.role == EndpointRole.SHARE }
        assertEquals("https://portal.example/share?u=%u&t=%t&s=%s", share.url)

        val feeds = endpoints.filter { it.role == EndpointRole.FEED }.map { it.url }
        assertEquals(
            listOf("https://portal.example/rss.xml", "http://127.0.0.1:8080/rss.xml"),
            feeds,
        )

        val monitor = endpoints.first { it.role == EndpointRole.MONITOR }
        assertEquals("https://portal.example/news", monitor.url)
        assertEquals("main > article", monitor.selector)
    }

    @Test
    fun allocateCopyBundle_generatesUniqueKeyNonRedundantCopyNameAndRebindsEndpoints() {
        val base = LiteAppRestoreBundle(
            liteApp = LiteApp(
                id = 99L,
                key = "example.com-abcd1234",
                name = "Example",
                startUrl = "https://example.com/",
                displayOrder = 4L,
            ),
            endpoints = listOf(
                Endpoint(
                    id = 11L,
                    liteAppKey = "example.com-abcd1234",
                    role = EndpointRole.BOOKMARK,
                    url = "https://example.com/a",
                    name = "A",
                ),
            ),
            tagNames = listOf("News"),
            userScripts = listOf(UserScriptRef("dark.user.js")),
        )

        val existingKeys = mutableSetOf("EXAMPLE.COM-ABCD1234", "fixed-key")
        val copy1 = LiteBoxBackupCodec.allocateCopyBundle(
            source = base,
            existingKeys = existingKeys,
            keyGenerator = { "FIXED-KEY" },
        )
        assertEquals("fixed-key-2", copy1.liteApp.key)
        assertEquals("Example (Copy)", copy1.liteApp.name)
        assertEquals(0L, copy1.liteApp.id)
        assertNull(copy1.liteApp.displayOrder)
        assertEquals(0L, copy1.endpoints.single().id)
        assertEquals("fixed-key-2", copy1.endpoints.single().liteAppKey)
        assertTrue(LiteAppValidators.isValidStorageKey(copy1.liteApp.key))

        val copy2 = LiteBoxBackupCodec.allocateCopyBundle(
            source = copy1,
            existingKeys = existingKeys,
            keyGenerator = { "fixed-key" },
        )
        assertEquals("fixed-key-3", copy2.liteApp.key)
        assertEquals("Example (Copy 2)", copy2.liteApp.name)

        val copy3 = LiteBoxBackupCodec.allocateCopyBundle(
            source = copy2,
            existingKeys = existingKeys,
            keyGenerator = { "a".repeat(128) },
        )
        assertTrue(LiteAppValidators.isValidStorageKey(copy3.liteApp.key))
        assertEquals("Example (Copy 3)", copy3.liteApp.name)
    }

    @Test
    fun rustArchiveRoundTrip_plainAndEncryptedManifest_roundTripsThroughHostRustAndCodec() = runTest {
        val iconPng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3)
        val exportBundle = LiteAppExportBundle(
            liteApp = LiteApp(
                key = "example.com-deadbeef",
                name = "Example Portal",
                startUrl = "https://example.com/home",
                sandbox = Sandbox.PURPLE.suffix,
                themeColorHex = "#336699",
                settings = CoreWebViewSettings(
                    dayNightMode = DayNightMode.DAY,
                    textZoom = 120,
                    openLinks = OpenLinksMode.BROWSER,
                ),
                permissions = Permissions(
                    location = PermissionState.GRANTED,
                    files = PermissionState.DENIED,
                ),
            ),
            endpoints = listOf(
                Endpoint(
                    liteAppKey = "example.com-deadbeef",
                    role = EndpointRole.BOOKMARK,
                    url = "https://example.com/docs",
                    name = "Docs",
                    displayOrder = 0L,
                ),
                Endpoint(
                    liteAppKey = "example.com-deadbeef",
                    role = EndpointRole.SEARCH,
                    url = "https://example.com/search?q=%s",
                    name = "Search",
                ),
                Endpoint(
                    liteAppKey = "example.com-deadbeef",
                    role = EndpointRole.SHARE,
                    url = "https://example.com/share?u=%u&t=%t&s=%s",
                    name = "Share",
                ),
                Endpoint(
                    liteAppKey = "example.com-deadbeef",
                    role = EndpointRole.FEED,
                    url = "https://example.com/feed.xml",
                    name = "Feed",
                ),
                Endpoint(
                    liteAppKey = "example.com-deadbeef",
                    role = EndpointRole.MONITOR,
                    url = "https://example.com/updates",
                    name = "Updates",
                    selector = "div.changelog",
                ),
            ),
            tagNames = listOf("Work", "Docs"),
            userScripts = listOf(UserScriptRef("helper.user.js")),
        )

        val manifestJson = LiteBoxBackupCodec.encodeManifestJson(
            LiteBoxBackupCodec.buildExportManifest(exportBundle),
        )

        val plainArchive = createLiteboxArchive(manifestJson, iconPng, null)
        assertFalse(LiteBoxBackupCodec.isEncryptedLiteboxArchive(plainArchive))

        val encryptedArchive = createLiteboxArchive(manifestJson, iconPng, "correct-horse-passphrase")
        assertTrue(LiteBoxBackupCodec.isEncryptedLiteboxArchive(encryptedArchive))

        val extracted = extractLiteboxArchive(
            encryptedArchive,
            ArchiveExtractOptions(
                passphrase = "correct-horse-passphrase",
                maxEntries = 64u,
                maxUncompressedBytes = 16_777_216uL,
            ),
        )
        assertArrayEquals(iconPng, extracted.iconPngBytes)

        val restored = LiteBoxBackupCodec.parseAndNormalizeRestoreManifest(extracted.manifestJson).getOrThrow()
        assertEquals(0, restored.skippedEndpointCount)
        assertEquals(exportBundle.liteApp.key, restored.bundle.liteApp.key)
        assertEquals(exportBundle.liteApp.name, restored.bundle.liteApp.name)
        assertEquals(exportBundle.liteApp.startUrl, restored.bundle.liteApp.startUrl)
        assertEquals(Sandbox.PURPLE.suffix, restored.bundle.liteApp.sandbox)
        assertEquals("#336699", restored.bundle.liteApp.themeColorHex)
        assertEquals(exportBundle.liteApp.settings, restored.bundle.liteApp.settings)
        assertEquals(exportBundle.liteApp.permissions, restored.bundle.liteApp.permissions)
        assertEquals(exportBundle.tagNames, restored.bundle.tagNames)
        assertEquals(exportBundle.userScripts, restored.bundle.userScripts)
        assertEquals(5, restored.bundle.endpoints.size)

        // Also exercise real host generateLiteAppKey via allocateCopyBundle
        val copied = LiteBoxBackupCodec.allocateCopyBundle(
            source = restored.bundle,
            existingKeys = mutableSetOf(restored.bundle.liteApp.key),
            keyGenerator = ::generateLiteAppKey,
        )
        assertTrue(copied.liteApp.key.startsWith("example.com-"))
        assertNotEquals(restored.bundle.liteApp.key, copied.liteApp.key)
        assertEquals("Example Portal (Copy)", copied.liteApp.name)
    }

    @Test
    fun buildExportManifest_and_parseAndNormalizeRestoreManifest_handleV5SandboxMetadataSafely() {
        val coloredBundle = LiteAppExportBundle(
            liteApp = LiteApp(
                key = "work-12345678",
                name = "Work App",
                startUrl = "https://work.example/",
                sandbox = Sandbox.BLUE.suffix,
            ),
            endpoints = emptyList(),
            tagNames = emptyList(),
            userScripts = emptyList(),
            sandboxMetadata = SandboxMetadata(
                sandbox = Sandbox.BLUE,
                label = "  Work  ",
                enabled = false,
            ),
        )
        val coloredManifest = LiteBoxBackupCodec.buildExportManifest(coloredBundle)
        assertEquals(6, coloredManifest.manifestVersion)
        assertEquals(ManifestSandboxMetadata(label = "Work", enabled = false), coloredManifest.sandboxMetadata)
        val coloredJson = LiteBoxBackupCodec.encodeManifestJson(coloredManifest)
        assertTrue(coloredJson.contains("\"manifest_version\": 6"))
        assertTrue(coloredJson.contains("\"sandbox_metadata\""))

        // Default label + enabled=true omits sandbox_metadata; DEFAULT/INCOGNITO omits sandbox_metadata
        val defaultColoredManifest = LiteBoxBackupCodec.buildExportManifest(
            coloredBundle.copy(
                sandboxMetadata = SandboxMetadata(sandbox = Sandbox.BLUE, label = "   ", enabled = true),
            ),
        )
        assertNull(defaultColoredManifest.sandboxMetadata)
        assertFalse(LiteBoxBackupCodec.encodeManifestJson(defaultColoredManifest).contains("\"sandbox_metadata\""))

        val defaultSandboxManifest = LiteBoxBackupCodec.buildExportManifest(
            coloredBundle.copy(
                liteApp = coloredBundle.liteApp.copy(sandbox = ""),
                sandboxMetadata = SandboxMetadata(sandbox = Sandbox.DEFAULT, label = "Default", enabled = false),
            ),
        )
        assertNull(defaultSandboxManifest.sandboxMetadata)

        // Restore valid v5 sandbox_metadata
        val restoredColored = LiteBoxBackupCodec.parseAndNormalizeRestoreManifest(coloredJson).getOrThrow()
        assertEquals(
            SandboxMetadata(sandbox = Sandbox.BLUE, label = "Work", enabled = false),
            restoredColored.bundle.sandboxMetadata,
        )

        // allocateCopyBundle preserves sandboxMetadata
        val copied = LiteBoxBackupCodec.allocateCopyBundle(
            source = restoredColored.bundle,
            existingKeys = mutableSetOf(restoredColored.bundle.liteApp.key),
            keyGenerator = { "work-copy" },
        )
        assertEquals(restoredColored.bundle.sandboxMetadata, copied.sandboxMetadata)

        // v3..v5 without sandbox_metadata -> sandboxMetadata == null
        val noMetadataJson = """
            {
              "manifest_version": 5,
              "key": "nometa-1234",
              "name": "No Meta",
              "start_url": "https://nometa.example/",
              "sandbox": "sandbox.teal"
            }
        """.trimIndent()
        assertNull(LiteBoxBackupCodec.parseAndNormalizeRestoreManifest(noMetadataJson).getOrThrow().bundle.sandboxMetadata)

        // Too-long / invalid label is silently dropped without failing Lite-App restore
        val tooLongLabelJson = """
            {
              "manifest_version": 5,
              "key": "longlabel-1234",
              "name": "Long Label",
              "start_url": "https://longlabel.example/",
              "sandbox": "sandbox.red",
              "sandbox_metadata": {
                "label": "${"X".repeat(33)}",
                "enabled": false
              }
            }
        """.trimIndent()
        val restoredTooLong = LiteBoxBackupCodec.parseAndNormalizeRestoreManifest(tooLongLabelJson).getOrThrow()
        assertEquals(
            SandboxMetadata(sandbox = Sandbox.RED, label = null, enabled = false),
            restoredTooLong.bundle.sandboxMetadata,
        )

        // sandbox_metadata ignored for DEFAULT and INCOGNITO
        val defaultWithMetaJson = """
            {
              "manifest_version": 5,
              "key": "defmeta-1234",
              "name": "Default Meta",
              "start_url": "https://defmeta.example/",
              "sandbox": "",
              "sandbox_metadata": { "label": "Ignored", "enabled": false }
            }
        """.trimIndent()
        assertNull(LiteBoxBackupCodec.parseAndNormalizeRestoreManifest(defaultWithMetaJson).getOrThrow().bundle.sandboxMetadata)

        val incognitoWithMetaJson = """
            {
              "manifest_version": 5,
              "key": "incmeta-1234",
              "name": "Incognito Meta",
              "start_url": "https://incmeta.example/",
              "sandbox": "incognito",
              "sandbox_metadata": { "label": "Ignored", "enabled": false }
            }
        """.trimIndent()
        assertNull(LiteBoxBackupCodec.parseAndNormalizeRestoreManifest(incognitoWithMetaJson).getOrThrow().bundle.sandboxMetadata)
    }

    @Test
    fun buildExportManifest_and_parseAndNormalizeRestoreManifest_roundTripV6PoliciesCustomProfileAndRules() {
        val workProfileId = "profile.work"
        val workSandboxId = SandboxId.CustomProfile(workProfileId)
        val customProfileBundle = LiteAppExportBundle(
            liteApp = LiteApp(
                key = "work-portal-1234",
                name = "Work Portal",
                startUrl = "https://portal.work.example/",
                sandbox = workProfileId,
            ),
            endpoints = emptyList(),
            tagNames = emptyList(),
            userScripts = emptyList(),
            customSandboxProfile = CustomSandboxProfile(
                profileId = workProfileId,
                displayName = "Work Container",
                colorHex = "#2979ff",
                enabled = true,
            ),
            sandboxPolicy = SandboxPolicy(
                sandboxId = workSandboxId,
                proxy = SandboxProxyConfig(
                    scheme = ProxyScheme.SOCKS5,
                    host = "127.0.0.1",
                    port = 9050,
                ),
                ephemeral = true,
                flagSecure = true,
                requireAuth = true,
                authTimeout = SandboxAuthTimeout.ONE_MINUTE,
                outboundMode = OutboundContainmentMode.ROUTE_TO_INCOGNITO,
            ),
            sandboxDomainRules = listOf(
                SandboxDomainRule(hostPattern = "portal.work.example", sandboxId = workSandboxId, enabled = true),
                SandboxDomainRule(hostPattern = "*.work.example", sandboxId = workSandboxId, enabled = true),
                SandboxDomainRule(hostPattern = "disabled.work.example", sandboxId = workSandboxId, enabled = false),
            ),
        )
        val customManifest = LiteBoxBackupCodec.buildExportManifest(customProfileBundle)
        assertEquals(6, customManifest.manifestVersion)
        assertEquals(
            ManifestCustomSandboxProfile(
                profileId = workProfileId,
                displayName = "Work Container",
                colorHex = "#2979FF",
                enabled = true,
            ),
            customManifest.customSandboxProfile,
        )
        // CustomProfile does not support per-sandbox proxy; proxy fields must be stripped in exported policy
        assertNull(customManifest.sandboxPolicy?.proxyHost)
        assertNull(customManifest.sandboxPolicy?.proxyScheme)
        assertTrue(customManifest.sandboxPolicy?.ephemeral == true)
        assertTrue(customManifest.sandboxPolicy?.flagSecure == true)
        assertTrue(customManifest.sandboxPolicy?.requireAuth == true)
        assertEquals(60, customManifest.sandboxPolicy?.authTimeoutSec)
        assertEquals(OutboundContainmentMode.ROUTE_TO_INCOGNITO, customManifest.sandboxPolicy?.outboundMode)
        assertEquals(listOf("portal.work.example", "*.work.example"), customManifest.sandboxDomainRules)

        val customJson = LiteBoxBackupCodec.encodeManifestJson(customManifest)
        val restoredCustom = LiteBoxBackupCodec.parseAndNormalizeRestoreManifest(customJson).getOrThrow()
        assertEquals(workProfileId, restoredCustom.bundle.liteApp.sandbox)
        assertEquals("Work Container", restoredCustom.bundle.customSandboxProfile?.displayName)
        assertEquals("#2979FF", restoredCustom.bundle.customSandboxProfile?.colorHex)
        assertNull(restoredCustom.bundle.sandboxPolicy?.proxy)
        assertTrue(restoredCustom.bundle.sandboxPolicy?.flagSecure == true)
        assertEquals(SandboxAuthTimeout.ONE_MINUTE, restoredCustom.bundle.sandboxPolicy?.authTimeout)
        assertEquals(
            listOf("portal.work.example", "*.work.example"),
            restoredCustom.bundle.sandboxDomainRules.map { it.hostPattern },
        )

        // Colored sandbox v6 manifest preserves proxy and domain rules through full Rust archive round-trip
        val blueId = SandboxId.BuiltIn(Sandbox.BLUE)
        val blueBundle = LiteAppExportBundle(
            liteApp = LiteApp(
                key = "blue-app-1234",
                name = "Blue App",
                startUrl = "https://blue.example/",
                sandbox = Sandbox.BLUE.suffix,
            ),
            endpoints = emptyList(),
            tagNames = emptyList(),
            userScripts = emptyList(),
            sandboxPolicy = SandboxPolicy(
                sandboxId = blueId,
                proxy = SandboxProxyConfig(
                    scheme = ProxyScheme.HTTPS,
                    host = "proxy.example.com",
                    port = 8443,
                    bypassRules = listOf("<local>", "*.internal.example"),
                    reverseBypass = true,
                ),
                flagSecure = true,
                outboundMode = OutboundContainmentMode.BLOCK,
            ),
            sandboxDomainRules = listOf(
                SandboxDomainRule(hostPattern = "*.blue.example", sandboxId = blueId, enabled = true),
            ),
        )
        val blueManifestJson = LiteBoxBackupCodec.encodeManifestJson(
            LiteBoxBackupCodec.buildExportManifest(blueBundle),
        )
        val blueArchive = createLiteboxArchive(blueManifestJson, null, null)
        val blueExtracted = extractLiteboxArchive(
            blueArchive,
            ArchiveExtractOptions(passphrase = null, maxEntries = 64u, maxUncompressedBytes = 16_777_216uL),
        )
        val blueRestored = LiteBoxBackupCodec.parseAndNormalizeRestoreManifest(blueExtracted.manifestJson).getOrThrow()
        assertEquals(ProxyScheme.HTTPS, blueRestored.bundle.sandboxPolicy?.proxy?.scheme)
        assertEquals("proxy.example.com", blueRestored.bundle.sandboxPolicy?.proxy?.host)
        assertEquals(8443, blueRestored.bundle.sandboxPolicy?.proxy?.port)
        assertEquals(listOf("<local>", "*.internal.example"), blueRestored.bundle.sandboxPolicy?.proxy?.bypassRules)
        assertTrue(blueRestored.bundle.sandboxPolicy?.proxy?.reverseBypass == true)
        assertEquals(OutboundContainmentMode.BLOCK, blueRestored.bundle.sandboxPolicy?.outboundMode)
        assertEquals(listOf("*.blue.example"), blueRestored.bundle.sandboxDomainRules.map { it.hostPattern })

        // Restore strips invalid credentialed proxy host while preserving valid non-proxy fields
        val tamperedProxyJson = """
            {
              "manifest_version": 6,
              "key": "tampered-1234",
              "name": "Tampered",
              "start_url": "https://tampered.example/",
              "sandbox": "incognito",
              "sandbox_policy": {
                "proxy_scheme": "HTTP",
                "proxy_host": "user:secret@proxy.example.com",
                "proxy_port": 8080,
                "ephemeral": false,
                "flag_secure": true
              }
            }
        """.trimIndent()
        val restoredTampered = LiteBoxBackupCodec.parseAndNormalizeRestoreManifest(tamperedProxyJson).getOrThrow()
        assertNull(restoredTampered.bundle.sandboxPolicy?.proxy)
        assertTrue(restoredTampered.bundle.sandboxPolicy?.ephemeral == true)
        assertTrue(restoredTampered.bundle.sandboxPolicy?.flagSecure == true)
    }

    @Test
    fun parseAndNormalizeRestoreManifest_toleratesExplicitNullsUnknownEnumsPartialProfilesAndCorruptItems() {
        for (version in 3..6) {
            val nullsJson = """
                {
                  "manifest_version": $version,
                  "key": "nulls-app-$version",
                  "name": "Nulls App $version",
                  "start_url": "https://nulls.example/",
                  "sandbox": null,
                  "theme_color": null,
                  "display_order": null,
                  "icons": null,
                  "tags": null,
                  "display": null,
                  "user_scripts": null,
                  "settings": null,
                  "permissions": null,
                  "bookmarks": null,
                  "feeds": null,
                  "monitors": null,
                  "search": null,
                  "share": null,
                  "sandbox_metadata": null,
                  "custom_sandbox_profile": null,
                  "sandbox_policy": null,
                  "sandbox_domain_rules": null
                }
            """.trimIndent()
            val parsedNulls = LiteBoxBackupCodec.parseAndNormalizeRestoreManifest(nullsJson)
            assertTrue("Expected v$version explicit-nulls manifest to decode", parsedNulls.isSuccess)
            val result = parsedNulls.getOrThrow()
            assertEquals(CoreWebViewSettings(), result.bundle.liteApp.settings)
            assertEquals(Permissions(), result.bundle.liteApp.permissions)
            assertTrue(result.bundle.endpoints.isEmpty())
            assertTrue(result.bundle.tagNames.isEmpty())
            assertEquals(0, result.rawTagCount)
            assertEquals(0, result.skippedEndpointCount)
            assertNull(result.bundle.sandboxMetadata)
            assertNull(result.bundle.customSandboxProfile)
            assertNull(result.bundle.sandboxPolicy)
        }

        val tolerantV6Json = """
            {
              "manifest_version": 6,
              "key": "tolerant-v6-1234",
              "name": "Tolerant V6",
              "start_url": "https://tolerant.example/",
              "sandbox": "profile.work",
              "settings": {
                "day_night_mode": "night",
                "open_links": "FUTURE_MODE",
                "text_zoom": 125
              },
              "permissions": {
                "location": "FUTURE_PERM",
                "files": "GRANTED"
              },
              "custom_sandbox_profile": {
                "profile_id": "profile.work",
                "display_name": null
              },
              "sandbox_policy": {
                "proxy_scheme": "QUIC",
                "proxy_host": "proxy.example.com",
                "proxy_port": 8443,
                "outbound_mode": "FUTURE_CONTAINMENT",
                "flag_secure": true
              },
              "icons": [
                { "src": "icon.png", "sizes": "192x192" },
                null,
                "corrupt-icon"
              ],
              "tags": [
                "News",
                null,
                123,
                { "bad": true },
                "Tech"
              ],
              "user_scripts": [
                { "file_name": "reader.user.js" },
                null,
                42,
                { "file_name": null }
              ],
              "bookmarks": [
                { "name": "Good Bookmark", "url": "https://tolerant.example/good" },
                null,
                99,
                { "name": "Malformed Url Type", "url": 12345 },
                { "name": "Unsafe JS", "url": "javascript:alert(1)" }
              ],
              "sandbox_domain_rules": [
                "tolerant.example",
                null,
                77
              ]
            }
        """.trimIndent()

        val tolerantResult = LiteBoxBackupCodec.parseAndNormalizeRestoreManifest(tolerantV6Json)
        assertTrue("Expected tolerant v6 manifest to succeed", tolerantResult.isSuccess)
        val parsed = tolerantResult.getOrThrow()

        assertEquals(DayNightMode.NIGHT, parsed.bundle.liteApp.settings.dayNightMode)
        assertEquals(OpenLinksMode.IN_APP, parsed.bundle.liteApp.settings.openLinks)
        assertEquals(125, parsed.bundle.liteApp.settings.textZoom)
        assertEquals(PermissionState.UNKNOWN, parsed.bundle.liteApp.permissions.location)
        assertEquals(PermissionState.GRANTED, parsed.bundle.liteApp.permissions.files)
        assertNull(parsed.bundle.customSandboxProfile)
        assertNull(parsed.bundle.sandboxPolicy?.proxy)
        assertTrue(parsed.bundle.sandboxPolicy?.flagSecure == true)
        assertEquals(OutboundContainmentMode.ALLOW_ALL, parsed.bundle.sandboxPolicy?.outboundMode)
        assertEquals(5, parsed.rawTagCount)
        assertEquals(listOf("News", "Tech"), parsed.bundle.tagNames)
        assertEquals(listOf(UserScriptRef("reader.user.js")), parsed.bundle.userScripts)
        assertEquals(4, parsed.skippedEndpointCount)
        assertEquals(1, parsed.bundle.endpoints.size)
        assertEquals("https://tolerant.example/good", parsed.bundle.endpoints.single().url)
        assertEquals(listOf("tolerant.example"), parsed.bundle.sandboxDomainRules.map { it.hostPattern })

        // Non-object settings/permissions/sandbox_metadata fall back to defaults/null
        val nonObjectSectionsJson = """
            {
              "manifest_version": 5,
              "key": "nonobj-1234",
              "name": "NonObj",
              "start_url": "https://nonobj.example/",
              "sandbox": "sandbox.blue",
              "settings": "corrupt-string",
              "permissions": 42,
              "sandbox_metadata": ["not", "an", "object"],
              "custom_sandbox_profile": {
                "profile_id": "profile.work",
                "display_name": "Missing Color"
              }
            }
        """.trimIndent()
        val nonObjParsed = LiteBoxBackupCodec.parseAndNormalizeRestoreManifest(nonObjectSectionsJson).getOrThrow()
        assertEquals(CoreWebViewSettings(), nonObjParsed.bundle.liteApp.settings)
        assertEquals(Permissions(), nonObjParsed.bundle.liteApp.permissions)
        assertNull(nonObjParsed.bundle.sandboxMetadata)
        assertNull(nonObjParsed.bundle.customSandboxProfile)

        // Required identity fields remain strictly validated
        val stillRejected = listOf(
            """{"manifest_version":6,"key":null,"name":"App","start_url":"https://a.example/"}""",
            """{"manifest_version":6,"key":123,"name":"App","start_url":"https://a.example/"}""",
            """{"manifest_version":6,"key":"k1","name":null,"start_url":"https://a.example/"}""",
            """{"manifest_version":6,"key":"k1","name":123,"start_url":"https://a.example/"}""",
            """{"manifest_version":6,"key":"k1","name":"App","start_url":null}""",
            """{"manifest_version":6,"key":"k1","name":"App","start_url":123}""",
            """{"manifest_version":99,"key":"k1","name":"App","start_url":"https://a.example/"}""",
        )
        stillRejected.forEach { badJson ->
            assertTrue(
                "Expected invalid identity manifest to fail: $badJson",
                LiteBoxBackupCodec.parseAndNormalizeRestoreManifest(badJson).isFailure,
            )
        }
    }

    @Test
    fun backupExportAndRestore_preservesTagsUpTo64CharsAndDropsOver64() {
        val tag40 = "a".repeat(40)
        val tag41 = "b".repeat(41)
        val tag64 = "c".repeat(64)
        val tag65 = "d".repeat(65)

        val bundle = LiteAppExportBundle(
            liteApp = LiteApp(
                id = 99L,
                key = "tags64.example-1234",
                name = "Tags App",
                startUrl = "https://tags.example/",
                sandbox = null,
                themeColorHex = null,
                displayOrder = 1L,
                settings = CoreWebViewSettings(),
                permissions = Permissions(),
            ),
            endpoints = emptyList(),
            tagNames = listOf(tag40, "  $tag41  ", tag64, tag65),
            userScripts = emptyList(),
        )

        val exportedManifest = LiteBoxBackupCodec.buildExportManifest(bundle)
        assertEquals(listOf(tag40, tag41, tag64), exportedManifest.tags)

        val manifestJson = LiteBoxBackupCodec.encodeManifestJson(exportedManifest)
        val withTooLongTagJson = manifestJson.replace(
            """"$tag64"""",
            """"$tag64", "$tag65"""",
        )
        val restored = LiteBoxBackupCodec.parseAndNormalizeRestoreManifest(withTooLongTagJson).getOrThrow()
        assertEquals(4, restored.rawTagCount)
        assertEquals(listOf(tag40, tag41, tag64), restored.bundle.tagNames)
    }

    @Test
    fun buildExportManifest_includesNormalizedFolderWhenPresentAndOmitsWhenNullOrInvalid() {
        val baseBundle = LiteAppExportBundle(
            liteApp = LiteApp(
                id = 10L,
                key = "ig.example-1234",
                name = "IG",
                startUrl = "https://ig.example/",
                settings = CoreWebViewSettings(),
                permissions = Permissions(),
            ),
            endpoints = emptyList(),
            tagNames = emptyList(),
            userScripts = emptyList(),
        )

        val withFolder = LiteBoxBackupCodec.buildExportManifest(baseBundle.copy(folderName = "  Social  "))
        assertEquals(6, withFolder.manifestVersion)
        assertEquals("Social", withFolder.folder)
        val withFolderJson = LiteBoxBackupCodec.encodeManifestJson(withFolder)
        assertTrue(withFolderJson.contains(""""manifest_version": 6"""))
        assertTrue(withFolderJson.contains(""""folder": "Social""""))

        val withoutFolder = LiteBoxBackupCodec.buildExportManifest(baseBundle.copy(folderName = null))
        assertNull(withoutFolder.folder)
        assertFalse(LiteBoxBackupCodec.encodeManifestJson(withoutFolder).contains(""""folder""""))

        val invalidFolder = LiteBoxBackupCodec.buildExportManifest(baseBundle.copy(folderName = "a".repeat(41)))
        assertNull(invalidFolder.folder)
        assertFalse(LiteBoxBackupCodec.encodeManifestJson(invalidFolder).contains(""""folder""""))
    }

    @Test
    fun parseAndNormalizeRestoreManifest_decodesValidFolderAndSafelyDropsInvalidOrNonStringValues() {
        for (version in 3..6) {
            val validJson = """
                {
                  "manifest_version": $version,
                  "key": "ig-v$version",
                  "name": "IG",
                  "start_url": "https://ig.example/",
                  "folder": "  Social  "
                }
            """.trimIndent()
            val parsed = LiteBoxBackupCodec.parseAndNormalizeRestoreManifest(validJson).getOrThrow()
            assertEquals("Social", parsed.bundle.folderName)

            val absentJson = """
                {
                  "manifest_version": $version,
                  "key": "ig-absent-v$version",
                  "name": "IG",
                  "start_url": "https://ig.example/"
                }
            """.trimIndent()
            assertNull(LiteBoxBackupCodec.parseAndNormalizeRestoreManifest(absentJson).getOrThrow().bundle.folderName)
        }

        val badFolderLiterals = listOf(
            """""""",
            """"   """",
            """"${"a".repeat(41)}"""",
            """"bad\u0000folder"""",
            "123",
            "true",
            "null",
            "[]",
        )
        for (literal in badFolderLiterals) {
            val json = """
                {
                  "manifest_version": 6,
                  "key": "ig-bad",
                  "name": "IG",
                  "start_url": "https://ig.example/",
                  "folder": $literal
                }
            """.trimIndent()
            val parsed = LiteBoxBackupCodec.parseAndNormalizeRestoreManifest(json)
            assertTrue("Expected restore to succeed while dropping invalid folder=$literal", parsed.isSuccess)
            assertNull("Expected null folderName for literal=$literal", parsed.getOrThrow().bundle.folderName)
        }
    }

    @Test
    fun allocateCopyBundle_preservesFolderName() {
        val source = LiteBoxBackupCodec.parseAndNormalizeRestoreManifest(
            """{"manifest_version":6,"key":"ig-1","name":"IG","start_url":"https://ig.example/","folder":"Social"}""",
        ).getOrThrow().bundle

        val copy = LiteBoxBackupCodec.allocateCopyBundle(
            source = source,
            existingKeys = mutableSetOf("ig-1"),
            keyGenerator = { "ig-copy" },
        )
        assertEquals("Social", copy.folderName)
    }
}
