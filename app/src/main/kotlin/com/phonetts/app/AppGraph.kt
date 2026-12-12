package com.phonetts.app

import android.content.Context
import android.system.Os
import com.phonetts.app.audio.export.ExportFormats
import com.phonetts.app.device.DeviceInfo
import com.phonetts.app.diagnostics.OperationJournal
import com.phonetts.app.diagnostics.traceSpeech
import com.phonetts.app.hf.HfDownloader
import com.phonetts.app.hf.HttpUrlConnectionClient
import com.phonetts.app.runtime.ExecuTorchRuntime
import com.phonetts.app.runtime.LiteRtRuntime
import com.phonetts.app.runtime.MediaPipeSpeechRuntime
import com.phonetts.app.runtime.NativeCosyVoiceRuntime
import com.phonetts.app.runtime.NativeGgmlTtsRuntime
import com.phonetts.app.runtime.OnnxRuntime
import com.phonetts.app.sideload.ModelBackup
import com.phonetts.app.sideload.SideloadCoordinator
import com.phonetts.app.store.FilesDurableStore
import com.phonetts.app.text.EspeakPhonemizer
import com.phonetts.app.textimport.FileTextImporter
import com.phonetts.core.download.hf.HfCatalog
import com.phonetts.core.engine.EngineContext
import com.phonetts.core.engine.PlatformServices
import com.phonetts.core.metrics.BenchmarkHistory
import com.phonetts.core.metrics.SynthesisHistory
import com.phonetts.core.metrics.UsageStatsStore
import com.phonetts.core.model.ModelDescriptor
import com.phonetts.core.model.ModelResolutionException
import com.phonetts.core.prefs.AppThemePreference
import com.phonetts.core.prefs.BlendedVoiceStore
import com.phonetts.core.prefs.DefaultVoicePreference
import com.phonetts.core.prefs.DocumentBookmarksStore
import com.phonetts.core.prefs.DocumentLibrary
import com.phonetts.core.prefs.DocumentLibraryMigration
import com.phonetts.core.prefs.DocumentMemory
import com.phonetts.core.prefs.LastUsedSelectionStore
import com.phonetts.core.prefs.LongDocumentPreferences
import com.phonetts.core.prefs.OnboardingState
import com.phonetts.core.prefs.ReadingTextPreferences
import com.phonetts.core.prefs.ResourceUsageStore
import com.phonetts.core.prefs.StorageLocationPreference
import com.phonetts.core.registry.EngineLoader
import com.phonetts.core.registry.EngineManager
import com.phonetts.core.registry.EngineRegistry
import com.phonetts.core.registry.ModelCatalog
import com.phonetts.core.registry.ModelManager
import com.phonetts.core.registry.RuntimeRegistry
import com.phonetts.core.resolver.DetectionFailureExplainer
import com.phonetts.core.resolver.Resolver
import com.phonetts.core.session.SessionStateStore
import com.phonetts.core.sideload.DirectoryBundleReader
import com.phonetts.core.sideload.InstalledContent
import com.phonetts.core.sideload.ModelImporter
import com.phonetts.core.storage.ModelStorageMigrator
import com.phonetts.core.store.DurableErrorLog
import com.phonetts.core.store.FavoritesStore
import java.io.FileNotFoundException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * :app's [PlatformServices] implementation: the one Android-shaped fact ([appContext]) that a
 * discovered [com.phonetts.core.engine.EngineProvider] may need but that :core is forbidden from
 * knowing about (e.g. `SystemTtsEngineProvider`, which wraps an installed OS `TextToSpeech`
 * service rather than loading weights of its own). :core only ever sees the neutral marker
 * interface via [EngineContext.platform]; a provider that needs Android casts to this concrete
 * type itself.
 */
class AppPlatformServices(val appContext: Context) : PlatformServices

