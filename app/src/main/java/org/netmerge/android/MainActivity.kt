package org.netmerge.android

import android.Manifest
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Brush
import org.netmerge.android.ui.LocalPalette
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.netmerge.android.ui.ExperimentalVpnSettings
import org.netmerge.android.ui.DiagnosticsScreen
import org.netmerge.android.ui.BenchmarkScreen
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import org.netmerge.android.ui.MainScreen
import org.netmerge.android.ui.NetMergeTheme

class MainActivity : ComponentActivity() {

    private val vpnConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            MergeVpnService.start(this)
        } else {
            Toast.makeText(this, R.string.vpn_denied, Toast.LENGTH_LONG).show()
        }
    }

    private var pendingReport: String? = null
    private val exportReport = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val report = pendingReport
        pendingReport = null
        if (uri != null && report != null) {
            val ok = runCatching { contentResolver.openOutputStream(uri)?.use { it.write(report.toByteArray(Charsets.UTF_8)) } ?: error("Cannot open file") }.isSuccess
            Toast.makeText(this, if(ok) "Diagnostic report saved" else "Export failed", Toast.LENGTH_SHORT).show()
        }
    }

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        Engine.loadSettings(this)
        setContent {
            NetMergeTheme {
                val phase by Engine.phase.collectAsState()
                val stats by Engine.stats.collectAsState()
                val history by Engine.history.collectAsState()
                val even by Engine.evenSplit.collectAsState()
                val policy by Engine.balancePolicy.collectAsState()
                val error by Engine.error.collectAsState()
                val mode by Engine.mode.collectAsState()
                var settings by remember { mutableStateOf(0) } // 0 home, 1 profile, 2 exclusions, 3 diagnostics, 4 benchmark
                DisposableEffect(settings) {
                    if (BuildConfig.EXPERIMENTAL_VPN && settings == 1) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
                }
                if (BuildConfig.EXPERIMENTAL_VPN && settings != 0) {
                    val palette = LocalPalette.current
                    Column(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(palette.backgroundTop,palette.backgroundBottom))).safeDrawingPadding().padding(20.dp)) {
                        TextButton(onClick = { settings = 0 }) { Text("Back") }
                        if (settings == 4) BenchmarkScreen(onExport={
                            pendingReport=Benchmark.report()
                            exportReport.launch("net-merge-benchmark.json")
                        },modifier=Modifier.weight(1f)) else if (settings == 3) DiagnosticsScreen(onExport = {
                            pendingReport = Diagnostics.report()
                            exportReport.launch("net-merge-diagnostics.json")
                        }, modifier = Modifier.weight(1f)) else ExperimentalVpnSettings(
                            running = phase != Engine.Phase.OFF,
                            profilePage = settings == 1,
                            validate = { link, ip -> NativeBackend.validate(link, ip) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                } else MainScreen(
                    phase = phase,
                    stats = stats,
                    history = history,
                    evenSplit = even,
                    balancePolicy = policy,
                    onBalancePolicy = { Engine.setBalancePolicy(this,it) },
                    onToggle = ::toggle,
                    onEvenSplit = { Engine.setEvenSplit(this, it) },
                    error = error,
                    onOpenVpnSettings = if (BuildConfig.EXPERIMENTAL_VPN) ({ settings = 1 }) else null,
                    onOpenExclusions = if (BuildConfig.EXPERIMENTAL_VPN) ({ settings = 2 }) else null,
                    onOpenDiagnostics = if (BuildConfig.EXPERIMENTAL_VPN) ({ settings = 3 }) else null,
                    onOpenBenchmark = if (BuildConfig.EXPERIMENTAL_VPN) ({ settings = 4 }) else null,
                    mode = mode,
                    onMode = { Engine.setMode(this,it) },
                )
            }
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        // Debug builds only: lets the CI screenshot job switch merging on without tapping.
        if (!BuildConfig.EXPERIMENTAL_VPN && BuildConfig.DEBUG && intent.getBooleanExtra("autostart", false) && Engine.phase.value == Engine.Phase.OFF) {
            toggle()
        }
    }

    override fun onStop() {
        Benchmark.cancel()
        super.onStop()
    }

    private fun toggle() {
        if(Benchmark.running.value) return
        if (Engine.phase.value != Engine.Phase.OFF) {
            MergeVpnService.stop(this)
            return
        }
        val consent = VpnService.prepare(this)
        if (consent != null) vpnConsent.launch(consent) else MergeVpnService.start(this)
    }
}
