package com.galaane.litebox.feature.admin.ui

import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import com.galaane.litebox.core.model.ColorContrast
import com.galaane.litebox.core.model.UserScriptLibraryItem
import com.galaane.litebox.core.prefs.PrefsKeys
import com.galaane.litebox.feature.admin.settings.SEARCH_ENGINE_PRESETS
import com.galaane.litebox.feature.admin.settings.SearchEnginePreset
import com.galaane.litebox.feature.admin.userscripts.TextFileEditorUiState
import com.galaane.litebox.feature.admin.userscripts.UserScriptLibraryItemUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.litebox_core.UserScriptRunAt
import kotlin.math.roundToInt

class AdminUiPolicyTest {
    @Test
    fun formatByteSize_zeroBytesKilobytesMegabytes_formatsCleanly() {
        assertEquals("0 B", formatByteSize(-1024L))
        assertEquals("0 B", formatByteSize(-1L))
        assertEquals("0 B", formatByteSize(0L))
        assertEquals("512 B", formatByteSize(512L))
        assertEquals("1.0 KB", formatByteSize(1_024L))
        assertEquals("1.5 MB", formatByteSize(1_572_864L))
        assertEquals("1.0 GB", formatByteSize(1_073_741_824L))
    }

    @Test
    fun syncFrequencyLabelRes_all8ValidFrequencies_returnDistinctNonZeroResources() {
        assertEquals(8, PrefsKeys.VALID_SYNC_FREQUENCIES_SEC.size)
        val resourceIds = PrefsKeys.VALID_SYNC_FREQUENCIES_SEC.map { frequencySec ->
            val resId = syncFrequencyLabelRes(frequencySec)
            assertNotEquals("Expected non-zero resource for $frequencySec", 0, resId)
            resId
        }
        assertEquals(8, resourceIds.toSet().size)
    }

    @Test
    fun remainingDebugTapsHint_taps1To7_showsHintOnlyOnTaps4Through6() {
        assertNull(remainingDebugTapsHint(0))
        for (tap in 1..3) {
            assertNull("Tap $tap should not show hint", remainingDebugTapsHint(tap))
        }
        assertEquals(3, remainingDebugTapsHint(4))
        assertEquals(2, remainingDebugTapsHint(5))
        assertEquals(1, remainingDebugTapsHint(6))
        assertNull(remainingDebugTapsHint(7))
        assertNull(remainingDebugTapsHint(8))
    }

    @Test
    fun searchEnginePresets_allFiveUseHttpsAndDistinctIds() {
        val expected = listOf(
            SearchEnginePreset(
                id = "duckduckgo",
                name = "DuckDuckGo",
                queryUrlPrefix = "https://duckduckgo.com/?q=",
            ),
            SearchEnginePreset(
                id = "brave",
                name = "Brave Search",
                queryUrlPrefix = "https://search.brave.com/search?q=",
            ),
            SearchEnginePreset(
                id = "bing",
                name = "Bing",
                queryUrlPrefix = "https://www.bing.com/search?q=",
            ),
            SearchEnginePreset(
                id = "yandex",
                name = "Yandex",
                queryUrlPrefix = "https://yandex.com/search/?text=",
            ),
            SearchEnginePreset(
                id = "google",
                name = "Google",
                queryUrlPrefix = "https://google.com/search?q=",
            ),
        )
        assertEquals(expected, SEARCH_ENGINE_PRESETS)
        assertEquals(PrefsKeys.DEFAULT_SEARCH_QUERY_URL, SEARCH_ENGINE_PRESETS.last().queryUrlPrefix)
        for (preset in SEARCH_ENGINE_PRESETS) {
            assertTrue("Preset ${preset.id} must be non-blank", preset.id.isNotBlank())
            assertTrue("Preset ${preset.name} must be non-blank", preset.name.isNotBlank())
            assertTrue(
                "Preset ${preset.id} must use https://",
                preset.queryUrlPrefix.startsWith("https://"),
            )
        }
        assertEquals(5, SEARCH_ENGINE_PRESETS.map { it.id }.toSet().size)
        assertEquals(5, SEARCH_ENGINE_PRESETS.map { it.name }.toSet().size)
        assertEquals(5, SEARCH_ENGINE_PRESETS.map { it.queryUrlPrefix }.toSet().size)
    }

    @Test
    fun entryInitGuardViewModel_retainsInitializedFlagWithinStoreAndResetsOnNewStore() {
        val entryStore = ViewModelStore()
        val entryOwner = object : ViewModelStoreOwner {
            override val viewModelStore: ViewModelStore = entryStore
        }
        val firstLookup = ViewModelProvider(entryOwner)[EntryInitGuardViewModel::class.java]
        assertFalse(firstLookup.initialized)
        assertNull(firstLookup.loadedKey)

        firstLookup.initialized = true
        firstLookup.loadedKey = "dark_mode.user.js"

        val configChangeLookup = ViewModelProvider(entryOwner)[EntryInitGuardViewModel::class.java]
        assertSame(firstLookup, configChangeLookup)
        assertTrue(configChangeLookup.initialized)
        assertEquals("dark_mode.user.js", configChangeLookup.loadedKey)

        val freshEntryStore = ViewModelStore()
        val freshOwner = object : ViewModelStoreOwner {
            override val viewModelStore: ViewModelStore = freshEntryStore
        }
        val freshLookup = ViewModelProvider(freshOwner)[EntryInitGuardViewModel::class.java]
        assertFalse(freshLookup.initialized)
        assertNull(freshLookup.loadedKey)
        entryStore.clear()
        freshEntryStore.clear()
    }