/**
 * The app's object graph, built once in [PhoneTtsApplication]. This is the single startup wiring
 * point the reviews flagged as missing: it registers the real ONNX [OnnxRuntime], seeds the
 * [EngineRegistry] from the ServiceLoader-discovered engine modules (naming no model), and
 * assembles the resolver / catalog / importer / downloader / sideload chain over them.
 */
class AppGraph(context: Context) {
    // Public: the generation/download notifiers (built in TtsViewModel / MainActivity) need the
    // application Context, and there is no reason to hide the already-app-scoped context from them.
    val appContext = context.applicationContext
    val durableErrorLog = durableErrorLogFor(appContext)
    internal val operationJournal = OperationJournal(appContext, FilesDurableStore(durableDir(appContext)), durableErrorLog)


    // Both pluggable backends live in one registry (spec §5.3): the ONNX Runtime the Tier-A/B
    // engines use, and the non-ONNX ggml NativeTtsRuntime that runs CosyVoice3's whole text→audio
    // pipeline. The latter reports isAvailable()=false unless the app was built with
    // -PwithCosyVoice=true, in which case CosyVoice simply isn't offered - registration itself is
    // harmless and unconditional.
    val runtimeRegistry =
        RuntimeRegistry().apply {
            register(OnnxRuntime())
            register(MediaPipeSpeechRuntime(appContext.cacheDir, durableErrorLog, operationJournal))
            register(NativeCosyVoiceRuntime())
            // Registered UNCONDITIONALLY (never hidden behind a flag): ExecuTorch ships in the APK
            // via its Maven AAR, and the ggml bridge is present too. Both report isAvailable()=false
            // gracefully - no crash - when their native piece isn't built/loaded on this build, so a
            // model that needs them surfaces a clear error rather than silently disappearing.
            register(ExecuTorchRuntime())
            register(NativeGgmlTtsRuntime())
            // LiteRT (.tflite) backend (issue #109). Every load/run failure it hits is written to the
            // durable error log the user can copy - the lambda runs only when the runtime is used, by
            // which point durableErrorLog (declared below) is initialised, and it supplies the clock
            // at the app edge so :core never reads it.
            register(LiteRtRuntime { durableErrorLog.record(System.currentTimeMillis(), "litert", it) })
        }

    // EspeakPhonemizer never throws (see its kdoc): it falls back to PassthroughPhonemizer
    // internally and logs a warning if the native lib/data files aren't present on this device
    // or this build (docs/espeak-ng-integration.md), so no try/catch is needed here.
    private val phonemizer = EspeakPhonemizer(appContext)

    // The [EngineContext] every discovered [com.phonetts.core.engine.EngineProvider] is built
    // from. [platform] is :app's own [PlatformServices] impl, exposing the application Context
    // to whichever provider's engine needs one - e.g. an engine wrapping an installed OS service
    // rather than loading weights of its own (`SystemTtsEngineProvider`). :core never sees the
    // concrete type, only the neutral marker (rule: :core stays Android-free).
    private val engineContext = EngineContext(runtimeRegistry, phonemizer, platform = AppPlatformServices(appContext))

    // Discovered once and reused both to seed the registry (below) and to pull each provider's
    // always-available descriptors in [registerBuiltInDescriptors] - the SAME ServiceLoader path
    // every engine (built-in or sideloadable) goes through. No engine is named here (rule 5):
    // adding/removing one is adding/removing a module + its META-INF/services entry, nothing else.
    private val discoveredProviders = EngineLoader.discoverProviders()

    val engineRegistry =
        EngineRegistry().also { registry -> EngineLoader.seed(registry, engineContext, discoveredProviders) }
    private val preferenceStore = PrefsPreferenceStore(appContext)
    val benchmarkHistory = BenchmarkHistory(preferenceStore)
    val synthesisHistory = SynthesisHistory(preferenceStore, benchmarkHistory::notifyObservationsChanged)
    val engineManager = EngineManager(engineRegistry, ::traceSpeech, ::prepareInstallation, synthesisHistory::record)
    val catalog = ModelCatalog()

