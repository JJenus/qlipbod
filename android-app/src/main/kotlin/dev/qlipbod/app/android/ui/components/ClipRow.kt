package dev.qlipbod.app.android.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.qlipbod.app.android.ui.theme.QlipbodTheme
import dev.qlipbod.app.android.ui.theme.UiTokens

@Composable
fun ClipRow(
    content: String,
    metadata: String,
    modifier: Modifier = Modifier,
    isProtected: Boolean = false,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    iconDescription: String? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Surface(
            modifier = Modifier.size(UiTokens.Size.clipIconDp.dp),
            color = QlipbodTheme.colors.neutralBg,
            shape = QlipbodTheme.shapes.field,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    icon ?: if (isProtected) Icons.Outlined.Lock else Icons.Outlined.ContentCopy,
                    contentDescription = iconDescription
                        ?: if (isProtected) "Protected clipboard item" else "Clipboard item",
                    tint = QlipbodTheme.colors.neutralFg,
                )
            }
        }
        Spacer(Modifier.width(11.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
            Text(content, color = QlipbodTheme.colors.ink, fontSize = 13.sp, maxLines = 2)
            Text(metadata, color = QlipbodTheme.colors.muted, fontSize = 12.sp)
        }
        if (trailing != null) trailing()
    }
}

@androidx.compose.ui.tooling.preview.Preview
@Composable
private fun ClipRowPreview() {
    QlipbodTheme { ClipRow("Copied text from the clipboard", "Just now · This phone") }
}
