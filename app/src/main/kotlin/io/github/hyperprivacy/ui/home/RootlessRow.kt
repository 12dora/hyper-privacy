package io.github.hyperprivacy.ui.home

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import io.github.hyperprivacy.R
import io.github.hyperprivacy.ui.HyperPrivacyTheme
import io.github.hyperprivacy.ui.components.AppIcons
import io.github.hyperprivacy.ui.components.IconBadge
import io.github.hyperprivacy.ui.components.NavRow
import io.github.hyperprivacy.ui.rootless.RootlessRuleState
import io.github.hyperprivacy.ui.rootless.RootlessUi
import io.github.hyperprivacy.ui.rootless.sampleRootless

/** Something is wrong: a cut failed, earlier cuts are still in place, or an enabled rule is not applied. */
private fun RootlessUi.needsAttention(): Boolean =
    failed || cleanupPending || (enabled && rules.any { it.state == RootlessRuleState.PENDING })

/**
 * The way into rootless mode, shown under the status row while the module is inactive: what it does,
 * how many apps it blocks, or a warning when it is on but not in effect.
 */
@Composable
internal fun RootlessRow(rootless: RootlessUi, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val warning = rootless.needsAttention()
    val blocked = rootless.blockedCount
    val summary = when {
        rootless.cleanupPending -> stringResource(R.string.rootless_cleanup)
        warning -> stringResource(R.string.rootless_entry_warning)
        rootless.active -> pluralStringResource(R.plurals.rootless_entry_active, blocked, blocked)
        else -> stringResource(R.string.rootless_entry_off)
    }
    NavRow(
        title = stringResource(R.string.rootless_title),
        summary = summary,
        summaryColor = if (warning) colors.tertiary else Color.Unspecified,
        onClick = onClick,
        leading = {
            when {
                warning -> IconBadge(AppIcons.ShieldAlert, colors.tertiaryContainer, colors.onTertiaryContainer)
                rootless.active -> IconBadge(AppIcons.Shield, colors.primaryContainer, colors.onPrimaryContainer)
                else -> IconBadge(AppIcons.Shield, colors.secondaryContainer, colors.onSecondaryContainer)
            }
        },
    )
}

@Preview(showBackground = true)
@Composable
private fun RootlessRowPreview() {
    HyperPrivacyTheme { RootlessRow(sampleRootless(), onClick = {}) }
}

@Preview(showBackground = true)
@Composable
private fun RootlessRowOffPreview() {
    HyperPrivacyTheme { RootlessRow(RootlessUi(available = true), onClick = {}) }
}