    // A small dedicated scope for the one-shot system-TTS discovery [hydrate] kicks off below.
    // Deliberately NOT run inline/synchronously the way hydrate()'s own folder scan is: Android
    // delivers TextToSpeech's init callback back through this process's main-thread Looper no
    // matter which thread constructed it, so blocking any thread on a latch waiting for that
    // callback risks starving the very Looper that would deliver it. Launching a coroutine instead
    // never blocks a thread - the catalog picks up the discovered engines within about a second of
    // startup, via the same catalog.list() re-reads the UI already does on every model-list refresh.
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // Read-only "why did detection fail" narration (issue #19-2): explain() only calls the same
    // VoiceEngine.inspect() probe the resolver already used and changes no state, so it is safe to
    // invoke right here, on the failure path, before surfacing a [ModelResolutionException].
    val detectionFailureExplainer = DetectionFailureExplainer()

    private val overrideStore = PrefsOverrideStore(appContext)
    private val resolver =
        Resolver(engineRegistry.list(), overrideStore) { bundle ->
            val report = detectionFailureExplainer.explain(bundle, engineRegistry.list())
            throw ModelResolutionException(report.problem, report.summary)
        }

    // Backs every preferences-derived feature below, including where models are stored (issue
    // #4/#5) - declared early because [modelsBaseDir] (and anything built from it) needs it ready.

    fun externalAutomationEnabled(): Boolean =
        preferenceStore.getString(AUTOMATION_ENABLED)?.toBooleanStrictOrNull() ?: BuildConfig.GITHUB_DISTRIBUTION

    fun setExternalAutomationEnabled(enabled: Boolean) {
        preferenceStore.putString(AUTOMATION_ENABLED, enabled.toString())
    }

    // App-private storage by default; a user-picked folder (internal or SD card) once one is
    // chosen on the Manage screen, so downloaded weights SURVIVE an uninstall/reinstall (issue
    // #4/#5). Read fresh on every call rather than cached, so switching it takes effect immediately
    // for anything that calls this instead of capturing a fixed File once.
    val storageLocationPreference = StorageLocationPreference(preferenceStore)

    /** Where model folders currently live: the app-private default, or the user's chosen folder. */
    fun modelsBaseDir(): java.io.File =
        storageLocationPreference.customBasePath()?.let { java.io.File(it) } ?: appContext.filesDir

    private val installedContent = InstalledContent(preferenceStore) { file ->
        runCatching { Os.stat(file.absolutePath) }.getOrNull()?.let {
            "${it.st_dev}:${it.st_ino}:${it.st_ctime}"
        }.orEmpty()
    }
    val importer = ModelImporter(DirectoryBundleReader(), resolver, catalog, installedContent) { descriptor ->
        engineRegistry.get(descriptor.engineId)?.runtimeUnavailableReason()
    }
    val fileTextImporter = FileTextImporter(appContext)
    private suspend fun prepareInstallation(descriptor: ModelDescriptor, force: Boolean): ModelDescriptor {
        if (descriptor.installationRoot == null) return descriptor
        val current = catalog.get(descriptor.modelId)
            ?: throw FileNotFoundException("The selected model installation is unavailable")
        check(current.installationRoot == descriptor.installationRoot &&
            current.engineId == descriptor.engineId && current.source == descriptor.source &&
            current.assetPaths == descriptor.assetPaths
        ) { "The model changed. Select it again to use the current installation." }
        val effective = descriptor.copy(installedAssetFingerprint = current.installedAssetFingerprint)
        if (!force && effective.installedAssetFingerprint != null) return effective
        return withContext(Dispatchers.IO) {
            val context = currentCoroutineContext()
            importer.verify(effective, context::ensureActive)
        }
    }

    val sideloadCoordinator = SideloadCoordinator(appContext, importer, ::modelsBaseDir)
    internal val modelBackup = ModelBackup(appContext, ::modelsBaseDir, ::hydrate)
    val hfCatalog = HfCatalog(HttpUrlConnectionClient())

