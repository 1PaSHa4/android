package org.netmerge.android

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Main-thread only, bounded in-memory diagnostic recorder. No traffic payload, remote
 * address, network handle, package name, Wi-Fi SSID, profile or raw exception is stored. */
internal object Diagnostics {
    private const val LIMIT = 300
    private val rows = ArrayDeque<JSONObject>()
    private val _count = MutableStateFlow(0)
    val count = _count.asStateFlow()
    private val _latest = MutableStateFlow<List<Stats>>(emptyList())
    val latest = _latest.asStateFlow()
    private var started = SystemClock.elapsedRealtime()
    private var sessionMode = Engine.Mode.MERGE_VPN.name
    private var dropped = 0
    private var sessionPolicy = "legacy"
    private val aliases = mutableMapOf<String,Int>()

    fun begin(mode: Engine.Mode, even: Boolean) {
        rows.clear()
        aliases.clear()
        dropped = 0
        _latest.value = emptyList()
        started = SystemClock.elapsedRealtime()
        sessionMode = mode.name
        sessionPolicy = Engine.balancePolicy.value.wire
        event("start", even)
    }

    private fun append(row: JSONObject) {
        row.put("elapsedMs", SystemClock.elapsedRealtime() - started)
        if (rows.size >= LIMIT) { rows.removeFirst(); dropped++ }
        rows.addLast(row)
        _count.value = rows.size
    }

    fun event(code: String, even: Boolean) {
        append(JSONObject().put("event",code).put("evenSplit",even))
    }

    fun sample(stats: List<Stats>, even: Boolean, final: Boolean = false) {
        _latest.value = stats.filter { it.present }
        val a = JSONArray()
        for (s in stats) {
            val kind = when {
                s.displayName.startsWith("Wi-Fi") -> "Wi-Fi"
                s.displayName.startsWith("Mobile") -> "Mobile data"
                else -> "Other"
            }
            val alias = aliases.getOrPut(s.name) { aliases.size + 1 }
            a.put(JSONObject()
                .put("network",kind).put("sessionNetwork",alias).put("present",s.present)
                .put("ipv4",s.state).put("ipv6",s.state6)
                .put("rxBytes",s.bytesIn).put("txBytes",s.bytesOut)
                .put("rxBytesPerSecond",s.rateIn).put("txBytesPerSecond",s.rateOut)
                .put("activeTCP",s.active).put("linkCooldownFailures",s.failed)
                .put("tcpAttempts",s.tcpAttempts).put("tcpOpened",s.tcpOpened).put("tcpErrors",s.tcpErrors)
                .put("tcpRetryableErrors",s.tcpRetryable)
                .put("tcpUnresolvedAtSnapshot",maxOf(0L,s.tcpAttempts-s.tcpOpened-s.tcpErrors))
                .put("adaptiveRx4",s.adaptiveRx).put("adaptiveRx6",s.adaptiveRx6).put("adaptiveTx4",s.adaptiveTx).put("adaptiveTx6",s.adaptiveTx6).put("explorationPicks",s.explorationPicks)
                .put("udpAttempts",s.udpAttempts).put("udpOpened",s.udpOpened).put("udpErrors",s.udpErrors)
                .put("weight4",s.weight).put("weight6",s.weight6).put("initialWeight",s.baseWeight)
                .put("peakBytesPerSecond4",s.peak).put("peakBytesPerSecond6",s.peak6)
                .put("peakUploadBytesPerSecond4",s.peakUp).put("peakUploadBytesPerSecond6",s.peakUp6)
                .put("uploading",s.uploading)
                .put("tcpProbeMs4",if(s.probeMS>0) s.probeMS else JSONObject.NULL)
                .put("tcpProbeMs6",if(s.probeMS6>0) s.probeMS6 else JSONObject.NULL))
        }
        append(JSONObject().put("event",if(final) "finalSample" else "sample").put("evenSplit",even).put("networks",a))
    }

    fun report(): String = JSONObject()
        .put("schema",2).put("balancePolicy",sessionPolicy).put("appVersion",BuildConfig.VERSION_NAME).put("mode",sessionMode)
        .put("droppedRecords",dropped).put("records",JSONArray(rows.toList())).toString(2)
}
