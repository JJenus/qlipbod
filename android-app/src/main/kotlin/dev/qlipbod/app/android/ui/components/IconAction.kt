package dev.qlipbod.app.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.qlipbod.app.android.ui.theme.QlipbodTheme

/** Compact icon-only control from the reference `.iconbtn` token. */
@Composable
fun IconAction(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color? = null,
) {
    val colors = QlipbodTheme.colors
    val shape = QlipbodTheme.shapes.field
    Box(
        modifier = modifier
            .size(36.dp)
            .clip(shape)
            .background(colors.iconButtonBg)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(18.dp),
            tint = (tint ?: colors.iconButtonFg).copy(alpha = if (enabled) 1f else 0.38f),
        )
    }
}

@Preview(name = "Icon action dark")
@Composable
private fun IconActionDarkPreview() {
    QlipbodTheme(darkTheme = true) {
        Row(Modifier.padding(8.dp)) {
            IconAction(Icons.Outlined.Delete, contentDescription = "Delete clipboard item", onClick = {})
        }
    }
}

@Preview(name = "Icon action light")
@Composable
private fun IconActionLightPreview() {
    QlipbodTheme(darkTheme = false) {
        Row(Modifier.padding(8.dp)) {
            IconAction(Icons.Outlined.Delete, contentDescription = "Delete clipboard item", onClick = {})
        }
    }
}