    // A `var`, not a `val`: HfDownloader captures its base dir at construction (its own File field
    // is fixed - that class is owned elsewhere and deliberately untouched here), so relocating
    // storage (issue #4/#5) rebuilds it via [relocateStorage] rather than mutating it in place.
    var hfDownloader: HfDownloader = HfDownloader(modelsBaseDir(), importer, errorLog = durableErrorLog, journal = operationJournal)
        private set

    // Manage (list sizes / delete) downloaded models. File I/O is injected so :core stays pure;
    // deleting the loaded model unloads it first and forgets its saved override (PrefsOverrideStore
    // is clearable), keeping the catalog, memory, and override store consistent. Also owns the
    // storage-location switch (issue #4/#5): [relocateStorage] MIGRATES already-downloaded models
    // from the old base dir to the new one (the data-loss bug this fixes - see its own kdoc),
    // rebuilds [hfDownloader], and re-scans the newly chosen folder.
    val modelManager =
        ModelManager(
            catalog = catalog,
            dirSizeBytes = { modelId -> ModelStorage.sizeBytes(modelsBaseDir(), modelId) },
            deleteModelDir = { modelId -> ModelStorage.delete(modelsBaseDir(), modelId) },
            overrideStore = overrideStore,
            engineManager = engineManager,
            storageLocation = storageLocationPreference,
            onStorageLocationChanged = ::relocateStorage,
            assignEngineAction = { bundleId, engineId -> assignEngineToBundle(bundleId, engineId) },
        )

    // The manual "pick an engine" fallback's app-shaped half (issue: bug #1 - the picker described
    // in ModelManager/Resolver had nothing on the Android side that could actually re-read a bundle
    // off disk and hand it to a chosen engine). A downloaded/sideloaded bundle's folder name IS its
    // [com.phonetts.core.model.ModelBundle.id] ([hydrate] imports it the same way, via
    // `folder.absolutePath`), so the on-disk location a bundleId maps to is reconstructible from
    // [modelsBaseDir] alone - no separate bundleId→path table is needed.
    private fun assignEngineToBundle(
        bundleId: String,
        engineId: String,
    ) = importer.importWithChosenEngine(ModelStorage.modelDir(modelsBaseDir(), bundleId).absolutePath, engineId)

    // Runs when the user picks a new storage location or resets to the default (issue #4/#5,
    // data-loss bug fix). [oldPath]/[newPath] are the raw custom-base-path values from BEFORE and
    // AFTER [ModelManager.changeStorageLocation] just persisted the change (null means "app-private
    // default" on either side) - passed explicitly rather than re-read, because by the time this
    // runs the preference already holds the NEW value only.
    //
    // Order matters: migrate the physical model folders from old → new FIRST (never lose a
    // downloaded model), THEN unload/clear/rescan - otherwise the old catalog is dropped and the
    // new one built from a location the files were never moved to, which is exactly how models
    // used to go missing (and worse, stayed reported as "installed" while being neither usable nor
    // deletable). Re-picking the SAME folder (rule 2) resolves as [ModelStorageMigrator.sameLocation]
    // and returns immediately, touching nothing - no unload, no clear, no rescan.
    private fun relocateStorage(
        oldPath: String?,
        newPath: String?,
    ): String? {
        val oldBaseDir = oldPath?.let { java.io.File(it) } ?: appContext.filesDir
        val newBaseDir = newPath?.let { java.io.File(it) } ?: appContext.filesDir
        if (ModelStorageMigrator.sameLocation(oldBaseDir, newBaseDir)) return null

        val outcome =
            ModelStorageMigrator.migrate(
                oldBaseDir.resolve(ModelStorage.MODELS_DIR),
                newBaseDir.resolve(ModelStorage.MODELS_DIR),
            )

        // rule #6: one engine loaded at a time, and its weights may live under the OLD base dir.
        hfDownloader = HfDownloader(modelsBaseDir(), importer, errorLog = durableErrorLog, journal = operationJournal)
        // The old catalog may name models that no longer resolve at the new location (or, thanks to
        // the migration above, now genuinely do) - cleared and immediately re-scanned rather than
        // trusting stale entries, exactly [hydrate]'s own job, just triggered mid-session.
        catalog.clear()
        hydrate()

        return relocationMessage(outcome)
    }

