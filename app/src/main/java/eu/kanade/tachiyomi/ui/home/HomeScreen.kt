package eu.kanade.tachiyomi.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEach
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import cafe.adriel.voyager.navigator.tab.LocalTabNavigator
import cafe.adriel.voyager.navigator.tab.TabNavigator
import eu.kanade.presentation.theme.LocalFloatingNavHeight
import eu.kanade.presentation.theme.glassChrome
import eu.kanade.presentation.theme.inkCurlAccent
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.ui.browse.BrowseTab
import eu.kanade.tachiyomi.ui.download.DownloadQueueScreen
import eu.kanade.tachiyomi.ui.history.HistoryTab
import eu.kanade.tachiyomi.ui.library.LibraryTab
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.more.MoreTab
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.updates.UpdatesTab
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import mihon.app.di.appGraph
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.KeyboardArrowLeft
import mihon.icons.materialsymbols.rounded.KeyboardArrowRight
import mihon.icons.materialsymbols.rounded.SwapCalls
import soup.compose.material.motion.animation.materialFadeThroughIn
import soup.compose.material.motion.animation.materialFadeThroughOut
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.i18n.*
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.LocalModalOverlayTracker
import tachiyomi.presentation.core.components.ModalOverlayTracker
import tachiyomi.presentation.core.components.adaptive.LocalInkCurlWindowState
import tachiyomi.presentation.core.components.adaptive.WindowWidthClass
import tachiyomi.presentation.core.components.material.LocalFloatingBottomPadding
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource

object HomeScreen : Screen() {

    private val librarySearchEvent = Channel<String>()
    private val openTabEvent = Channel<Tab>()
    private val showBottomNavEvent = Channel<Boolean>()

    @Suppress("ConstPropertyName")
    private const val TabFadeDuration = 200

    @Suppress("ConstPropertyName")
    private const val TabNavigatorKey = "HomeTabs"

    private val PillOuterVerticalMargin = 10.dp
    private val PillFallbackHeight = 64.dp

    private val TABS = listOf(
        LibraryTab,
        UpdatesTab,
        HistoryTab,
        BrowseTab,
        MoreTab,
    )

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val density = LocalDensity.current
        val uiPreferences = remember(context) { context.appGraph.uiPreferences }

        val dockEnd by produceState(initialValue = uiPreferences.floatingNavDockEnd.get(), uiPreferences) {
            uiPreferences.floatingNavDockEnd.changes().collectLatest { value = it }
        }
        val collapsedPref by produceState(initialValue = uiPreferences.floatingNavCollapsed.get(), uiPreferences) {
            uiPreferences.floatingNavCollapsed.changes().collectLatest { value = it }
        }
        val thumbDeckEnabled by produceState(initialValue = uiPreferences.thumbDeckEnabled.get(), uiPreferences) {
            uiPreferences.thumbDeckEnabled.changes().collectLatest { value = it }
        }
        val thumbDeckAutoHide by produceState(initialValue = uiPreferences.thumbDeckAutoHide.get(), uiPreferences) {
            uiPreferences.thumbDeckAutoHide.changes().collectLatest { value = it }
        }

        // Thumb Deck Resume target: the most recent history entry that clears
        // the Family Mode gate. filterHistory is fail-closed, so a blocked or
        // unresolvable title simply yields no Resume action. The collector
        // combines history with the gate snapshot (the LibraryViewModel
        // pattern): eligibility is re-evaluated the moment the snapshot
        // changes — extensions finishing loading, an approval revoked — so a
        // title that loses eligibility stops being the Resume target at
        // once, and a newly eligible one is offered without waiting for a
        // history emission or a recreation.
        val resumeTarget by produceState<HistoryWithRelations?>(initialValue = null, context) {
            val graph = context.appGraph
            combine(
                graph.getHistory.subscribe(""),
                graph.familyModeGate.snapshot,
            ) { entries, _ -> entries }
                .collectLatest { entries ->
                    value = graph.familyModeGate.filterHistory(entries).firstOrNull()
                }
        }

