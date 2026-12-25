package dev.qlipbod.app.linux.web

import dev.qlipbod.app.linux.daemon.FakeClipboard
import dev.qlipbod.app.linux.daemon.newTestDaemon
import dev.qlipbod.app.linux.daemon.trustFor
import dev.qlipbod.sync.storage.SecureFiles
import java.io.File
import java.net.InetAddress
import java.nio.file.StandardWatchEventKinds.ENTRY_CREATE
import java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Isolated headed-browser QA: no real clipboard, real identity, or existing user state is touched. */
fun main() {
    val directory = File(checkNotNull(System.getenv("QLIPBOD_UI_FIXTURE_DIR")))
    SecureFiles.directory(directory)
    val tlsDirectory = File(directory, "tls")
    if (!File(tlsDirectory, "browser-tls.p12").exists()) BrowserTls.initialize(tlsDirectory, listOf("localhost"))
    val clipboard = FakeClipboard("Private bootstrap text must not appear automatically")
    val settings = dev.qlipbod.sync.settings.SyncSettings(File(directory, dev.qlipbod.sync.settings.SyncSettings.FILE_NAME))
    val daemon = newTestDaemon(
        "fixture-desktop", clipboard, trustFor("fixture-desktop"),
        allowSensitive = { settings.syncSensitive },
        historyRetentionDays = { settings.historyRetentionDays },
    )
    val web = BrowserCompanion(
        daemon, directory, 0, InetAddress.getByName("127.0.0.1"), BrowserTls.load(tlsDirectory), "localhost",
        settings = settings,
    )
    val shutdown = Thread { web.close(); daemon.close() }
    Runtime.getRuntime().addShutdownHook(shutdown)
    directory.toPath().fileSystem.newWatchService().use { watch ->
        directory.toPath().register(watch, ENTRY_CREATE, ENTRY_MODIFY)
        try {
            web.start()
            SecureFiles.write(File(directory, "ready.json"), buildJsonObject {
                put("ownerUrl", web.ownerUrl); put("ownerOrigin", web.ownerOrigin)
                put("remoteOrigin", web.remoteOrigin); put("ownerToken", web.ownerToken)
            }.toString())
            println("Isolated browser QA fixture ready; addresses are in ${File(directory, "ready.json")}")
            while (!File(directory, "stop").exists()) {
                val key = watch.poll(1, TimeUnit.SECONDS) ?: continue
                key.pollEvents().filter { it.context().toString() == "desktop-copy.txt" }.forEach {
                    clipboard.value = File(directory, "desktop-copy.txt").readText()
                    daemon.poll()
                }
                key.reset()
            }
        } finally {
            web.close(); daemon.close()
            Runtime.getRuntime().removeShutdownHook(shutdown)
        }
    }
}
