package io.github.hyperprivacy.ui.blocked

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import io.github.hyperprivacy.R
import io.github.hyperprivacy.ui.Dimens
import io.github.hyperprivacy.ui.LocalLanguageTag
import io.github.hyperprivacy.ui.components.AppIcon
import java.text.NumberFormat

/* The rows of the blocked-count page. */

private const val EXPANDED_ROTATION = 180f
internal const val APP_KEY_PREFIX = "app:"

/** One row of a grouped card on this page. */
internal sealed interface Line {
    val key: String

    /** A rule with its count; opens the rule's page when it has one. */
    data class Rule(val row: CountRow, val parent: String) : Line {
        override val key: String get() = "rule/$parent/${row.key}"
    }

    /** An app with its total; folds out its own rules below it. */
    data class App(val app: AppCount, val expanded: Boolean) : Line {
        override val key: String get() = "app/${app.packageName}"
    }

    /** The "show all" / "show less" row of the list or group [group]. */
    data class More(val group: String, val total: Int, val expanded: Boolean, val apps: Boolean) : Line {
        override val key: String get() = "more/$group"
    }
}

/** What the rows of the page do. */
internal class LineActions(
    val openRule: (String) -> Unit,
    val isOpenable: (String) -> Boolean,
    val toggle: (String) -> Unit,
)

@Composable
internal fun LineRow(line: Line, actions: LineActions) {
    when (line) {
        is Line.Rule -> {
            val id = line.row.ruleId
            CountRowLayout(
                title = line.row.label.text(),
                hits = line.row.hits,
                // Rows under an app are its breakdown: indented, so they read as part of it.
                indent = line.parent.startsWith(APP_KEY_PREFIX),
                onClick = id?.takeIf(actions.isOpenable)?.let { ruleId -> { actions.openRule(ruleId) } },
            )
        }

        is Line.App -> AppRow(line.app, line.expanded) { actions.toggle(APP_KEY_PREFIX + line.app.packageName) }

        is Line.More -> MoreRow(line) { actions.toggle(line.group) }
    }
}

@Composable
private fun CountLabel.text(): String = when (this) {
    is CountLabel.Named -> text.resolve(LocalLanguageTag.current)
    CountLabel.Suspect -> stringResource(R.string.sdk_suspect_title)
    is CountLabel.Unknown -> ruleId
}

/** A title with its count on the right; clickable when [onClick] is given. */
@Composable
private fun CountRowLayout(title: String, hits: Long, indent: Boolean, onClick: (() -> Unit)?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = Dimens.RowMinHeight)
            .then(
                if (onClick != null) {
                    Modifier.clickable(role = Role.Button, onClick = onClick)
                } else {
                    Modifier.semantics(mergeDescendants = true) {}
                },
            )
            .padding(
                start = if (indent) Dimens.Gutter + Dimens.ListIcon + Dimens.Gutter else Dimens.Gutter,
                end = Dimens.Gutter,
                top = Dimens.RowVertical,
                bottom = Dimens.RowVertical,
            ),
        horizontalArrangement = Arrangement.spacedBy(Dimens.Gutter),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = if (indent) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        CountText(hits)
    }
}

@Composable
private fun AppRow(app: AppCount, expanded: Boolean, onToggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val rotation by animateFloatAsState(if (expanded) EXPANDED_ROTATION else 0f, label = "blockedAppChevron")
    val stateLabel = stringResource(if (expanded) R.string.state_expanded else R.string.state_collapsed)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = Dimens.TallRowMinHeight)
            .clickable(role = Role.Button, onClick = onToggle)
            .semantics { stateDescription = stateLabel }
            .padding(start = Dimens.Gutter, end = Dimens.Small, top = Dimens.RowVertical, bottom = Dimens.RowVertical),
        horizontalArrangement = Arrangement.spacedBy(Dimens.Gutter),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(app.packageName, Dimens.ListIcon)
        Text(
            text = app.label,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        CountText(app.total)
        Icon(
            imageVector = Icons.Filled.KeyboardArrowDown,
            contentDescription = null,
            tint = colors.onSurfaceVariant,
            modifier = Modifier.rotate(rotation),
        )
    }
}

@Composable
private fun MoreRow(line: Line.More, onClick: () -> Unit) {
    val text = when {
        line.expanded -> stringResource(R.string.blocked_show_less)
        line.apps -> pluralStringResource(R.plurals.blocked_show_all_apps, line.total, line.total)
        else -> pluralStringResource(R.plurals.blocked_show_all_rules, line.total, line.total)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = Dimens.TouchTarget)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Dimens.Gutter, vertical = Dimens.RowVertical),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
internal fun CountText(hits: Long) {
    Text(
        text = NumberFormat.getIntegerInstance().format(hits),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
