package dev.qlipbod.app.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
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
fun BrandMark(
    modifier: Modifier = Modifier,
    size: Int = UiTokens.Size.brandMarkDp,
) {
    Box(
        modifier = modifier
            .size(size.dp)
            .background(
                color = QlipbodTheme.colors.accent,
                shape = RoundedCornerShape(UiTokens.Radius.brandMarkDp.dp),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "q",
            color = QlipbodTheme.colors.accentButtonFg,
            fontSize = (size * 0.68f).sp,
            fontWeight = FontWeight.Black,
        )
    }
}

@androidx.compose.ui.tooling.preview.Preview
@Composable
private fun BrandMarkPreview() {
    QlipbodTheme { BrandMark() }
}
