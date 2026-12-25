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

    /**
     * Clipboard history for the normal UI (ui-architecture §11, §12.4). Search and filters run
     * over already-safe runtime history; sensitive entries are never matched by hidden content
     * and their previews stay masked (§5.10). Retention and deletion are backed by core state.
     */
    fun clipboard(
        snapshot: QlipbodRuntime.Snapshot,
        nowMillis: Long = System.currentTimeMillis(),
        query: String = "",
        filter: ClipboardFilter = ClipboardFilter.All,
    ): ClipboardUi {
        val needle = query.trim()
        val entries = snapshot.history
            .asSequence()
            .filter { clip ->
                needle.isEmpty() ||
                    (!clip.sensitive && clip.content.contains(needle, ignoreCase = true))
            }
            .filter { clip ->
                when (filter) {
                    ClipboardFilter.All -> true
                    ClipboardFilter.Protected -> clip.sensitive
                    ClipboardFilter.Text -> !clip.sensitive && !isLikelyCode(clip.content)
                    ClipboardFilter.Code -> !clip.sensitive && isLikelyCode(clip.content)
                }
            }
            .map { clip ->
                val time = clip.sentAtMillis?.let { relativeTime(it, nowMillis) } ?: "Time unavailable"
                val source = clip.sourceLabel.trim().ifEmpty { "Paired computer" }
                val origin = if (clip.fromThisDevice) "This phone" else "Received from $source"
                val kind = when {
                    clip.sensitive -> ClipboardEntryKind.Protected
                    isLikelyCode(clip.content) -> ClipboardEntryKind.Code
                    else -> ClipboardEntryKind.Text
                }
                val metadata = when (kind) {
                    ClipboardEntryKind.Protected -> "Protected · Preview hidden · $time"
                    ClipboardEntryKind.Code -> "Code · $origin · $time"
                    ClipboardEntryKind.Text -> "Text · $origin · $time"
                }
                ClipboardEntryUi(
                    content = if (clip.sensitive) SENSITIVE_CLIP_PREVIEW else clip.content,
                    metadata = metadata,
                    isProtected = clip.sensitive,
                    entryId = clip.entryId,
                    kind = kind,
                )
            }
            .toList()

        val total = snapshot.history.size
        val retentionLabel = retentionLabel(snapshot.historyRetentionDays)
        val filteredEmpty = total > 0 && entries.isEmpty()
        val emptyTitle = when {
            total == 0 -> "No clipboard history yet"
            else -> "No matching clipboard items"
        }
        val emptyDescription = when {
            total == 0 ->
                "Copy something on this phone or receive a clip from a paired computer to see it here."
            needle.isNotEmpty() && filter != ClipboardFilter.All ->
                "Try a different search or filter. Sensitive entries are never searched by content."
            needle.isNotEmpty() ->
                "Try a different search. Sensitive entries are never searched by content."
            else -> "No items match this filter. Try another filter."
        }
        return ClipboardUi(
            entries = entries,
            emptyTitle = emptyTitle,
            emptyDescription = emptyDescription,
            notice = "Stored locally on this phone in plaintext. Retention: $retentionLabel (change in Settings).",
            error = snapshot.error,
            query = query,
            filter = filter,
            filterOptions = filterOptions(filter),
            totalCount = total,
            canClearHistory = total > 0,
            isFilteredEmpty = filteredEmpty,
            retentionLabel = retentionLabel,
            retentionOptions = retentionOptions(snapshot.historyRetentionDays),
        )
    }

    /** Retention choices shared by Clipboard status and Settings. */
    fun retentionOptions(selectedDays: Int?): List<RetentionOptionUi> = listOf(
        RetentionOptionUi(7, "7 days", selectedDays == 7),
        RetentionOptionUi(30, "30 days", selectedDays == 30),
        RetentionOptionUi(90, "90 days", selectedDays == 90),
        RetentionOptionUi(null, "Forever", selectedDays == null),
    )

    private fun retentionLabel(days: Int?): String = when {
        days == null || days <= 0 -> "Forever"
        days == 1 -> "1 day"
        else -> "$days days"
    }

    private fun filterOptions(selected: ClipboardFilter): List<ClipboardFilterOptionUi> = listOf(
        ClipboardFilterOptionUi(ClipboardFilter.All, "All items", selected == ClipboardFilter.All),
        ClipboardFilterOptionUi(ClipboardFilter.Text, "Text", selected == ClipboardFilter.Text),
        ClipboardFilterOptionUi(ClipboardFilter.Code, "Code", selected == ClipboardFilter.Code),
        ClipboardFilterOptionUi(ClipboardFilter.Protected, "Protected", selected == ClipboardFilter.Protected),
    )

    private fun isLikelyCode(text: String): Boolean =
        text.isNotBlank() && CODE_PATTERN.containsMatchIn(text)

    // Deliberately conservative: ordinary prose that starts with a common word ("from", "make", "return")
    // must stay Text; a line only counts as Code when it carries a shell command, a code declaration, or
    // an operator/tag that plain text practically never uses.
    private val CODE_PATTERN = Regex(
        listOf(
            """^\s*(?:\./)?(?:git|gradle|gradlew|npm|pnpm|yarn|docker|kubectl|curl|ssh|sudo|make|cargo|python3?|kotlinc?|java|node|adb|grep|rg|sed|awk|cd|ls|cat|echo)\s+\S""",
            """\$\s+\S""",
            """&&|\|\||=>|::|->|==|!=|[{}]""",
            """^\s*(?:fun\s+[A-Za-z_]\w*\s*\(|val\s+[A-Za-z_]\w*\s*(?::|=)|var\s+[A-Za-z_]\w*\s*(?::|=)|(?:class|object|interface)\s+[A-Za-z_]\w*|def\s+[A-Za-z_]\w*\s*\(|import\s+[A-Za-z_][\w.]*|package\s+[A-Za-z_][\w.]*|(?:function|fn)\s+[A-Za-z_]\w*\s*\(|pub\s+fn\b|SELECT\s+.+\s+FROM\b|INSERT\s+INTO\b|UPDATE\s+\w+\s+SET\b|DELETE\s+FROM\b)""",
            """</?[A-Za-z][A-Za-z0-9-]*(?:\s[^>]*)?>""",
        ).joinToString("|"),
        setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE),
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

    private const val SENSITIVE_CLIP_PREVIEW = "••••••••••••••••••••"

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
