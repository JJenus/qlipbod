package dev.qlipbod.app.android.ui.screens.clipboard

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.qlipbod.app.android.ui.components.ButtonStyle
import dev.qlipbod.app.android.ui.components.ClipRow
import dev.qlipbod.app.android.ui.components.EmptyState
import dev.qlipbod.app.android.ui.components.FilterChip
import dev.qlipbod.app.android.ui.components.IconAction
import dev.qlipbod.app.android.ui.components.NoticeBanner
import dev.qlipbod.app.android.ui.components.NoticeTone
import dev.qlipbod.app.android.ui.components.PageHeader
import dev.qlipbod.app.android.ui.components.Panel
import dev.qlipbod.app.android.ui.components.QlipbodButton
import dev.qlipbod.app.android.ui.components.QlipbodDialog
import dev.qlipbod.app.android.ui.components.QlipbodTextField
import dev.qlipbod.app.android.ui.state.ClipboardEntryKind
import dev.qlipbod.app.android.ui.state.ClipboardEntryUi
import dev.qlipbod.app.android.ui.state.ClipboardFilter
import dev.qlipbod.app.android.ui.state.ClipboardFilterOptionUi
import dev.qlipbod.app.android.ui.state.ClipboardUi
import dev.qlipbod.app.android.ui.state.RetentionOptionUi
import dev.qlipbod.app.android.ui.theme.QlipbodTheme

/**
 * Clipboard history for the normal UI (ui-architecture §11, §12.4). Search and filters run over
 * already-safe runtime history; sensitive previews are always masked. Deletion, clearing, and
 * retention are backed by persisted core/runtime state, with a confirmation before clearing.
 */
@Composable
fun ClipboardScreen(
    state: ClipboardUi,
    onManualSync: () -> Unit,
    onQueryChange: (String) -> Unit,
    onFilterChange: (ClipboardFilter) -> Unit,
    onDeleteEntry: (String) -> Unit,
    onClearHistory: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showClearDialog by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        PageHeader(
            eyebrow = "LOCAL HISTORY",
            title = "Clipboard",
            subtitle = "Review items saved on this device. Sensitive previews are hidden.",
            action = {
                QlipbodButton(
                    text = "Clear history",
                    onClick = { showClearDialog = true },
                    style = ButtonStyle.Secondary,
                    enabled = state.canClearHistory,
                )
            },
        )
        QlipbodTextField(
            value = state.query,
            onValueChange = onQueryChange,
            placeholder = "Search clipboard history…",
            leadingIcon = Icons.Outlined.Search,
            trailingIcon = if (state.query.isNotEmpty()) {
                {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(
                            Icons.Outlined.Close,
                            contentDescription = "Clear search",
                            tint = QlipbodTheme.colors.muted,
                        )
                    }
                }
            } else {
                null
            },
        )
        if (state.filterOptions.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                state.filterOptions.forEach { option ->
                    FilterChip(
                        label = option.label,
                        selected = option.selected,
                        onClick = { onFilterChange(option.filter) },
                    )
                }
            }
        }
        if (state.error != null) {
            NoticeBanner(text = state.error, tone = NoticeTone.Danger)
        }
        Panel {
            if (state.entries.isEmpty()) {
                EmptyState(title = state.emptyTitle, description = state.emptyDescription)
            } else {
                state.entries.forEachIndexed { index, entry ->
                    if (index > 0) Spacer(Modifier.height(14.dp))
                    ClipRow(
                        content = entry.content,
                        metadata = entry.metadata,
                        isProtected = entry.isProtected,
                        icon = when (entry.kind) {
                            ClipboardEntryKind.Text -> Icons.AutoMirrored.Outlined.Notes
                            ClipboardEntryKind.Code -> Icons.Outlined.Code
                            ClipboardEntryKind.Protected -> Icons.Outlined.Lock
                        },
                        iconDescription = when (entry.kind) {
                            ClipboardEntryKind.Text -> "Text clipboard item"
                            ClipboardEntryKind.Code -> "Code clipboard item"
                            ClipboardEntryKind.Protected -> "Protected clipboard item"
                        },
                        trailing = {
                            IconAction(
                                icon = Icons.Outlined.Delete,
                                contentDescription = "Delete clipboard item",
                                onClick = { onDeleteEntry(entry.entryId) },
                                enabled = entry.entryId.isNotBlank(),
                            )
                        },
                    )
                }
            }
        }
        QlipbodButton(
            text = "Re-sync current clipboard",
            onClick = onManualSync,
            modifier = Modifier.fillMaxWidth(),
            style = ButtonStyle.Secondary,
            leadingIcon = Icons.Outlined.Refresh,
        )
        Text(
            text = state.notice,
            color = QlipbodTheme.colors.muted,
            fontSize = 12.sp,
        )
    }

    if (showClearDialog) {
        QlipbodDialog(
            title = "Clear clipboard history?",
            text = "This removes the saved clipboard items on this phone. This action cannot be undone.",
            confirmLabel = "Clear history",
            confirmStyle = ButtonStyle.Danger,
            onConfirm = {
                showClearDialog = false
                onClearHistory()
            },
            onDismiss = { showClearDialog = false },
        )
    }
}

