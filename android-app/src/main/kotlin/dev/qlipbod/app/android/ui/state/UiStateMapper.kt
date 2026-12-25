package dev.qlipbod.app.android.ui.state

import dev.qlipbod.app.android.QlipbodRuntime
import dev.qlipbod.app.android.Requirements
import dev.qlipbod.app.android.ui.engineering.EngineeringPairedUi
import dev.qlipbod.app.android.ui.engineering.EngineeringUi

/**
 * Turns runtime and permission state into plain, testable UI words and models (ui-architecture §5.4, §7).
 * Must not expose technical identifiers: fingerprints, addresses, ports, and device IDs only exist in engineering mode.
 */
object UiStateMapper {
    fun overview(
        snapshot: QlipbodRuntime.Snapshot,
        deviceName: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): OverviewUi {
        val health = when {
            !snapshot.running -> Health.NeedsSetup
            snapshot.paused -> Health.Paused
            snapshot.connections.isNotEmpty() -> Health.Connected
            else -> Health.Searching
        }
        val lastActivity = listOfNotNull(snapshot.lastReceivedAt, snapshot.lastSentAt).maxOrNull()
        val lastReceived = snapshot.lastReceived?.takeIf { it.isNotBlank() }
        val computers = snapshot.pairedDevices.map { device ->
            val online = snapshot.connections.any { it.startsWith(device.fingerprintHex.take(12)) }
            ComputerUi(
                name = device.label,
                status = if (online) Reachability.Online else Reachability.Away,
                statusLabel = if (online) "Online" else "Away",
                lastSeen = null,
            )
        }
        return OverviewUi(
            deviceName = deviceName,
            deviceType = "This phone",
            health = health,
            healthLabel = when (health) {
                Health.Connected -> "Connected"
                Health.Searching -> "Searching"
                Health.Paused -> "Paused"
                Health.NeedsSetup -> "Needs setup"
            },
            lastSync = lastActivity?.let { relativeTime(it, nowMillis) },
            trustedCount = snapshot.pairedDevices.size,
            liveConnections = snapshot.connections.size,
            computers = computers,
            lastReceived = lastReceived,
            lastReceivedMeta = if (lastReceived == null) null else snapshot.lastReceivedAt?.let { "Received ${relativeTime(it, nowMillis)}" } ?: "Received",
            notice = when {
                !snapshot.running -> "The sync service is not running."
                snapshot.paused -> "Clipboard sync is paused on this phone."
                else -> null
            },
            error = snapshot.error,
        )
    }

    /**
     * Technical view for `ui.engineering` only (ui-architecture §5.10, §8). This is deliberately the only mapper
     * function that copies fingerprints, ports, raw connection text, and logs into a UI model.
     */
    fun engineering(snapshot: QlipbodRuntime.Snapshot): EngineeringUi = EngineeringUi(
        running = snapshot.running,
        status = snapshot.status,
        paused = snapshot.paused,
        listeningPort = snapshot.port.takeIf { it > 0 },
        fingerprint = snapshot.fingerprint.takeIf { it.isNotBlank() && it != "not initialized" },
        copyListening = snapshot.copyListening,
        paired = snapshot.pairedDevices.map { EngineeringPairedUi(it.label, it.fingerprintHex) },
        connections = snapshot.connections,
        logLines = snapshot.logLines,
        error = snapshot.error,
    )

    fun setup(items: List<Requirements.Item>): SetupUi {
        val requirements = items.map { item ->
            SetupRequirementUi(
                id = when (item.id) {
                    Requirements.Id.NOTIFICATIONS -> SetupRequirementId.Notifications
                    Requirements.Id.COPY_LISTENING -> SetupRequirementId.CopyListening
                    Requirements.Id.BATTERY -> SetupRequirementId.Battery
                },
                title = item.title,
                description = item.why,
                granted = item.granted,
                status = if (item.granted) "Allowed" else "Not allowed yet",
                actionLabel = "Allow",
                showAppInfoAction = item.id == Requirements.Id.COPY_LISTENING,
            )
        }
        val allAllowed = requirements.isNotEmpty() && requirements.all { it.granted }
        return SetupUi(
            eyebrow = "PERMISSIONS",
            title = "Set up Qlipbod",
            intro = "Qlipbod keeps your clipboards in sync, so it needs the permissions below. It will not run until every one is allowed. If you would rather not, choose Exit.",
            requirements = requirements,
            allAllowed = allAllowed,
            notice = if (allAllowed) "All permissions allowed. Opening Qlipbod…" else "Qlipbod will not run until every permission is allowed.",
            exitLabel = "Exit",
        )
    }

    private fun relativeTime(epochMillis: Long, nowMillis: Long): String {
        val seconds = ((nowMillis - epochMillis).coerceAtLeast(0)) / 1000
        return when {
            seconds < 60 -> "Just now"
            seconds < 3600 -> "${seconds / 60} min ago"
            seconds < 86_400 -> "${seconds / 3600} h ago"
            else -> "${seconds / 86_400} d ago"
        }
    }
}
