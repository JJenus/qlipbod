package dev.qlipbod.app.android.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.qlipbod.app.android.ui.theme.QlipbodTheme
import dev.qlipbod.app.android.ui.theme.UiTokens

@Composable
fun Panel(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = QlipbodTheme.shapes.panel,
        color = QlipbodTheme.colors.surface,
        border = BorderStroke(1.dp, QlipbodTheme.colors.line),
        shadowElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier.padding(UiTokens.Space.panelPaddingMobileDp.dp),
            content = content,
        )
    }
}

@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            color = QlipbodTheme.colors.ink,
            fontSize = UiTokens.Type.h2SizeSp.sp,
            fontWeight = FontWeight(UiTokens.Type.h2Weight),
        )
        if (action != null) {
            Spacer(Modifier.weight(1f))
            action()
        }
    }
}

@androidx.compose.ui.tooling.preview.Preview
@Composable
private fun PanelPreview() {
    QlipbodTheme {
        Panel {
            SectionHeader("Paired devices")
            Text("Your trusted computers will appear here.", color = QlipbodTheme.colors.muted)
        }
    }
}
