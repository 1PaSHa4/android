package org.netmerge.android

import org.json.JSONArray

/** Parsed form of the engine's per-network stats (netmerge.Netmerge.stats()). */
data class Stats(
    val name: String,
    val state: String,
    val state6: String,
    val active: Long,
    val total: Long,
    val failed: Long,
    val bytesIn: Long,
    val bytesOut: Long,
    val rateIn: Double,
    val rateOut: Double,
    val weight: Double,
    val present: Boolean,
    val weight6: Double = 0.0,
    val baseWeight: Double = 0.0,
    val peak: Double = 0.0,
    val peak6: Double = 0.0,
    val peakUp: Double = 0.0,
    val peakUp6: Double = 0.0,
    val uploading: Boolean = false,
    val tcpAttempts: Long = 0,
    val tcpOpened: Long = 0,
    val tcpErrors: Long = 0,
    val tcpRetryable: Long = 0,
    val udpAttempts: Long = 0,
    val udpOpened: Long = 0,
    val udpErrors: Long = 0,
    val probeMS: Double = 0.0,
    val probeMS6: Double = 0.0,
    val adaptiveRx: Double = 0.0,
    val adaptiveRx6: Double = 0.0,
    val adaptiveTx: Double = 0.0,
    val adaptiveTx6: Double = 0.0,
    val explorationPicks: Long = 0,
) {
    val displayName: String get() = name.substringBefore(" [")

    /** "up", "checking" or "no internet", folding IPv4 and IPv6 into one word. */
    val status: String
        get() = when {
            state == "up" || state6 == "up" -> "up"
            state == "checking" || state6 == "checking" -> "checking"
            else -> "no internet"
        }

    companion object {
        fun parse(json: String): List<Stats> {
            val arr = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
            return (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Stats(
                    o.optString("name"), o.optString("state"), o.optString("state6"),
                    o.optLong("active"), o.optLong("total"), o.optLong("failed"),
                    o.optLong("bytesIn"), o.optLong("bytesOut"),
                    o.optDouble("rateIn", 0.0), o.optDouble("rateOut", 0.0),
                    o.optDouble("weight", 1.0), o.optBoolean("present"),
                    o.optDouble("weight6",0.0),o.optDouble("baseWeight",0.0),
                    o.optDouble("peak",0.0),o.optDouble("peak6",0.0),o.optDouble("peakUp",0.0),o.optDouble("peakUp6",0.0),o.optBoolean("uploading"),
                    o.optLong("tcpAttempts"),o.optLong("tcpOpened"),o.optLong("tcpErrors"),o.optLong("tcpRetryable"),
                    o.optLong("udpAttempts"),o.optLong("udpOpened"),o.optLong("udpErrors"),o.optDouble("probeMS",0.0),o.optDouble("probeMS6",0.0),
                    o.optDouble("adaptiveRx",0.0),o.optDouble("adaptiveRx6",0.0),o.optDouble("adaptiveTx",0.0),o.optDouble("adaptiveTx6",0.0),o.optLong("explorationPicks"),
                )
            }
        }

        fun rate(bytesPerSec: Double): String = size(bytesPerSec) + "/s"

        fun size(bytes: Double): String = when {
            bytes >= 1e9 -> "%.1f GB".format(bytes / 1e9)
            bytes >= 1e6 -> "%.1f MB".format(bytes / 1e6)
            bytes >= 1e3 -> "%.0f kB".format(bytes / 1e3)
            else -> "%.0f B".format(bytes)
        }
    }
}
