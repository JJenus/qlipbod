package dev.qlipbod.sync.discovery

/**
 * Bounds how often a service that resolved without TXT is re-requested. Once a name has used its [maxAttempts] it is
 * given up on for good (the caller reports it as-is) until [forget] is called when the service disappears. The earlier
 * code removed its counter at the limit, so the next resolve started counting again and the retries never ended.
 */
internal class ResolveRetryTracker(private val maxAttempts: Int) {
    private val attempts = HashMap<String, Int>()
    private val gaveUp = HashSet<String>()

    /** The 1-based attempt to schedule, or null when [name] must be reported without another request. */
    @Synchronized
    fun nextAttempt(name: String): Int? {
        if (name in gaveUp) return null
        val next = (attempts[name] ?: 0) + 1
        if (next > maxAttempts) {
            attempts.remove(name)
            gaveUp.add(name)
            return null
        }
        attempts[name] = next
        return next
    }

    @Synchronized
    fun forget(name: String) {
        attempts.remove(name)
        gaveUp.remove(name)
    }
}
