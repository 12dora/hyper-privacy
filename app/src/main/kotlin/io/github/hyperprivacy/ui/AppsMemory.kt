package io.github.hyperprivacy.ui

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import io.github.hyperprivacy.ui.apps.toggleSelection

/**
 * Apps tab state that must outlive the tab while another tab or an app's page is shown (pages are
 * swapped by the navigation's `AnimatedContent`): the filter, the search, the apps picked for a batch, the list
 * and title bar positions, and the snackbar host both Apps pages show (scope request outcomes are routed
 * to it by the navigation shell while one of them is in front).
 */
@Stable
internal class AppsMemory(
    onlyTrackers: MutableState<Boolean>,
    searching: MutableState<Boolean>,
    query: MutableState<String>,
    selected: MutableState<Set<String>>,
    val scroll: TabScroll,
) {
    var onlyTrackers by onlyTrackers
    var searching by searching
    var query by query

    /** Apps picked for a batch; selecting is on while any is picked. */
    var selected by selected
        private set
    val snackbar = SnackbarHostState()

    val selecting: Boolean get() = selected.isNotEmpty()

    fun select(packages: Collection<String>, on: Boolean) {
        selected = toggleSelection(selected, packages, on)
        // Using multi-select once is as good as having read the hint.
        if (on && packages.isNotEmpty()) UiHints.markSelectSeen()
    }

    fun clearSelection() {
        selected = emptySet()
    }

    /** Leaves search mode and forgets the query. */
    fun closeSearch() {
        searching = false
        query = ""
    }
}

@Composable
internal fun rememberAppsMemory(): AppsMemory {
    val onlyTrackers = rememberSaveable { mutableStateOf(false) }
    val searching = rememberSaveable { mutableStateOf(false) }
    val query = rememberSaveable { mutableStateOf("") }
    val selected = rememberSaveable(stateSaver = SelectionSaver) { mutableStateOf(emptySet<String>()) }
    val scroll = rememberTabScroll()
    val memory = remember(onlyTrackers, searching, query, selected, scroll) {
        AppsMemory(onlyTrackers, searching, query, selected, scroll)
    }
    return memory
}

private val SelectionSaver = listSaver<Set<String>, String>(save = { it.toList() }, restore = { it.toSet() })
