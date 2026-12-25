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
}