    @Test
    fun canSaveUserScriptEditor_checksLoadingSavingLoadErrorParseErrorCompatibilityAndBlank() {
        val validState = TextFileEditorUiState(
            fileName = "dark_mode.user.js",
            displayName = "Dark Mode",
            content = "// ==UserScript==\n// @name Dark Mode\n// @grant none\n// ==/UserScript==\nconsole.log(1);",
            savedContent = "",
            isLoading = false,
            isSaving = false,
            loadError = null,
            isCompatible = true,
            parseError = null,
            parsedRunAt = UserScriptRunAt.DOCUMENT_IDLE,
            matchCount = 1,
        )

        assertTrue(canSaveUserScriptEditor(validState))
        assertFalse(canSaveUserScriptEditor(validState.copy(isLoading = true)))
        assertFalse(canSaveUserScriptEditor(validState.copy(isSaving = true)))
        assertFalse(canSaveUserScriptEditor(validState.copy(loadError = "Unable to read UserScript")))
        assertFalse(canSaveUserScriptEditor(validState.copy(parseError = "Missing ==UserScript== header")))
        assertFalse(canSaveUserScriptEditor(validState.copy(isCompatible = false)))
        assertFalse(canSaveUserScriptEditor(validState.copy(content = "   \n\t  ")))
        assertTrue(canSaveUserScriptEditor(validState.copy(content = "a".repeat(1_048_576))))
        assertFalse(canSaveUserScriptEditor(validState.copy(content = "a".repeat(1_048_577))))
        assertTrue(canSaveUserScriptEditor(validState.copy(content = "é".repeat(524_288))))
        assertFalse(canSaveUserScriptEditor(validState.copy(content = "é".repeat(524_289))))
        assertTrue(canSaveUserScriptEditor(validState.copy(content = "€".repeat(349_525))))
        assertFalse(canSaveUserScriptEditor(validState.copy(content = "€".repeat(349_526))))
        assertTrue(canSaveUserScriptEditor(validState.copy(content = "\uD83D\uDE00".repeat(262_144))))
        assertFalse(canSaveUserScriptEditor(validState.copy(content = "\uD83D\uDE00".repeat(262_145))))
    }

    @Test
    fun editorUiState_isDirtyTracksChangesAndIgnoresWhenLoadErrorPresent() {
        val initial = TextFileEditorUiState(
            fileName = "helper.user.js",
            content = "// original",
            savedContent = "// original",
            loadError = null,
        )
        assertFalse(initial.isDirty)

        val edited = initial.copy(content = "// modified")
        assertTrue(edited.isDirty)

        val reverted = edited.copy(content = "// original")
        assertFalse(reverted.isDirty)

        val withLoadError = edited.copy(loadError = "Read failed")
        assertFalse(withLoadError.isDirty)
    }

    @Test
    fun isUserScriptLibraryInstalled_reflectsInstalledFileName() {
        val sampleItem = UserScriptLibraryItem(
            id = "sample-script",
            name = "Sample Script",
            description = "Helper script",
            category = "Utility",
            version = "1.0",
            fileName = "sample_script.user.js",
            matchSummary = "https://*/*",
            source = "// ==UserScript==\n// @name Sample Script\n// @grant none\n// ==/UserScript==",
        )

        assertFalse(
            isUserScriptLibraryInstalled(
                UserScriptLibraryItemUi(item = sampleItem, installedFileName = null),
            ),
        )
        assertTrue(
            isUserScriptLibraryInstalled(
                UserScriptLibraryItemUi(item = sampleItem, installedFileName = "sample_script.user.js"),
            ),
        )
    }

    @Test
    fun runAtLabelRes_allThreeRunAtValues_returnDistinctNonZeroResources() {
        val resourceIds = UserScriptRunAt.entries.map { runAt ->
            val resId = runAtLabelRes(runAt)
            assertNotEquals("Expected non-zero resource for $runAt", 0, resId)
            resId
        }
        assertEquals(3, resourceIds.toSet().size)
    }

    @Test
    fun homeGridAndControlsPolicy_keeps100DpMinCardAndWrapsBelow340Dp() {
        assertEquals(100.dp, HOME_GRID_MIN_CARD_WIDTH_DP)
        assertTrue(shouldWrapHomeControlsRow(320.dp))
        assertTrue(shouldWrapHomeControlsRow(339.dp))
        assertFalse(shouldWrapHomeControlsRow(340.dp))
        assertFalse(shouldWrapHomeControlsRow(360.dp))
        assertFalse(shouldWrapHomeControlsRow(412.dp))
    }

    @Test
    fun homeGridCardPolicy_preservesSquareAvatarAndWcagAaMoreIconContrast() {
        assertEquals(40.dp, HOME_GRID_AVATAR_SIZE_DP)
        assertTrue(12.dp + HOME_GRID_AVATAR_SIZE_DP + 48.dp <= HOME_GRID_MIN_CARD_WIDTH_DP)
        assertTrue(HOME_GRID_MORE_ICON_ALPHA >= 0.80f)

        val alphaByte = (HOME_GRID_MORE_ICON_ALPHA * 255f).roundToInt().coerceIn(0, 255)
        val lightFg = (alphaByte shl 24) or 0x00554543
        val darkFg = (alphaByte shl 24) or 0x00C9B9B7
        assertTrue(ColorContrast.contrastRatio(lightFg, 0xFFFFFFFF.toInt()) >= 4.5)
        assertTrue(ColorContrast.contrastRatio(darkFg, 0xFF1A1515.toInt()) >= 4.5)
    }

    @Test
    fun createThemeColorRowSwatchSize_alignsTextStartWith52DpInsetDivider() {
        assertEquals(22.dp, CREATE_THEME_SWATCH_SIZE_DP)
        assertEquals(52.dp, 16.dp + CREATE_THEME_SWATCH_SIZE_DP + 14.dp)
    }
}
