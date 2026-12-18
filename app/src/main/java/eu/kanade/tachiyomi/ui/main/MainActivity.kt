package eu.kanade.tachiyomi.ui.main

import android.animation.ValueAnimator
import android.app.SearchManager
import android.app.assist.AssistContent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.core.animation.doOnEnd
import androidx.core.net.toUri
import androidx.core.splashscreen.SplashScreen
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.util.Consumer
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.interpolator.view.animation.LinearOutSlowInInterpolator
import androidx.lifecycle.lifecycleScope
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.NavigatorDisposeBehavior
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.zacsweers.metro.Inject
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.source.interactor.GetIncognitoState
import eu.kanade.presentation.components.AppStateBanners
import eu.kanade.presentation.components.DownloadedOnlyBannerBackgroundColor
import eu.kanade.presentation.components.IncognitoModeBannerBackgroundColor
import eu.kanade.presentation.components.IndexingBannerBackgroundColor
import eu.kanade.presentation.components.RemoteAiConsentDialog
import eu.kanade.presentation.more.settings.screen.browse.ExtensionStoresScreen
import eu.kanade.presentation.more.settings.screen.data.RestoreBackupScreen
import eu.kanade.presentation.util.AssistContentScreen
import eu.kanade.presentation.util.DefaultNavigatorScreenTransition
import eu.kanade.presentation.util.ProvideInkCurlWindowState
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.ui.base.activity.BaseActivity
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.deeplink.DeepLinkScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.data.updater.LibraryUpdatePrompt
import eu.kanade.tachiyomi.ui.more.OnboardingScreen
import eu.kanade.tachiyomi.ui.setting.SettingsScreen
import eu.kanade.tachiyomi.util.storage.getUriCompat
import eu.kanade.tachiyomi.util.system.createFileInCacheDir
import eu.kanade.tachiyomi.util.system.dpToPx
import eu.kanade.tachiyomi.util.system.isBenchmarkBuildType
import eu.kanade.tachiyomi.util.system.isNavigationBarNeedsScrim
import eu.kanade.tachiyomi.util.system.toShareIntent
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.updaterEnabled
import eu.kanade.tachiyomi.util.view.setComposeContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import logcat.LogPriority
import mihon.app.di.AppGraph
import mihon.app.di.appGraph
import mihon.core.metro.metroGraph
import mihon.core.migration.Migrator
import tachiyomi.core.common.Constants
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.util.collectAsState

class MainActivity : BaseActivity() {

    private val graph: AppGraph by lazy { metroGraph() }

    @Inject private lateinit var libraryPreferences: LibraryPreferences

    @Inject private lateinit var preferences: BasePreferences

    @Inject private lateinit var downloadCache: DownloadCache

    @Inject private lateinit var chapterCache: ChapterCache

    @Inject private lateinit var getIncognitoState: GetIncognitoState

    @Inject private lateinit var extensionManager: ExtensionManager

    @Inject private lateinit var syncManager: SyncManager

    @Inject private lateinit var familyModeGate: eu.kanade.domain.family.FamilyModeGate

    @Inject private lateinit var getManga: tachiyomi.domain.manga.interactor.GetManga

    @Inject private lateinit var coverSplashController: CoverSplashController

    // To be checked by splash screen. If true then splash screen will be removed.
    var ready = false

    private var navigator: Navigator? = null

