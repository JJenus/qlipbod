package dev.qlipbod.app.android.ui.engineering

/**
 * Technical-only view models (ui-architecture §8). These are the only models allowed to carry fingerprints,
 * addresses, ports, and logs; normal UI models in `ui.state` deliberately have no such fields.
 */
data class EngineeringPairedUi(
    val label: String,
    val fingerprint: String,
)

data class EngineeringUi(
    val running: Boolean,
    val status: String,
    val paused: Boolean,
    val listeningPort: Int?,
    val fingerprint: String?,
    val copyListening: Boolean,
    val paired: List<EngineeringPairedUi>,
    val connections: List<String>,
    val logLines: List<String>,
    val error: String?,
)
