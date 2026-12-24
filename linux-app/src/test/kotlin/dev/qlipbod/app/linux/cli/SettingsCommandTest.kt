package dev.qlipbod.app.linux.cli

import dev.qlipbod.sync.settings.SyncSettings
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SettingsCommandTest {
    private fun dir(): File = createTempDirectory("qlipbod-settings-cli").toFile()

    @Test
    fun `settings default to off, can be turned on and off, and report plainly`() {
        val d = dir()
        val out = mutableListOf<String>()
        assertEquals(0, QlipbodCli.runSettings(CliCommand.Settings(null, null, d)) { out += it })
        assertTrue(out.last().contains("sync-sensitive off"))

        assertEquals(0, QlipbodCli.runSettings(CliCommand.Settings("sync-sensitive", "on", d)) { out += it })
        assertTrue(SyncSettings(File(d, SyncSettings.FILE_NAME)).syncSensitive)
        assertTrue(out.last().contains("ON"))

        QlipbodCli.runSettings(CliCommand.Settings("sync-sensitive", null, d)) { out += it }
        assertTrue(out.last().contains("DO sync"))

        QlipbodCli.runSettings(CliCommand.Settings("sync-sensitive", "off", d)) { out += it }
        assertFalse(SyncSettings(File(d, SyncSettings.FILE_NAME)).syncSensitive)
    }
}
