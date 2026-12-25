package dev.qlipbod.app.android.ui.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.sp
import dev.qlipbod.app.android.ui.theme.QlipbodTheme

/** Modal confirmation from the reference `.modalback`/`.modal` pair. */
@Composable
fun QlipbodDialog(
    title: String,
    text: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    dismissLabel: String = "Cancel",
    confirmStyle: ButtonStyle = ButtonStyle.Primary,
    confirmEnabled: Boolean = true,
) {
    val colors = QlipbodTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier,
        containerColor = colors.surface,
        shape = QlipbodTheme.shapes.modal,
        title = {
            Text(
                text = title,
                color = colors.ink,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Text(
                text = text,
                color = colors.muted,
                fontSize = 13.sp,
                lineHeight = 19.sp,
            )
        },
        confirmButton = {
            val confirmColor = when (confirmStyle) {
                ButtonStyle.Primary -> colors.accent
                ButtonStyle.Danger -> colors.danger
                ButtonStyle.Secondary -> colors.secondaryButtonFg
                ButtonStyle.Ghost -> colors.muted
            }
            TextButton(onClick = onConfirm, enabled = confirmEnabled) {
                Text(confirmLabel, color = confirmColor, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(dismissLabel, color = colors.muted, fontSize = 13.sp)
            }
        },
    )
}

@Preview(name = "Dialog dark")
@Composable
private fun DialogDarkPreview() {
    QlipbodTheme(darkTheme = true) {
        QlipbodDialog(
            title = "Clear clipboard history?",
            text = "This removes the saved clipboard items on this phone. This action cannot be undone.",
            confirmLabel = "Clear history",
            confirmStyle = ButtonStyle.Danger,
            onConfirm = {},
            onDismiss = {},
        )
    }
}

@Preview(name = "Dialog light")
@Composable
private fun DialogLightPreview() {
    QlipbodTheme(darkTheme = false) {
        QlipbodDialog(
            title = "Clear clipboard history?",
            text = "This removes the saved clipboard items on this phone. This action cannot be undone.",
            confirmLabel = "Clear history",
            confirmStyle = ButtonStyle.Danger,
            onConfirm = {},
            onDismiss = {},
        )
    }
}
