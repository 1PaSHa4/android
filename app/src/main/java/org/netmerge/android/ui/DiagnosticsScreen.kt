package org.netmerge.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.netmerge.android.Diagnostics
import org.netmerge.android.Engine
import org.netmerge.android.Stats

@Composable
internal fun DiagnosticsScreen(onExport: () -> Unit, modifier: Modifier = Modifier) {
    val count by Diagnostics.count.collectAsState()
    val stats by Diagnostics.latest.collectAsState()
    val phase by Engine.phase.collectAsState()
    val policy by Engine.balancePolicy.collectAsState()
    val p = LocalPalette.current
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Diagnostics",style = MaterialTheme.typography.headlineSmall)
        Text("Current selection · "+phase.name+" · "+policy.title)
        Text("$count / 300 records. Local only; cleared on next start or process death.",color=p.muted)
        Button(enabled = count > 0,onClick=onExport) { Text("Export diagnostic JSON") }
        Text("No destinations, IP addresses, VPN keys or traffic contents are included.",color=p.muted)
        for(s in stats) {
            Column(Modifier.fillMaxWidth().background(p.card,RoundedCornerShape(16.dp)).padding(14.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                Text(s.displayName,style=MaterialTheme.typography.titleMedium)
                Text("IPv4: ${s.state} · IPv6: ${s.state6}")
                Text("↓ ${Stats.rate(s.rateIn)}   ↑ ${Stats.rate(s.rateOut)}")
                Text("Received ${Stats.size(s.bytesIn.toDouble())} · Sent ${Stats.size(s.bytesOut.toDouble())}")
                Text("TCP opened/attempted: ${s.tcpOpened}/${s.tcpAttempts} · errors: ${s.tcpErrors}")
                Text("Retry-eligible errors: ${s.tcpRetryable}")
                Text("Unresolved at snapshot: ${maxOf(0L,s.tcpAttempts-s.tcpOpened-s.tcpErrors)} · exploration: ${s.explorationPicks}")
                Text("UDP sockets: ${s.udpOpened}/${s.udpAttempts} · errors: ${s.udpErrors}")
                Text("Weight IPv4/IPv6: %.2f / %.2f · initial %.2f".format(s.weight,s.weight6,s.baseWeight))
                Text("TCP connect probe: "+(if(s.probeMS>0) "%.1f ms".format(s.probeMS) else "n/a")+" / "+(if(s.probeMS6>0) "%.1f ms".format(s.probeMS6) else "n/a"))
                Text("Observed peak IPv4: ${Stats.rate(s.peak)} · upload ${Stats.rate(s.peakUp)}",color=p.muted)
            }
        }
        Text("Weights select new flows, not a fixed share of bytes. Probe latency is TCP connect time, not ICMP ping.",color=p.muted)
    }
}
