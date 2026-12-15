package ai.id.vasperalabs.litebox.core.model

import java.io.File
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigSchemasTest {
    @OptIn(ExperimentalSerializationApi::class)
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        decodeEnumsCaseInsensitive = true
    }

    private fun assetFile(relativePath: String): File {
        val assetsDir = checkNotNull(System.getProperty("litebox.assetsDir")) {
            "System property 'litebox.assetsDir' must be set by Gradle testOptions"
        }
        return File(assetsDir, relativePath)
    }

    @Test
    fun contentBlockersJson_bundledAsset_decodesAllLists() {
        val config = json.decodeFromString<ContentBlockerConfig>(assetFile("content-blockers.json").readText())
        val lists = checkNotNull(config.lists)

        assertEquals(2, lists.size)
        assertTrue(lists.all { it.enabled })
        assertTrue(lists.all { !it.name.isNullOrBlank() && !it.url.isNullOrBlank() && !it.info.isNullOrBlank() })
        assertEquals(
            listOf(
                "https://cdn.jsdelivr.net/gh/hagezi/dns-blocklists@latest/wildcard/pro-onlydomains.txt",
                "https://cdn.jsdelivr.net/gh/hagezi/dns-blocklists@latest/wildcard/tif.mini-onlydomains.txt",
            ),
            lists.map { it.url },
        )
    }

    @Test
    fun oauthHostsJson_bundledAsset_decodesKnownHosts() {
        val config = json.decodeFromString<OAuthHostsConfig>(assetFile("oauth-hosts.json").readText())

        assertTrue("accounts.google.com" in config.hosts)
        assertTrue("github.com" in config.hosts)
    }

    @Test
    fun userAgentsJson_bundledAsset_decodesPresets() {
        val config = json.decodeFromString<BundledUserAgentsConfig>(assetFile("user-agents.json").readText())

        assertEquals(8, config.userAgents.size)
        assertTrue(config.userAgents.all { it.title.isNotBlank() && it.userAgent.isNotBlank() })
    }

    @Test
    fun assetsIndexJson_bundledFontsAndInlineEmptyContainer_decodeContainers() {
        val fontsContainer = json.decodeFromString<AssetsContainer>(assetFile("fonts/v1/index.json").readText())
        assertEquals(1, fontsContainer.assets.size)
        assertEquals("fonts", fontsContainer.assets[0].directoryName)
        assertEquals(2, fontsContainer.assets[0].files.size)

        val emptyContainerJson = """{"assets":[{"directory_name":"userscripts","files":[]}]}"""
        val userscriptsContainer = json.decodeFromString<AssetsContainer>(emptyContainerJson)
        assertEquals(1, userscriptsContainer.assets.size)
        assertEquals("userscripts", userscriptsContainer.assets[0].directoryName)
        assertEquals(0, userscriptsContainer.assets[0].files.size)
    }

    @Test
    fun liteAppsLibraryCatalog_parsesRequiredAndOptionalFields() {
        val payload = """
            {
              "apps": [
                {
                  "name": "Example News",
                  "start_url": "https://news.example/",
                  "category": "News",
                  "theme_color": "#1E88E5",
                  "description": "Independent news reader",
                  "search_url": "https://news.example/search?q=%s",
                  "feed_url": "https://news.example/rss.xml"
                },
                {
                  "name": "Minimal App",
                  "start_url": "https://minimal.example/"
                }
              ]
            }
        """.trimIndent()

        val catalog = json.decodeFromString<LiteAppsLibraryCatalog>(payload)
        assertEquals(2, catalog.apps.size)

        val full = catalog.apps[0]
        assertEquals("Example News", full.name)
        assertEquals("https://news.example/", full.startUrl)
        assertEquals("News", full.category)
        assertEquals("#1E88E5", full.themeColorHex)
        assertEquals("Independent news reader", full.description)
        assertEquals("https://news.example/search?q=%s", full.searchUrl)
        assertEquals("https://news.example/rss.xml", full.feedUrl)

        val minimal = catalog.apps[1]
        assertEquals("Minimal App", minimal.name)
        assertEquals("https://minimal.example/", minimal.startUrl)
        assertEquals("General", minimal.category)
        assertNull(minimal.themeColorHex)
        assertNull(minimal.description)
        assertNull(minimal.searchUrl)
        assertNull(minimal.feedUrl)
    }

    @Test
    fun userScriptLibraryCatalog_decodesBundledAndRemoteShapes() {
        val payload = """
            {
              "scripts": [
                {
                  "id": "scroll-to-top",
                  "name": "Scroll to Top",
                  "description": "Adds a floating button to return to the top of long pages.",
                  "category": "Navigation",
                  "version": "1.2",
                  "author": "LiteBox",
                  "file_name": "scroll-to-top.user.js",
                  "match_summary": "https://*/*",
                  "source": "// ==UserScript==\n// @name Scroll to Top\n// @grant none\n// ==/UserScript==\n"
                },
                {
                  "id": "remote-clean",
                  "name": "Remote Clean",
                  "file_name": "remote-clean.user.js",
                  "url": "https://scripts.example/remote-clean.user.js",
                  "sha256": "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                  "md5": "d41d8cd98f00b204e9800998ecf8427e"
                }
              ]
            }
        """.trimIndent()

        val catalog = json.decodeFromString<UserScriptLibraryCatalog>(payload)
        assertEquals(2, catalog.scripts.size)

        val bundled = catalog.scripts[0]
        assertEquals("scroll-to-top", bundled.id)
        assertEquals("Scroll to Top", bundled.name)
        assertEquals("Adds a floating button to return to the top of long pages.", bundled.description)
        assertEquals("Navigation", bundled.category)
        assertEquals("1.2", bundled.version)
        assertEquals("LiteBox", bundled.author)
        assertEquals("scroll-to-top.user.js", bundled.fileName)
        assertEquals("https://*/*", bundled.matchSummary)
        assertTrue(bundled.source!!.contains("Scroll to Top"))
        assertNull(bundled.url)
        assertNull(bundled.sha256)
        assertNull(bundled.md5)

        val remote = catalog.scripts[1]
        assertEquals("remote-clean", remote.id)
        assertEquals("Remote Clean", remote.name)
        assertEquals("", remote.description)
        assertEquals("General", remote.category)
        assertEquals("1.0", remote.version)
        assertNull(remote.author)
        assertEquals("remote-clean.user.js", remote.fileName)
        assertEquals("*://*/*", remote.matchSummary)
        assertNull(remote.source)
        assertEquals("https://scripts.example/remote-clean.user.js", remote.url)
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", remote.sha256)
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", remote.md5)

        assertTrue(UserScriptLibraryCatalog().scripts.isEmpty())
    }
}
