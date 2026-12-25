package dev.qlipbod.app.android.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.qlipbod.app.android.ui.theme.QlipbodTheme

/** Reference `.filter` chip used for clipboard filters and retention choices. */
@Composable
fun FilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = QlipbodTheme.colors
    val shape = QlipbodTheme.shapes.pill
    Surface(
        modifier = modifier
            .clip(shape)
            .clickable(onClick = onClick),
        shape = shape,
        color = if (selected) colors.accentSoft else colors.surface,
        contentColor = if (selected) colors.accent else colors.muted,
        border = BorderStroke(1.dp, if (selected) colors.accentSoftBorder else colors.line),
    ) {
        Box(
            modifier = Modifier
                .defaultMinSize(minHeight = 36.dp)
                .padding(horizontal = 12.dp, vertical = 7.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                color = if (selected) colors.accent else colors.muted,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

@Preview(name = "Filter chips dark")
@Composable
private fun FilterChipsDarkPreview() {
    QlipbodTheme(darkTheme = true) {
        var selected by remember { mutableStateOf("All items") }
        Row {
            listOf("All items", "Text", "Code", "Protected").forEach { label ->
                FilterChip(
                    label = label,
                    selected = selected == label,
                    onClick = { selected = label },
                    modifier = Modifier.padding(end = 8.dp),
                )
            }
        }
    }
}

@Preview(name = "Filter chips light")
@Composable
private fun FilterChipsLightPreview() {
    QlipbodTheme(darkTheme = false) {
        Row {
            FilterChip(label = "All items", selected = true, onClick = {}, modifier = Modifier.padding(end = 8.dp))
            FilterChip(label = "Text", selected = false, onClick = {})
        }
    }
}
