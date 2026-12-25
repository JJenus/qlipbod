package dev.qlipbod.app.android.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import dev.qlipbod.app.android.ui.theme.QlipbodTheme

/** Shared field styling from the reference `.field` token for search and form inputs. */
@Composable
fun QlipbodTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    label: String? = null,
    leadingIcon: ImageVector? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    singleLine: Boolean = true,
) {
    val colors = QlipbodTheme.colors
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        singleLine = singleLine,
        shape = QlipbodTheme.shapes.field,
        textStyle = TextStyle(fontSize = 13.sp, color = colors.ink),
        placeholder = if (placeholder.isNotEmpty()) {
            { Text(placeholder, color = colors.muted, fontSize = 13.sp) }
        } else {
            null
        },
        label = label?.let { text -> { Text(text, fontSize = 12.sp) } },
        leadingIcon = leadingIcon?.let { icon ->
            {
                Icon(
                    icon,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = colors.muted,
                )
            }
        },
        trailingIcon = trailingIcon,
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = colors.surface,
            unfocusedContainerColor = colors.surface,
            disabledContainerColor = colors.neutralBg,
            focusedBorderColor = colors.accent,
            unfocusedBorderColor = colors.line,
            disabledBorderColor = colors.line,
            cursorColor = colors.accent,
            focusedTextColor = colors.ink,
            unfocusedTextColor = colors.ink,
            disabledTextColor = colors.muted,
            focusedPlaceholderColor = colors.muted,
            unfocusedPlaceholderColor = colors.muted,
        ),
    )
}

@Preview(name = "Field dark")
@Composable
private fun FieldDarkPreview() {
    QlipbodTheme(darkTheme = true) {
        var query by remember { mutableStateOf("") }
        QlipbodTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = "Search clipboard history…",
            leadingIcon = Icons.Outlined.Search,
        )
    }
}

@Preview(name = "Field light")
@Composable
private fun FieldLightPreview() {
    QlipbodTheme(darkTheme = false) {
        var query by remember { mutableStateOf("meeting") }
        QlipbodTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = "Search clipboard history…",
            leadingIcon = Icons.Outlined.Search,
        )
    }
}
