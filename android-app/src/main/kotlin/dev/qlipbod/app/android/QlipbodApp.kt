package dev.qlipbod.app.android

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalConfiguration
import dev.qlipbod.app.android.ui.components.ClipRow
import dev.qlipbod.app.android.ui.components.DeviceRow
import dev.qlipbod.app.android.ui.components.EmptyState
import dev.qlipbod.app.android.ui.components.Eyebrow
import dev.qlipbod.app.android.ui.components.FilterChip
import dev.qlipbod.app.android.ui.components.NoticeBanner
import dev.qlipbod.app.android.ui.components.NoticeTone
import dev.qlipbod.app.android.ui.components.PageHeader
import dev.qlipbod.app.android.ui.components.Panel
import dev.qlipbod.app.android.ui.components.PillTone
import dev.qlipbod.app.android.ui.components.SectionHeader
import dev.qlipbod.app.android.ui.components.SettingRow
import dev.qlipbod.app.android.ui.components.StatTile
import dev.qlipbod.app.android.ui.components.StatusPill
import dev.qlipbod.app.android.ui.components.QlipbodButton
import dev.qlipbod.app.android.ui.engineering.EngineeringScreen
import dev.qlipbod.app.android.ui.screens.clipboard.ClipboardScreen
import dev.qlipbod.app.android.ui.state.ClipboardFilter
import dev.qlipbod.app.android.ui.state.Health
import dev.qlipbod.app.android.ui.state.UiStateMapper
import dev.qlipbod.app.android.ui.theme.QlipbodTheme

private enum class AppTab(val label: String) {
    Overview("Overview"), Clipboard("Clipboard"), Devices("Devices"), Settings("Settings")
}

@Composable
fun QlipbodApp(
    snapshot: QlipbodRuntime.Snapshot,
    deviceName: String,
    sensitiveSyncEnabled: Boolean,
    batteryExempt: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRefresh: () -> Unit,
    onPauseToggle: () -> Unit,
    onManualSync: () -> Unit,
    onScanPair: () -> Unit,
    onNearbyPair: () -> Unit,
    onInviteComputer: () -> Unit = {},
    onManageDevices: () -> Unit,
    onCopyListening: () -> Unit,
    onBatterySettings: () -> Unit,
    onSensitiveSyncChange: (Boolean) -> Unit,
    onHistoryRetentionChange: (Int?) -> Unit,
    onDeleteHistoryEntry: (String) -> Unit,
    onClearHistory: () -> Unit,
    onEngineeringModeChange: (Boolean) -> Unit,
    onEngineeringConnect: (host: String, port: String) -> Unit,
    onEngineeringProbe: (host: String, port: String) -> Unit,
    onShareDiagnostics: () -> Unit,
) {
    var selected by rememberSaveable { mutableIntStateOf(0) }
    var engineeringOpen by rememberSaveable { mutableStateOf(false) }
    var clipboardQuery by rememberSaveable { mutableStateOf("") }
    var clipboardFilterName by rememberSaveable { mutableStateOf(ClipboardFilter.All.name) }
    if (snapshot.engineeringMode && engineeringOpen) {
        EngineeringScreen(
            state = UiStateMapper.engineering(snapshot),
            onBack = { engineeringOpen = false },
            onRefreshLog = onRefresh,
            onConnect = onEngineeringConnect,
            onProbe = onEngineeringProbe,
            onShareDiagnostics = onShareDiagnostics,
        )
        return
    }
    val tabs = AppTab.entries
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    Scaffold(
        containerColor = QlipbodTheme.colors.background,
        bottomBar = {
            if (!wide) {
                NavigationBar(containerColor = QlipbodTheme.colors.surface) {
                    tabs.forEachIndexed { index, tab ->
                        NavigationBarItem(
                            selected = selected == index,
                            onClick = { selected = index },
                            icon = { TabIcon(index) },
                            label = { Text(tab.label) },
                        )
                    }
                }
            }
        },
    ) { insets ->
        Row(Modifier.fillMaxSize().padding(insets)) {
            if (wide) {
                NavigationRail(containerColor = QlipbodTheme.colors.surface) {
                    tabs.forEachIndexed { index, tab ->
                        NavigationRailItem(
                            selected = selected == index,
                            onClick = { selected = index },
                            icon = { TabIcon(index) },
                            label = { Text(tab.label) },
                        )
                    }
                }
            }
            Column(
                Modifier.weight(1f).fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                when (tabs[selected]) {
                    AppTab.Overview -> OverviewScreen(snapshot, deviceName, onStart, onStop, onRefresh, onPauseToggle, onManualSync, onScanPair, onNearbyPair, onInviteComputer)
                    AppTab.Clipboard -> {
                        val filter = ClipboardFilter.entries.firstOrNull { it.name == clipboardFilterName }
                            ?: ClipboardFilter.All
                        ClipboardScreen(
                            state = UiStateMapper.clipboard(
                                snapshot,
                                query = clipboardQuery,
                                filter = filter,
                            ),
                            onManualSync = onManualSync,
                            onQueryChange = { clipboardQuery = it },
                            onFilterChange = { clipboardFilterName = it.name },
                            onDeleteEntry = onDeleteHistoryEntry,
                            onClearHistory = onClearHistory,
                        )
                    }
                    AppTab.Devices -> DevicesScreen(snapshot, onScanPair, onNearbyPair, onManageDevices)
                    AppTab.Settings -> SettingsScreen(
                        s = snapshot,
                        sensitiveSyncEnabled = sensitiveSyncEnabled,
                        batteryExempt = batteryExempt,
                        engineeringMode = snapshot.engineeringMode,
                        onPauseToggle = onPauseToggle,
                        onCopyListening = onCopyListening,
                        onBatterySettings = onBatterySettings,
                        onSensitiveSyncChange = onSensitiveSyncChange,
                        onHistoryRetentionChange = onHistoryRetentionChange,
                        onEngineeringModeChange = onEngineeringModeChange,
                        onOpenEngineering = { engineeringOpen = true },
                        onStart = onStart,
                        onStop = onStop,
                    )
                }
            }
        }
    }
}