    // A partial failure is the only outcome worth surfacing: [ModelStorageMigrator] never deletes a
    // source it couldn't confirm was copied (fail safe), so nothing is lost, but the user needs to
    // know some models are still sitting at the OLD location instead of the one they just picked.
    private fun relocationMessage(outcome: ModelStorageMigrator.Outcome): String? =
        (outcome as? ModelStorageMigrator.Outcome.PartialFailure)?.let {
            "Couldn't move ${it.failedNames.joinToString(", ")} to the new folder - " +
                "left in place at the old location so nothing was lost."
        }

    // Preferences-backed features: the per-language default voice, per-document resume, and the
    // GLOBAL last-used model/voice/speed (issue #19-1 - one shared "where I left off", deliberately
    // not per-document; see LastUsedSelection's kdoc). All model facts still come from
    // descriptor.voices / the registry - these only persist the user's choices. Voice *favorites*
    // now live solely in [favoritesStore] (one source of truth); this no longer holds them.
    val defaultVoicePreference = DefaultVoicePreference(preferenceStore)
    val documentMemory = DocumentMemory(preferenceStore)
    val readingTextPreferences = ReadingTextPreferences(preferenceStore)
    val lastUsedSelection = LastUsedSelectionStore(preferenceStore)

    // Saved voice mixes (issue #42): only the recipe (two source voice ids + weight) is stored;
    // the blended embedding is recomputed by the engine on load, so no audio/embedding is persisted.
    val blendedVoices = BlendedVoiceStore(preferenceStore)

    // Long-document (spill-to-disk) mode (issue #34): an opt-in toggle only; the actual scratch file
    // is minted by [newSpillFile] so :core stays Android-free (it takes a plain java.io.File).
    val longDocumentPreferences = LongDocumentPreferences(preferenceStore)

    // UI-preference seams over the same store: the chosen color theme (reading/OLED schemes) and
    // the one-shot "has the first-run walkthrough been seen?" flag. Both hold only the user's
    // choice - the theme's concrete colors live in the theme layer, the walkthrough copy in its UI.
    val appThemePreference = AppThemePreference(preferenceStore)
    val onboardingState = OnboardingState(preferenceStore)

    // Resource-cost hinting (issue #38): the descriptor carries each engine's a-priori peak-RAM
    // estimate; this store refines it from peak RAM previous loads actually cost. Persisted benchmark
    // history (issue #39, off-by-default power-user view) rides the same preference store.
    val resourceUsageStore = ResourceUsageStore(preferenceStore)

    // Durable JSON-document storage foundation (issue #114): one filesDir-backed home shared by
    // every "must survive a restart" store below, mirroring how DownloadDiagnosticsLog persists but
    // generalised behind the :core DurableStore seam. Lives under filesDir/durable (app-private
    // internal storage), so it is untouched by a model-storage relocation (only weights move).
    private val durableStore = FilesDurableStore(durableDir(appContext))

    // Saved multi-document library (issue #19-5): titles/text only, keyed by the same content-derived
    // id DocumentMemory uses for resume positions (see TtsViewModel.documentIdFor), so opening a saved
    // document lines up with its resume point automatically. Backed by [durableStore] (issue #140 -
    // SHA-256 document identity replaced the old collidable 32-bit hash), so it must be declared AFTER
    // durableStore above, not the plain [preferenceStore] this used to read.
    val documentLibrary = DocumentLibrary(durableStore)