    init {
        registerSecureActivity(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        graph.inject(this)
        val isLaunch = savedInstanceState == null

        // Prevent splash screen showing up on configuration changes
        val splashScreen = if (isLaunch) installSplashScreen() else null

        super.onCreate(savedInstanceState)

        Migrator.awaitAndRelease()

        // Do not let the launcher create a new activity http://stackoverflow.com/questions/16283079
        if (!isTaskRoot) {
            finish()
            return
        }

        setComposeContent {
            val context = LocalContext.current

            var incognito by remember { mutableStateOf(false) }
            val downloadOnly by preferences.downloadedOnly.collectAsState()
            val indexing by downloadCache.isInitializing.collectAsState()

            val isSystemInDarkTheme = isSystemInDarkTheme()
            val statusBarBackgroundColor = when {
                indexing -> IndexingBannerBackgroundColor
                downloadOnly -> DownloadedOnlyBannerBackgroundColor
                incognito -> IncognitoModeBannerBackgroundColor
                else -> MaterialTheme.colorScheme.surface
            }
            LaunchedEffect(isSystemInDarkTheme, statusBarBackgroundColor) {
                // Draw edge-to-edge and set system bars color to transparent
                val lightStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.BLACK)
                val darkStyle = SystemBarStyle.dark(Color.TRANSPARENT)
                enableEdgeToEdge(
                    statusBarStyle = if (statusBarBackgroundColor.luminance() > 0.5) lightStyle else darkStyle,
                    navigationBarStyle = if (isSystemInDarkTheme) darkStyle else lightStyle,
                )
            }

            ProvideInkCurlWindowState {
                Navigator(
                    screen = HomeScreen,
                    disposeBehavior = NavigatorDisposeBehavior(disposeNestedNavigators = false, disposeSteps = true),
                ) { navigator ->
                    LaunchedEffect(navigator) {
                        this@MainActivity.navigator = navigator

                        if (isLaunch) {
                            // Set start screen
                            handleIntentAction(intent, navigator)

                            // Reset Incognito Mode on relaunch
                            preferences.incognitoMode.set(false)
                        }
                    }
                    LaunchedEffect(navigator.lastItem) {
                        (navigator.lastItem as? BrowseSourceScreen)?.sourceId
                            .let(getIncognitoState::subscribe)
                            .collectLatest { incognito = it }
                    }

                    val scaffoldInsets = WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal)
                    Scaffold(
                        topBar = {
                            AppStateBanners(
                                downloadedOnlyMode = downloadOnly,
                                incognitoMode = incognito,
                                indexing = indexing,
                                modifier = Modifier.windowInsetsPadding(scaffoldInsets),
                            )
                        },
                        contentWindowInsets = scaffoldInsets,
                    ) { contentPadding ->
                        // Consume insets already used by app state banners
                        Box {
                            // Shows current screen
                            DefaultNavigatorScreenTransition(
                                navigator = navigator,
                                modifier = Modifier
                                    .padding(contentPadding)
                                    .consumeWindowInsets(contentPadding),
                            )

                            // Draw navigation bar scrim when needed
                            if (remember { isNavigationBarNeedsScrim() }) {
                                Spacer(
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .fillMaxWidth()
                                        .windowInsetsBottomHeight(WindowInsets.navigationBars)
                                        .alpha(0.8f)
                                        .background(MaterialTheme.colorScheme.surfaceContainer),
                                )
                            }

                            // Book-open cover splash, topmost in the box:
                            // shows the tapped book's cover while its
                            // destination prepares (Family Mode gated).
                            eu.kanade.presentation.components.CoverSplashHost(
                                navigator = navigator,
                                gate = familyModeGate,
                                getManga = getManga,
                                controller = coverSplashController,
                            )
                        }
                    }

                    // Pop source-related screens when incognito mode is turned off
                    LaunchedEffect(Unit) {
                        preferences.incognitoMode.changes()
                            .drop(1)
                            .filter { !it }
                            .onEach {
                                val currentScreen = navigator.lastItem
                                if (currentScreen is BrowseSourceScreen ||
                                    (currentScreen is MangaScreen && currentScreen.fromSource)
                                ) {
                                    navigator.popUntilRoot()
                                }
                            }
                            .launchIn(this)
                    }

                    HandleOnNewIntent(context = context, navigator = navigator)

                    // Hosts the cloud-AI consent dialog app-wide: any feature
                    // that wants to send content to an AI provider must get
                    // approval through this first.
                    val remoteAiConsent = remember { context.appGraph.remoteAiConsent }
                    RemoteAiConsentDialog(consent = remoteAiConsent)

                    if (!isBenchmarkBuildType) {
                        if (isLaunch) CheckForUpdates()
                        ShowOnboarding()
                    }

                    if (isLaunch) CrashRecoveryGate()

                    // Not launch-gated: the gate renders only while a release
                    // is pending, and a rotation mid-check recreates the
                    // activity with isLaunch false — the pending splash must
                    // survive that (Codex P2 on PR #62).
                    UpdateSplashGate(navigator)
                }
            }
        }

        val startTime = System.currentTimeMillis()
        splashScreen?.setKeepOnScreenCondition {
            val elapsed = System.currentTimeMillis() - startTime
            elapsed <= SPLASH_MIN_DURATION || (!ready && elapsed <= SPLASH_MAX_DURATION)
        }
        setSplashScreenExitAnimation(splashScreen)

        if (isLaunch && libraryPreferences.autoClearChapterCache.get()) {
            lifecycleScope.launch(Dispatchers.IO) {
                chapterCache.clear()
            }
        }

