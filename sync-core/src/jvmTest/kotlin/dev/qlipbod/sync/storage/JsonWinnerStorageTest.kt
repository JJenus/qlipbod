package dev.qlipbod.sync.storage

import dev.qlipbod.sync.identity.DeviceId
import dev.qlipbod.sync.protocol.SyncEvent
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNull

class JsonWinnerStorageTest {
    @Test
    fun `winner metadata survives restart without persisting clipboard payload`() {
        val dir = createTempDirectory("qlipbod-winner").toFile()
        try {
            val file = File(dir, "winner.json")
            val storage = JsonWinnerStorage(file)
            assertNull(storage.load())
            val event = SyncEvent(origin = DeviceId("phone"), sequence = 123, payload = "private payload")
            storage.save(event.totalOrderKey())
            assertEquals(event.totalOrderKey(), JsonWinnerStorage(file).load())
            assertFalse(file.readText().contains(event.payload))
        } finally { dir.deleteRecursively() }
    }

    @Test
    fun `corrupt winner metadata cannot silently reset conflict ordering`() {
        val dir = createTempDirectory("qlipbod-winner").toFile()
        try {
            val file = File(dir, "winner.json").apply { writeText("\"not-an-order-key\"") }
            assertFails { JsonWinnerStorage(file).load() }
        } finally { dir.deleteRecursively() }
    }
}
