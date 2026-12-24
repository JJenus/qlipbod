package dev.qlipbod.app.linux.cli

import dev.qlipbod.app.linux.clipboard.ClipboardProcess
import java.io.File
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertTrue

class EntryPointTest {
    @Test
    fun `real entry point help and doctor exit without starting discovery`() {
        val java = File(System.getProperty("java.home"), "bin/java").path
        val agent = ManagementFactory.getRuntimeMXBean().inputArguments.filter {
            it.startsWith("-javaagent:") && it.contains("jacoco")
        }
        val classpath = checkNotNull(System.getProperty("qlipbod.test.classpath"))
        fun run(argument: String) = ClipboardProcess.run(listOf(java) + agent + listOf(
            "-cp", classpath, "dev.qlipbod.app.linux.cli.MainKt", argument,
        ), timeoutMs = 10_000).orEmpty()
        assertTrue(run("help").contains("usage:"))
        val diagnostics = run("doctor")
        assertTrue(diagnostics.contains("clipboard session:"))
        assertTrue(diagnostics.contains("discovery:"))
    }
}
