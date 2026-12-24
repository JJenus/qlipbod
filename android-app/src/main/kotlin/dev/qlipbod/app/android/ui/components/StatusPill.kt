package dev.qlipbod.app.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.qlipbod.app.android.ui.theme.QlipbodTheme
import dev.qlipbod.app.android.ui.theme.UiTokens

enum class PillTone { Success, Warning, Danger, Neutral }

@Composable
fun StatusPill(
    text: String,
    tone: PillTone = PillTone.Neutral,
    modifier: Modifier = Modifier,
) {
    val colors = QlipbodTheme.colors
    val (foreground, background) = when (tone) {
        PillTone.Success -> colors.success to colors.successBg
        PillTone.Warning -> colors.warning to colors.warningBg
        PillTone.Danger -> colors.danger to colors.dangerBg
        PillTone.Neutral -> colors.neutralFg to colors.neutralBg
    }
    Row(
        modifier = modifier
            .background(background, QlipbodTheme.shapes.pill)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.foundation.layout.Spacer(
            Modifier.size(6.dp).background(foreground, CircleShape),
        )
        Text(
            text = text,
            color = foreground,
            fontSize = UiTokens.Type.pillSizeSp.coerceAtLeast(12).sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight(UiTokens.Type.pillWeight),
            maxLines = 1,
        )
    }
}

@androidx.compose.ui.tooling.preview.Preview
@Composable
private fun StatusPillPreview() {
    QlipbodTheme {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusPill("Connected", PillTone.Success)
            StatusPill("Paused", PillTone.Warning)
        }
    }
}
