package dev.qlipbod.app.android.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.em
import dev.qlipbod.app.android.ui.theme.QlipbodTheme
import dev.qlipbod.app.android.ui.theme.UiTokens

@Composable
fun Eyebrow(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text.uppercase(),
        modifier = modifier,
        color = QlipbodTheme.colors.eyebrow,
        fontSize = UiTokens.Type.eyebrowSizeSp.coerceAtLeast(12).sp,
        fontWeight = FontWeight(UiTokens.Type.eyebrowWeight),
        letterSpacing = UiTokens.Type.eyebrowLetterSpacingEm.em,
    )
}

@Composable
fun PageHeader(
    eyebrow: String,
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Eyebrow(eyebrow)
            Text(
                text = title,
                modifier = Modifier.padding(top = 5.dp),
                color = QlipbodTheme.colors.ink,
                fontSize = UiTokens.Type.h1SizeMobileSp.sp,
                fontWeight = FontWeight(UiTokens.Type.h1Weight),
                letterSpacing = UiTokens.Type.h1LetterSpacingEm.em,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    modifier = Modifier.padding(top = 5.dp),
                    color = QlipbodTheme.colors.muted,
                    fontSize = UiTokens.Type.bodySizeSp.coerceAtLeast(12).sp,
                )
            }
        }
        if (action != null) {
            Spacer(Modifier.width(12.dp))
            action()
        }
    }
}

@androidx.compose.ui.tooling.preview.Preview
@Composable
private fun PageHeaderPreview() {
    QlipbodTheme {
        PageHeader("Overview", "Your devices", "Keep your clipboard in sync.")
    }
}
