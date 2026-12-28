package dev.qlipbod.sync.net

import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Which of several candidate addresses answer on [port] right now (probed together, so a dead one costs one timeout, not one each). */
object Reachability {
    fun reachable(addresses: List<String>, port: Int, timeoutMs: Int = 1_500): List<String> {
        if (addresses.isEmpty()) return emptyList()
        val pool = Executors.newFixedThreadPool(addresses.size)
        try {
            val probes = addresses.map { address ->
                pool.submit<Boolean> {
                    runCatching { Socket().use { it.connect(InetSocketAddress(address, port), timeoutMs); true } }.getOrDefault(false)
                }
            }
            return addresses.filterIndexed { index, _ ->
                runCatching { probes[index].get(timeoutMs + 500L, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            }
        } finally {
            pool.shutdownNow()
        }
    }
}
