package org.netmerge.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Explicit, foreground-only baseline experiment. All HTTPS requests are bound
 * to their selected Android Network. No measurement passes through the TUN.
 * The same server and fixed request sizes are used for all groups.
 */
internal object Benchmark {
    private const val HOST = "https://speed.cloudflare.com"
    private const val STREAMS = 4
    private const val DOWN = 10_000_000
    private const val UP = 5_000_000
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val connections = ConcurrentHashMap.newKeySet<HttpURLConnection>()
    private val cancelled = AtomicBoolean(false)
    private var job: Job? = null
    private val _running = MutableStateFlow(false)
    val running = _running.asStateFlow()
    private val _status = MutableStateFlow("Ready")
    val status = _status.asStateFlow()
    private val _results = MutableStateFlow<List<GroupResult>>(emptyList())
    val results = _results.asStateFlow()

    data class LinkResult(val name: String, val bytes: Long, val requests: Int, val successful: Int)
    data class PhaseResult(val elapsedMs: Long, val links: List<LinkResult>) {
        val complete get() = links.all { it.successful == it.requests }
        val mbps get() = links.sumOf { it.bytes } * 8.0 / maxOf(1L,elapsedMs) / 1000.0
        fun rate(link: LinkResult) = link.bytes * 8.0 / maxOf(1L,elapsedMs) / 1000.0
    }
    data class GroupResult(val name: String, val idleMs: Map<String,Double?>, val download: PhaseResult, val upload: PhaseResult)
    private data class Transfer(val bytes: Long, val ok: Boolean)
    private fun hasVpn(context:Context): Boolean {
        val cm=context.getSystemService(ConnectivityManager::class.java)
        return cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true }
    }

    fun start(context: Context) {
        if (_running.value || Engine.phase.value!=Engine.Phase.OFF) return
        if (hasVpn(context)) { _status.value="Turn off any active VPN first"; return }
        val app=context.applicationContext
        cancelled.set(false)
        _results.value=emptyList()
        _running.value=true
        _status.value="Waiting for Wi-Fi and mobile data…"
        job=scope.launch {
            val tracker=NetworkTracker(app){}
            try {
                tracker.start()
                // Request both radios; allow up to 8 seconds to obtain both.
                for (attempt in 0 until 16) {
                    checkActive()
                    val nets=tracker.current()
                    if (nets.any{it.name.startsWith("Wi-Fi")} && nets.any{it.name.startsWith("Mobile data")}) break
                    delay(500)
                }
                val nets=tracker.current()
                val wifi=nets.firstOrNull{it.name.startsWith("Wi-Fi")}
                val cell=nets.firstOrNull{it.name.startsWith("Mobile data")}
                val groups=buildList {
                    wifi?.let{add("Wi-Fi only" to listOf(it))}
                    cell?.let{add("Mobile only" to listOf(it))}
                    if(wifi!=null && cell!=null) add("Both · direct parallel" to listOf(wifi,cell))
                }
                if(groups.isEmpty()) { _status.value="No usable network";return@launch }
                for((name,links) in groups) {
                    checkActive()
                    _status.value="$name: latency"
                    val idle=withContext(Dispatchers.IO) {
                        links.associate { link -> link.name to medianProbe(link.network) }
                    }
                    _status.value="$name: download"
                    val down=phase(links,false)
                    checkActive()
                    _status.value="$name: upload"
                    val up=phase(links,true)
                    _results.value=_results.value+GroupResult(name,idle,down,up)
                    delay(750)
                }
                _status.value=if(groups.size==3) "Finished" else "Finished · only one network available"
            } catch(_:CancellationException) {
                _status.value="Cancelled"
            } catch(_:Exception) {
                _status.value="Benchmark failed; completed groups retained"
            } finally {
                tracker.stop()
                closeConnections()
                _running.value=false
                job=null
            }
        }
    }

    // The foreground UI explicitly owns this test; never start traffic automatically.
    fun cancel() {
        if (!_running.value) return
        cancelled.set(true)
        _status.value="Cancelling…"
        job?.cancel()
        // Disconnect on a worker; timeouts also bound stalled reads.
        scope.launch(Dispatchers.IO) { closeConnections() }
    }
    private fun closeConnections() {
        for(c in connections) runCatching { c.disconnect() }
    }
    private fun checkActive() {
        if(cancelled.get()) throw CancellationException()
    }
    private fun connection(network:Network,path:String):HttpURLConnection {
        checkActive()
        val c=network.openConnection(URL(HOST+path),Proxy.NO_PROXY) as HttpURLConnection
        c.connectTimeout=8000
        c.readTimeout=8000
        c.instanceFollowRedirects=false
        c.useCaches=false
        c.setRequestProperty("Cache-Control","no-cache")
        c.setRequestProperty("Accept-Encoding","identity")
        c.setRequestProperty("Connection","close")
        connections.add(c)
        return c
    }
    private inline fun <T> request(network:Network,path:String,body:(HttpURLConnection)->T):T {
        val c=connection(network,path)
        try { checkActive();return body(c) }
        finally { connections.remove(c);c.disconnect() }
    }

    private fun medianProbe(network:Network):Double? {
        val samples=mutableListOf<Double>()
        repeat(3) {
            checkActive()
            val start=SystemClock.elapsedRealtimeNanos()
            try {
                request(network,"/__down?bytes=0") { c ->
                    if(c.responseCode in 200..299) samples.add((SystemClock.elapsedRealtimeNanos()-start)/1e6)
                }
            } catch(e:CancellationException){throw e}
              catch(_:Exception){}
        }
        return samples.sorted().let { if(it.isEmpty()) null else it[it.size/2] }
    }

    private fun transfer(network:Network,upload:Boolean,payload:ByteArray):Transfer {
        var bytes=0L
        try {
            if(upload) {
                request(network,"/__up") { c ->
                    c.requestMethod="POST";c.doOutput=true
                    c.setRequestProperty("Content-Type","application/octet-stream")
                    c.setFixedLengthStreamingMode(payload.size)
                    c.outputStream.use { out ->
                        var off=0
                        while(off<payload.size) {
                            checkActive()
                            val n=minOf(65536,payload.size-off)
                            out.write(payload,off,n);off+=n
                        }
                    }
                    // Count uploads only after a successful server response.
                    if(c.responseCode in 200..299) bytes=payload.size.toLong()
                }
                return Transfer(bytes,bytes==payload.size.toLong())
            }
            request(network,"/__down?bytes=$DOWN") { c ->
                if(c.responseCode !in 200..299) return@request
                c.inputStream.use { input ->
                    val buffer=ByteArray(65536)
                    while(bytes<DOWN) {
                        checkActive()
                        val n=input.read(buffer,0,minOf(buffer.size.toLong(),DOWN-bytes).toInt())
                        if(n<0)break
                        bytes+=n
                    }
                }
            }
            return Transfer(bytes,bytes==DOWN.toLong())
        } catch(e:CancellationException){throw e}
          catch(_:Exception){return Transfer(if(upload)0 else bytes,false)}
    }

    private suspend fun phase(links:List<NetworkTracker.Tracked>,upload:Boolean):PhaseResult=withContext(Dispatchers.IO) {
        // Prepare synthetic, incompressible data outside the measured interval.
        val payload=if(upload) ByteArray(UP).also{SecureRandom().nextBytes(it)} else ByteArray(0)
        val start=SystemClock.elapsedRealtime()
        val results=coroutineScope {
            links.map { link ->
                async {
                    val transfers=coroutineScope {
                        List(STREAMS) { async(Dispatchers.IO) { transfer(link.network,upload,payload) } }.awaitAll()
                    }
                    LinkResult(link.name,transfers.sumOf{it.bytes},STREAMS,transfers.count{it.ok})
                }
            }.awaitAll()
        }
        PhaseResult(SystemClock.elapsedRealtime()-start,results)
    }

    fun report():String {
        fun phaseJson(p:PhaseResult)=JSONObject().put("elapsedMs",p.elapsedMs).put("complete",p.complete)
            .put("aggregateMbps",p.mbps).put("links",JSONArray(p.links.map { l ->
                JSONObject().put("network",l.name).put("bytes",l.bytes).put("requests",l.requests)
                    .put("successful",l.successful).put("mbps",p.rate(l))
            }))
        return JSONObject().put("schema",1).put("appVersion",BuildConfig.VERSION_NAME)
            .put("kind","direct-bound-network-baseline").put("server","speed.cloudflare.com")
            .put("streamsPerNetwork",STREAMS).put("downloadBytesPerStream",DOWN).put("uploadBytesPerStream",UP)
            .put("groups",JSONArray(_results.value.map { g ->
                JSONObject().put("name",g.name)
                    .put("idleHttpsMs",JSONObject().also{ o->g.idleMs.forEach{(k,v)->o.put(k,v?:JSONObject.NULL)} })
                    .put("download",phaseJson(g.download)).put("upload",phaseJson(g.upload))
            })).toString(2)
    }
}
