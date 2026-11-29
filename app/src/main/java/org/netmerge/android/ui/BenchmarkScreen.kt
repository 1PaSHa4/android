package org.netmerge.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.netmerge.android.Benchmark
import org.netmerge.android.Engine

@Composable
internal fun BenchmarkScreen(onExport:()->Unit,modifier:Modifier=Modifier) {
    val context=LocalContext.current
    val running by Benchmark.running.collectAsState()
    val status by Benchmark.status.collectAsState()
    val results by Benchmark.results.collectAsState()
    val phase by Engine.phase.collectAsState()
    val p=LocalPalette.current
    DisposableEffect(Unit) { onDispose { Benchmark.cancel() } }
    Column(modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Text("Benchmark",style=MaterialTheme.typography.headlineSmall)
        Text("Direct Wi-Fi, mobile data, and both in parallel. This deliberately bypasses the merge engine; stop all VPNs first.")
        Text("Cloudflare HTTPS · 4 streams per network · 2 s warm-up + 10 s measured per direction. May transfer several GB; max 9.6 GB of test payload across a full run.",color=p.muted)
        Text("Cloudflare receives your ordinary connection IPs and synthetic test data. No VPN credentials or visited sites are sent.",color=p.muted)
        if(phase!=Engine.Phase.OFF) Text("Stop merging before testing.",color=p.warn)
        Button(enabled=!running && phase==Engine.Phase.OFF,onClick={Benchmark.start(context)}) {Text("Run direct benchmark")}
        if(running) OutlinedButton(onClick={Benchmark.cancel()}){Text("Cancel")}
        Text(status)
        for(g in results) {
            Column(Modifier.fillMaxWidth().background(p.card,RoundedCornerShape(16.dp)).padding(14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Text(g.name,style=MaterialTheme.typography.titleMedium)
                for((label,r) in listOf("Download" to g.download,"Upload" to g.upload)) {
                    Text("$label: %.1f Mbps".format(r.mbps)+(if(r.complete) "" else " · limited / incomplete"))
                    for(l in r.links) {
                        Text("  ${l.name}: %.1f Mbps · errors ${l.errors} · cap ${l.capHits}".format(r.rate(l)),color=p.muted)
                        if(l.errors>0) Text("  "+l.errorKinds.entries.joinToString { "${it.key}: ${it.value}" }+" · retries ${l.retryAttempts} · stopped workers ${l.workersStoppedEarly}",color=p.warn)
                        val sorted=l.loadedMs.sorted()
                        Text("  Loaded HTTPS: "+(if(sorted.isEmpty()) "unavailable" else "${sorted[sorted.size/2].toInt()} ms · ${sorted.size} samples"),color=p.muted)
                    }
                }
                for((name,ms) in g.idleMs) Text("$name HTTPS latency: "+(ms?.let{"%.1f ms".format(it)}?:"unavailable"),color=p.muted)
            }
        }
        OutlinedButton(enabled=!running && results.isNotEmpty(),onClick=onExport){Text("Export benchmark JSON")}
        Text("Direct-path baselines only. Upload is conservative acknowledged HTTP goodput; requests crossing window edges are excluded. HTTPS latency is not ICMP RTT. Errors and caps limit interpretation.",color=p.muted)
    }
}