        // Drive sync (S1): apply-on-open — pull the other devices' progress
        // in and publish ours, silently. Failures degrade to local-only.
        if (isLaunch) {
            lifecycleScope.launch {
                notifySyncOutcome(syncManager.syncNow())
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Returning to the app (e.g. back to the Library) re-syncs, rate-limited
        // inside the manager so plain resumes stay cheap.
        lifecycleScope.launch {
            syncManager.syncOnOpen()?.let { notifySyncOutcome(it) }
        }
    }

    override fun onStop() {
        // Publish any progress the reader saved before the app leaves the foreground.
        syncManager.onAppBackground()
        super.onStop()
    }

    /** The brief's "quiet toast": degraded sync is mentioned once per incident, never nagged. */
    private fun notifySyncOutcome(outcome: SyncManager.Outcome) {
        val messageRes = when (outcome) {
            SyncManager.Outcome.FOLDER_UNAVAILABLE -> MR.strings.sync_folder_unavailable
            SyncManager.Outcome.FILE_CORRUPT -> MR.strings.sync_file_corrupt
            SyncManager.Outcome.FAILED -> MR.strings.sync_failed
            else -> return
        }
        if (syncManager.consumeDegradedNotice()) {
            toast(messageRes)
        }
    }

    override fun onProvideAssistContent(outContent: AssistContent) {
        super.onProvideAssistContent(outContent)
        when (val screen = navigator?.lastItem) {
            is AssistContentScreen -> {
                screen.onProvideAssistUrl()?.let { outContent.webUri = it.toUri() }
            }
        }
    }

    @Composable
    private fun HandleOnNewIntent(context: Context, navigator: Navigator) {
        LaunchedEffect(Unit) {
            callbackFlow {
                val componentActivity = context as ComponentActivity
                val consumer = Consumer<Intent> { trySend(it) }
                componentActivity.addOnNewIntentListener(consumer)
                awaitClose { componentActivity.removeOnNewIntentListener(consumer) }
            }
                .collectLatest { handleIntentAction(it, navigator) }
        }
    }

    /**
     * Update splash (Bryan's Dec 17, 2026 call): when the launch check finds
     * a stable update, the splash is the first thing shown on app open —
     * it replaces the old Library Home update card. Update now hands off to
     * the existing update screen; the splash's other actions live in
     * [UpdateSplash] itself.
     */
    @Composable
    private fun UpdateSplashGate(navigator: Navigator) {
        val update by LibraryUpdatePrompt.release.collectAsState()
        val pendingRelease = update ?: return
        eu.kanade.tachiyomi.data.updater.UpdateSplash(
            release = pendingRelease,
            onUpdateNow = {
                navigator.push(
                    eu.kanade.tachiyomi.ui.more.NewUpdateScreen(
                        pendingRelease.version,
                        pendingRelease.info,
                        pendingRelease.releaseLink,
                        pendingRelease.downloadLink,
                        pendingRelease.digest,
                    ),
                )
                LibraryUpdatePrompt.dismiss()
            },
        )
    }

    @Composable
    private fun CheckForUpdates() {
        val context = LocalContext.current
        LaunchedEffect(Unit) {
            if (updaterEnabled) LibraryUpdatePrompt.checkOnce(context.applicationContext, context.appGraph.updateChecker)
        }

        // Extensions updates
        LaunchedEffect(Unit) {
            try {
                extensionManager.checkForUpdates()
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e)
            }
        }
    }

    /**
     * Crash recovery (Anchor 1): on a cold start, if the previous reader
     * session ended uncleanly within the last 10 minutes, offer the
     * non-blocking recovery sheet. The offer is consumed (snapshot marked
     * clean) on resume or dismiss so it never nags twice.
     */
    @Composable
    private fun CrashRecoveryGate() {
        val context = LocalContext.current
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        var snapshot by remember {
            mutableStateOf<eu.kanade.tachiyomi.crash.recovery.ReaderSessionSnapshot?>(null)
        }

        LaunchedEffect(Unit) {
            val loaded = kotlinx.coroutines.withContext(Dispatchers.IO) {
                eu.kanade.tachiyomi.crash.recovery.ReaderSessionSnapshotStore
                    .fromContext(context).load()
            }
            if (eu.kanade.tachiyomi.crash.recovery.CrashRecoveryPolicy
                    .shouldOfferRecovery(loaded, System.currentTimeMillis())
            ) {
                snapshot = loaded
            }
        }

        val current = snapshot ?: return

        fun consume() {
            snapshot = null
            scope.launch(Dispatchers.IO) {
                eu.kanade.tachiyomi.crash.recovery.ReaderSessionSnapshotStore
                    .fromContext(context)
                    .update { it.copy(cleanExit = true) }
            }
        }

        eu.kanade.presentation.crash.CrashRecoverySheet(
            snapshot = current,
            onResume = {
                consume()
                startActivity(
                    eu.kanade.tachiyomi.ui.reader.ReaderActivity
                        .newIntent(context, current.mangaId, current.chapterId),
                )
            },
            onResumeSafeMode = {
                eu.kanade.tachiyomi.crash.recovery.CrashRecoverySession.safeModeActive = true
                consume()
                startActivity(
                    eu.kanade.tachiyomi.ui.reader.ReaderActivity
                        .newIntent(context, current.mangaId, current.chapterId, safeMode = true),
                )
            },
            onExport = {
                scope.launch { exportCrashDocument(context, current) }
            },
            onDismiss = { consume() },
        )
    }

