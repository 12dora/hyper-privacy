package io.github.hyperprivacy.ui.apps

/* Pure rules of the Apps tab's batch operations: what can be selected and what a batch really changes. */

/** Whether the Apps tab can select [this]: protection can be written and its scan has finished (or failed). */
internal fun UserAppUi.selectable(canEdit: Boolean): Boolean = canEdit && scan != ScanState.PENDING

/** The packages of [apps] that can be selected, in list order. */
internal fun selectablePackages(apps: List<UserAppUi>, canEdit: Boolean): List<String> =
    apps.filter { it.selectable(canEdit) }.map { it.packageName }

/** [selection] with [packages] added ([selected]) or removed. */
internal fun toggleSelection(selection: Set<String>, packages: Collection<String>, selected: Boolean): Set<String> =
    if (selected) selection + packages else selection - packages.toSet()

/** The part of [selection] that is not among [selectable] any more (filtered out, or no longer editable). */
internal fun staleSelection(selection: Set<String>, selectable: Collection<String>): Set<String> =
    selection - selectable.toSet()

/**
 * The packages a switch of protection to [on] really writes: not those whose scan is still pending
 * ([isPending], also an unknown app) and not those already in that state ([isProtected]).
 * Order and uniqueness follow [packages].
 */
internal fun batchWrites(
    packages: Collection<String>,
    on: Boolean,
    isProtected: (String) -> Boolean,
    isPending: (String) -> Boolean,
): List<String> = packages.distinct().filter { !isPending(it) && isProtected(it) != on }

/** [batchWrites] as the page shows it: what turning [packages] on or off would change. */
internal fun AppsUi.batchTargets(packages: Collection<String>, on: Boolean): List<String> {
    val byPackage = apps.associateBy { it.packageName }
    return batchWrites(
        packages = packages,
        on = on,
        isProtected = { byPackage[it]?.protected == true },
        isPending = { byPackage[it]?.scan.let { scan -> scan == null || scan == ScanState.PENDING } },
    )
}

/** Protected apps that lack LSPosed scope and have no request open: what the page offers to ask for in one go. */
internal fun scopeCandidates(apps: List<UserAppUi>): List<String> =
    apps.filter { it.awaitingScope && !it.requesting }.map { it.packageName }

/**
 * Whether the one-time "long-press to select" hint shows: only to someone who can use it (can edit, at
 * least one [selectableCount]), on the plain list (loaded, not searching, not already selecting), and
 * until it was [seen] (dismissed, or multi-select used).
 */
internal fun showSelectHint(
    seen: Boolean,
    canEdit: Boolean,
    loaded: Boolean,
    searching: Boolean,
    selecting: Boolean,
    selectableCount: Int,
): Boolean = !seen && canEdit && loaded && !searching && !selecting && selectableCount > 0
