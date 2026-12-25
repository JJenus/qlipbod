package dev.qlipbod.app.android.ui.state

import dev.qlipbod.app.android.QlipbodRuntime
import dev.qlipbod.app.android.Requirements
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UiStateMapperTest {
    private val now = 1_700_000_000_000L
    private val fp = "ab".repeat(32)

    @Test
    fun `a stopped runtime needs setup and omits unavailable data`() {
        val ui = UiStateMapper.overview(
            QlipbodRuntime.Snapshot(running = false, fingerprint = fp, port = 4343),
            deviceName = "Pixel",
            nowMillis = now,
        )

        assertEquals(Health.NeedsSetup, ui.health)
        assertEquals("Needs setup", ui.healthLabel)
        assertEquals("Pixel", ui.deviceName)
        assertEquals("The sync service is not running.", ui.notice)
        assertEquals(0, ui.trustedCount)
        assertEquals(0, ui.liveConnections)
        assertTrue(ui.computers.isEmpty())
        assertNull(ui.lastSync)
        assertNull(ui.lastReceived)
        assertNull(ui.lastReceivedMeta)
        assertFalse(ui.toString().contains(fp))
        assertFalse(ui.toString().contains("4343"))
    }

    @Test
    fun `a running runtime with no live connection is searching`() {
        val ui = UiStateMapper.overview(
            QlipbodRuntime.Snapshot(
                running = true,
                pairedDevices = listOf(QlipbodRuntime.PairedDevice("Work laptop", fp)),
            ),
            deviceName = "Pixel",
            nowMillis = now,
        )

        assertEquals(Health.Searching, ui.health)
        assertEquals("Searching", ui.healthLabel)
        assertNull(ui.notice)
        assertEquals(1, ui.trustedCount)
        assertEquals(0, ui.liveConnections)
        assertEquals(listOf(ComputerUi("Work laptop", Reachability.Away, "Away")), ui.computers)
    }

    @Test
    fun `a paused runtime reports paused even when connections exist`() {
        val ui = UiStateMapper.overview(
            QlipbodRuntime.Snapshot(
                running = true,
                paused = true,
                connections = listOf("${fp.take(12)} connected 2s ago"),
            ),
            deviceName = "Pixel",
            nowMillis = now,
        )

        assertEquals(Health.Paused, ui.health)
        assertEquals("Paused", ui.healthLabel)
        assertEquals("Clipboard sync is paused on this phone.", ui.notice)
        assertEquals(1, ui.liveConnections)
    }

    @Test
    fun `a connected paired computer is online and the latest activity wins`() {
        val ui = UiStateMapper.overview(
            QlipbodRuntime.Snapshot(
                running = true,
                pairedDevices = listOf(
                    QlipbodRuntime.PairedDevice("Work laptop", fp),
                    QlipbodRuntime.PairedDevice("Home desktop", "cd".repeat(32)),
                ),
                connections = listOf("${fp.take(12)} connected 10s ago"),
                lastReceived = "hello from the laptop",
                lastReceivedAt = now - 240_000,
                lastSentAt = now - 30_000,
            ),
            deviceName = "Pixel",
            nowMillis = now,
        )

        assertEquals(Health.Connected, ui.health)
        assertEquals("Connected", ui.healthLabel)
        assertEquals(listOf(Reachability.Online, Reachability.Away), ui.computers.map { it.status })
        assertEquals("Just now", ui.lastSync)
        assertEquals("hello from the laptop", ui.lastReceived)
        assertEquals("Received 4 min ago", ui.lastReceivedMeta)
        assertNull(ui.computers[0].lastSeen)
    }

    @Test
    fun `runtime errors stay available for a notice banner`() {
        val ui = UiStateMapper.overview(
            QlipbodRuntime.Snapshot(running = true, error = "Pairing failed"),
            deviceName = "Pixel",
            nowMillis = now,
        )

        assertEquals("Pairing failed", ui.error)
    }

    @Test
    fun `setup maps every missing requirement to an allow action`() {
        val ui = UiStateMapper.setup(
            listOf(
                Requirements.Item(Requirements.Id.NOTIFICATIONS, "Notifications", "Shows status", false),
                Requirements.Item(Requirements.Id.COPY_LISTENING, "Copy listening", "Notices copies", false),
                Requirements.Item(Requirements.Id.BATTERY, "Run in the background", "Prevents sleep", false),
            ),
        )

        assertFalse(ui.allAllowed)
        assertEquals("Qlipbod will not run until every permission is allowed.", ui.notice)
        assertEquals(
            listOf(SetupRequirementId.Notifications, SetupRequirementId.CopyListening, SetupRequirementId.Battery),
            ui.requirements.map { it.id },
        )
        assertTrue(ui.requirements.all { !it.granted && it.status == "Not allowed yet" && it.actionLabel == "Allow" })
        assertTrue(ui.requirements.single { it.id == SetupRequirementId.CopyListening }.showAppInfoAction)
        assertTrue(ui.requirements.filter { it.id != SetupRequirementId.CopyListening }.none { it.showAppInfoAction })
    }

    @Test
    fun `setup reports allowed items and completion when every requirement is granted`() {
        val ui = UiStateMapper.setup(
            listOf(
                Requirements.Item(Requirements.Id.NOTIFICATIONS, "Notifications", "Shows status", true),
                Requirements.Item(Requirements.Id.COPY_LISTENING, "Copy listening", "Notices copies", true),
                Requirements.Item(Requirements.Id.BATTERY, "Run in the background", "Prevents sleep", true),
            ),
        )

        assertTrue(ui.allAllowed)
        assertEquals("All permissions allowed. Opening Qlipbod…", ui.notice)
        assertTrue(ui.requirements.all { it.granted && it.status == "Allowed" })
    }

    @Test
    fun `setup with no requirements is not treated as allowed`() {
        val ui = UiStateMapper.setup(emptyList())

        assertFalse(ui.allAllowed)
        assertTrue(ui.requirements.isEmpty())
    }

    @Test
    fun `engineering exposes the technical identifiers and live log`() {
        val ui = UiStateMapper.engineering(
            QlipbodRuntime.Snapshot(
                running = true,
                fingerprint = fp,
                port = 4343,
                paused = true,
                copyListening = true,
                pairedDevices = listOf(QlipbodRuntime.PairedDevice("Work laptop", fp)),
                connections = listOf("${fp.take(12)} connected 10s ago"),
                status = "listening",
                error = "dial failed",
                logLines = listOf("service:listening port=4343", "pair:ok fp=abababababab"),
            ),
        )

        assertTrue(ui.running)
        assertEquals("listening", ui.status)
        assertTrue(ui.paused)
        assertEquals(4343, ui.listeningPort)
        assertEquals(fp, ui.fingerprint)
        assertTrue(ui.copyListening)
        assertEquals("Work laptop", ui.paired.single().label)
        assertEquals(fp, ui.paired.single().fingerprint)
        assertEquals(listOf("${fp.take(12)} connected 10s ago"), ui.connections)
        assertEquals(2, ui.logLines.size)
        assertEquals("dial failed", ui.error)
    }

    @Test
    fun `engineering omits an uninitialized fingerprint and a stopped port`() {
        val ui = UiStateMapper.engineering(QlipbodRuntime.Snapshot())

        assertFalse(ui.running)
        assertEquals("stopped", ui.status)
        assertNull(ui.listeningPort)
        assertNull(ui.fingerprint)
        assertTrue(ui.paired.isEmpty())
        assertTrue(ui.connections.isEmpty())
        assertTrue(ui.logLines.isEmpty())
    }

    @Test
    fun `clipboard maps recent items with safe sources and relative times`() {
        val ui = UiStateMapper.clipboard(
            QlipbodRuntime.Snapshot(
                fingerprint = fp,
                port = 4343,
                history = listOf(
                    QlipbodRuntime.HistoryClip("Meeting notes", "This phone", true, now - 120_000, false),
                    QlipbodRuntime.HistoryClip("git status", "Work laptop", false, now - 300_000, false),
                    QlipbodRuntime.HistoryClip("old link", "Paired computer", false, now - 3_600_000, false),
                ),
            ),
            nowMillis = now,
        )

        assertEquals(3, ui.entries.size)
        assertEquals("Meeting notes", ui.entries[0].content)
        assertEquals("Text · This phone · 2 min ago", ui.entries[0].metadata)
        assertEquals(ClipboardEntryKind.Text, ui.entries[0].kind)
        assertFalse(ui.entries[0].isProtected)
        assertEquals("git status", ui.entries[1].content)
        assertEquals("Code · Received from Work laptop · 5 min ago", ui.entries[1].metadata)
        assertEquals(ClipboardEntryKind.Code, ui.entries[1].kind)
        assertEquals("Text · Received from Paired computer · 1 h ago", ui.entries[2].metadata)
        assertNull(ui.error)
        assertFalse(ui.toString().contains(fp))
        assertFalse(ui.toString().contains("4343"))
    }

    @Test
    fun `clipboard masks sensitive entries even if runtime contains their content`() {
        val ui = UiStateMapper.clipboard(
            QlipbodRuntime.Snapshot(
                history = listOf(
                    QlipbodRuntime.HistoryClip("sensitive-example", "Work laptop", false, now - 3_600_000, true),
                ),
            ),
            nowMillis = now,
        )

        val entry = ui.entries.single()
        assertTrue(entry.isProtected)
        assertEquals(ClipboardEntryKind.Protected, entry.kind)
        assertEquals("••••••••••••••••••••", entry.content)
        assertEquals("Protected · Preview hidden · 1 h ago", entry.metadata)
        assertFalse(ui.toString().contains("sensitive-example"))
    }

    @Test
    fun `clipboard uses an honest empty state and notice when no items exist`() {
        val ui = UiStateMapper.clipboard(QlipbodRuntime.Snapshot(), nowMillis = now)

        assertTrue(ui.entries.isEmpty())
        assertEquals("No clipboard history yet", ui.emptyTitle)
        assertEquals(
            "Copy something on this phone or receive a clip from a paired computer to see it here.",
            ui.emptyDescription,
        )
        assertTrue(ui.notice.contains("plaintext"))
        assertTrue(ui.notice.contains("Retention: 30 days"))
        assertFalse(ui.notice.contains("not available yet"))
        assertFalse(ui.notice.contains("durable", ignoreCase = true))
        assertEquals(0, ui.totalCount)
        assertFalse(ui.canClearHistory)
        assertFalse(ui.isFilteredEmpty)
        assertNull(ui.error)
    }

    @Test
    fun `clipboard reports missing timestamps and sources honestly`() {
        val ui = UiStateMapper.clipboard(
            QlipbodRuntime.Snapshot(
                history = listOf(
                    QlipbodRuntime.HistoryClip("from phone", "This phone", true, null, false),
                    QlipbodRuntime.HistoryClip("from computer", "", false, null, false),
                ),
            ),
            nowMillis = now,
        )

        assertEquals("Text · This phone · Time unavailable", ui.entries[0].metadata)
        assertEquals("Text · Received from Paired computer · Time unavailable", ui.entries[1].metadata)
    }

    @Test
    fun `clipboard keeps a runtime error for the notice banner`() {
        val ui = UiStateMapper.clipboard(
            QlipbodRuntime.Snapshot(error = "History could not be loaded."),
            nowMillis = now,
        )

        assertEquals("History could not be loaded.", ui.error)
    }

    @Test
    fun `clipboard search is case-insensitive and never matches hidden sensitive content`() {
        val ui = UiStateMapper.clipboard(
            QlipbodRuntime.Snapshot(
                history = listOf(
                    QlipbodRuntime.HistoryClip("Meeting notes: REVIEW deployment", "This phone", true, now, false),
                    QlipbodRuntime.HistoryClip("review password policy", "Work laptop", false, now - 60_000, false),
                    QlipbodRuntime.HistoryClip("hunter2-secret", "Work laptop", false, now - 120_000, true),
                ),
            ),
            nowMillis = now,
            query = "Review",
        )

        assertEquals(
            listOf("Meeting notes: REVIEW deployment", "review password policy"),
            ui.entries.map { it.content },
        )
        assertEquals(3, ui.totalCount)
        assertTrue(ui.canClearHistory)

        val secretSearch = UiStateMapper.clipboard(
            QlipbodRuntime.Snapshot(
                history = listOf(
                    QlipbodRuntime.HistoryClip("hunter2-secret", "Work laptop", false, now, true),
                ),
            ),
            nowMillis = now,
            query = "hunter2",
        )
        assertTrue(secretSearch.entries.isEmpty(), "sensitive payloads are excluded from search")
        assertTrue(secretSearch.isFilteredEmpty)
        assertEquals("No matching clipboard items", secretSearch.emptyTitle)
        assertEquals(
            "Try a different search. Sensitive entries are never searched by content.",
            secretSearch.emptyDescription,
        )
    }

    @Test
    fun `clipboard filters separate text code and protected entries`() {
        val snapshot = QlipbodRuntime.Snapshot(
            history = listOf(
                QlipbodRuntime.HistoryClip("Meeting notes", "This phone", true, now, false),
                QlipbodRuntime.HistoryClip("git status --short", "This phone", true, now - 60_000, false),
                QlipbodRuntime.HistoryClip("secret-value", "Work laptop", false, now - 120_000, true),
            ),
        )

        val text = UiStateMapper.clipboard(snapshot, nowMillis = now, filter = ClipboardFilter.Text)
        assertEquals(listOf("Meeting notes"), text.entries.map { it.content })
        assertEquals(3, text.totalCount)
        assertTrue(text.filterOptions.single { it.selected }.filter == ClipboardFilter.Text)

        val code = UiStateMapper.clipboard(snapshot, nowMillis = now, filter = ClipboardFilter.Code)
        assertEquals(listOf("git status --short"), code.entries.map { it.content })
        assertEquals(ClipboardEntryKind.Code, code.entries.single().kind)

        val protected = UiStateMapper.clipboard(snapshot, nowMillis = now, filter = ClipboardFilter.Protected)
        val protectedEntry = protected.entries.single()
        assertTrue(protectedEntry.isProtected)
        assertEquals(ClipboardEntryKind.Protected, protectedEntry.kind)
        assertEquals("••••••••••••••••••••", protectedEntry.content)
        assertFalse(protected.toString().contains("secret-value"))

        val all = UiStateMapper.clipboard(snapshot, nowMillis = now, filter = ClipboardFilter.All)
        assertEquals(
            listOf("All items", "Text", "Code", "Protected"),
            all.filterOptions.map { it.label },
        )
        assertTrue(all.filterOptions.first().selected)
    }

    @Test
    fun `clipboard filtered-empty state reports why nothing matches`() {
        val snapshot = QlipbodRuntime.Snapshot(
            history = listOf(
                QlipbodRuntime.HistoryClip("Meeting notes", "This phone", true, now, false),
            ),
        )

        val filterOnly = UiStateMapper.clipboard(snapshot, nowMillis = now, filter = ClipboardFilter.Code)
        assertTrue(filterOnly.entries.isEmpty())
        assertTrue(filterOnly.isFilteredEmpty)
        assertTrue(filterOnly.canClearHistory, "clearing remains available while hidden items exist")
        assertEquals(1, filterOnly.totalCount)
        assertEquals("No matching clipboard items", filterOnly.emptyTitle)
        assertEquals("No items match this filter. Try another filter.", filterOnly.emptyDescription)

        val searchAndFilter = UiStateMapper.clipboard(
            snapshot,
            nowMillis = now,
            query = "meeting",
            filter = ClipboardFilter.Code,
        )
        assertEquals(
            "Try a different search or filter. Sensitive entries are never searched by content.",
            searchAndFilter.emptyDescription,
        )
    }

    @Test
    fun `clipboard retention options cover the reference choices and label forever honestly`() {
        assertEquals(
            listOf("7 days", "30 days", "90 days", "Forever"),
            UiStateMapper.retentionOptions(30).map { it.label },
        )
        assertTrue(UiStateMapper.retentionOptions(30).single { it.selected }.days == 30)
        assertTrue(UiStateMapper.retentionOptions(null).single { it.selected }.days == null)
        assertEquals(listOf(7, 30, 90, null), UiStateMapper.retentionOptions(90).map { it.days })

        val seven = UiStateMapper.clipboard(
            QlipbodRuntime.Snapshot(historyRetentionDays = 7),
            nowMillis = now,
        )
        assertEquals("7 days", seven.retentionLabel)
        assertTrue(seven.notice.contains("Retention: 7 days"))

        val forever = UiStateMapper.clipboard(
            QlipbodRuntime.Snapshot(historyRetentionDays = null),
            nowMillis = now,
        )
        assertEquals("Forever", forever.retentionLabel)
        assertTrue(forever.notice.contains("Retention: Forever"))
        assertEquals(
            listOf("7 days", "30 days", "90 days", "Forever"),
            forever.retentionOptions.map { it.label },
        )
    }

    @Test
    fun `clipboard carries opaque entry ids without leaking technical identifiers`() {
        val ui = UiStateMapper.clipboard(
            QlipbodRuntime.Snapshot(
                fingerprint = fp,
                port = 4343,
                history = listOf(
                    QlipbodRuntime.HistoryClip(
                        content = "Meeting notes",
                        sourceLabel = "Work laptop",
                        fromThisDevice = false,
                        sentAtMillis = now,
                        sensitive = false,
                        entryId = "0123456789abcdef",
                    ),
                ),
            ),
            nowMillis = now,
        )

        assertEquals("0123456789abcdef", ui.entries.single().entryId)
        val rendered = ui.toString()
        assertFalse(rendered.contains(fp))
        assertFalse(rendered.contains("4343"))
        assertFalse(rendered.contains("origin", ignoreCase = true))
        assertFalse(rendered.contains("sequence", ignoreCase = true))
    }
}
