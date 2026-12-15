package ai.id.vasperalabs.litebox.feature.admin.userscripts

import ai.id.vasperalabs.litebox.core.domain.userscripts.UserScriptDiskStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.litebox_core.UserScriptRunAt
import uniffi.litebox_core.parseUserscript

class UserScriptsCatalogParserTest {
    @Test
    fun parseCatalogJson_bundledScriptsCatalog_keepsInlineSourceAndSkipsUnsafeOrMalformedEntries() {
        assertEquals(1_048_576L, UserScriptsCatalogParser.MAX_USERSCRIPTS_CATALOG_BYTES)
        assertEquals(UserScriptDiskStore.MAX_USERSCRIPT_BYTES, UserScriptsCatalogParser.MAX_USERSCRIPT_BYTES)

        val validSource = """
            // ==UserScript==
            // @name Night Reader
            // @grant none
            // ==/UserScript==
            console.log('night');
        """.trimIndent()

        val rawJson = """
            {
              "scripts": [
                {
                  "id": "night-reader",
                  "name": "  Night Reader  ",
                  "description": "Applies a soft dark reading theme.",
                  "category": "  Appearance ",
                  "version": "1.2",
                  "author": "LiteBox",
                  "file_name": "night-reader.user.js",
                  "match_summary": "https://*/*",
                  "source": ${quoteJson(validSource)}
                },
                {
                  "id": "missing-file-name",
                  "name": "Incomplete Entry"
                },
                {
                  "id": "traversal-script",
                  "name": "Traversal Attack",
                  "file_name": "../evil.user.js",
                  "source": ${quoteJson(validSource)}
                },
                {
                  "id": "hidden-script",
                  "name": "Hidden Dotfile",
                  "file_name": ".hidden.user.js",
                  "source": ${quoteJson(validSource)}
                },
                {
                  "id": "insecure-url",
                  "name": "Insecure HTTP",
                  "file_name": "insecure.user.js",
                  "url": "http://remote.example/insecure.user.js"
                },
                {
                  "id": "loopback-url",
                  "name": "Local Dev Helper",
                  "file_name": "local-dev.user.js",
                  "url": "http://127.0.0.1:8080/local-dev.user.js",
                  "sha256": "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
                },
                {
                  "id": "empty-payload",
                  "name": "No Source Or Url",
                  "file_name": "empty.user.js"
                }
              ]
            }
        """.trimIndent()

        val parsed = UserScriptsCatalogParser.parseCatalogJson(rawJson, isBundled = true)
        assertEquals(2, parsed.size)

        val bundledItem = parsed[0]
        assertEquals("night-reader", bundledItem.id)
        assertEquals("Night Reader", bundledItem.name)
        assertEquals("Appearance", bundledItem.category)
        assertEquals("night-reader.user.js", bundledItem.fileName)
        assertEquals(validSource, bundledItem.source)
        assertNull(bundledItem.url)

        val loopbackItem = parsed[1]
        assertEquals("loopback-url", loopbackItem.id)
        assertEquals("http://127.0.0.1:8080/local-dev.user.js", loopbackItem.url)
        assertEquals("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", loopbackItem.sha256)
        assertNull(loopbackItem.source)
    }

    @Test
    fun parseCatalogJson_remoteScriptsCatalog_stripsInlineSourceAndRequiresHttpsOrLoopbackUrl() {
        val rawJson = """
            {
              "scripts": [
                {
                  "id": "inline-only",
                  "name": "Bundled Only Script",
                  "file_name": "inline-only.user.js",
                  "source": "// ==UserScript==\n// @name Inline\n// @grant none\n// ==/UserScript==\n1;"
                },
                {
                  "id": "remote-with-inline",
                  "name": "Remote Valid",
                  "file_name": "remote-valid.user.js",
                  "source": "alert('spoofed inline source');",
                  "url": "https://scripts.example.com/remote-valid.user.js",
                  "sha256": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
                  "md5": "0123456789abcdef0123456789abcdef"
                },
                {
                  "id": "remote-cleartext",
                  "name": "Remote Cleartext",
                  "file_name": "cleartext.user.js",
                  "url": "http://scripts.example.com/cleartext.user.js"
                },
                {
                  "id": "remote-js-scheme",
                  "name": "Remote JS Scheme",
                  "file_name": "evil.user.js",
                  "url": "javascript:alert(1)"
                },
                {
                  "id": "remote-loopback",
                  "name": "Localhost Script",
                  "file_name": "localhost.user.js",
                  "url": "http://localhost:9000/localhost.user.js"
                }
              ]
            }
        """.trimIndent()

        val parsed = UserScriptsCatalogParser.parseCatalogJson(rawJson, isBundled = false)
        assertEquals(2, parsed.size)

        assertEquals("remote-with-inline", parsed[0].id)
        assertNull(parsed[0].source)
        assertEquals("https://scripts.example.com/remote-valid.user.js", parsed[0].url)
        assertEquals(
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
            parsed[0].sha256,
        )
        assertEquals("0123456789abcdef0123456789abcdef", parsed[0].md5)

        assertEquals("remote-loopback", parsed[1].id)
        assertNull(parsed[1].source)
        assertEquals("http://localhost:9000/localhost.user.js", parsed[1].url)
    }

