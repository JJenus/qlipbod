package dev.qlipbod.app.android.ui.screens.clipboard

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.qlipbod.app.android.ui.components.ButtonStyle
import dev.qlipbod.app.android.ui.components.ClipRow
import dev.qlipbod.app.android.ui.components.EmptyState
import dev.qlipbod.app.android.ui.components.NoticeBanner
import dev.qlipbod.app.android.ui.components.NoticeTone
import dev.qlipbod.app.android.ui.components.PageHeader
import dev.qlipbod.app.android.ui.components.Panel
import dev.qlipbod.app.android.ui.components.QlipbodButton
import dev.qlipbod.app.android.ui.state.ClipboardEntryUi
import dev.qlipbod.app.android.ui.state.ClipboardUi
import dev.qlipbod.app.android.ui.theme.QlipbodTheme

/**
 * Clipboard history backed by the core/runtime history that exists today (ui-architecture §11 stage 10,
 * §12.4). Search, filters, retention controls, deletion, and copying from rows are not implemented yet.
 */
@Composable
fun ClipboardScreen(
    state: ClipboardUi,
    onManualSync: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        PageHeader(
            eyebrow = "LOCAL HISTORY",
            title = "Clipboard",
            subtitle = "Recent clipboard items from sync activity on this phone. Sensitive previews are hidden.",
        )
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
}

@Preview(name = "Clipboard dark - populated")
@Composable
private fun ClipboardDarkPreview() {
    QlipbodTheme(darkTheme = true) {
        PreviewFrame { ClipboardScreen(previewState(), onManualSync = {}) }
    }
}

@Preview(name = "Clipboard light - populated")
@Composable
private fun ClipboardLightPreview() {
    QlipbodTheme(darkTheme = false) {
        PreviewFrame { ClipboardScreen(previewState(), onManualSync = {}) }
    }
}

@Preview(name = "Clipboard dark - empty")
@Composable
private fun ClipboardDarkEmptyPreview() {
    QlipbodTheme(darkTheme = true) {
        PreviewFrame { ClipboardScreen(previewState(entries = emptyList()), onManualSync = {}) }
    }
}

@Preview(name = "Clipboard light - empty")
@Composable
private fun ClipboardLightEmptyPreview() {
    QlipbodTheme(darkTheme = false) {
        PreviewFrame { ClipboardScreen(previewState(entries = emptyList()), onManualSync = {}) }
    }
}

@Preview(name = "Clipboard dark - error")
@Composable
private fun ClipboardDarkErrorPreview() {
    QlipbodTheme(darkTheme = true) {
        PreviewFrame {
            ClipboardScreen(previewState(error = "History could not be loaded."), onManualSync = {})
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
): ClipboardUi = ClipboardUi(
    entries = entries,
    emptyTitle = "No clipboard history yet",
    emptyDescription = "Copy something on this phone or receive a clip from a paired computer to see it here.",
    notice = "Shows recent items from clipboard sync. Search, filters, retention controls, and deleting items are not available yet.",
    error = error,
)

private val previewEntries = listOf(
    ClipboardEntryUi(
        content = "Meeting notes: review deployment checklist before release.",
        metadata = "Received from Work laptop · 2 min ago",
        isProtected = false,
    ),
    ClipboardEntryUi(
        content = "git status --short && ./gradlew test",
        metadata = "This phone · 18 min ago",
        isProtected = false,
    ),
    ClipboardEntryUi(
        content = "••••••••••••••••••••",
        metadata = "Sensitive · Preview hidden · 1 h ago",
        isProtected = true,
    ),
)
