package dev.qlipbod.app.android.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.qlipbod.app.android.ui.theme.QlipbodTheme

@Composable
fun EmptyState(
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    icon: @Composable () -> Unit = {
        Icon(
            Icons.Outlined.ContentCopy,
            contentDescription = null,
            tint = QlipbodTheme.colors.muted,
            modifier = Modifier.size(26.dp),
        )
    },
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(vertical = 28.dp, horizontal = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        icon()
        Spacer(Modifier.size(12.dp))
        Text(title, color = QlipbodTheme.colors.ink, fontSize = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
        Spacer(Modifier.size(5.dp))
        Text(description, color = QlipbodTheme.colors.muted, fontSize = 12.sp)
        if (action != null) {
            Spacer(Modifier.size(14.dp))
            action()
        }
    }
}

@androidx.compose.ui.tooling.preview.Preview
@Composable
private fun EmptyStatePreview() {
    QlipbodTheme { EmptyState("Nothing copied yet", "Copy something on this phone to see it here.") }
}
