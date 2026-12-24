package dev.qlipbod.app.android.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.qlipbod.app.android.ui.theme.QlipbodTheme
import dev.qlipbod.app.android.ui.theme.UiTokens

@Composable
fun StatTile(
    label: String,
    value: String,
    caption: String? = null,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        color = QlipbodTheme.colors.surface,
        shape = QlipbodTheme.shapes.stat,
        border = androidx.compose.foundation.BorderStroke(1.dp, QlipbodTheme.colors.line),
    ) {
        Column(Modifier.padding(13.dp)) {
            Text(label, color = QlipbodTheme.colors.muted, fontSize = 12.sp)
            Text(
                value,
                modifier = Modifier.padding(top = 5.dp),
                color = QlipbodTheme.colors.ink,
                fontSize = UiTokens.Type.statSizeMobileSp.sp,
                fontWeight = FontWeight(UiTokens.Type.statWeight),
                letterSpacing = UiTokens.Type.statLetterSpacingEm.sp,
            )
            if (!caption.isNullOrBlank()) {
                Text(caption, modifier = Modifier.padding(top = 2.dp), color = QlipbodTheme.colors.muted, fontSize = 12.sp)
            }
        }
    }
}

@androidx.compose.ui.tooling.preview.Preview
@Composable
private fun StatTilePreview() {
    QlipbodTheme { StatTile("Trusted devices", "2", "Both available") }
}
