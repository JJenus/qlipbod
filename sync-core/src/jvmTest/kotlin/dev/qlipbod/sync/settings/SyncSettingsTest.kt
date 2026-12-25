package dev.qlipbod.sync.settings

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SyncSettingsTest {
    private fun file(): File = File(createTempDirectory("qlipbod-settings").toFile(), SyncSettings.FILE_NAME)

    @Test
    fun `sensitive clips do not sync by default`() {
        assertFalse(SyncSettings(file()).syncSensitive)
    }

    @Test
    fun `the choice persists across instances`() {
        val f = file()
        SyncSettings(f).setSyncSensitive(true)
        assertTrue(SyncSettings(f).syncSensitive)
        SyncSettings(f).setSyncSensitive(false)
        assertFalse(SyncSettings(f).syncSensitive)
    }

    @Test
    fun `a running reader sees a change made by another process after the cache window`() {
        val f = file()
        var now = 1_000L
        val reader = SyncSettings(f) { now }
        assertFalse(reader.syncSensitive)
        SyncSettings(f).setSyncSensitive(true) // the CLI toggling the setting
        now += 10
        assertFalse(reader.syncSensitive, "inside the cache window the old value may still be served")
        now += SyncSettings.CACHE_MILLIS
        assertTrue(reader.syncSensitive)
    }

    @Test
    fun `unknown keys are preserved and garbage means off`() {
        val f = file()
        f.writeText("futureKey=1\nnot a setting\nsyncSensitive=maybe\n")
        val settings = SyncSettings(f)
        assertFalse(settings.syncSensitive)
        settings.setSyncSensitive(true)
        val text = f.readText()
        assertTrue(text.contains("futureKey=1"))
        assertTrue(text.contains("syncSensitive=true"))
        assertEquals(1, Regex("syncSensitive=").findAll(text).count())
    }

    @Test
    fun `engineering mode is off by default and persists across instances`() {
        val f = file()
        assertFalse(SyncSettings(f).engineeringMode)
        SyncSettings(f).setEngineeringMode(true)
        assertTrue(SyncSettings(f).engineeringMode)
        assertTrue(f.readText().contains("engineeringMode=true"))
        SyncSettings(f).setEngineeringMode(false)
        assertFalse(SyncSettings(f).engineeringMode)
    }

    @Test
    fun `engineering mode and sensitive sync do not overwrite each other`() {
        val f = file()
        val settings = SyncSettings(f)
        settings.setSyncSensitive(true)
        settings.setEngineeringMode(true)
        val reloaded = SyncSettings(f)
        assertTrue(reloaded.syncSensitive)
        assertTrue(reloaded.engineeringMode)
        SyncSettings(f).setEngineeringMode(false)
        assertTrue(SyncSettings(f).syncSensitive)
    }
}