    /** Builds the .md crash document, saves a copy under crash_reports/, and shares it. */
    private suspend fun exportCrashDocument(
        context: Context,
        snapshot: eu.kanade.tachiyomi.crash.recovery.ReaderSessionSnapshot,
    ) {
        val markdown = kotlinx.coroutines.withContext(Dispatchers.IO) {
            val writer = eu.kanade.tachiyomi.crash.recovery.CrashReportWriter.fromContext(context)
            val reportJson = writer.latestReport()?.readText()
                ?: kotlinx.serialization.json.Json.encodeToString(
                    kotlinx.serialization.json.JsonElement.serializer(),
                    writer.buildReport(
                        epochMs = snapshot.timestampUtc,
                        threadName = "export",
                        throwable = null,
                        snapshot = snapshot,
                        // This process's ring buffer starts empty after a
                        // native/process kill, so merge in the breadcrumbs
                        // persisted to disk by the process that died (the
                        // sink also persists this process's own entries, so
                        // dedupe keeps each breadcrumb once).
                        ringEntries = (
                            eu.kanade.tachiyomi.crash.recovery.WebGpuDiagnosticLogStore
                                .fromContext(context).readEntries() +
                                ca.mpreg.webgpuviewer.diagnostics.WebGpuDiagnosticRingBuffer.shared.snapshot()
                            ).distinct(),
                        // No crash file exists, so this report is a
                        // synthesized fallback — label it as one instead of
                        // letting its blank fields look like lost data.
                        fallbackNote = eu.kanade.tachiyomi.crash.recovery.CrashReportWriter.FALLBACK_REPORT_NOTE,
                    ),
                )
            val rendered = eu.kanade.tachiyomi.crash.recovery.CrashReportWriter.renderMarkdown(
                reportJson,
                eu.kanade.tachiyomi.BuildConfig.VERSION_NAME,
            )
            // Save-to-documents copy kept with the crash reports.
            try {
                java.io.File(
                    eu.kanade.tachiyomi.crash.recovery.CrashReportWriter.reportsDir(context),
                    "crash_report_${snapshot.timestampUtc}.md",
                ).apply {
                    parentFile?.mkdirs()
                    writeText(rendered)
                }
            } catch (_: Exception) {
            }
            rendered
        }
        val shareFile = context.createFileInCacheDir("inkcurl_crash_report.md")
        shareFile.writeText(markdown)
        val uri = shareFile.getUriCompat(context)
        context.startActivity(uri.toShareIntent(context, "text/markdown"))
    }

    @Composable
    private fun ShowOnboarding() {
        val navigator = LocalNavigator.currentOrThrow

        LaunchedEffect(Unit) {
            if (!preferences.shownOnboardingFlow.get() && navigator.lastItem !is OnboardingScreen) {
                navigator.push(OnboardingScreen())
            }
        }
    }

