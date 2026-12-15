package ai.id.vasperalabs.litebox.core.domain.userscripts

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import uniffi.litebox_core.parseUserscript
import uniffi.litebox_core.sanitizeFilename
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class UserScriptDiskStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun saveScript_compatibleScript_writesAtomicUserJsAndResolvesCollisions() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("files-save")
        val store = UserScriptDiskStore(
            filesDir = filesDir,
            parseUserscriptFn = { raw, name -> parseUserscript(raw, name) },
            sanitizeFilenameFn = ::sanitizeFilename,
            ioDispatcher = dispatcher,
        )

        val firstSource = """
            // ==UserScript==
            // @name Night Reader
            // @match https://example.com/*
            // @grant none
            // ==/UserScript==
            console.log("first");
        """.trimIndent()
        val secondSource = """
            // ==UserScript==
            // @name Night Reader
            // @match https://example.org/*
            // @grant none
            // ==/UserScript==
            console.log("second");
        """.trimIndent()

        val firstSaved = store.saveScript(firstSource).getOrThrow()
        val secondSaved = store.saveScript(secondSource).getOrThrow()

        assertEquals("Night Reader.user.js", firstSaved.fileName)
        assertEquals("Night Reader-1.user.js", secondSaved.fileName)
        assertTrue(firstSaved.fileName.endsWith(".user.js"))
        assertTrue(secondSaved.fileName.endsWith(".user.js"))

        val userscriptsDir = File(filesDir, "userscripts")
        val diskFiles = userscriptsDir.listFiles()?.map { it.name }?.sorted()
        assertEquals(listOf("Night Reader-1.user.js", "Night Reader.user.js"), diskFiles)
        assertTrue(userscriptsDir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })

        val listed = store.listScripts()
        assertEquals(
            listOf("Night Reader-1.user.js", "Night Reader.user.js"),
            listed.map { it.fileName },
        )
        assertEquals(listOf("Night Reader", "Night Reader"), listed.map { it.record.displayName })

        assertEquals(firstSource, store.readRawSource(firstSaved.fileName).getOrThrow())
        assertEquals(secondSource, store.readRawSource(secondSaved.fileName).getOrThrow())
    }

    @Test
    fun saveScript_incompatibleRequireOrGrantOrOversized_failsCleanly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("files-reject")
        val store = UserScriptDiskStore(
            filesDir = filesDir,
            parseUserscriptFn = { raw, name -> parseUserscript(raw, name) },
            sanitizeFilenameFn = ::sanitizeFilename,
            ioDispatcher = dispatcher,
        )

        val withRequire = """
            // ==UserScript==
            // @name RequireScript
            // @require https://cdn.example/a.js
            // @grant none
            // ==/UserScript==
            console.log(1);
        """.trimIndent()
        val withGrant = """
            // ==UserScript==
            // @name GrantScript
            // @grant GM_xmlhttpRequest
            // ==/UserScript==
            console.log(1);
        """.trimIndent()
        val blankSource = "   \n\t  "
        val oversizedHeader = "// ==UserScript==\n// @name BigScript\n// @grant none\n// ==/UserScript==\n"
        val oversizedBody = "a".repeat(1_048_577 - oversizedHeader.toByteArray(Charsets.UTF_8).size)
        val oversizedSource = oversizedHeader + oversizedBody
        assertEquals(1_048_577, oversizedSource.toByteArray(Charsets.UTF_8).size)

        assertTrue(store.saveScript(withRequire).isFailure)
        assertTrue(store.saveScript(withGrant).isFailure)
        assertTrue(store.saveScript(blankSource).isFailure)
        assertTrue(store.saveScript(oversizedSource).isFailure)

        val userscriptsDir = File(filesDir, "userscripts")
        assertTrue(!userscriptsDir.exists() || userscriptsDir.listFiles().isNullOrEmpty())
    }

    @Test
    fun resolveScriptFile_traversalAndInvalidExtensions_returnsNull() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("files-resolve")
        val store = UserScriptDiskStore(
            filesDir = filesDir,
            parseUserscriptFn = { raw, name -> parseUserscript(raw, name) },
            sanitizeFilenameFn = ::sanitizeFilename,
            ioDispatcher = dispatcher,
        )

        val invalidNames = listOf(
            "../evil.user.js",
            "a/b.user.js",
            "a\\b.user.js",
            ".hidden.user.js",
            "plain.txt",
            "",
            "bad\u0000.user.js",
            "foo..bar.user.js",
            "a".repeat(121) + ".user.js",
        )
        for (name in invalidNames) {
            assertNull("Expected null for '$name'", store.resolveScriptFile(name))
        }

        val validSource = """
            // ==UserScript==
            // @name Deletable
            // @grant none
            // ==/UserScript==
            console.log("ok");
        """.trimIndent()
        val saved = store.saveScript(validSource).getOrThrow()
        assertNotNull(store.resolveScriptFile(saved.fileName))

        assertTrue(store.deleteScript(saved.fileName).getOrThrow())
        assertFalse(store.deleteScript(saved.fileName).getOrThrow())
    }

    @Test
    fun listScripts_corruptOrOversizedDiskFiles_skipsGracefullyAndDoesNotCrash() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("files-corrupt")
        val userscriptsDir = File(filesDir, "userscripts").apply { mkdirs() }

        File(userscriptsDir, "empty.user.js").writeText("", Charsets.UTF_8)
        File(userscriptsDir, "corrupt.user.js").writeText(
            "// ==UserScript==\n// @name Broken\n// missing end marker",
            Charsets.UTF_8,
        )
        File(userscriptsDir, "ignored.txt").writeText("console.log('not userscript');", Charsets.UTF_8)
        File(userscriptsDir, ".dotfile.user.js").writeText(
            "// ==UserScript==\n// @name Hidden\n// ==/UserScript==\nconsole.log(1);",
            Charsets.UTF_8,
        )

        val validSource = """
            // ==UserScript==
            // @name Alpha Clean
            // @grant none
            // ==/UserScript==
            console.log("valid");
        """.trimIndent()
        File(userscriptsDir, "alpha.user.js").writeText(validSource, Charsets.UTF_8)

        val store = UserScriptDiskStore(
            filesDir = filesDir,
            parseUserscriptFn = { raw, name -> parseUserscript(raw, name) },
            sanitizeFilenameFn = ::sanitizeFilename,
            ioDispatcher = dispatcher,
        )

        val listed = store.listScripts()
        assertEquals(1, listed.size)
        assertEquals("alpha.user.js", listed.single().fileName)
        assertEquals("Alpha Clean", listed.single().record.displayName)
    }

    @Test
    fun saveScript_longNameWithCollision_capsFilenameLengthAt128() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("files-long")
        val store = UserScriptDiskStore(
            filesDir = filesDir,
            parseUserscriptFn = { raw, name -> parseUserscript(raw, name) },
            sanitizeFilenameFn = ::sanitizeFilename,
            ioDispatcher = dispatcher,
        )

        val longName = "L".repeat(140)
        val source = """
            // ==UserScript==
            // @name $longName
            // @grant none
            // ==/UserScript==
            console.log(1);
        """.trimIndent()

        val first = store.saveScript(source).getOrThrow()
        val second = store.saveScript(source).getOrThrow()

        assertTrue(first.fileName.endsWith(".user.js"))
        assertTrue(second.fileName.endsWith("-1.user.js"))
        assertTrue(first.fileName.length <= UserScriptDiskStore.MAX_FILENAME_LENGTH)
        assertTrue(second.fileName.length <= UserScriptDiskStore.MAX_FILENAME_LENGTH)
        assertNotNull(store.resolveScriptFile(first.fileName))
        assertNotNull(store.resolveScriptFile(second.fileName))
    }

    @Test
    fun saveScript_consecutiveDotsInName_collapsesDotsAndSavesCleanly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("files-dots")
        val store = UserScriptDiskStore(
            filesDir = filesDir,
            parseUserscriptFn = { raw, name -> parseUserscript(raw, name) },
            sanitizeFilenameFn = ::sanitizeFilename,
            ioDispatcher = dispatcher,
        )

        val ellipsisSource = """
            // ==UserScript==
            // @name Wait...What
            // @grant none
            // ==/UserScript==
            console.log("ellipsis");
        """.trimIndent()
        val dotsOnlySource = """
            // ==UserScript==
            // @name ......
            // @grant none
            // ==/UserScript==
            console.log("dots");
        """.trimIndent()

        val savedEllipsis = store.saveScript(ellipsisSource).getOrThrow()
        val savedDotsOnly = store.saveScript(dotsOnlySource).getOrThrow()

        assertEquals("Wait.What.user.js", savedEllipsis.fileName)
        assertEquals("userscript.user.js", savedDotsOnly.fileName)
        assertNotNull(store.resolveScriptFile(savedEllipsis.fileName))
        assertNotNull(store.resolveScriptFile(savedDotsOnly.fileName))
    }

    @Test
    fun isValidScriptFileName_acceptsCanonicalAndRejectsTraversalOrNonUserJs() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("files-validate")
        val store = UserScriptDiskStore(
            filesDir = filesDir,
            parseUserscriptFn = { raw, name -> parseUserscript(raw, name) },
            sanitizeFilenameFn = ::sanitizeFilename,
            ioDispatcher = dispatcher,
        )

        val validNames = listOf(
            "scroll-to-top.user.js",
            "Night Reader.USER.JS",
            "a.user.js",
            "a".repeat(120) + ".user.js",
        )
        for (name in validNames) {
            assertTrue("Expected true for '$name'", UserScriptDiskStore.isValidScriptFileName(name))
        }

        val invalidNames = listOf(
            "",
            "   ",
            " scroll-to-top.user.js",
            "scroll-to-top.user.js ",
            "../evil.user.js",
            "a/b.user.js",
            "a\\b.user.js",
            ".hidden.user.js",
            ".user.js",
            "plain.js",
            "plain.txt",
            "bad\u0000.user.js",
            "bad\n.user.js",
            "foo..bar.user.js",
            "a".repeat(121) + ".user.js",
        )
        for (name in invalidNames) {
            assertFalse("Expected false for '$name'", UserScriptDiskStore.isValidScriptFileName(name))
        }

        // resolveScriptFile continues trimming outer whitespace for backward compatibility.
        assertNotNull(store.resolveScriptFile(" scroll-to-top.user.js "))
    }

    @Test
    fun saveScript_preferSuggestedFileNameTrue_preservesSlugAndResolvesCollisions() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("files-suggested")
        val store = UserScriptDiskStore(
            filesDir = filesDir,
            parseUserscriptFn = { raw, name -> parseUserscript(raw, name) },
            sanitizeFilenameFn = ::sanitizeFilename,
            ioDispatcher = dispatcher,
        )

        val source = """
            // ==UserScript==
            // @name Night Reader
            // @match https://example.com/*
            // @grant none
            // ==/UserScript==
            console.log("slug");
        """.trimIndent()

        val first = store.saveScript(
            rawSource = source,
            suggestedFileName = "scroll-to-top.user.js",
            overwriteExisting = false,
            preferSuggestedFileName = true,
        ).getOrThrow()
        val second = store.saveScript(
            rawSource = source,
            suggestedFileName = "scroll-to-top.user.js",
            overwriteExisting = false,
            preferSuggestedFileName = true,
        ).getOrThrow()
        val displayPreferred = store.saveScript(
            rawSource = source,
            suggestedFileName = "scroll-to-top.user.js",
            overwriteExisting = false,
            preferSuggestedFileName = false,
        ).getOrThrow()

        assertEquals("scroll-to-top.user.js", first.fileName)
        assertEquals("scroll-to-top-1.user.js", second.fileName)
        assertEquals("Night Reader.user.js", displayPreferred.fileName)
    }

    @Test
    fun overwriteScript_editsNameAndBody_keepsFilenameAtomicAndRejectsIncompatibleOrOversized() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("files-overwrite")
        val store = UserScriptDiskStore(
            filesDir = filesDir,
            parseUserscriptFn = { raw, name -> parseUserscript(raw, name) },
            sanitizeFilenameFn = ::sanitizeFilename,
            ioDispatcher = dispatcher,
        )

        val originalSource = """
            // ==UserScript==
            // @name Original Script
            // @match https://example.com/*
            // @grant none
            // ==/UserScript==
            console.log("v1");
        """.trimIndent()
        val saved = store.saveScript(originalSource).getOrThrow()
        assertEquals("Original Script.user.js", saved.fileName)

        val editedSource = """
            // ==UserScript==
            // @name Renamed Script
            // @match https://example.org/*
            // @grant none
            // ==/UserScript==
            console.log("v2");
        """.trimIndent()
        val overwritten = store.overwriteScript(saved.fileName, editedSource).getOrThrow()
        assertEquals("Original Script.user.js", overwritten.fileName)
        assertEquals("Original Script.user.js", overwritten.record.fileName)
        assertEquals("Renamed Script", overwritten.record.displayName)
        assertEquals(editedSource, store.readRawSource(saved.fileName).getOrThrow())

        val userscriptsDir = File(filesDir, "userscripts")
        assertEquals(listOf("Original Script.user.js"), userscriptsDir.listFiles()?.map { it.name })

        val withRequire = """
            // ==UserScript==
            // @name Renamed Script
            // @require https://cdn.example/lib.js
            // @grant none
            // ==/UserScript==
            console.log("bad");
        """.trimIndent()
        val withGrant = """
            // ==UserScript==
            // @name Renamed Script
            // @grant GM_xmlhttpRequest
            // ==/UserScript==
            console.log("bad");
        """.trimIndent()
        val unterminated = "// ==UserScript==\n// @name Broken\nconsole.log(1);"
        val oversizedHeader = "// ==UserScript==\n// @name BigScript\n// @grant none\n// ==/UserScript==\n"
        val oversizedSource = oversizedHeader + "a".repeat(1_048_577 - oversizedHeader.toByteArray(Charsets.UTF_8).size)

        assertTrue(store.overwriteScript(saved.fileName, withRequire).isFailure)
        assertTrue(store.overwriteScript(saved.fileName, withGrant).isFailure)
        assertTrue(store.overwriteScript(saved.fileName, "   \n  ").isFailure)
        assertTrue(store.overwriteScript(saved.fileName, unterminated).isFailure)
        assertTrue(store.overwriteScript(saved.fileName, oversizedSource).isFailure)
        val invalidTargetResult = store.overwriteScript("../evil.user.js", editedSource)
        assertTrue(invalidTargetResult.isFailure)
        assertTrue(invalidTargetResult.exceptionOrNull() is IllegalArgumentException)
        assertTrue(store.overwriteScript("plain.txt", editedSource).isFailure)

        // Existing valid script on disk must remain untouched and no .tmp files left behind.
        assertEquals(editedSource, store.readRawSource(saved.fileName).getOrThrow())
        assertTrue(userscriptsDir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
    }

    @Test
    fun listScripts_cachesUnchangedFilesAndInvalidatesOnContentChangeOrDelete() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("files-stat-cache")
        var parseInvocations = 0
        val store = UserScriptDiskStore(
            filesDir = filesDir,
            parseUserscriptFn = { raw, name ->
                parseInvocations++
                parseUserscript(raw, name)
            },
            sanitizeFilenameFn = ::sanitizeFilename,
            ioDispatcher = dispatcher,
        )

        val scriptV1 = """
            // ==UserScript==
            // @name Stat Cache Script
            // @match https://example.com/*
            // @grant none
            // ==/UserScript==
            console.log("v1");
        """.trimIndent()
        val saved = store.saveScript(scriptV1).getOrThrow()
        assertEquals(1, parseInvocations)

        // First listScripts reuses write-through cache entry (0 re-parses); fresh cold store parses once then caches.
        assertEquals(1, store.listScripts().size)
        assertEquals(1, parseInvocations)

        var coldParseInvocations = 0
        val coldStore = UserScriptDiskStore(
            filesDir = filesDir,
            parseUserscriptFn = { raw, name ->
                coldParseInvocations++
                parseUserscript(raw, name)
            },
            sanitizeFilenameFn = ::sanitizeFilename,
            ioDispatcher = dispatcher,
        )
        assertEquals(1, coldStore.listScripts().size)
        assertEquals(1, coldParseInvocations)
        assertEquals(1, coldStore.listScripts().size)
        assertEquals(1, coldParseInvocations)

        // Replacing content with a different byte size forces re-parse cleanly.
        val scriptV2 = "$scriptV1\nconsole.log(\"modified-length\");"
        coldStore.overwriteScript(saved.fileName, scriptV2).getOrThrow().let { }
        assertEquals(2, coldParseInvocations)
        assertEquals(1, coldStore.listScripts().size)
        assertEquals(2, coldParseInvocations)

        assertTrue(coldStore.deleteScript(saved.fileName).getOrThrow())
        assertTrue(coldStore.listScripts().isEmpty())
    }

    @Test
    fun mutationRevision_incrementsOnlyOnSuccessfulDiskWritesAndExistingDeletes() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("files-revision")
        val store = UserScriptDiskStore(
            filesDir = filesDir,
            parseUserscriptFn = { raw, name -> parseUserscript(raw, name) },
            sanitizeFilenameFn = ::sanitizeFilename,
            ioDispatcher = dispatcher,
        )

        assertEquals(0L, store.mutationRevision.value)

        // Failed save (blank source & incompatible @require) must NOT bump revision
        assertTrue(store.saveScript("   ").isFailure)
        assertTrue(
            store.saveScript(
                """
                // ==UserScript==
                // @name Bad
                // @require https://cdn.example/a.js
                // @grant none
                // ==/UserScript==
                console.log(1);
                """.trimIndent(),
            ).isFailure,
        )
        assertEquals(0L, store.mutationRevision.value)

        // Successful saveScript -> rev 1
        val saved = store.saveScript(
            """
            // ==UserScript==
            // @name Revision Check
            // @grant none
            // ==/UserScript==
            console.log("v1");
            """.trimIndent(),
        ).getOrThrow()
        assertEquals(1L, store.mutationRevision.value)

        // Failed overwrite -> stays 1; valid overwrite -> rev 2
        assertTrue(store.overwriteScript("../bad.user.js", "// bad").isFailure)
        assertEquals(1L, store.mutationRevision.value)

        store.overwriteScript(
            saved.fileName,
            """
            // ==UserScript==
            // @name Revision Check
            // @grant none
            // ==/UserScript==
            console.log("v2");
            """.trimIndent(),
        ).getOrThrow().let { }
        assertEquals(2L, store.mutationRevision.value)

        // Deleting missing file -> returns false, stays 2
        assertFalse(store.deleteScript("missing.user.js").getOrThrow())
        assertEquals(2L, store.mutationRevision.value)

        // Deleting existing file -> returns true, rev 3
        assertTrue(store.deleteScript(saved.fileName).getOrThrow())
        assertEquals(3L, store.mutationRevision.value)
    }
}
