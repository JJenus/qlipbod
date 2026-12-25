package dev.qlipbod.app.android.ui.engineering

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.qlipbod.app.android.ui.components.ButtonStyle
import dev.qlipbod.app.android.ui.components.NoticeBanner
import dev.qlipbod.app.android.ui.components.NoticeTone
import dev.qlipbod.app.android.ui.components.PageHeader
import dev.qlipbod.app.android.ui.components.Panel
import dev.qlipbod.app.android.ui.components.QlipbodButton
import dev.qlipbod.app.android.ui.components.SectionHeader
import dev.qlipbod.app.android.ui.theme.QlipbodTheme

/**
 * Technical screen moved out of normal UI behind the persisted Engineering mode switch
 * (ui-architecture §8). It is the only place that shows fingerprints, addresses, ports, the
 * live log, manual connect, network probe, and diagnostics export.
 */
@Composable
fun EngineeringScreen(
    state: EngineeringUi,
    onBack: () -> Unit,
    onRefreshLog: () -> Unit,
    onConnect: (host: String, port: String) -> Unit,
    onProbe: (host: String, port: String) -> Unit,
    onShareDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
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
            QlipbodButton(
                text = "Back",
                onClick = onBack,
                style = ButtonStyle.Secondary,
                leadingIcon = Icons.Outlined.ArrowBack,
            )
        }
        PageHeader(
            eyebrow = "ENGINEERING",
            title = "Engineering mode",
            subtitle = "Technical status and diagnostics for troubleshooting.",
        )
        NoticeBanner(
            text = "Fingerprints, addresses, ports, and logs appear only on this screen while Engineering mode is on.",
            tone = NoticeTone.Warning,
        )

        Panel {
            SectionHeader("Service")
            Spacer(Modifier.height(8.dp))
            EngineeringLine("State", if (state.running) "Running" else "Stopped")
            EngineeringLine("Status", state.status)
            EngineeringLine("Paused", if (state.paused) "Yes" else "No")
            EngineeringLine("Listening port", state.listeningPort?.toString() ?: "Not listening")
            EngineeringLine("Fingerprint", state.fingerprint ?: "Not initialized")
            EngineeringLine("Copy listening", if (state.copyListening) "Enabled" else "Disabled")
            if (state.error != null) {
                Spacer(Modifier.height(10.dp))
                NoticeBanner(text = state.error, tone = NoticeTone.Danger)
            }
        }

        Panel {
            SectionHeader("Paired computers")
            Spacer(Modifier.height(8.dp))
            if (state.paired.isEmpty()) {
                Text("No paired computers.", color = QlipbodTheme.colors.muted, fontSize = 12.sp)
            } else {
                state.paired.forEachIndexed { index, device ->
                    if (index > 0) Spacer(Modifier.height(10.dp))
                    Text(device.label, color = QlipbodTheme.colors.ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text(device.fingerprint, color = QlipbodTheme.colors.muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }

        Panel {
            SectionHeader("Connections")
            Spacer(Modifier.height(8.dp))
            if (state.connections.isEmpty()) {
                Text("No live connections.", color = QlipbodTheme.colors.muted, fontSize = 12.sp)
            } else {
                state.connections.forEachIndexed { index, connection ->
                    if (index > 0) Spacer(Modifier.height(8.dp))
                    Text(connection, color = QlipbodTheme.colors.muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }

        Panel {
            SectionHeader("Manual connect")
            Spacer(Modifier.height(6.dp))
            Text(
                "Dial a paired computer directly by address when discovery cannot find it.",
                color = QlipbodTheme.colors.muted,
                fontSize = 12.sp,
            )
            Spacer(Modifier.height(10.dp))
            AddressFields(defaultPort = "4343") { host, port ->
                Spacer(Modifier.height(12.dp))
                QlipbodButton(
                    text = "Connect",
                    onClick = { onConnect(host, port) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        Panel {
            SectionHeader("Network probe")
            Spacer(Modifier.height(6.dp))
            Text(
                "Probe a host and port from each Android network and write the result to the log.",
                color = QlipbodTheme.colors.muted,
                fontSize = 12.sp,
            )
            Spacer(Modifier.height(10.dp))
            AddressFields(defaultPort = "4344") { host, port ->
                Spacer(Modifier.height(12.dp))
                QlipbodButton(
                    text = "Run network probe",
                    onClick = { onProbe(host, port) },
                    modifier = Modifier.fillMaxWidth(),
                    style = ButtonStyle.Secondary,
                )
            }
        }

        Panel {
            SectionHeader(
                title = "Live log",
                action = {
                    QlipbodButton(
                        text = "Refresh",
                        onClick = onRefreshLog,
                        style = ButtonStyle.Ghost,
                        leadingIcon = Icons.Outlined.Refresh,
                    )
                },
            )
            Spacer(Modifier.height(8.dp))
            if (state.logLines.isEmpty()) {
                Text("No log lines yet.", color = QlipbodTheme.colors.muted, fontSize = 12.sp)
            } else {
                state.logLines.forEach { line ->
                    Text(
                        text = line,
                        color = QlipbodTheme.colors.muted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }

        Panel {
            SectionHeader("Diagnostics")
            Spacer(Modifier.height(6.dp))
            Text(
                "Share the current technical status and recent log lines with another app. The app log is payload-free by design.",
                color = QlipbodTheme.colors.muted,
                fontSize = 12.sp,
            )
            Spacer(Modifier.height(12.dp))
            QlipbodButton(
                text = "Share diagnostics",
                onClick = onShareDiagnostics,
                modifier = Modifier.fillMaxWidth(),
                leadingIcon = Icons.Outlined.Share,
            )
        }
    }
}

@Composable
private fun EngineeringLine(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(
            text = label,
            modifier = Modifier.weight(0.9f),
            color = QlipbodTheme.colors.muted,
            fontSize = 12.sp,
        )
        Text(
            text = value,
            modifier = Modifier.weight(1.4f),
            color = QlipbodTheme.colors.ink,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
        )
    }
}

@Composable
private fun AddressFields(
    defaultPort: String,
    actions: @Composable (host: String, port: String) -> Unit,
) {
    var host by rememberSaveable { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf(defaultPort) }
    OutlinedTextField(
        value = host,
        onValueChange = { host = it },
        label = { Text("Host or IP") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = port,
        onValueChange = { port = it },
        label = { Text("Port") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    actions(host, port)
}

@Preview(name = "Engineering dark - populated")
@Composable
private fun EngineeringDarkPreview() {
    QlipbodTheme(darkTheme = true) {
        EngineeringScreen(
            state = previewEngineeringState(populated = true),
            onBack = {},
            onRefreshLog = {},
            onConnect = { _, _ -> },
            onProbe = { _, _ -> },
            onShareDiagnostics = {},
        )
    }
}

@Preview(name = "Engineering light - empty")
@Composable
private fun EngineeringLightEmptyPreview() {
    QlipbodTheme(darkTheme = false) {
        EngineeringScreen(
            state = previewEngineeringState(populated = false),
            onBack = {},
            onRefreshLog = {},
            onConnect = { _, _ -> },
            onProbe = { _, _ -> },
            onShareDiagnostics = {},
        )
    }
}

private fun previewEngineeringState(populated: Boolean): EngineeringUi =
    if (populated) {
        EngineeringUi(
            running = true,
            status = "listening",
            paused = false,
            listeningPort = 4343,
            fingerprint = "abababababababababababababababababababababababababababababababab",
            copyListening = true,
            paired = listOf(EngineeringPairedUi("Work laptop", "cdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcd")),
            connections = listOf("cdcdcdcdcdcd connected 12s ago last=3s ago"),
            logLines = listOf(
                "2026-12-25T00:00:00.000Z I service:listening port=4343 fp=abababababab",
                "2026-12-25T00:00:01.000Z I pair:ok fp=cdcdcdcdcdcd",
            ),
            error = null,
        )
    } else {
        EngineeringUi(
            running = false,
            status = "stopped",
            paused = false,
            listeningPort = null,
            fingerprint = null,
            copyListening = false,
            paired = emptyList(),
            connections = emptyList(),
            logLines = emptyList(),
            error = null,
        )
    }