@Composable
private fun TabIcon(index: Int) {
    val image = when (index) {
        0 -> Icons.Outlined.Home
        1 -> Icons.Outlined.ContentCopy
        2 -> Icons.Outlined.Devices
        else -> Icons.Outlined.Settings
    }
    Icon(image, contentDescription = null)
}

@Composable
private fun OverviewScreen(
    s: QlipbodRuntime.Snapshot,
    deviceName: String,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRefresh: () -> Unit,
    onPauseToggle: () -> Unit,
    onManualSync: () -> Unit,
    onScanPair: () -> Unit,
    onNearbyPair: () -> Unit,
    onInviteComputer: () -> Unit,
) {
    val ui = UiStateMapper.overview(s, deviceName)
    PageHeader("OVERVIEW", "Your devices", "Clipboard sync at a glance.")
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(color = QlipbodTheme.colors.accentSoft, shape = MaterialTheme.shapes.large) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Smartphone, contentDescription = null, tint = QlipbodTheme.colors.accent)
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(ui.deviceName, color = QlipbodTheme.colors.ink, fontWeight = FontWeight.SemiBold)
                Text(ui.deviceType, color = QlipbodTheme.colors.muted, fontSize = 12.sp)
            }
            StatusPill(
                ui.healthLabel,
                when (ui.health) {
                    Health.Connected -> PillTone.Success
                    Health.Searching -> PillTone.Warning
                    Health.Paused -> PillTone.Warning
                    Health.NeedsSetup -> PillTone.Neutral
                },
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            ui.notice ?: if (ui.lastSync != null) "Last sync ${ui.lastSync}." else "Ready to sync with your paired computers.",
            color = QlipbodTheme.colors.muted,
            fontSize = 13.sp,
        )
        if (ui.error != null) {
            Spacer(Modifier.height(8.dp))
            NoticeBanner(text = ui.error, tone = NoticeTone.Danger)
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (s.running) {
                ActionButton(if (s.paused) "Resume" else "Pause", if (s.paused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause, onPauseToggle, Modifier.weight(1f))
                ActionButton("Stop", Icons.Outlined.Stop, onStop, Modifier.weight(1f), secondary = true)
            } else {
                ActionButton("Start service", Icons.Outlined.PlayArrow, onStart, Modifier.weight(1f))
            }
            ActionButton("Refresh", Icons.Outlined.Refresh, onRefresh, Modifier.weight(1f), secondary = true)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        StatTile("Trusted devices", ui.trustedCount.toString(), modifier = Modifier.weight(1f))
        StatTile("Live connections", ui.liveConnections.toString(), modifier = Modifier.weight(1f))
    }
    Panel {
        SectionHeader("Clipboard")
        Spacer(Modifier.height(10.dp))
        if (ui.lastReceived == null) {
            EmptyState(title = "Nothing received yet", description = "Clipboard items received from a paired computer will appear here.")
        } else {
            ClipRow(
                content = ui.lastReceived.take(220),
                metadata = ui.lastReceivedMeta ?: "Latest received",
            )
        }
        Spacer(Modifier.height(10.dp))
        TextButton(onClick = onManualSync) { Text("Re-sync current clipboard") }
    }
    Panel {
        SectionHeader("Pair a computer")
        Text("Connect a trusted computer to start sharing clipboard items.", color = QlipbodTheme.colors.muted, fontSize = 13.sp)
        Spacer(Modifier.height(12.dp))
        ActionButton("Scan QR code", Icons.Outlined.Computer, onScanPair, Modifier.fillMaxWidth())
        TextButton(onClick = onNearbyPair) { Text("Pair nearby with a PIN") }
        TextButton(onClick = onInviteComputer) { Text("Invite a computer from this phone") }
    }
}

