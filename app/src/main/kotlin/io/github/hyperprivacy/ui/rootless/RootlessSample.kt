package io.github.hyperprivacy.ui.rootless

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/* Sample data for previews and debug demo mode: a fixed state, actions do nothing. */

/** Shizuku connected, rootless mode on, one rule per state worth seeing. */
internal fun sampleRootless(): RootlessUi = RootlessUi(
    available = true,
    shizuku = ShizukuState.READY,
    enabled = true,
    rules = listOf(
        RootlessRuleUi("analytics.firewall", enabled = true, state = RootlessRuleState.BLOCKED),
        RootlessRuleUi("msa.firewall", enabled = true, state = RootlessRuleState.PENDING),
        RootlessRuleUi("systemhelper.firewall", enabled = true, state = RootlessRuleState.BLOCKED),
        RootlessRuleUi("simactivate.firewall", enabled = false, state = RootlessRuleState.NOT_INSTALLED),
    ),
)

/** A [RootlessModel] that always reports [ui]. */
internal class StaticRootless(ui: RootlessUi) : RootlessModel {
    override val state: StateFlow<RootlessUi> = MutableStateFlow(ui).asStateFlow()

    override fun refresh() = Unit

    override fun setEnabled(on: Boolean) = Unit

    override fun setRuleEnabled(ruleId: String, on: Boolean) = Unit

    override fun requestPermission() = Unit

    override fun openShizuku() = Unit
}
