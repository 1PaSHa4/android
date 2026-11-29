package org.netmerge.android

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * App-wide state shared by the VPN service, the UI and the Quick Settings tile. The service
 * samples the Go engine once a second; the UI only observes.
 */
object Engine {
    enum class Phase { OFF, STARTING, ON }
    enum class Mode { MERGE_VPN, MERGE_ONLY }
    private val _mode = MutableStateFlow(if (BuildConfig.EXPERIMENTAL_VPN) Mode.MERGE_VPN else Mode.MERGE_ONLY)
    val mode: StateFlow<Mode> = _mode.asStateFlow()

    fun setMode(ctx: Context, mode: Mode) {
        if (!BuildConfig.EXPERIMENTAL_VPN || _phase.value != Phase.OFF) return
        if (prefs(ctx).edit().putString("mode", mode.name).commit()) {
            _mode.value = mode
            setError(null)
        }
    }

    /** Seconds of throughput history kept for the live chart. */
    const val HISTORY = 60

    private val _phase = MutableStateFlow(Phase.OFF)
    val phase: StateFlow<Phase> = _phase.asStateFlow()

    private val _stats = MutableStateFlow<List<Stats>>(emptyList())
    val stats: StateFlow<List<Stats>> = _stats.asStateFlow()

    /** Per network: total (down + up) bytes/s for the last [HISTORY] seconds, oldest first. */
    private val _history = MutableStateFlow<Map<String, List<Float>>>(emptyMap())
    val history: StateFlow<Map<String, List<Float>>> = _history.asStateFlow()

    enum class BalancePolicy(val wire: String, val title: String) { LEGACY("legacy","Auto (legacy)"), EVEN("even","Even"), ADAPTIVE("adaptive","Adaptive v2") }
    private val _balancePolicy = MutableStateFlow(BalancePolicy.LEGACY)
    val balancePolicy = _balancePolicy.asStateFlow()
    private val _evenSplit = MutableStateFlow(false)
    val evenSplit: StateFlow<Boolean> = _evenSplit.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()
    internal fun setError(message: String?) {
        _error.value = message
        if (message != null && BuildConfig.EXPERIMENTAL_VPN) Diagnostics.event("serviceError",_evenSplit.value)
    }

    val running: Boolean get() = _phase.value == Phase.ON

    internal fun setPhase(p: Phase) {
        _phase.value = p
        if (BuildConfig.EXPERIMENTAL_VPN && p != Phase.STARTING) Diagnostics.event(p.name.lowercase(),_evenSplit.value)
        if (p == Phase.OFF) {
            _stats.value = emptyList()
            _history.value = emptyMap()
        }
    }

    /** Reads the engine's counters. Called by the service every second while it runs. */
    internal fun sample() {
        val all = Stats.parse(NativeBackend.stats())
        if (BuildConfig.EXPERIMENTAL_VPN) Diagnostics.sample(all,_evenSplit.value)
        val now = all.filter { it.present }
        _stats.value = now
        val old = _history.value
        _history.value = now.associate { s ->
            val prev = old[s.name] ?: List(HISTORY) { 0f }
            s.name to (prev + (s.rateIn + s.rateOut).toFloat()).takeLast(HISTORY)
        }
    }

    // --- settings ---

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun loadSettings(ctx: Context) {
        _mode.value = if (!BuildConfig.EXPERIMENTAL_VPN) Mode.MERGE_ONLY else
            if (prefs(ctx).getString("mode", null) == Mode.MERGE_ONLY.name) Mode.MERGE_ONLY else Mode.MERGE_VPN
        val legacyEven = prefs(ctx).getBoolean("even_split",false)
        val stored = prefs(ctx).getString("balance_policy",null)
        _balancePolicy.value = if (BuildConfig.EXPERIMENTAL_VPN) BalancePolicy.entries.find { it.wire == stored } ?: if (legacyEven) BalancePolicy.EVEN else BalancePolicy.ADAPTIVE else if (legacyEven) BalancePolicy.EVEN else BalancePolicy.LEGACY
        _evenSplit.value = _balancePolicy.value == BalancePolicy.EVEN
        applySettings()
    }

    fun setEvenSplit(ctx: Context, on: Boolean) = setBalancePolicy(ctx,if(on) BalancePolicy.EVEN else BalancePolicy.LEGACY)

    fun setBalancePolicy(ctx: Context, policy: BalancePolicy) {
        if (BuildConfig.EXPERIMENTAL_VPN && _phase.value != Phase.OFF) return
        if (!BuildConfig.EXPERIMENTAL_VPN && policy == BalancePolicy.ADAPTIVE) return
        if (!prefs(ctx).edit().putString("balance_policy",policy.wire).putBoolean("even_split",policy == BalancePolicy.EVEN).commit()) return
        _balancePolicy.value = policy
        _evenSplit.value = policy == BalancePolicy.EVEN
        applySettings()
    }

    private fun applySettings() {
        runCatching { NativeBackend.setBalancePolicy(_balancePolicy.value) }
    }
}