@Composable
private fun DevicesScreen(s: QlipbodRuntime.Snapshot, onScan: () -> Unit, onNearby: () -> Unit, onManage: () -> Unit) {
    PageHeader("TRUST", "Devices", "Computers paired with this phone.")
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionHeader("Trusted computers", Modifier.weight(1f))
            StatusPill("${s.pairedDevices.size} paired", PillTone.Neutral)
        }
        if (s.pairedDevices.isEmpty()) {
            EmptyState(title = "No paired computers", description = "Pair a computer to begin syncing.")
        } else {
            s.pairedDevices.forEachIndexed { index, device ->
                if (index > 0) Spacer(Modifier.height(14.dp))
                DeviceRow(device.label, "Paired computer", "Trusted", PillTone.Neutral)
            }
        }
        Spacer(Modifier.height(12.dp))
        Text("Live connections: ${s.connections.size}", color = QlipbodTheme.colors.muted, fontSize = 12.sp)
        TextButton(onClick = onManage) { Text("Manage / forget paired computers") }
    }
    Panel {
        SectionHeader("Add a computer")
        ActionButton("Scan QR code", Icons.Outlined.Computer, onScan, Modifier.fillMaxWidth())
        TextButton(onClick = onNearby) { Text("Pair with nearby computer using PIN") }
    }
}

