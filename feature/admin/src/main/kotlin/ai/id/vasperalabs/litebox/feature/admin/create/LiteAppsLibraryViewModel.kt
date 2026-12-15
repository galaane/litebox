package ai.id.vasperalabs.litebox.feature.admin.create

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.domain.catalog.RemoteCatalogLoader
import ai.id.vasperalabs.litebox.core.domain.emitBuffered
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.model.BrowserDestination
import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.core.model.LiteAppLaunchRequest
import ai.id.vasperalabs.litebox.core.model.LiteAppValidators
import ai.id.vasperalabs.litebox.core.model.LiteAppsLibraryCatalog
import ai.id.vasperalabs.litebox.core.model.LiteAppsLibraryItem
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.network.HttpFetcher
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import ai.id.vasperalabs.litebox.feature.admin.AdminRoute
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.ShortcutPinGateway
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 * Dedicated ViewModel for `LiteAppsLibrary`: bundled & custom HTTPS/loopback JSON catalog
 * loading via [RemoteCatalogLoader], category/search filtering, installed-app tracking, and 1-tap install.
 */
class LiteAppsLibraryViewModel(
    private val liteAppRepository: LiteAppRepository,
    private val prefsRepository: PrefsRepository,
    httpFetcher: HttpFetcher,
    shortcutPinGateway: ShortcutPinGateway,
    filesDir: File,
    private val bundledLibraryJsonProvider: () -> String,
    generateLiteAppKeyFn: (String) -> String = RustCoreBridge::generateLiteAppKey,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    private val _state = MutableStateFlow(LibraryUiState())
    val state: StateFlow<LibraryUiState> = _state.asStateFlow()

    private val _effects = Channel<LiteAppsLibraryEffect>(Channel.BUFFERED)
    val effects: Flow<LiteAppsLibraryEffect> = _effects.receiveAsFlow()

    private val persister = LiteAppCreationPersister(
        liteAppRepository = liteAppRepository,
        shortcutPinGateway = shortcutPinGateway,
        filesDir = filesDir,
        generateLiteAppKeyFn = generateLiteAppKeyFn,
        ioDispatcher = ioDispatcher,
        defaultDispatcher = defaultDispatcher,
    )
    private val remoteCatalogLoader = RemoteCatalogLoader(
        httpFetcher = httpFetcher,
        ioDispatcher = ioDispatcher,
        defaultDispatcher = defaultDispatcher,
    )

    private var loadLibraryJob: Job? = null
    private var installJob: Job? = null
    private var customCatalogJob: Job? = null
    private var refreshPersistenceJob: Job? = null
    private var isStale: Boolean = false

    /** Handles a typed user event from `LiteAppsLibraryScreen` or `LiteAppsLibraryModalContent`. */
    fun onEvent(event: LiteAppsLibraryEvent) {
        when (event) {
            is LiteAppsLibraryEvent.LoadLibrary -> handleLoadLibrary(forceNetwork = event.forceNetwork)
            is LiteAppsLibraryEvent.UpdateLibrarySearch -> handleUpdateLibrarySearch(event.query)
            is LiteAppsLibraryEvent.SelectLibraryCategory -> handleSelectLibraryCategory(event.category)
            is LiteAppsLibraryEvent.InstallRecipe -> handleInstallRecipe(event.item)
            is LiteAppsLibraryEvent.CustomizeRecipe -> handleCustomizeRecipe(event.item)
            is LiteAppsLibraryEvent.OpenInstalledRecipe -> handleOpenInstalledRecipe(event.liteAppKey)
            LiteAppsLibraryEvent.OpenCustomCatalogModal -> handleOpenCustomCatalogModal()
            is LiteAppsLibraryEvent.UpdateCustomCatalogDraft -> handleUpdateCustomCatalogDraft(event.url)
            LiteAppsLibraryEvent.SubmitCustomCatalogUrl -> handleSubmitCustomCatalogUrl()
            LiteAppsLibraryEvent.ResetCustomCatalogToBundled -> handleResetCustomCatalogToBundled()
            LiteAppsLibraryEvent.DismissModal -> handleDismissModal()
        }
    }

    /** Marks library installed-app indicators stale while the Library route is inactive. */
    fun markStale() {
        isStale = true
    }

    /** Reloads installed-app indicators if marked stale while Library route was inactive. */
    fun refreshIfStale() {
        if (isStale) {
            isStale = false
            refreshFromPersistence()
        }
    }

    /** Refreshes library installed-app indicators on host `onStart()`. */
    fun refreshOnHostStart() {
        isStale = false
        refreshFromPersistence()
    }

    /** Refreshes library installed-app indicators after sibling ViewModel changes. */
    fun refreshFromPersistence() {
        isStale = false
        if (_state.value.recipes.isEmpty()) return
        refreshPersistenceJob?.cancel()
        refreshPersistenceJob = viewModelScope.launch {
            refreshLibraryInstalledState()
        }
    }

    override fun onCleared() {
        super.onCleared()
        loadLibraryJob?.cancel()
        installJob?.cancel()
        customCatalogJob?.cancel()
        refreshPersistenceJob?.cancel()
    }

    private fun handleLoadLibrary(forceNetwork: Boolean) {
        loadLibraryJob?.cancel()
        _state.update { it.copy(isLoading = true) }

        loadLibraryJob = viewModelScope.launch {
            val catalogResult = remoteCatalogLoader.loadWithBundledFallback(
                readConfiguredUrl = { prefsRepository.getCustomLiteAppsLibraryUrl() },
                normalizeConfiguredUrl = { raw ->
                    AdminUrlValidators.normalizeStartUrl(raw)
                        .getOrNull()
                        ?.takeIf { AdminUrlValidators.isAllowedHttpsOrLoopbackUrl(it) }
                },
                forceNetwork = forceNetwork,
                maxBytes = MAX_CATALOG_BYTES,
                strictUtf8 = false,
                parseRemote = ::parseAndSanitizeCatalog,
                loadBundledRaw = bundledLibraryJsonProvider,
                parseBundled = ::parseAndSanitizeCatalog,
            )

            when (catalogResult) {
                is RemoteCatalogLoader.CatalogLoadResult.BundledFailed -> {
                    _state.update { current ->
                        current.copy(
                            isLoading = false,
                            bannerMessage = "Unable to load Lite-Apps catalog.",
                        )
                    }
                    emitEffect(LiteAppsLibraryEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                }

                is RemoteCatalogLoader.CatalogLoadResult.Loaded -> {
                    val bannerMessage = when (val reason = catalogResult.fallbackReason) {
                        RemoteCatalogLoader.FallbackReason.InvalidConfiguredUrl ->
                            "Custom catalog URL is invalid; showing bundled catalog."
                        is RemoteCatalogLoader.FallbackReason.CustomLoadFailed ->
                            "Could not load custom catalog (${reason.reason}); showing bundled catalog."
                        null -> null
                    }
                    val existingApps = runCancellableCatching {
                        liteAppRepository.getAllLiteApps()
                    }.getOrDefault(emptyList())

                    applyCatalogToLibraryState(
                        items = catalogResult.items,
                        existingApps = existingApps,
                        customCatalogUrl = catalogResult.validCustomUrl ?: catalogResult.configuredRawUrl,
                        usingCustomCatalog = catalogResult.usedCustomCatalog,
                        bannerMessage = bannerMessage,
                    )
                }
            }
        }
    }

    private suspend fun parseAndSanitizeCatalog(rawJson: String): List<LiteAppsLibraryItem> =
        withContext(defaultDispatcher) {
            val decoded = CATALOG_JSON.decodeFromString<LiteAppsLibraryCatalog>(rawJson)
            decoded.apps.mapNotNull { sanitizeLibraryItem(it) }
        }

    private fun sanitizeLibraryItem(item: LiteAppsLibraryItem): LiteAppsLibraryItem? {
        val trimmedName = item.name.trim()
        if (trimmedName.isEmpty()) return null
        val normalizedStartUrl = AdminUrlValidators.normalizeStartUrl(item.startUrl)
            .getOrNull()
            ?.takeIf {
                AdminUrlValidators.isAllowedHttpsOrLoopbackUrl(it) &&
                    LiteAppValidators.isNavigableStartUrl(it)
            }
            ?: return null

        val category = item.category.trim().ifEmpty { DEFAULT_CATEGORY }
        val themeColorHex = AdminUrlValidators.normalizeThemeColorHex(item.themeColorHex)
        val description = item.description?.trim()?.takeIf { it.isNotEmpty() }
        val searchUrl = persister.sanitizeOptionalSearchUrl(item.searchUrl)
        val feedUrl = persister.sanitizeOptionalFeedUrl(item.feedUrl)

        return LiteAppsLibraryItem(
            name = trimmedName,
            startUrl = normalizedStartUrl,
            category = category,
            themeColorHex = themeColorHex,
            description = description,
            searchUrl = searchUrl,
            feedUrl = feedUrl,
        )
    }

    private fun applyCatalogToLibraryState(
        items: List<LiteAppsLibraryItem>,
        existingApps: List<LiteApp>,
        customCatalogUrl: String?,
        usingCustomCatalog: Boolean,
        bannerMessage: String?,
    ) {
        val installedByCanonical = buildInstalledKeyMap(existingApps)
        val categories = items.map { it.category }.distinct()
        _state.update { current ->
            val recipes = items.map { item ->
                val canonical = AdminUrlValidators.canonicalCompareUrl(item.startUrl)
                LibraryRecipeUi(
                    item = item,
                    installedLiteAppKey = installedByCanonical[canonical],
                )
            }
            val validCategory = current.selectedCategory?.takeIf { selected ->
                categories.any { it.equals(selected, ignoreCase = true) }
            }
            current.copy(
                isLoading = false,
                recipes = recipes,
                visibleRecipes = filterLibraryRecipes(recipes, validCategory, current.searchQuery),
                categories = categories,
                selectedCategory = validCategory,
                customCatalogUrl = customCatalogUrl,
                usingCustomCatalog = usingCustomCatalog,
                bannerMessage = bannerMessage,
            )
        }
    }

    private fun handleUpdateLibrarySearch(query: String) {
        _state.update { current ->
            current.copy(
                searchQuery = query,
                visibleRecipes = filterLibraryRecipes(current.recipes, current.selectedCategory, query),
            )
        }
    }

    private fun handleSelectLibraryCategory(category: String?) {
        _state.update { current ->
            current.copy(
                selectedCategory = category,
                visibleRecipes = filterLibraryRecipes(current.recipes, category, current.searchQuery),
            )
        }
    }

    private fun handleInstallRecipe(item: LiteAppsLibraryItem) {
        if (_state.value.installingUrl != null) return

        val normalizedStartUrl = AdminUrlValidators.normalizeStartUrl(item.startUrl)
            .getOrNull()
            ?.takeIf {
                AdminUrlValidators.isAllowedHttpsOrLoopbackUrl(it) &&
                    LiteAppValidators.isNavigableStartUrl(it)
            }
        if (normalizedStartUrl == null) {
            emitEffect(LiteAppsLibraryEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            return
        }

        val trimmedName = item.name.trim().ifEmpty { normalizedStartUrl }
        val validatedSearchUrl = persister.sanitizeOptionalSearchUrl(item.searchUrl)
        val validatedFeedUrl = persister.sanitizeOptionalFeedUrl(item.feedUrl)
        val themeColorHex = AdminUrlValidators.normalizeThemeColorHex(item.themeColorHex)

        _state.update { it.copy(installingUrl = normalizedStartUrl) }
        installJob = viewModelScope.launch {
            try {
                val existingApps = liteAppRepository.getAllLiteApps()
                val targetCanonical = AdminUrlValidators.canonicalCompareUrl(normalizedStartUrl)
                val existingApp = existingApps.firstOrNull { app ->
                    AdminUrlValidators.canonicalCompareUrl(app.startUrl) == targetCanonical
                }
                if (existingApp != null) {
                    markRecipeInstalled(targetCanonical, existingApp.key)
                    emitEffect(
                        LiteAppsLibraryEffect.ShowToast(
                            AdminToastKey.LITE_APP_INSTALLED,
                            arg = existingApp.name,
                        ),
                    )
                    return@launch
                }

                val shouldPin = runCancellableCatching {
                    prefsRepository.isCreateHomeScreenIcons()
                }.getOrDefault(true)

                val newApp = persister.createAndPersistNewLiteApp(
                    existingApps = existingApps,
                    name = trimmedName,
                    startUrl = normalizedStartUrl,
                    sandboxId = SandboxId.BuiltIn(Sandbox.DEFAULT),
                    themeColorHex = themeColorHex,
                    searchUrl = validatedSearchUrl,
                    feedUrls = listOfNotNull(validatedFeedUrl),
                    iconPngBytes = null,
                    shouldPinShortcut = shouldPin,
                )

                markRecipeInstalled(targetCanonical, newApp.key)
                emitEffect(LiteAppsLibraryEffect.NotifyHomeChanged)
                emitEffect(LiteAppsLibraryEffect.ShowToast(AdminToastKey.LITE_APP_INSTALLED, arg = newApp.name))
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                emitEffect(LiteAppsLibraryEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            } finally {
                _state.update { it.copy(installingUrl = null) }
            }
        }
    }

    private fun markRecipeInstalled(canonicalStartUrl: String, liteAppKey: String) {
        _state.update { current ->
            val updatedRecipes = current.recipes.map { recipe ->
                if (AdminUrlValidators.canonicalCompareUrl(recipe.item.startUrl) == canonicalStartUrl) {
                    recipe.copy(installedLiteAppKey = liteAppKey)
                } else {
                    recipe
                }
            }
            current.copy(
                recipes = updatedRecipes,
                visibleRecipes = filterLibraryRecipes(
                    recipes = updatedRecipes,
                    selectedCategory = current.selectedCategory,
                    searchQuery = current.searchQuery,
                ),
            )
        }
    }

    private fun handleCustomizeRecipe(item: LiteAppsLibraryItem) {
        val route = AdminRoute.CreateLiteApp(
            prefillName = item.name.trim().takeIf { it.isNotEmpty() },
            prefillUrl = AdminUrlValidators.normalizeStartUrl(item.startUrl).getOrNull() ?: item.startUrl,
            prefillThemeColorHex = AdminUrlValidators.normalizeThemeColorHex(item.themeColorHex),
            prefillSearchUrl = persister.sanitizeOptionalSearchUrl(item.searchUrl),
            prefillFeedUrl = persister.sanitizeOptionalFeedUrl(item.feedUrl),
        )
        emitEffect(LiteAppsLibraryEffect.NavigateToCreateWithPrefill(route))
    }

    private fun handleOpenInstalledRecipe(liteAppKey: String) {
        emitEffect(
            LiteAppsLibraryEffect.LaunchLiteApp(
                LiteAppLaunchRequest(
                    liteAppKey = liteAppKey,
                    destination = BrowserDestination.WEB,
                ),
            ),
        )
    }

    private fun handleOpenCustomCatalogModal() {
        _state.update {
            it.copy(
                activeModal = LiteAppsLibraryModal.CustomCatalogUrl(
                    draftUrl = it.customCatalogUrl.orEmpty(),
                    error = null,
                    isValidating = false,
                ),
            )
        }
    }

    private fun handleUpdateCustomCatalogDraft(url: String) {
        _state.update { current ->
            val modal = current.activeModal as? LiteAppsLibraryModal.CustomCatalogUrl ?: return@update current
            current.copy(activeModal = modal.copy(draftUrl = url, error = null))
        }
    }

    private fun handleSubmitCustomCatalogUrl() {
        val modal = _state.value.activeModal as? LiteAppsLibraryModal.CustomCatalogUrl ?: return
        if (modal.isValidating) return

        val normalized = AdminUrlValidators.normalizeStartUrl(modal.draftUrl).getOrElse { err ->
            _state.update {
                it.copy(activeModal = modal.copy(error = err.message ?: INVALID_CATALOG_URL_ERROR))
            }
            return
        }
        if (!AdminUrlValidators.isAllowedHttpsOrLoopbackUrl(normalized)) {
            _state.update {
                it.copy(activeModal = modal.copy(error = CUSTOM_CATALOG_HTTPS_ERROR))
            }
            return
        }

        _state.update { it.copy(activeModal = modal.copy(error = null, isValidating = true)) }
        customCatalogJob?.cancel()
        customCatalogJob = viewModelScope.launch {
            val saved = runCancellableCatching {
                prefsRepository.setCustomLiteAppsLibraryUrl(normalized)
            }
            coroutineContext.ensureActive()
            val latestModal = _state.value.activeModal as? LiteAppsLibraryModal.CustomCatalogUrl ?: return@launch
            saved.onSuccess {
                _state.update { it.copy(activeModal = null) }
                emitEffect(LiteAppsLibraryEffect.ShowToast(AdminToastKey.CATALOG_UPDATED))
                handleLoadLibrary(forceNetwork = true)
            }.onFailure {
                _state.update {
                    it.copy(
                        activeModal = latestModal.copy(
                            error = "Unable to save catalog URL.",
                            isValidating = false,
                        ),
                    )
                }
            }
        }
    }

    private fun handleResetCustomCatalogToBundled() {
        customCatalogJob?.cancel()
        customCatalogJob = viewModelScope.launch {
            val cleared = runCancellableCatching {
                prefsRepository.setCustomLiteAppsLibraryUrl(null)
            }
            cleared.onSuccess {
                _state.update { current ->
                    current.copy(
                        activeModal = if (current.activeModal is LiteAppsLibraryModal.CustomCatalogUrl) {
                            null
                        } else {
                            current.activeModal
                        },
                    )
                }
                emitEffect(LiteAppsLibraryEffect.ShowToast(AdminToastKey.CATALOG_RESET))
                handleLoadLibrary(forceNetwork = false)
            }.onFailure {
                emitEffect(LiteAppsLibraryEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    private fun handleDismissModal() {
        if (_state.value.activeModal is LiteAppsLibraryModal.CustomCatalogUrl) {
            customCatalogJob?.cancel()
            customCatalogJob = null
        }
        _state.update { it.copy(activeModal = null) }
    }

    private suspend fun refreshLibraryInstalledState() {
        val existingApps = runCancellableCatching {
            liteAppRepository.getAllLiteApps()
        }.getOrNull() ?: return
        val installedByCanonical = buildInstalledKeyMap(existingApps)
        _state.update { current ->
            val updatedRecipes = current.recipes.map { recipe ->
                val canonical = AdminUrlValidators.canonicalCompareUrl(recipe.item.startUrl)
                recipe.copy(installedLiteAppKey = installedByCanonical[canonical])
            }
            current.copy(
                recipes = updatedRecipes,
                visibleRecipes = filterLibraryRecipes(
                    recipes = updatedRecipes,
                    selectedCategory = current.selectedCategory,
                    searchQuery = current.searchQuery,
                ),
            )
        }
    }

    private fun buildInstalledKeyMap(existingApps: List<LiteApp>): Map<String, String> {
        val map = LinkedHashMap<String, String>(existingApps.size)
        for (app in existingApps) {
            val canonical = AdminUrlValidators.canonicalCompareUrl(app.startUrl)
            if (canonical !in map) {
                map[canonical] = app.key
            }
        }
        return map
    }

    private fun filterLibraryRecipes(
        recipes: List<LibraryRecipeUi>,
        selectedCategory: String?,
        searchQuery: String,
    ): List<LibraryRecipeUi> {
        val trimmedQuery = searchQuery.trim()
        if (selectedCategory == null && trimmedQuery.isEmpty()) {
            return recipes
        }
        return recipes.filter { recipe ->
            val matchesCategory = selectedCategory == null ||
                recipe.item.category.equals(selectedCategory, ignoreCase = true)
            val matchesSearch = trimmedQuery.isEmpty() ||
                recipe.item.name.contains(trimmedQuery, ignoreCase = true) ||
                recipe.item.startUrl.contains(trimmedQuery, ignoreCase = true) ||
                recipe.item.description?.contains(trimmedQuery, ignoreCase = true) == true
            matchesCategory && matchesSearch
        }
    }

    private fun emitEffect(effect: LiteAppsLibraryEffect) {
        _effects.emitBuffered(viewModelScope, effect)
    }

    companion object {
        const val MAX_CATALOG_BYTES: Long = 1_048_576L
        private const val DEFAULT_CATEGORY: String = "General"
        private const val INVALID_CATALOG_URL_ERROR: String = "Enter a valid catalog URL"
        private const val CUSTOM_CATALOG_HTTPS_ERROR: String =
            "Catalog URL must use https:// or loopback http://"

        @OptIn(ExperimentalSerializationApi::class)
        private val CATALOG_JSON: Json = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }
    }
}
