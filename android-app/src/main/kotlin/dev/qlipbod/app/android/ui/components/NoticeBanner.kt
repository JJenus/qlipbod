package dev.qlipbod.app.android.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.qlipbod.app.android.ui.theme.QlipbodTheme

enum class NoticeTone { Info, Warning, Danger }

@Composable
fun NoticeBanner(
    text: String,
    modifier: Modifier = Modifier,
    tone: NoticeTone = NoticeTone.Info,
) {
    val colors = QlipbodTheme.colors
    val (background, border, foreground, icon) = when (tone) {
        NoticeTone.Info -> NoticePalette(colors.accentSoft, colors.accentSoftBorder, colors.accent, Icons.Outlined.Info)
        NoticeTone.Warning -> NoticePalette(colors.noticeBg, colors.noticeBorder, colors.noticeFg, Icons.Outlined.WarningAmber)
        NoticeTone.Danger -> NoticePalette(colors.dangerBg, colors.danger, colors.danger, Icons.Outlined.ErrorOutline)
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = background,
        shape = QlipbodTheme.shapes.notice,
        border = BorderStroke(1.dp, border),
    ) {
        Row(
            modifier = Modifier.padding(13.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = foreground)
            Text(text, color = foreground, fontSize = 12.sp)
        }
    }
}

private data class NoticePalette(
    val background: Color,
    val border: Color,
    val foreground: Color,
    val icon: ImageVector,
)

@androidx.compose.ui.tooling.preview.Preview
@Composable
private fun NoticeBannerPreview() {
    QlipbodTheme {
        NoticeBanner("Your clipboard is paused on this device.", tone = NoticeTone.Warning)
    }
}
