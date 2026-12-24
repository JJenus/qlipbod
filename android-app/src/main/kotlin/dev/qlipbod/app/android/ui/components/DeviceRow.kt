package dev.qlipbod.app.android.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Computer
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
fun DeviceRow(
    name: String,
    subtitle: String,
    status: String,
    tone: PillTone,
    modifier: Modifier = Modifier,
    icon: @Composable () -> Unit = {
        Icon(Icons.Outlined.Computer, contentDescription = null, tint = QlipbodTheme.colors.accent)
    },
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Surface(
            modifier = Modifier.size(UiTokens.Size.deviceIconDp.dp),
            shape = RoundedCornerShape(UiTokens.Radius.deviceIconDp.dp),
            color = QlipbodTheme.colors.accentSoft,
        ) {
            androidx.compose.foundation.layout.Box(contentAlignment = Alignment.Center) { icon() }
        }
        Spacer(Modifier.width(11.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
            Text(name, color = QlipbodTheme.colors.ink, fontSize = 13.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
            Text(subtitle, color = QlipbodTheme.colors.muted, fontSize = 12.sp)
        }
        StatusPill(status, tone)
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing()
        }
    }
}

@androidx.compose.ui.tooling.preview.Preview
@Composable
private fun DeviceRowPreview() {
    QlipbodTheme { DeviceRow("MacBook Pro", "This computer · Last seen now", "Online", PillTone.Success) }
}