    /**
     * Sets custom splash screen exit animation on devices prior to Android 12.
     *
     * When custom animation is used, status and navigation bar color will be set to transparent and will be restored
     * after the animation is finished.
     */
    @Suppress("Deprecation")
    private fun setSplashScreenExitAnimation(splashScreen: SplashScreen?) {
        val root = findViewById<View>(android.R.id.content)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && splashScreen != null) {
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT

            splashScreen.setOnExitAnimationListener { splashProvider ->
                // For some reason the SplashScreen applies (incorrect) Y translation to the iconView
                splashProvider.iconView.translationY = 0F

                val activityAnim = ValueAnimator.ofFloat(1F, 0F).apply {
                    interpolator = LinearOutSlowInInterpolator()
                    duration = SPLASH_EXIT_ANIM_DURATION
                    addUpdateListener { va ->
                        val value = va.animatedValue as Float
                        root.translationY = value * 16.dpToPx
                    }
                }

                val splashAnim = ValueAnimator.ofFloat(1F, 0F).apply {
                    interpolator = FastOutSlowInInterpolator()
                    duration = SPLASH_EXIT_ANIM_DURATION
                    addUpdateListener { va ->
                        val value = va.animatedValue as Float
                        splashProvider.view.alpha = value
                    }
                    doOnEnd {
                        splashProvider.remove()
                    }
                }

                activityAnim.start()
                splashAnim.start()
            }
        }
    }

    private fun handleIntentAction(intent: Intent, navigator: Navigator): Boolean {
        val notificationId = intent.getIntExtra("notificationId", -1)
        if (notificationId > -1) {
            NotificationReceiver.dismissNotification(
                applicationContext,
                notificationId,
                intent.getIntExtra("groupId", 0),
            )
        }

        val tabToOpen = when (intent.action) {
            Constants.SHORTCUT_LIBRARY -> HomeScreen.Tab.Library()
            Constants.SHORTCUT_MANGA -> {
                val idToOpen = intent.extras?.getLong(Constants.MANGA_EXTRA) ?: return false
                navigator.popUntilRoot()
                HomeScreen.Tab.Library(idToOpen)
            }
            Constants.SHORTCUT_UPDATES -> HomeScreen.Tab.Updates
            Constants.SHORTCUT_HISTORY -> HomeScreen.Tab.History
            Constants.SHORTCUT_SOURCES -> HomeScreen.Tab.Browse(false)
            Constants.SHORTCUT_EXTENSIONS -> HomeScreen.Tab.Browse(true)
            Constants.SHORTCUT_DOWNLOADS -> {
                navigator.popUntilRoot()
                HomeScreen.Tab.More(toDownloads = true)
            }
            Intent.ACTION_APPLICATION_PREFERENCES -> {
                navigator.popUntilRoot()
                navigator.push(SettingsScreen())
                null
            }
            Intent.ACTION_SEARCH, Intent.ACTION_SEND, "com.google.android.gms.actions.SEARCH_ACTION" -> {
                // If the intent match the "standard" Android search intent
                // or the Google-specific search intent (triggered by saying or typing "search *query* on *Tachiyomi*" in Google Search/Google Assistant)

                // Get the search query provided in extras, and if not null, perform a global search with it.
                val query = intent.getStringExtra(SearchManager.QUERY) ?: intent.getStringExtra(Intent.EXTRA_TEXT)
                if (!query.isNullOrEmpty()) {
                    navigator.popUntilRoot()
                    navigator.push(DeepLinkScreen(query))
                }
                null
            }
            INTENT_SEARCH -> {
                val query = intent.getStringExtra(INTENT_SEARCH_QUERY)
                if (!query.isNullOrEmpty()) {
                    val filter = intent.getStringExtra(INTENT_SEARCH_FILTER)
                    navigator.popUntilRoot()
                    navigator.push(GlobalSearchScreen(query, filter))
                }
                null
            }
            Intent.ACTION_VIEW -> {
                // Handling opening of backup files
                if (intent.data.toString().endsWith(".tachibk")) {
                    navigator.popUntilRoot()
                    navigator.push(RestoreBackupScreen(intent.data.toString()))
                }
                // Deep link to add extension store
                else if (intent.isAddExtensionStoreIntent()) {
                    intent.data?.getQueryParameter("url")?.let { repoUrl ->
                        navigator.popUntilRoot()
                        navigator.push(ExtensionStoresScreen(repoUrl))
                    }
                }
                null
            }
            else -> return false
        }

        if (tabToOpen != null) {
            lifecycleScope.launch { HomeScreen.openTab(tabToOpen) }
        }

        ready = true
        return true
    }

    private fun Intent.isAddExtensionStoreIntent(): Boolean {
        return (scheme == "tachiyomi" && data?.host == "add-repo") ||
            (scheme == "mihon" && data?.host == "extension-store")
    }

    companion object {
        const val INTENT_SEARCH = "eu.kanade.tachiyomi.SEARCH"
        const val INTENT_SEARCH_QUERY = "query"
        const val INTENT_SEARCH_FILTER = "filter"
    }
}

// Splash screen
private const val SPLASH_MIN_DURATION = 500 // ms
private const val SPLASH_MAX_DURATION = 5000 // ms
private const val SPLASH_EXIT_ANIM_DURATION = 400L // ms