@Composable
private fun SettingsScreen(
    s: QlipbodRuntime.Snapshot,
    sensitiveSyncEnabled: Boolean,
    batteryExempt: Boolean,
    engineeringMode: Boolean,
    onPauseToggle: () -> Unit,
    onCopyListening: () -> Unit,
    onBatterySettings: () -> Unit,
    onSensitiveSyncChange: (Boolean) -> Unit,
    onHistoryRetentionChange: (Int?) -> Unit,
    onEngineeringModeChange: (Boolean) -> Unit,
    onOpenEngineering: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    PageHeader("PREFERENCES", "Settings", "Control how Qlipbod runs and what it shares.")
    Panel {
        SectionHeader("Sync service")
        SettingRow(Icons.Outlined.Refresh, "Service state", if (s.running) "Listening for paired computers" else "Stopped")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (s.running) {
                ActionButton(if (s.paused) "Resume sync" else "Pause sync", if (s.paused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause, onPauseToggle, Modifier.weight(1f))
                ActionButton("Stop service", Icons.Outlined.Stop, onStop, Modifier.weight(1f), secondary = true)
            } else ActionButton("Start service", Icons.Outlined.PlayArrow, onStart, Modifier.fillMaxWidth())
        }
    }
    Panel {
        SectionHeader("Device & background")
        SettingRow(Icons.Outlined.Smartphone, "Copy listening", if (s.copyListening) "Enabled in Android accessibility settings" else "Not enabled")
        ActionButton(if (s.copyListening) "Review copy-listening access" else "Enable copy listening", Icons.Outlined.ContentCopy, onCopyListening, Modifier.fillMaxWidth(), secondary = true)
        Spacer(Modifier.height(10.dp))
        SettingRow(Icons.Outlined.BatteryChargingFull, "Background activity", if (batteryExempt) "Battery optimization is disabled" else "Android may restrict background syncing")
        ActionButton("Battery settings", Icons.Outlined.Settings, onBatterySettings, Modifier.fillMaxWidth(), secondary = true)
    }
    Panel {
        SectionHeader("Privacy & security")
        SettingRow(Icons.Outlined.Lock, "Sync sensitive copies", "Passwords and one-time codes can be shared with trusted computers.")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (sensitiveSyncEnabled) "Enabled" else "Off (recommended)", Modifier.weight(1f), color = QlipbodTheme.colors.muted, fontSize = 12.sp)
            Switch(checked = sensitiveSyncEnabled, onCheckedChange = onSensitiveSyncChange)
        }
        Text("Off by default. Enabling this sends matching secret copies to every paired computer.", color = QlipbodTheme.colors.muted, fontSize = 11.sp)
    }
    Panel {
        SectionHeader("Clipboard & history")
        val retentionOptions = UiStateMapper.retentionOptions(s.historyRetentionDays)
        val currentRetention = retentionOptions.firstOrNull { it.selected }?.label ?: "Forever"
        SettingRow(Icons.Outlined.History, "History retention", currentRetention)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            retentionOptions.forEach { option ->
                FilterChip(
                    label = option.label,
                    selected = option.selected,
                    onClick = { onHistoryRetentionChange(option.days) },
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Clipboard history is stored locally on this phone in plaintext. Older saved items are removed automatically after the retention period. Sensitive previews stay hidden.",
            color = QlipbodTheme.colors.muted,
            fontSize = 11.sp,
        )
    }
    Panel {
        SectionHeader("About")
        SettingRow(Icons.Outlined.Info, "Engineering mode", "Show fingerprints, addresses, ports, the live log, and diagnostics.")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (engineeringMode) "On" else "Off", Modifier.weight(1f), color = QlipbodTheme.colors.muted, fontSize = 12.sp)
            Switch(checked = engineeringMode, onCheckedChange = onEngineeringModeChange)
        }
        Text("Off by default. Technical details stay out of the normal screens until you turn this on.", color = QlipbodTheme.colors.muted, fontSize = 11.sp)
        if (engineeringMode) {
            Spacer(Modifier.height(10.dp))
            ActionButton("Open engineering mode", Icons.Outlined.Settings, onOpenEngineering, Modifier.fillMaxWidth(), secondary = true)
        }
    }
    if (s.error != null) {
        Panel { SectionHeader("Service error"); Text(s.error, color = QlipbodTheme.colors.danger) }
    }
}

@Composable
private fun ActionButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    secondary: Boolean = false,
) {
    Button(
        onClick = onClick,
        modifier = modifier.height(48.dp),
        shape = QlipbodTheme.shapes.button,
        colors = if (secondary) ButtonDefaults.buttonColors(
            containerColor = QlipbodTheme.colors.secondaryButtonBg,
            contentColor = QlipbodTheme.colors.secondaryButtonFg,
        ) else ButtonDefaults.buttonColors(
            containerColor = QlipbodTheme.colors.accent,
            contentColor = QlipbodTheme.colors.accentButtonFg,
        ),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(7.dp))
        Text(label, maxLines = 1, fontSize = 12.sp)
    }
}