        var showFullNav by remember { mutableStateOf(false) }
        var deckScrollHidden by remember { mutableStateOf(false) }
        val currentThumbDeckEnabled by rememberUpdatedState(thumbDeckEnabled)
        val currentThumbDeckAutoHide by rememberUpdatedState(thumbDeckAutoHide)
        val deckScrollTracker = remember { ThumbDeckScrollTracker() }
        val deckNestedScroll = remember(density, deckScrollTracker) {
            object : NestedScrollConnection {
                override fun onPostScroll(
                    consumed: Offset,
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset {
                    if (currentThumbDeckEnabled && currentThumbDeckAutoHide) {
                        val deltaDp = with(density) { -consumed.y.toDp().value }
                        if (deltaDp != 0f && deckScrollTracker.onScroll(deltaDp)) {
                            deckScrollHidden = deckScrollTracker.hidden
                        }
                    }
                    return Offset.Zero
                }
            }
        }

        var requestedVisible by remember { mutableStateOf(true) }
        var measuredPillHeightPx by remember { mutableIntStateOf(0) }

        // Sheets composed inside the tabs register here while visible; the pill
        // is drawn after the tab content in the box below, so it would sit on
        // top of them — it hides instead until the last sheet dismisses.
        val modalOverlayTracker = remember { ModalOverlayTracker() }
        val modalOverlayVisible = modalOverlayTracker.isModalOverlayVisible

        LaunchedEffect(Unit) {
            showBottomNavEvent.receiveAsFlow().collectLatest { show ->
                requestedVisible = show
            }
        }

        val windowState = LocalInkCurlWindowState.current
        val useNavigationRail = windowState.widthClass == WindowWidthClass.EXPANDED && windowState.useExpandedLayout

        val floatingBottomClearance = if (useNavigationRail || !requestedVisible || modalOverlayVisible) {
            0.dp
        } else {
            val pillHeight = if (measuredPillHeightPx > 0) {
                with(density) { measuredPillHeightPx.toDp() }
            } else {
                PillFallbackHeight
            }
            pillHeight + PillOuterVerticalMargin * 2
        }

        TabNavigator(
            tab = LibraryTab,
            key = TabNavigatorKey,
        ) { tabNavigator ->
            CompositionLocalProvider(
                LocalNavigator provides navigator,
                LocalFloatingBottomPadding provides floatingBottomClearance,
                LocalFloatingNavHeight provides floatingBottomClearance,
                LocalModalOverlayTracker provides modalOverlayTracker,
            ) {
                if (useNavigationRail) {
                    val scope = rememberCoroutineScope()
                    Row(modifier = Modifier.fillMaxSize()) {
                        if (requestedVisible && !modalOverlayVisible) {
                            NavigationRail(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            ) {
                                Spacer(modifier = Modifier.weight(1f))
                                TABS.fastForEach { tab ->
                                    val selected = tabNavigator.current::class == tab::class
                                    val label = if (tab is BrowseTab) {
                                        stringResource(MR.strings.tab_new_stories)
                                    } else {
                                        tab.options.title
                                    }
                                    val badge = tabBadge(tab)
                                    NavigationRailItem(
                                        selected = selected,
                                        onClick = {
                                            if (!selected) {
                                                tabNavigator.current = tab
                                            } else {
                                                scope.launch { tab.onReselect(navigator) }
                                            }
                                        },
                                        icon = {
                                            BadgedBox(badge = { badge?.invoke() }) {
                                                Icon(
                                                    painter = tab.options.icon!!,
                                                    contentDescription = label,
                                                )
                                            }
                                        },
                                        label = {
                                            Text(
                                                text = label,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                        colors = NavigationRailItemDefaults.colors(
                                            indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                            selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                            selectedTextColor = MaterialTheme.colorScheme.primary,
                                        ),
                                    )
                                }
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }

                        AnimatedContent(
                            targetState = tabNavigator.current,
                            transitionSpec = {
                                materialFadeThroughIn(
                                    initialScale = 1f,
                                    durationMillis = TabFadeDuration,
                                ) togetherWith materialFadeThroughOut(durationMillis = TabFadeDuration)
                            },
                            label = "tabContent",
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxSize(),
                        ) {
                            tabNavigator.saveableState(key = "currentTab", it) {
                                it.Content()
                            }
                        }
                    }
                } else {
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .nestedScroll(deckNestedScroll),
                    ) {
                        val scope = rememberCoroutineScope()
                        val navState = FloatingNavPolicy.resolve(
                            availableWidthDp = maxWidth.value,
                            dockEnd = dockEnd,
                            collapsedPreference = collapsedPref,
                            requestedVisible = requestedVisible,
                        )
                        val deckState = ThumbDeckPolicy.resolve(
                            availableWidthDp = maxWidth.value,
                            enabled = thumbDeckEnabled,
                            dockEnd = dockEnd,
                            requestedVisible = requestedVisible && !showFullNav,
                            scrollHidden = deckScrollHidden,
                            hasResumeTarget = resumeTarget != null,
                        )

                        LaunchedEffect(tabNavigator.current) {
                            showFullNav = false
                            deckScrollTracker.reveal()
                            deckScrollHidden = false
                        }

                        AnimatedContent(
                            targetState = tabNavigator.current,
                            transitionSpec = {
                                materialFadeThroughIn(
                                    initialScale = 1f,
                                    durationMillis = TabFadeDuration,
                                ) togetherWith materialFadeThroughOut(durationMillis = TabFadeDuration)
                            },
                            label = "tabContent",
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            tabNavigator.saveableState(key = "currentTab", it) {
                                it.Content()
                            }
                        }

                        AnimatedVisibility(
                            visible = navState.isVisible && !modalOverlayVisible && !deckState.isVisible,
                            enter = fadeIn() + slideInVertically { it / 2 },
                            exit = fadeOut() + slideOutVertically { it / 2 },
                            modifier = Modifier
                                .align(navState.alignment)
                                .windowInsetsPadding(WindowInsets.navigationBars)
                                .padding(
                                    horizontal = if (navState.isWideDockable) 20.dp else 12.dp,
                                    vertical = PillOuterVerticalMargin,
                                ),
                        ) {
                            FloatingGlassNavPill(
                                navState = navState,
                                dockEnd = dockEnd,
                                onFlipDock = { uiPreferences.floatingNavDockEnd.set(!dockEnd) },
                                onToggleCollapsed = { uiPreferences.floatingNavCollapsed.set(!collapsedPref) },
                                modifier = Modifier.onSizeChanged { measuredPillHeightPx = it.height },
                            )
                        }

                        AnimatedVisibility(
                            visible = deckState.isVisible && !deckState.isScrollHidden && !modalOverlayVisible,
                            enter = fadeIn() + slideInVertically { it / 2 },
                            exit = fadeOut() + slideOutVertically { it / 2 },
                            modifier = Modifier
                                .align(deckState.alignment)
                                .windowInsetsPadding(WindowInsets.navigationBars)
                                .padding(horizontal = 20.dp, vertical = PillOuterVerticalMargin),
                        ) {
                            ThumbDeckDock(
                                actions = deckState.actions,
                                selectedAction = when (tabNavigator.current) {
                                    LibraryTab -> ThumbDeckAction.LIBRARY
                                    BrowseTab -> ThumbDeckAction.SEARCH
                                    else -> null
                                },
                                resumeTitle = resumeTarget?.title,
                                onAction = { action ->
                                    when (action) {
                                        ThumbDeckAction.LIBRARY -> {
                                            if (tabNavigator.current != LibraryTab) {
                                                tabNavigator.current = LibraryTab
                                            } else {
                                                scope.launch { LibraryTab.onReselect(navigator) }
                                            }
                                        }
                                        ThumbDeckAction.SEARCH -> {
                                            if (tabNavigator.current != BrowseTab) {
                                                tabNavigator.current = BrowseTab
                                            } else {
                                                scope.launch { BrowseTab.onReselect(navigator) }
                                            }
                                        }
                                        ThumbDeckAction.RESUME -> resumeTarget?.let { target ->
                                            context.startActivity(
                                                ReaderActivity.newIntent(
                                                    context,
                                                    target.mangaId,
                                                    target.chapterId,
                                                ),
                                            )
                                        }
                                    }
                                },
                                onExpandToFullNav = {
                                    // Full navigation means the expanded pill:
                                    // clear the collapsed preference too, or the
                                    // full nav would render collapsed and hide
                                    // the other destinations.
                                    uiPreferences.floatingNavCollapsed.set(false)
                                    showFullNav = true
                                },
                                modifier = Modifier.onSizeChanged { measuredPillHeightPx = it.height },
                            )
                        }

                        AnimatedVisibility(
                            visible = deckState.isScrollHidden && !modalOverlayVisible,
                            enter = fadeIn() + slideInVertically { it / 2 },
                            exit = fadeOut() + slideOutVertically { it / 2 },
                            modifier = Modifier
                                .align(deckState.alignment)
                                .windowInsetsPadding(WindowInsets.navigationBars)
                                .padding(horizontal = 20.dp, vertical = PillOuterVerticalMargin),
                        ) {
                            ThumbDeckRevealHandle(
                                onReveal = {
                                    deckScrollTracker.reveal()
                                    deckScrollHidden = false
                                },
                                modifier = Modifier.onSizeChanged { measuredPillHeightPx = it.height },
                            )
                        }
                    }
                }
            }

            val goToLibraryTab = { tabNavigator.current = LibraryTab }

            BackHandler(enabled = tabNavigator.current != LibraryTab, onBack = goToLibraryTab)

            LaunchedEffect(Unit) {
                launch {
                    librarySearchEvent.receiveAsFlow().collectLatest {
                        goToLibraryTab()
                        LibraryTab.search(it)
                    }
                }
                launch {
                    openTabEvent.receiveAsFlow().collectLatest {
                        tabNavigator.current = when (it) {
                            is Tab.Library -> LibraryTab
                            Tab.Updates -> UpdatesTab
                            Tab.History -> HistoryTab
                            is Tab.Browse -> {
                                if (it.toExtensions) {
                                    BrowseTab.showExtension()
                                }
                                BrowseTab
                            }
                            is Tab.More -> MoreTab
                        }

                        if (it is Tab.Library && it.mangaIdToOpen != null) {
                            navigator.push(MangaScreen(it.mangaIdToOpen))
                        }
                        if (it is Tab.More && it.toDownloads) {
                            navigator.push(DownloadQueueScreen)
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun FloatingGlassNavPill(
        navState: FloatingNavResolvedState,
        dockEnd: Boolean,
        onFlipDock: () -> Unit,
        onToggleCollapsed: () -> Unit,
        modifier: Modifier = Modifier,
    ) {
        val tabNavigator = LocalTabNavigator.current
        val currentTab = tabNavigator.current

        Row(
            modifier = modifier
                .wrapContentWidth()
                .glassChrome(RoundedCornerShape(32.dp))
                .animateContentSize()
                .padding(horizontal = 6.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (navState.isCollapsedPill) {
                val expandIcon = if (dockEnd) {
                    MaterialSymbols.Rounded.KeyboardArrowLeft
                } else {
                    MaterialSymbols.Rounded.KeyboardArrowRight
                }
                if (dockEnd) {
                    IconButton(
                        onClick = onToggleCollapsed,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = expandIcon,
                            contentDescription = stringResource(MR.strings.action_expand_nav_pill),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                CollapsedActivePillItem(
                    tab = currentTab,
                    hasAnyUnreadBadge = hasAnyNavBadge(),
                    onExpand = onToggleCollapsed,
                )
                if (!dockEnd) {
                    IconButton(
                        onClick = onToggleCollapsed,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = expandIcon,
                            contentDescription = stringResource(MR.strings.action_expand_nav_pill),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                if (navState.isWideDockable && !dockEnd) {
                    WideDockControls(
                        dockEnd = false,
                        onFlipDock = onFlipDock,
                        onCollapse = onToggleCollapsed,
                    )
                    VerticalDivider(
                        modifier = Modifier
                            .height(24.dp)
                            .padding(horizontal = 2.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                    )
                }

                TABS.fastForEach { tab ->
                    FloatingNavItem(tab = tab)
                }

                if (navState.isWideDockable && dockEnd) {
                    VerticalDivider(
                        modifier = Modifier
                            .height(24.dp)
                            .padding(horizontal = 2.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                    )
                    WideDockControls(
                        dockEnd = true,
                        onFlipDock = onFlipDock,
                        onCollapse = onToggleCollapsed,
                    )
                }
            }
        }
    }

    @Composable
    private fun WideDockControls(
        dockEnd: Boolean,
        onFlipDock: () -> Unit,
        onCollapse: () -> Unit,
    ) {
        val collapseIcon = if (dockEnd) {
            MaterialSymbols.Rounded.KeyboardArrowRight
        } else {
            MaterialSymbols.Rounded.KeyboardArrowLeft
        }
        IconButton(
            onClick = onFlipDock,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = MaterialSymbols.Rounded.SwapCalls,
                contentDescription = stringResource(
                    if (dockEnd) MR.strings.action_dock_nav_left else MR.strings.action_dock_nav_right,
                ),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(
            onClick = onCollapse,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = collapseIcon,
                contentDescription = stringResource(MR.strings.action_collapse_nav_pill),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    @Composable
    private fun CollapsedActivePillItem(
        tab: cafe.adriel.voyager.navigator.tab.Tab,
        hasAnyUnreadBadge: Boolean,
        onExpand: () -> Unit,
    ) {
        val label = if (tab is BrowseTab) {
            stringResource(MR.strings.tab_new_stories)
        } else {
            tab.options.title
        }
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.primaryContainer)
                .clickable(
                    role = Role.Button,
                    onClick = onExpand,
                )
                .heightIn(min = 48.dp)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BadgedBox(
                badge = {
                    if (hasAnyUnreadBadge) {
                        Badge(
                            containerColor = MaterialTheme.inkCurlAccent,
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape),
                        )
                    }
                },
            ) {
                Icon(
                    painter = tab.options.icon!!,
                    contentDescription = label,
            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(20.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onPrimaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    @Composable
    private fun FloatingNavItem(tab: eu.kanade.presentation.util.Tab) {
        val tabNavigator = LocalTabNavigator.current
        val navigator = LocalNavigator.currentOrThrow
        val scope = rememberCoroutineScope()
        val selected = tabNavigator.current::class == tab::class
        val label = if (tab is BrowseTab) {
            stringResource(MR.strings.tab_new_stories)
        } else {
            tab.options.title
        }
        val badge = tabBadge(tab)

        val containerColor = if (selected) {
        MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surface.copy(alpha = 0f)
        }
        val contentColor = if (selected) {
        MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }

        Column(
            modifier = Modifier
                .clip(RoundedCornerShape(24.dp))
                .background(containerColor)
                .clickable(
                    role = Role.Tab,
                    onClick = {
                        if (!selected) {
                            tabNavigator.current = tab
                        } else {
                            scope.launch { tab.onReselect(navigator) }
                        }
                    },
                )
                .heightIn(min = 48.dp)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            BadgedBox(
                badge = { badge?.invoke() },
            ) {
                Icon(
                    painter = tab.options.icon!!,
                    contentDescription = label,
                    tint = contentColor,
                    modifier = Modifier.size(22.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    @Composable
    private fun hasAnyNavBadge(): Boolean {
        val context = LocalContext.current
        val total by produceState(initialValue = 0) {
            val graph = context.appGraph
            combine(
                graph.libraryPreferences.newShowUpdatesCount.changes(),
                graph.libraryPreferences.newUpdatesCount.changes(),
                graph.sourcePreferences.extensionUpdatesCount.changes(),
            ) { showUpdates, updatesCount, extCount ->
                (if (showUpdates) updatesCount else 0) + extCount
            }
                .collectLatest { value = it }
        }
        return total > 0
    }

    @Composable
    private fun tabBadge(tab: eu.kanade.presentation.util.Tab): (@Composable () -> Unit)? {
        val context = LocalContext.current
        val count by produceState(initialValue = 0, tab) {
            val graph = context.appGraph
            when (tab) {
                is UpdatesTab -> {
                    combine(
                        graph.libraryPreferences.newShowUpdatesCount.changes(),
                        graph.libraryPreferences.newUpdatesCount.changes(),
                    ) { show, count ->
                        if (show) count else 0
                    }
                        .collectLatest { value = it }
                }

                is BrowseTab -> {
                    graph.sourcePreferences.extensionUpdatesCount.changes()
                        .collectLatest { value = it }
                }

                else -> value = 0
            }
        }
        if (count <= 0) return null
        return {
            Badge(
                containerColor = MaterialTheme.inkCurlAccent,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                val desc = when (tab) {
                    is UpdatesTab -> pluralStringResource(
                        MR.plurals.notification_chapters_generic,
                        count = count,
                        count,
                    )

                    is BrowseTab -> pluralStringResource(
                        MR.plurals.update_check_notification_ext_updates,
                        count = count,
                        count,
                    )

                    else -> null
                }
                Text(
                    text = count.toString(),
                    modifier = Modifier.semantics {
                        if (desc != null) contentDescription = desc
                    },
                )
            }
        }
    }

    suspend fun search(query: String) {
        librarySearchEvent.send(query)
    }

    suspend fun openTab(tab: Tab) {
        openTabEvent.send(tab)
    }

    suspend fun showBottomNav(show: Boolean) {
        showBottomNavEvent.send(show)
    }

    sealed interface Tab {
        data class Library(val mangaIdToOpen: Long? = null) : Tab
        data object Updates : Tab
        data object History : Tab
        data class Browse(val toExtensions: Boolean = false) : Tab
        data class More(val toDownloads: Boolean) : Tab
    }
}
