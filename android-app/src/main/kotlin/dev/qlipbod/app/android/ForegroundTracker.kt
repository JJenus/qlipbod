package dev.qlipbod.app.android

/** Minimal foreground marker so a copy made while the app is open does not launch a probe. */
object ForegroundTracker {
    @Volatile
    var resumedActivities: Int = 0

    val appVisible: Boolean get() = resumedActivities > 0
}
