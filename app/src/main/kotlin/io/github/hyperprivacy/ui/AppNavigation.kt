package io.github.hyperprivacy.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.NavigationEventTransitionState
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import io.github.hyperprivacy.ModuleConnection
import io.github.hyperprivacy.R
import io.github.hyperprivacy.ui.app.AppScreen
import io.github.hyperprivacy.ui.blocked.BlockedMemory
import io.github.hyperprivacy.ui.blocked.BlockedScreen
import io.github.hyperprivacy.ui.blocked.rememberBlockedMemory
import io.github.hyperprivacy.ui.detail.RuleDetailScreen
import io.github.hyperprivacy.ui.health.HealthScreen
import io.github.hyperprivacy.ui.rootless.RootlessScreen
import io.github.hyperprivacy.ui.search.SearchScreen
import io.github.hyperprivacy.ui.settings.EndpointsScreen
import io.github.hyperprivacy.ui.settings.LauncherIcon
import io.github.hyperprivacy.ui.settings.LauncherIconState
import io.github.hyperprivacy.ui.settings.SettingsScreen
import io.github.hyperprivacy.ui.settings.rememberBackupActions
import io.github.hyperprivacy.ui.theme.Appearance
import io.github.hyperprivacy.ui.theme.AppearanceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val SLIDE_DIVISOR = 4
private const val BACK_SCALE_DELTA = 0.1f
private val BackShape = RoundedCornerShape(28.dp)

/** Catalogs up to this size open with every category unfolded; larger ones start folded. */
private const val EXPAND_ALL_MAX_RULES = 16

/** Deeper pages slide in from the end; going back reverses the motion. */
private fun AnimatedContentTransitionScope<List<Route>>.pageTransition(): ContentTransform {
    val direction = if (targetState.size >= initialState.size) 1 else -1
    return (slideInHorizontally { direction * it / SLIDE_DIVISOR } + fadeIn()) togetherWith
        (slideOutHorizontally { -direction * it / SLIDE_DIVISOR } + fadeOut())
}

/** The back stack, root first. Pushing the current top again is a no-op (double taps). */
@Stable
internal class Navigator(private val holder: MutableState<List<Route>>) {
    val stack: List<Route> get() = holder.value

    fun push(route: Route) {
        if (stack.last() != route) holder.value = stack + route
    }

    fun pop() {
        if (stack.size > 1) holder.value = stack.dropLast(1)
    }

    /** Back to the tabs, dropping every page pushed over them. */
    fun popToRoot() {
        if (stack.size > 1) holder.value = stack.take(1)
    }
}

/** Everything the pages share: the model, the back stack, the selected tab and each tab's state. */
@Stable
internal class Shell(
    val model: UiModel,
    val nav: Navigator,
    tab: MutableState<Tab>,
    val overview: TabScroll,
    val system: SystemMemory,
    val apps: AppsMemory,
    /** The blocked-count page's view, unfolded groups and position, kept while a rule is open over it. */
    val blocked: BlockedMemory,
    val snackbar: SnackbarHostState,
    /** Outlives every page: work started from a page (a write, its undo snackbar) is not cut short by leaving it. */
    val scope: CoroutineScope,
) {
    var tab by tab

    /** Selecting the current tab again scrolls it back to the top. */
    fun select(target: Tab, scope: CoroutineScope) {
        if (target != tab) {
            tab = target
            return
        }
        val scroll = when (target) {
            Tab.OVERVIEW -> overview
            Tab.SYSTEM -> system.scroll
            Tab.APPS -> apps.scroll
        }
        scope.launch { scroll.reset() }
    }

    /**
     * Back: a deeper page first, then the selection and an open search of the Apps tab, then from another tab to
     * Overview; on Overview the system takes it (exit).
     */
    val canGoBack: Boolean get() = nav.stack.size > 1 || tab != Tab.OVERVIEW

    fun back() {
        when {
            nav.stack.size > 1 -> {
                // Leaving the search forgets what was typed; opening a result and returning does not.
                if (nav.stack.last() == Route.Search) system.query = ""
                nav.pop()
            }

            tab == Tab.APPS && apps.selecting -> apps.clearSelection()

            tab == Tab.APPS && apps.searching -> apps.closeSearch()

            else -> tab = Tab.OVERVIEW
        }
    }
}

