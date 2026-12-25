package dev.qlipbod.app.android.ui.state

/** Health shown in normal UI; technical connection state stays in engineering mode. */
enum class Health { Connected, Searching, Paused, NeedsSetup }

enum class Reachability { Online, Away }

data class ComputerUi(
    val name: String,
    val status: Reachability,
    val statusLabel: String,
    val lastSeen: String? = null,
)

/**
 * Normal-UI view of [dev.qlipbod.app.android.QlipbodRuntime.Snapshot].
 * Deliberately has no fingerprint, address, port, or device ID field (ui-architecture §5.10, §7).
 */
data class OverviewUi(
    val deviceName: String,
    val deviceType: String,
    val health: Health,
    val healthLabel: String,
    val lastSync: String?,
    val trustedCount: Int,
    val liveConnections: Int,
    val computers: List<ComputerUi>,
    val lastReceived: String?,
    val lastReceivedMeta: String?,
    val notice: String?,
    val error: String?,
)

enum class SetupRequirementId { Notifications, CopyListening, Battery }

data class SetupRequirementUi(
    val id: SetupRequirementId,
    val title: String,
    val description: String,
    val granted: Boolean,
    val status: String,
    val actionLabel: String,
    val showAppInfoAction: Boolean,
)

data class SetupUi(
    val eyebrow: String,
    val title: String,
    val intro: String,
    val requirements: List<SetupRequirementUi>,
    val allAllowed: Boolean,
    val notice: String,
    val exitLabel: String,
)

enum class ClipboardFilter { All, Text, Code, Protected }

enum class ClipboardEntryKind { Text, Code, Protected }

/** One row in the normal-UI clipboard history; sensitive previews are replaced before rendering. */
data class ClipboardEntryUi(
    val content: String,
    val metadata: String,
    val isProtected: Boolean,
    val entryId: String = "",
    val kind: ClipboardEntryKind = ClipboardEntryKind.Text,
)

data class ClipboardFilterOptionUi(
    val filter: ClipboardFilter,
    val label: String,
    val selected: Boolean,
)

data class RetentionOptionUi(
    val days: Int?,
    val label: String,
    val selected: Boolean,
)

/**
 * Normal-UI clipboard history model. It has no fingerprint, address, port, or device ID field
 * and describes only what the app can honestly show from current runtime history (§5.10, §12.4).
 */
data class ClipboardUi(
    val entries: List<ClipboardEntryUi>,
    val emptyTitle: String,
    val emptyDescription: String,
    val notice: String,
    val error: String?,
    val query: String = "",
    val filter: ClipboardFilter = ClipboardFilter.All,
    val filterOptions: List<ClipboardFilterOptionUi> = emptyList(),
    val totalCount: Int = entries.size,
    val canClearHistory: Boolean = entries.isNotEmpty() || totalCount > 0,
    val isFilteredEmpty: Boolean = false,
    val retentionLabel: String = "",
    val retentionOptions: List<RetentionOptionUi> = emptyList(),
)