    // Re-key an existing user's saved library and resume positions onto the new SHA-256 document ids
    // (issue #140). Without this call the migration is dead code and every previously-saved document
    // becomes permanently invisible - still on disk, never read again - which is a worse bug than the
    // hash collision it fixes. Idempotent and fail-closed: it clears the legacy key only after a
    // complete pass, so an interrupted run simply retries next launch.
    //
    // Runs OFF the main thread. AppGraph is constructed in Application.onCreate(), so doing this
    // inline blocked app startup on rewriting every saved document's full text to disk - and
    // FilesDurableStore's own kdoc says plainly that callers must not do that on the main thread.
    // It would have stalled the very first launch after upgrading, for exactly the users who have a
    // library worth migrating. The migration is idempotent and fail-closed, so running it
    // concurrently with startup is safe: an interrupted pass simply retries next launch.
    init {
        appScope.launch(Dispatchers.IO) {
            hfDownloader.migrateDiagnostics(appContext.filesDir)
            if (modelsBaseDir() != appContext.filesDir) hfDownloader.migrateDiagnostics()
            DocumentLibraryMigration.migrate(preferenceStore, documentLibrary, documentMemory)
        }
    }

    /**
     * The shared Favorites store the tournament (#113), home-favorites (#119), and persistence (#114)
     * work consume: favorite voices (modelId + voiceId), favorite models (modelId), and flagged/
     * downvoted models (modelId + optional reason). Loaded from disk at construction, persisted on
     * every change. The single source of truth for voice and model favorites; [defaultVoicePreference]
     * now holds only the per-language default voice, not favorites.
     */
    val favoritesStore = FavoritesStore(durableStore)

    // Named per-document bookmarks (#150), over the same durable store the favorites/session state
    // use. Wired here rather than left as a note - the reading library defaults to a store at this
    // exact path either way, so an unwired copy would silently be a second, divergent instance.
    val documentBookmarks = DocumentBookmarksStore(durableStore)

    // Cumulative listening/generation counters behind the Stats screen. Everything else Stats shows
    // (storage, benchmark history, download health) is read from stores that already existed; these
    // totals are the one genuinely new measurement, because GenerationStats and ListeningTimeEstimator
    // both compute per-run figures and then throw them away.
    val usageStatsStore = UsageStatsStore(durableStore)

    // What the user was doing last time: reader text, the audio toggles, each list's sort/filter.
    // None of it survived a restart before - no view model used SavedStateHandle, so anything not
    // written to a store died with the process (routine on a 4 GB phone whenever the app is
    // backgrounded). One document over the same durable store the favorites/error log already use,
    // rather than another dozen loose SharedPreferences keys.
    val sessionState = SessionStateStore(durableStore)

    /**
     * A fresh scratch file in app cache for a [com.phonetts.core.audio.buffer.ChunkSpill] (issue #34).
     * Lives in `cacheDir` so the OS can reclaim it under storage pressure; [ChunkSpill.close] deletes
     * it when the buffer is released.
     */
    fun newSpillFile(): java.io.File = java.io.File.createTempFile("phonetts_spill_", ".pcm", appContext.cacheDir)

    /** Device free RAM right now, in bytes - the reference point the resource-cost hints display against. */
    fun availableRamBytes(): Long = DeviceInfo.availableRamBytes(appContext)

    /** This process's current footprint, in bytes - recorded after a load to refine RAM estimates. */
    fun processMemoryBytes(): Long = DeviceInfo.processMemoryBytes()

    /** A stable name for this device, used to compare benchmark history like-for-like (issue #39). */
    val deviceName: String get() = DeviceInfo.name

    // The export-format registry (WAV always; AAC always; Opus on API 29+). The picker reads
    // display names/extensions/MIME from here - no format string is hardcoded in the UI (SSOT).
    val exportFormats = ExportFormats.available(appContext)

    // Drives the actual folder rescan behind [hydrate] (issue: overlapping catalog hydration races).
    // Retains the launched Job (cancelling any prior one before starting a new one) and serializes
    // the scan body behind a Mutex, so a stale scan of an OLD models folder can never write catalog
    // entries after a newer [relocateStorage]'s `catalog.clear()` - see [CatalogHydrator]'s own kdoc.
    private val catalogHydrator =
        CatalogHydrator(
            scope = appScope,
            folders = { modelsBaseDir().resolve(ModelStorage.MODELS_DIR).listFiles()?.filter { it.isDirectory } ?: emptyList() },
            importFolder = { path -> importer.import(path, verify = false) },
        )

