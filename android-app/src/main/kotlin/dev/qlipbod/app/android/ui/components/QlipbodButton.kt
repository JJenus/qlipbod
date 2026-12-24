package dev.qlipbod.app.android.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.qlipbod.app.android.ui.theme.QlipbodTheme
import dev.qlipbod.app.android.ui.theme.UiTokens

enum class ButtonStyle { Primary, Secondary, Danger, Ghost }

@Composable
fun QlipbodButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: ButtonStyle = ButtonStyle.Primary,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
) {
    val colors = QlipbodTheme.colors
    val (container, content) = when (style) {
        ButtonStyle.Primary -> colors.accent to colors.accentButtonFg
        ButtonStyle.Secondary -> colors.secondaryButtonBg to colors.secondaryButtonFg
        ButtonStyle.Danger -> colors.dangerBg to colors.danger
        ButtonStyle.Ghost -> Color.Transparent to colors.muted
    }
    Button(
        onClick = onClick,
        modifier = modifier.height(48.dp),
        enabled = enabled,
        shape = QlipbodTheme.shapes.button,
        colors = ButtonDefaults.buttonColors(
            containerColor = container,
            contentColor = content,
            disabledContainerColor = colors.neutralBg,
            disabledContentColor = colors.muted,
        ),
        elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp, pressedElevation = 0.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (leadingIcon != null) {
                Icon(leadingIcon, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = text,
                fontSize = UiTokens.Type.buttonSizeSp.coerceAtLeast(12).sp,
                fontWeight = FontWeight(UiTokens.Type.buttonWeight),
            )
        }
    }
}

@androidx.compose.ui.tooling.preview.Preview
@Composable
private fun QlipbodButtonPreview() {
    QlipbodTheme {
        QlipbodButton(text = "Pair device", onClick = {})
    }
}