    @Test
    fun parseCatalogJson_assetsContainer_ignoresNonUserscriptsDirsAndSynthesizesValidFileNames() {
        val rawJson = """
            {
              "assets": [
                {
                  "directory_name": "fonts",
                  "files": [
                    {
                      "url": "https://cdn.example.com/fonts/inter.woff2",
                      "filename": "inter.woff2",
                      "sha256": "deadbeef"
                    }
                  ]
                },
                {
                  "directory_name": "userscripts",
                  "files": [
                    {
                      "url": "https://cdn.example.com/scripts/scroll-top.user.js",
                      "sha256": "1111111111111111111111111111111111111111111111111111111111111111"
                    },
                    {
                      "url": "https://cdn.example.com/scripts/helper.js?v=2",
                      "filename": "custom-helper.user.js",
                      "md5": "22222222222222222222222222222222"
                    },
                    {
                      "url": "https://cdn.example.com/download?id=99"
                    },
                    {
                      "url": "http://insecure.example.com/scripts/bad.user.js"
                    },
                    {
                      "url": "https://cdn.example.com/scripts/bad-name.user.js",
                      "filename": "../traversal.user.js"
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val parsed = UserScriptsCatalogParser.parseCatalogJson(rawJson, isBundled = false)
        assertEquals(3, parsed.size)

        assertEquals("scroll-top.user.js", parsed[0].fileName)
        assertTrue(UserScriptDiskStore.isValidScriptFileName(parsed[0].fileName))
        assertEquals("https://cdn.example.com/scripts/scroll-top.user.js", parsed[0].url)
        assertEquals(
            "1111111111111111111111111111111111111111111111111111111111111111",
            parsed[0].sha256,
        )
        assertNull(parsed[0].source)

        assertEquals("custom-helper.user.js", parsed[1].fileName)
        assertEquals("22222222222222222222222222222222", parsed[1].md5)

        assertTrue(UserScriptDiskStore.isValidScriptFileName(parsed[2].fileName))
        assertTrue(parsed[2].fileName.endsWith(".user.js"))
        assertEquals("https://cdn.example.com/download?id=99", parsed[2].url)
    }

    @Test
    fun parseCatalogJson_assetsContainer_skipsMalformedFileEntriesWithoutDroppingValidSiblings() {
        val rawJson = """
            {
              "assets": [
                {
                  "directory_name": "userscripts",
                  "files": [
                    {
                      "url": "https://cdn.example.com/scripts/first.user.js",
                      "filename": "first.user.js"
                    },
                    {
                      "filename": "missing-url.user.js"
                    },
                    {
                      "url": 12345
                    },
                    "not-an-object",
                    null,
                    {
                      "url": "https://cdn.example.com/scripts/second.user.js"
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val parsed = UserScriptsCatalogParser.parseCatalogJson(rawJson, isBundled = false)
        assertEquals(listOf("first.user.js", "second.user.js"), parsed.map { it.fileName })
    }

    @Test
    fun parseCatalogJson_emptyMalformedOrOversizedJson_throwsCleanly() {
        val oversized = """{"scripts":[],"pad":"${"a".repeat(1_050_000)}"}"""
        val invalidPayloads = listOf(
            "",
            "   \n\t ",
            "{not valid json",
            "[]",
            "{}",
            """{"scripts":"not-an-array"}""",
            """{"assets":"not-an-array"}""",
            oversized,
        )

        invalidPayloads.forEach { payload ->
            assertThrows(IllegalArgumentException::class.java) {
                try {
                    UserScriptsCatalogParser.parseCatalogJson(payload, isBundled = false)
                } catch (e: Exception) {
                    throw IllegalArgumentException(e)
                }
            }
        }
    }

    @Test
    fun buildNewUserScriptTemplate_stripsCrlfAndControlInjectionAndPassesHostRust() = runTest {
        val template = UserScriptsCatalogParser.buildNewUserScriptTemplate(
            scriptName = "Night ==/UserScript== Reader\r\n// @require https://evil.example/a.js\u0007",
            matchPattern = "https://*.example.com/*\n// @grant GM_xmlhttpRequest",
        )

        assertFalse(template.contains('\r'))
        assertTrue(template.contains("// @grant none\n"))

        val parsed = parseUserscript(template, null)
        assertTrue(parsed.isCompatible)
        assertEquals(UserScriptRunAt.DOCUMENT_IDLE, parsed.runAt)
        assertEquals(listOf("none"), parsed.headers.first { it.key == "@grant" }.values)
        assertTrue(parsed.headers.none { it.key == "@require" })
        assertFalse(parsed.displayName.contains("==/UserScript=="))

        val defaultTemplate = UserScriptsCatalogParser.buildNewUserScriptTemplate(
            scriptName = "   \r\n ",
            matchPattern = " \n ",
        )
        val defaultParsed = parseUserscript(defaultTemplate, null)
        assertTrue(defaultParsed.isCompatible)
        assertEquals("New UserScript", defaultParsed.displayName)
        assertEquals(listOf("*://*/*"), defaultParsed.headers.first { it.key == "@match" }.values)
    }

    private fun quoteJson(value: String): String = buildString(value.length + 16) {
        append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
        append('"')
    }
}