@Preview(name = "Clipboard dark - populated")
@Composable
private fun ClipboardDarkPreview() {
    QlipbodTheme(darkTheme = true) {
        PreviewFrame {
            ClipboardScreen(
                state = previewState(),
                onManualSync = {},
                onQueryChange = {},
                onFilterChange = {},
                onDeleteEntry = {},
                onClearHistory = {},
            )
        }
    }
}

@Preview(name = "Clipboard light - populated")
@Composable
private fun ClipboardLightPreview() {
    QlipbodTheme(darkTheme = false) {
        PreviewFrame {
            ClipboardScreen(
                state = previewState(),
                onManualSync = {},
                onQueryChange = {},
                onFilterChange = {},
                onDeleteEntry = {},
                onClearHistory = {},
            )
        }
    }
}

@Preview(name = "Clipboard dark - empty")
@Composable
private fun ClipboardDarkEmptyPreview() {
    QlipbodTheme(darkTheme = true) {
        PreviewFrame {
            ClipboardScreen(
                state = previewState(entries = emptyList()),
                onManualSync = {},
                onQueryChange = {},
                onFilterChange = {},
                onDeleteEntry = {},
                onClearHistory = {},
            )
        }
    }
}

@Preview(name = "Clipboard light - empty")
@Composable
private fun ClipboardLightEmptyPreview() {
    QlipbodTheme(darkTheme = false) {
        PreviewFrame {
            ClipboardScreen(
                state = previewState(entries = emptyList()),
                onManualSync = {},
                onQueryChange = {},
                onFilterChange = {},
                onDeleteEntry = {},
                onClearHistory = {},
            )
        }
    }
}

@Preview(name = "Clipboard dark - filtered empty")
@Composable
private fun ClipboardDarkFilteredEmptyPreview() {
    QlipbodTheme(darkTheme = true) {
        PreviewFrame {
            ClipboardScreen(
                state = previewState(
                    entries = emptyList(),
                    totalCount = 3,
                    query = "meeting",
                    filter = ClipboardFilter.Code,
                    emptyTitle = "No matching clipboard items",
                    emptyDescription = "Try a different search or filter. Sensitive entries are never searched by content.",
                ),
                onManualSync = {},
                onQueryChange = {},
                onFilterChange = {},
                onDeleteEntry = {},
                onClearHistory = {},
            )
        }
    }
}

@Preview(name = "Clipboard light - filtered empty")
@Composable
private fun ClipboardLightFilteredEmptyPreview() {
    QlipbodTheme(darkTheme = false) {
        PreviewFrame {
            ClipboardScreen(
                state = previewState(
                    entries = emptyList(),
                    totalCount = 3,
                    query = "meeting",
                    filter = ClipboardFilter.Code,
                    emptyTitle = "No matching clipboard items",
                    emptyDescription = "Try a different search or filter. Sensitive entries are never searched by content.",
                ),
                onManualSync = {},
                onQueryChange = {},
                onFilterChange = {},
                onDeleteEntry = {},
                onClearHistory = {},
            )
        }
    }
}

