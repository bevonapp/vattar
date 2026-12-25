package app.bevon.vattar.core.meter

import kotlinx.serialization.Serializable

/**
 * Represents a discovered local energy meter on the user's LAN.
 */
@Serializable
data class DiscoveredMeter(
    val id: String,
    val name: String,
    val host: String,
    val port: Int = 80,
    val model: String = "Unknown",
    val adapterType: String = "shelly-pro-3em"
)

/**
 * Snapshot of real-time power and cumulative energy from a meter.
 */
@Serializable
data class MeterLiveStatus(
    val totalPowerWatts: Double,
    val phaseAPowerWatts: Double? = null,
    val phaseBPowerWatts: Double? = null,
    val phaseCPowerWatts: Double? = null,
    val totalActiveEnergyWh: Double? = null,
    val timestampEpochSeconds: Long
)

/**
 * Aggregated active energy consumption for a single time interval.
 */
@Serializable
data class EnergyInterval(
    val startEpochSeconds: Long,
    val durationSeconds: Int,
    val activeEnergyWh: Double
) {
    val activeEnergyKwh: Double get() = activeEnergyWh / 1000.0
}

/**
 * Time-series of consumption intervals belonging to a single meter.
 */
@Serializable
data class MeterReadingSeries(
    val meter: DiscoveredMeter,
    val intervals: List<EnergyInterval>
)

/**
 * Device-agnostic energy meter adapter interface.
 * Implement this interface to add support for additional local energy meters.
 */
interface EnergyMeterAdapter {
    val adapterType: String

    /**
     * Probes a host/port on the local network and returns a [DiscoveredMeter] if compatible,
     * or null if the host is not a supported device for this adapter.
     */
    suspend fun probeDevice(host: String, port: Int = 80): DiscoveredMeter?

    /**
     * Fetches current live power draw and cumulative energy counter.
     */
    suspend fun fetchLiveStatus(meter: DiscoveredMeter): MeterLiveStatus

    /**
     * Fetches historical active energy consumption in `[fromEpochSeconds, toEpochSeconds)`.
     * Implementations should return intervals aligned to [bucketSeconds] (default 900s = 15 min).
     */
    suspend fun fetchEnergyIntervals(
        meter: DiscoveredMeter,
        fromEpochSeconds: Long,
        toEpochSeconds: Long,
        bucketSeconds: Int = 900,
        onProgress: ((Float) -> Unit)? = null
    ): List<EnergyInterval>
}
