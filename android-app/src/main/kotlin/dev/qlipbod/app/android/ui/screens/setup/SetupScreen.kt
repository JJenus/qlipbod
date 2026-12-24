package dev.qlipbod.app.android.ui.screens.setup

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.qlipbod.app.android.ui.components.BrandMark
import dev.qlipbod.app.android.ui.components.ButtonStyle
import dev.qlipbod.app.android.ui.components.NoticeBanner
import dev.qlipbod.app.android.ui.components.NoticeTone
import dev.qlipbod.app.android.ui.components.PageHeader
import dev.qlipbod.app.android.ui.components.Panel
import dev.qlipbod.app.android.ui.components.PillTone
import dev.qlipbod.app.android.ui.components.QlipbodButton
import dev.qlipbod.app.android.ui.components.StatusPill
import dev.qlipbod.app.android.ui.state.SetupRequirementId
import dev.qlipbod.app.android.ui.state.SetupRequirementUi
import dev.qlipbod.app.android.ui.state.SetupUi
import dev.qlipbod.app.android.ui.theme.QlipbodTheme
import dev.qlipbod.app.android.ui.theme.UiTokens

@Composable
fun SetupScreen(
    state: SetupUi,
    onGrant: (SetupRequirementId) -> Unit,
    onOpenAppInfo: () -> Unit,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    error: String? = null,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(QlipbodTheme.colors.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BrandMark(size = 28)
            Spacer(Modifier.width(9.dp))
            Text(
                text = "qlipbod",
                color = QlipbodTheme.colors.ink,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        PageHeader(
            eyebrow = state.eyebrow,
            title = state.title,
            subtitle = state.intro,
        )
        if (error != null) {
            NoticeBanner(text = error, tone = NoticeTone.Danger)
        }
        state.requirements.forEach { requirement ->
            SetupRequirementPanel(
                requirement = requirement,
                onGrant = { onGrant(requirement.id) },
                onOpenAppInfo = onOpenAppInfo,
            )
        }
        NoticeBanner(
            text = state.notice,
            tone = if (state.allAllowed) NoticeTone.Info else NoticeTone.Warning,
        )
        QlipbodButton(
            text = state.exitLabel,
            onClick = onExit,
            modifier = Modifier.fillMaxWidth(),
            style = ButtonStyle.Secondary,
        )
    }
}

@Composable
private fun SetupRequirementPanel(
    requirement: SetupRequirementUi,
    onGrant: () -> Unit,
    onOpenAppInfo: () -> Unit,
) {
    Panel {
        Row(verticalAlignment = Alignment.Top) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = requirement.title,
                    modifier = Modifier.weight(1f),
                    color = QlipbodTheme.colors.ink,
                    fontSize = UiTokens.Type.h2SizeSp.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.width(8.dp))
                StatusPill(
                    text = requirement.status,
                    tone = if (requirement.granted) PillTone.Success else PillTone.Warning,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = requirement.description,
            color = QlipbodTheme.colors.muted,
            fontSize = 12.sp,
        )
        if (!requirement.granted) {
            Spacer(Modifier.height(12.dp))
            QlipbodButton(
                text = requirement.actionLabel,
                onClick = onGrant,
                modifier = Modifier.fillMaxWidth(),
                leadingIcon = requirement.icon(),
            )
        }
        if (requirement.showAppInfoAction) {
            Spacer(Modifier.height(8.dp))
            QlipbodButton(
                text = "Open App info (restricted settings)",
                onClick = onOpenAppInfo,
                modifier = Modifier.fillMaxWidth(),
                style = ButtonStyle.Secondary,
            )
        }
    }
}

private fun SetupRequirementUi.icon(): ImageVector = when (id) {
    SetupRequirementId.Notifications -> Icons.Outlined.Notifications
    SetupRequirementId.CopyListening -> Icons.Outlined.ContentCopy
    SetupRequirementId.Battery -> Icons.Outlined.BatteryChargingFull
}

@androidx.compose.ui.tooling.preview.Preview(name = "Setup dark - missing permissions")
@Composable
private fun SetupScreenDarkPreview() {
    QlipbodTheme(darkTheme = true) {
        SetupScreen(
            state = previewSetupState(notifications = false, copyListening = true, battery = false),
            onGrant = {},
            onOpenAppInfo = {},
            onExit = {},
        )
    }
}

@androidx.compose.ui.tooling.preview.Preview(name = "Setup light - missing permissions")
@Composable
private fun SetupScreenLightPreview() {
    QlipbodTheme(darkTheme = false) {
        SetupScreen(
            state = previewSetupState(notifications = false, copyListening = true, battery = false),
            onGrant = {},
            onOpenAppInfo = {},
            onExit = {},
        )
    }
}

@androidx.compose.ui.tooling.preview.Preview(name = "Setup dark - all allowed")
@Composable
private fun SetupScreenAllowedPreview() {
    QlipbodTheme(darkTheme = true) {
        SetupScreen(
            state = previewSetupState(notifications = true, copyListening = true, battery = true),
            onGrant = {},
            onOpenAppInfo = {},
            onExit = {},
        )
    }
}

private fun previewSetupState(notifications: Boolean, copyListening: Boolean, battery: Boolean): SetupUi =
    dev.qlipbod.app.android.ui.state.UiStateMapper.setup(
        listOf(
            dev.qlipbod.app.android.Requirements.Item(
                dev.qlipbod.app.android.Requirements.Id.NOTIFICATIONS,
                "Notifications",
                "Shows the sync status with Stop and Send actions.",
                notifications,
            ),
            dev.qlipbod.app.android.Requirements.Item(
                dev.qlipbod.app.android.Requirements.Id.COPY_LISTENING,
                "Copy listening (accessibility service)",
                "Lets Qlipbod notice when you copy in other apps. It listens for copy actions only.",
                copyListening,
            ),
            dev.qlipbod.app.android.Requirements.Item(
                dev.qlipbod.app.android.Requirements.Id.BATTERY,
                "Run in the background",
                "Stops Android from putting Qlipbod to sleep while the screen is off.",
                battery,
            ),
        ),
    )
