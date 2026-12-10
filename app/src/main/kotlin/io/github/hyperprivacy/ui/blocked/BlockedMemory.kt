package io.github.hyperprivacy.ui.blocked

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

/** The two views of the blocked-count page. */
internal enum class BlockedView { RULE, APP }

/**
 * Blocked-count page state that must outlive the page while a rule's page is pushed over it (the
 * navigation shows only the top page): the view, the unfolded groups and the list position. Held by
 * the navigation shell like the tabs' memory, saveable, and [reset] whenever the page is opened anew.
 */
@Stable
internal class BlockedMemory(
    view: MutableState<BlockedView>,
    expanded: MutableState<List<String>>,
    val list: LazyListState,
) {
    var view by view

    /** Keys of the sections, apps and lists unfolded past their top entries. */
    var expanded by expanded
        private set

    fun toggle(key: String) {
        expanded = if (key in expanded) expanded - key else expanded + key
    }

    /** Folds everything again (the counts were cleared). */
    fun collapse() {
        expanded = emptyList()
    }

    /** Back to the first view, folded, at the top: the page is opened from Overview. */
    fun reset() {
        view = BlockedView.RULE
        collapse()
        list.requestScrollToItem(0)
    }
}

@Composable
internal fun rememberBlockedMemory(): BlockedMemory {
    val view = rememberSaveable { mutableStateOf(BlockedView.RULE) }
    val expanded = rememberSaveable { mutableStateOf(listOf<String>()) }
    val list = rememberLazyListState()
    return remember(view, expanded, list) { BlockedMemory(view, expanded, list) }
}