@Composable
internal fun AppNavigation(model: UiModel) {
    val state by model.state.collectAsStateWithLifecycle()
    val stackHolder = rememberSaveable(stateSaver = Route.StackSaver) { mutableStateOf(listOf<Route>(Route.Tabs)) }
    val tabHolder = rememberSaveable { mutableStateOf(Tab.OVERVIEW) }
    val overview = rememberTabScroll()
    val system = rememberSystemMemory()
    val apps = rememberAppsMemory()
    val blocked = rememberBlockedMemory()
    val snackbar = remember { SnackbarHostState() }
    val shellScope = rememberCoroutineScope()
    val shell = remember(model, stackHolder, tabHolder, overview, system, apps, blocked, snackbar, shellScope) {
        Shell(model, Navigator(stackHolder), tabHolder, overview, system, apps, blocked, snackbar, shellScope)
    }
    ScopeMessages(shell)
    ExitAlertPrompt(shell)
    // Default unfolding is a one-off effect of the first state, not a write made while composing.
    LaunchedEffect(state.loaded) {
        if (state.loaded && system.expanded == null) {
            val keys = state.byCategory.map { it.key }
            system.expanded = if (state.rules.size <= EXPAND_ALL_MAX_RULES) keys else emptyList()
        }
    }

    val backState = rememberNavigationEventState(NavigationEventInfo.None)
    NavigationBackHandler(
        state = backState,
        isBackEnabled = shell.canGoBack,
        onBackCancelled = {},
        onBackCompleted = shell::back,
    )
    val backProgress = {
        (backState.transitionState as? NavigationEventTransitionState.InProgress)?.latestEvent?.progress ?: 0f
    }

    AnimatedContent(targetState = shell.nav.stack, transitionSpec = { pageTransition() }, label = "route") { target ->
        when (val route = target.last()) {
            Route.Tabs -> TabsPage(state, shell)
            else -> Page(route, state, shell, Modifier.predictiveBack(backProgress))
        }
    }
}

/** A page pushed over the tabs. */
@Composable
private fun Page(route: Route, state: UiState, shell: Shell, modifier: Modifier) {
    val model = shell.model
    val nav = shell.nav
    val toggleRule: (String, Boolean) -> Unit = { id, on -> model.setRulesEnabled(listOf(id), on) }
    val openRule: (String) -> Unit = { nav.push(Route.RuleDetail(it)) }
    when (route) {
        Route.Settings -> SettingsPage(state, shell, modifier)

        Route.Search -> SearchPage(state, toggleRule, openRule, shell, modifier)

        Route.Health -> HealthScreen(state, openRule, rememberReportExport(model), nav::pop, modifier)

        Route.Endpoints -> EndpointsScreen(state, model::refreshObserved, model::clearObserved, nav::pop, modifier)

        Route.Blocked -> BlockedScreen(state, openRule, model.counts::clear, nav::pop, modifier, shell.blocked)

        Route.Conflicts -> ConflictsPage(state, shell, modifier)

        Route.Rootless -> RootlessScreen(model.rootless, nav::pop, modifier)

        is Route.App, Route.AppDefaults, Route.Allowlist, is Route.UserApp, is Route.RuleDetail ->
            DetailPage(route, state, shell, modifier)

        // The root is shown by TabsPage, never as a pushed page.
        Route.Tabs -> Unit
    }
}

/** The pages about one rule or app, and the lists that edit what apps start with. */
@Composable
private fun DetailPage(route: Route, state: UiState, shell: Shell, modifier: Modifier) {
    val model = shell.model
    val nav = shell.nav
    val toggleRule: (String, Boolean) -> Unit = { id, on -> model.setRulesEnabled(listOf(id), on) }
    val openRule: (String) -> Unit = { nav.push(Route.RuleDetail(it)) }
    when (route) {
        // Until the first state arrives there is nothing to show, and "not found" would flash.
        is Route.App -> if (state.loaded) {
            AppScreen(route.packageName, state, toggleRule, openRule, nav::pop, modifier)
        }

        Route.AppDefaults -> AppDefaultsPage(state, model.trackers, nav, modifier)

        Route.Allowlist -> AllowlistPage(state, model.trackers, nav, modifier)

        is Route.UserApp -> UserAppPage(route.packageName, state, model.trackers, nav, shell.apps, modifier)

        is Route.RuleDetail -> if (state.loaded) {
            RuleDetailScreen(
                item = state.rule(route.ruleId),
                module = state.module,
                onToggle = { toggleRule(route.ruleId, it) },
                onBack = nav::pop,
                modifier = modifier,
            )
        }

        else -> Unit
    }
}