    /**
     * Re-import previously downloaded/sideloaded model folders so the catalog is repopulated on
     * every launch (a saved override makes each re-resolve fast). Best-effort per folder - a
     * folder the resolver can no longer identify is skipped, not fatal (though it IS recorded as an
     * [com.phonetts.core.registry.UnresolvedModel] by [importer], issue #8).
     *
     * Reads [modelsBaseDir] fresh, not a cached path, so a storage location picked in an earlier
     * session (issue #4/#5) is honored on this launch with no extra wiring.
     */
    fun hydrate() {
        appScope.launch(Dispatchers.IO) { operationJournal.recover() }
        // The folder re-import scales with how many models the user has downloaded (each folder is a
        // directory walk + a resolve across every registered engine). Run it OFF the main thread so a
        // large library can't stall the first frame for many seconds at launch: the catalog bumps its
        // revision as each model lands, and the home screen (TtsViewModel) re-reads the list on that
        // signal, so models appear as they resolve instead of the UI blocking on the whole scan. The
        // catalog is @Synchronized, so background mutation is safe. [catalogHydrator] retains the Job
        // and cancels any prior scan first, so calling this again (e.g. from [relocateStorage]) can't
        // race a still-running earlier scan.
        catalogHydrator.rescan()
        registerBuiltInDescriptors()
    }

    // Generic across EVERY discovered provider (rule 5 - no engine named in shared wiring): most
    // providers' [EngineProvider.builtInDescriptors] default to emptyList() and are effectively a
    // no-op here; a provider like `SystemTtsEngineProvider` that wraps an already-installed OS
    // service (issue #77) uses this hook to surface its "models" straight into [catalog], since
    // they aren't downloaded bundles the normal resolver pipeline ever sees. Best-effort and
    // non-fatal per provider: one provider's discovery failing (e.g. a device TTS query error)
    // must never break hydrate()'s (synchronous, load-bearing) bundle re-import above, and must
    // never hide another provider's descriptors.
    private fun registerBuiltInDescriptors() {
        appScope.launch {
            discoveredProviders.forEach { provider ->
                runCatching { provider.builtInDescriptors(engineContext) }
                    .getOrDefault(emptyList())
                    .forEach(catalog::add)
            }
        }
    }

    companion object {
        // Where the in-app update check looks for newer APKs (the GitHub Releases of this repo).
        private const val AUTOMATION_ENABLED = "external_automation_enabled"
        const val REPO_OWNER = "calebhk98"
        const val REPO_NAME = "PhoneTTS"

        // The one place the durable-store directory path is built, so [durableStore] above and
        // [durableErrorLogFor] below can never drift apart (SSOT).
        private fun durableDir(context: Context): java.io.File =
            java.io.File(context.applicationContext.filesDir, FilesDurableStore.DIRECTORY_NAME)

        /**
         * Builds the durable error log straight from a bare [Context], without needing a full
         * [AppGraph]. [com.phonetts.app.diagnostics.CrashReporter] uses this to install the crash
         * handler as the very first thing [com.phonetts.app.PhoneTtsApplication.onCreate] does - before
         * [AppGraph] itself is built - so a crash during graph construction is also captured, not just
         * crashes after startup finishes. Points at the exact same on-disk document [durableErrorLog]
         * reads/writes, so anything recorded here shows up once the graph exists and MainActivity reads
         * it for the Help screen (issue: crash log).
         */
        private val errorLogs = mutableMapOf<java.io.File, DurableErrorLog>()

        @Synchronized
        fun durableErrorLogFor(context: Context): DurableErrorLog =
            errorLogs.getOrPut(durableDir(context)) { DurableErrorLog(FilesDurableStore(durableDir(context))) }
    }
}
