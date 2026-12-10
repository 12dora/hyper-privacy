package io.github.hyperprivacy.ui.rootless

import androidx.annotation.StringRes
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import io.github.hyperprivacy.R
import io.github.hyperprivacy.core.rule.Rule
import io.github.hyperprivacy.ui.LocalLanguageTag
import io.github.hyperprivacy.ui.components.SwitchRow

/** One firewall rule: the catalog's own title and summary, or its impact, or a note on why it does nothing. */
@Composable
internal fun RuleSwitchRow(item: RootlessRuleUi, rule: Rule, idle: Boolean, onChange: (String, Boolean) -> Unit) {
    val tag = LocalLanguageTag.current
    val hint = item.state.hintRes()
    val impact = rule.impact?.let { stringResource(R.string.rule_impact, it.resolve(tag)) }
    SwitchRow(
        title = rule.title.resolve(tag),
        checked = item.enabled && item.state.switchable(),
        enabled = idle && item.state.switchable(),
        onCheckedChange = { onChange(item.ruleId, it) },
        summary = hint?.let { stringResource(it) } ?: impact ?: rule.summary.resolve(tag),
        summaryColor = if (item.state == RootlessRuleState.PENDING) {
            MaterialTheme.colorScheme.tertiary
        } else {
            Color.Unspecified
        },
    )
}

/** A note replacing the rule summary, only for states the switch alone does not tell. */
@StringRes
private fun RootlessRuleState.hintRes(): Int? = when (this) {
    RootlessRuleState.NOT_INSTALLED -> R.string.health_not_installed
    RootlessRuleState.UNSUPPORTED -> R.string.rootless_rule_unsupported
    RootlessRuleState.PENDING -> R.string.rule_missed
    RootlessRuleState.OFF, RootlessRuleState.BLOCKED -> null
}

/** There is nothing to cut for an app that is missing or shares its uid. */
private fun RootlessRuleState.switchable(): Boolean =
    this != RootlessRuleState.NOT_INSTALLED && this != RootlessRuleState.UNSUPPORTED