@Composable
private fun SettingsPage(state: UiState, shell: Shell, modifier: Modifier) {
    val model = shell.model
    val nav = shell.nav
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val live = model is MainViewModel
    val service by ModuleConnection.service.collectAsStateWithLifecycle()
    val frameworkBound = service != null
    var launcherIcon by remember(context, live, frameworkBound) {
        mutableStateOf(
            if (live) LauncherIcon.state(context, frameworkBound) else LauncherIconState(canHide = true),
        )
    }
    LaunchedEffect(lifecycle, context, live, frameworkBound) {
        if (!live) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            launcherIcon = LauncherIcon.state(context, frameworkBound)
        }
    }
    val appearance by AppearanceStore.appearance.collectAsStateWithLifecycle()
    SettingsScreen(
        state = state,
        appearance = appearance ?: Appearance(),
        onAppearanceChange = { next -> AppearanceStore.update { next } },
        onBack = nav::pop,
        onOpenHealth = { nav.push(Route.Health) },
        onExport = rememberReportExport(model),
        backup = rememberBackupActions(model.config),
        onDiagnosticChange = { model.setSwitch(ModuleSwitch.DIAGNOSTICS, it) },
        onSelfHideChange = { model.setSwitch(ModuleSwitch.SELF_HIDE, it) },
        launcherIcon = launcherIcon,
        onLauncherIconHiddenChange = { hide ->
            launcherIcon = if (live) {
                LauncherIcon.setHidden(context, hide, frameworkBound)
            } else {
                LauncherIcon.toggle(
                    current = launcherIcon,
                    hide = hide,
                    live = false,
                    setComponentState = {},
                    readState = { launcherIcon },
                )
            }
        },
        onResetDefaults = model::resetDefaults,
        onOpenEndpoints = { nav.push(Route.Endpoints) },
        onOpenConflicts = { nav.push(Route.Conflicts) },
        onOpenAllowlist = { nav.push(Route.Allowlist) },
        onRefreshObserved = model::refreshObserved,
        modifier = modifier,
    )
}

@Composable
private fun SearchPage(
    state: UiState,
    onToggleRule: (String, Boolean) -> Unit,
    onOpenRule: (String) -> Unit,
    shell: Shell,
    modifier: Modifier,
) {
    // The query lives in the System tab's memory: this page is disposed while a result is open.
    val system = shell.system
    SearchScreen(
        state = state,
        query = system.query,
        onQueryChange = { system.query = it },
        onToggleRule = onToggleRule,
        onOpenRule = onOpenRule,
        onOpenApp = { shell.nav.push(Route.App(it)) },
        onBack = shell::back,
        modifier = modifier,
    )
}

/**
 * The one collector of scope request outcomes (Home's and Apps', merged per answer by the broker):
 * each is shown once, on the snackbar host of the page in front (Overview, or the Apps list and app
 * pages). On a page without one it waits [SCOPE_MESSAGE_WAIT_MS] for the user to reach one, then is
 * dropped; a shown one is withdrawn after [LONG_SNACKBAR_MS], so none sits on a host whose page
 * was left, to pop up later.
 */
@Composable
private fun ScopeMessages(shell: Shell) {
    val resources = LocalResources.current
    var pending by remember { mutableStateOf<ScopeResult?>(null) }
    val device = shell.model.device
    LaunchedEffect(device) { device.messages.collect { pending = it } }
    ShowOnScopeHost(shell, pending?.let { resources.getString(it.messageRes()) }) { pending = null }
}

@Composable
internal fun ShowOnScopeHost(shell: Shell, message: String?, onConsumed: () -> Unit) {
    val host = shell.scopeHost()
    LaunchedEffect(message, host) {
        val text = message ?: return@LaunchedEffect
        if (host == null) {
            delay(SCOPE_MESSAGE_WAIT_MS)
            onConsumed()
            return@LaunchedEffect
        }
        onConsumed()
        host.currentSnackbarData?.dismiss()
        // On the shell's scope: clearing the message restarts this effect, which must not cancel the snackbar.
        shell.scope.launch {
            withTimeoutOrNull(LONG_SNACKBAR_MS) {
                host.showSnackbar(text, duration = SnackbarDuration.Long)
            }
        }
    }
}

/** The snackbar host of the page in front, if it has one. */
private fun Shell.scopeHost(): SnackbarHostState? {
    val top = nav.stack.last()
    return when {
        top is Route.UserApp -> apps.snackbar
        top != Route.Tabs -> null
        tab == Tab.OVERVIEW -> snackbar
        tab == Tab.APPS -> apps.snackbar
        else -> null
    }
}

/** How long an outcome waits for a page that can show it. */
private const val SCOPE_MESSAGE_WAIT_MS = 10_000L

/**
 * How long a [SnackbarDuration.Long] snackbar is left on a shell host: a little over its own
 * duration, which ends it on a page still in front; on a page left meanwhile it is withdrawn.
 */
internal const val LONG_SNACKBAR_MS = 10_500L

internal fun ScopeResult.messageRes(): Int = when (this) {
    ScopeResult.APPROVED -> R.string.scope_approved
    ScopeResult.APPROVED_REBOOT -> R.string.scope_approved_reboot
    ScopeResult.DENIED -> R.string.scope_denied
    ScopeResult.NO_RESPONSE -> R.string.scope_no_response
    ScopeResult.UNSUPPORTED -> R.string.scope_unsupported
}

/** Shrinks and rounds the page while the back gesture is in progress. */
private fun Modifier.predictiveBack(progress: () -> Float): Modifier = graphicsLayer {
    val fraction = progress()
    val scale = 1f - BACK_SCALE_DELTA * fraction
    scaleX = scale
    scaleY = scale
    shape = BackShape
    clip = fraction > 0f
}