@Preview(name = "Clipboard dark - error")
@Composable
private fun ClipboardDarkErrorPreview() {
    QlipbodTheme(darkTheme = true) {
        PreviewFrame {
            ClipboardScreen(
                state = previewState(error = "History could not be loaded."),
                onManualSync = {},
                onQueryChange = {},
                onFilterChange = {},
                onDeleteEntry = {},
                onClearHistory = {},
            )
        }
    }
}

@Preview(name = "Clipboard light - error")
@Composable
private fun ClipboardLightErrorPreview() {
    QlipbodTheme(darkTheme = false) {
        PreviewFrame {
            ClipboardScreen(
                state = previewState(error = "History could not be loaded."),
                onManualSync = {},
                onQueryChange = {},
                onFilterChange = {},
                onDeleteEntry = {},
                onClearHistory = {},
            )
        }
    }
}

@Composable
private fun PreviewFrame(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(QlipbodTheme.colors.background)
            .padding(horizontal = 20.dp, vertical = 22.dp),
    ) {
        content()
    }
}

private fun previewState(
    entries: List<ClipboardEntryUi> = previewEntries,
    error: String? = null,
    totalCount: Int = entries.size,
    query: String = "",
    filter: ClipboardFilter = ClipboardFilter.All,
    emptyTitle: String = "No clipboard history yet",
    emptyDescription: String = "Copy something on this phone or receive a clip from a paired computer to see it here.",
): ClipboardUi = ClipboardUi(
    entries = entries,
    emptyTitle = emptyTitle,
    emptyDescription = emptyDescription,
    notice = "Stored locally on this phone in plaintext. Retention: 30 days (change in Settings).",
    error = error,
    query = query,
    filter = filter,
    filterOptions = previewFilterOptions(filter),
    totalCount = totalCount,
    canClearHistory = totalCount > 0,
    isFilteredEmpty = totalCount > 0 && entries.isEmpty(),
    retentionLabel = "30 days",
    retentionOptions = listOf(
        RetentionOptionUi(7, "7 days", false),
        RetentionOptionUi(30, "30 days", true),
        RetentionOptionUi(90, "90 days", false),
        RetentionOptionUi(null, "Forever", false),
    ),
)

private fun previewFilterOptions(selected: ClipboardFilter): List<ClipboardFilterOptionUi> = listOf(
    ClipboardFilterOptionUi(ClipboardFilter.All, "All items", selected == ClipboardFilter.All),
    ClipboardFilterOptionUi(ClipboardFilter.Text, "Text", selected == ClipboardFilter.Text),
    ClipboardFilterOptionUi(ClipboardFilter.Code, "Code", selected == ClipboardFilter.Code),
    ClipboardFilterOptionUi(ClipboardFilter.Protected, "Protected", selected == ClipboardFilter.Protected),
)

private val previewEntries = listOf(
    ClipboardEntryUi(
        content = "Meeting notes: review deployment checklist before release.",
        metadata = "Text · Received from Work laptop · 2 min ago",
        isProtected = false,
        entryId = "preview-text-entry",
        kind = ClipboardEntryKind.Text,
    ),
    ClipboardEntryUi(
        content = "git status --short && ./gradlew test",
        metadata = "Code · This phone · 18 min ago",
        isProtected = false,
        entryId = "preview-code-entry",
        kind = ClipboardEntryKind.Code,
    ),
    ClipboardEntryUi(
        content = "••••••••••••••••••••",
        metadata = "Protected · Preview hidden · 1 h ago",
        isProtected = true,
        entryId = "preview-protected-entry",
        kind = ClipboardEntryKind.Protected,
    ),
)
