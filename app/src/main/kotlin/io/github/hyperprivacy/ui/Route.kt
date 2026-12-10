package io.github.hyperprivacy.ui

import androidx.compose.runtime.saveable.Saver

/** The three destinations of the bottom navigation bar, all shown by [Route.Tabs]. */
internal enum class Tab { OVERVIEW, SYSTEM, APPS }

/** Where the user is. [Tabs] is the root of a small back stack; every other page pushes over it. */
internal sealed interface Route {
    /** The bottom-bar destinations ([Tab]); which one is shown is kept apart from the stack. */
    data object Tabs : Route

    data object Settings : Route

    data object Search : Route

    data object Health : Route

    /** What was blocked how often, by rule and by app. */
    data object Blocked : Route

    /** Endpoints recorded in diagnostic mode. */
    data object Endpoints : Route

    /** Rootless mode: the firewall rules applied through Shizuku. */
    data object Rootless : Route

    data class RuleDetail(val ruleId: String) : Route

    /** A system app the catalog covers. */
    data class App(val packageName: String) : Route

    /** What a newly protected user-installed app starts with. */
    data object AppDefaults : Route

    /** Other installed modules that overlap with this one, and what to do about each. */
    data object Conflicts : Route

    /** Apps left visible to apps that have app-list hiding on. */
    data object Allowlist : Route

    /** A user-installed app and its protection. */
    data class UserApp(val packageName: String) : Route

    fun encode(): String = when (this) {
        Tabs -> TABS
        Settings -> SETTINGS
        Search -> SEARCH
        Health -> HEALTH
        Endpoints -> ENDPOINTS
        Blocked -> BLOCKED
        AppDefaults -> APP_DEFAULTS
        Allowlist -> ALLOWLIST
        Conflicts -> CONFLICTS
        Rootless -> ROOTLESS
        is RuleDetail -> RULE_PREFIX + ruleId
        is App -> APP_PREFIX + packageName
        is UserApp -> USER_APP_PREFIX + packageName
    }

    companion object {
        private const val TABS = "tabs"
        private const val SETTINGS = "settings"
        private const val SEARCH = "search"
        private const val HEALTH = "health"
        private const val ENDPOINTS = "endpoints"
        private const val BLOCKED = "blocked"
        private const val APP_DEFAULTS = "app-defaults"
        private const val ALLOWLIST = "allowlist"
        private const val CONFLICTS = "conflicts"
        private const val ROOTLESS = "rootless"
        private const val RULE_PREFIX = "rule:"
        private const val APP_PREFIX = "app:"
        private const val USER_APP_PREFIX = "user-app:"

        /** Saves the whole back stack, root first; unknown entries are dropped and the root is always [Tabs]. */
        val StackSaver: Saver<List<Route>, ArrayList<String>> = Saver(
            save = { stack -> ArrayList(stack.map { it.encode() }) },
            restore = { saved -> listOf(Tabs) + saved.mapNotNull(::decode).filter { it != Tabs } },
        )

        /** The pages without an argument, by their saved name. */
        private val PAGES: Map<String, Route> by lazy {
            listOf(Tabs, Settings, Search, Health, Endpoints, Blocked, AppDefaults, Allowlist, Conflicts, Rootless)
                .associateBy { it.encode() }
        }

        private fun decode(text: String): Route? = PAGES[text] ?: when {
            text.startsWith(RULE_PREFIX) -> RuleDetail(text.removePrefix(RULE_PREFIX))
            text.startsWith(APP_PREFIX) -> App(text.removePrefix(APP_PREFIX))
            text.startsWith(USER_APP_PREFIX) -> UserApp(text.removePrefix(USER_APP_PREFIX))
            else -> null
        }
    }
}
