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
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLongArray
import java.util.Collections

/**
 * Explicit, foreground-only baseline experiment. All HTTPS requests are bound
 * to their selected Android Network. No measurement passes through the TUN.
 * The same server, request sizes and timed measurement windows are used for all groups.
 */
internal object Benchmark {
    private const val HOST = "https://speed.cloudflare.com"
    private const val STREAMS = 4
    private const val DOWN = 10_000_000
    private const val UP = 5_000_000
    private const val WARMUP_MS = 2000L
    private const val MEASURE_SECONDS = 10
    private const val MAX_REQUESTS_PER_STREAM = 40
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

    data class LinkResult(val name: String, val bins: List<Long>, val requests: Int, val successful: Int, val errors: Int, val capHits: Int, val loadedMs: List<Double>, val errorKinds: Map<String,Int>, val retryAttempts: Int, val workersStoppedEarly: Int, val probeErrors: Int) {
        val bytes get() = bins.sum()
    }
    data class PhaseResult(val elapsedMs: Long, val links: List<LinkResult>) {
        val complete get() = links.all { it.bytes > 0 && it.errors == 0 && it.capHits == 0 }
        val intervalsMbps get() = (0 until MEASURE_SECONDS).map { i -> links.sumOf { it.bins[i] } * 8.0 / 1_000_000 }
        val mbps get() = links.sumOf { it.bytes } * 8.0 / maxOf(1L,elapsedMs) / 1000.0
        fun rate(link: LinkResult) = link.bytes * 8.0 / maxOf(1L,elapsedMs) / 1000.0
    }
    data class GroupResult(val name: String, val idleMs: Map<String,Double?>, val download: PhaseResult, val upload: PhaseResult)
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
                    if(hasVpn(app)) error("VPN active")
                    checkActive()
                    _status.value="$name: latency"
                    val idle=withContext(Dispatchers.IO) {
                        links.associate { link -> link.name to medianProbe(link.network) }
                    }
                    _status.value="$name: download"
                    val down=phase(links,false)
                    if(hasVpn(app)) error("VPN active")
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
        val snapshot=connections.toList()
        scope.launch(Dispatchers.IO) { for(c in snapshot) runCatching { c.disconnect() } }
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
        connections.add(c)
        return c
    }
    private inline fun <T> request(network:Network,path:String,body:(HttpURLConnection)->T):T {
        val c=connection(network,path)
        try { checkActive();return body(c) }
        finally { connections.remove(c);runCatching { c.disconnect() } }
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

    private class Window(val start:Long) {
        val measureStart=start+WARMUP_MS
        val end=measureStart+MEASURE_SECONDS*1000L
        fun open()=SystemClock.elapsedRealtime()<end
        fun index(now:Long):Int = if(now<measureStart || now>=end) -1 else ((now-measureStart)/1000).toInt()
    }
    private class Acc(val name:String) {
        val bins=AtomicLongArray(MEASURE_SECONDS)
        val requests=AtomicInteger()
        val successful=AtomicInteger()
        val errors=AtomicInteger()
        val capHits=AtomicInteger()
        val retries=AtomicInteger()
        val stopped=AtomicInteger()
        val probeErrors=AtomicInteger()
        val errorKinds=ConcurrentHashMap<String,AtomicInteger>()
        fun record(e:Exception) {
            errors.incrementAndGet()
            errorKinds.computeIfAbsent(BenchmarkRetry.kind(e)){AtomicInteger()}.incrementAndGet()
        }
        val loaded=Collections.synchronizedList(mutableListOf<Double>())
        fun count(w:Window,bytes:Long) {
            val i=w.index(SystemClock.elapsedRealtime())
            if(i>=0) bins.addAndGet(i,bytes)
        }
        fun result()=LinkResult(name,List(MEASURE_SECONDS){bins.get(it)},requests.get(),successful.get(),errors.get(),capHits.get(),loaded.toList(),errorKinds.mapValues{it.value.get()},retries.get(),stopped.get(),probeErrors.get())
    }

    private fun requireSuccess(c:HttpURLConnection) {
        val code=c.responseCode
        if(code !in 200..299) throw BenchmarkRetry.HttpFailure(code,c.getHeaderField("Retry-After")!=null)
    }

    private fun worker(network:Network,upload:Boolean,payload:ByteArray,w:Window,a:Acc) {
        var launched=0
        var consecutiveFailures=0
        while(w.open() && launched<MAX_REQUESTS_PER_STREAM) {
            checkActive()
            val requestStarted=SystemClock.elapsedRealtime()
            launched++
            a.requests.incrementAndGet()
            try {
                if(upload) {
                    request(network,"/__up") { c ->
                        c.requestMethod="POST";c.doOutput=true
                        c.setRequestProperty("Content-Type","application/octet-stream")
                        c.setFixedLengthStreamingMode(payload.size)
                        c.outputStream.use { out ->
                            var off=0
                            while(off<payload.size && w.open()) {
                                checkActive()
                                val n=minOf(65536,payload.size-off)
                                out.write(payload,off,n);off+=n
                            }
                            if(off!=payload.size) return@request
                        }
                        requireSuccess(c)
                        a.successful.incrementAndGet()
                        // Conservative application goodput: only acknowledge fully
                        // completed requests started inside the measurement window.
                        if(requestStarted>=w.measureStart) a.count(w,payload.size.toLong())
                    }
                } else {
                    request(network,"/__down?bytes=$DOWN") { c ->
                        requireSuccess(c)
                        c.inputStream.use { input ->
                            val buffer=ByteArray(65536)
                            var received=0L
                            while(received<DOWN && w.open()) {
                                checkActive()
                                val n=input.read(buffer,0,minOf(buffer.size.toLong(),DOWN-received).toInt())
                                if(n<0)break
                                received+=n
                                a.count(w,n.toLong())
                            }
                            if(received==DOWN.toLong()) a.successful.incrementAndGet()
                            else if(w.open()) throw BenchmarkRetry.ShortRead()
                        }
                    }
                }
                consecutiveFailures=0
            } catch(e:CancellationException){throw e}
              catch(e:Exception){
                checkActive()
                if(!w.open()) break
                a.record(e)
                consecutiveFailures++
                val backoff=BenchmarkRetry.delayMs(e,consecutiveFailures)
                if(backoff==null) {a.stopped.incrementAndGet();return}
                if(SystemClock.elapsedRealtime()+backoff>=w.end) break
                Thread.sleep(backoff)
                checkActive()
                if(w.open()) a.retries.incrementAndGet()
              }
        }
        if(launched>=MAX_REQUESTS_PER_STREAM && w.open()) a.capHits.incrementAndGet()
    }

    private fun loadedProbe(network:Network,w:Window,a:Acc) {
        while(w.open()) {
            checkActive()
            val start=SystemClock.elapsedRealtime()
            try {
                request(network,"/__down?bytes=0") { c ->
                    requireSuccess(c)
                    if(start>=w.measureStart && w.open())
                        a.loaded.add((SystemClock.elapsedRealtime()-start).toDouble())
                }
            } catch(e:CancellationException){throw e}
              catch(_:Exception){if(w.open()) a.probeErrors.incrementAndGet()}
            if(w.open()) Thread.sleep(500)
        }
    }

    private suspend fun phase(links:List<NetworkTracker.Tracked>,upload:Boolean):PhaseResult=coroutineScope {
        val payload=withContext(Dispatchers.IO) { if(upload) ByteArray(UP).also{SecureRandom().nextBytes(it)} else ByteArray(0) }
        val acc=links.map { Acc(it.name) }
        val w=Window(SystemClock.elapsedRealtime())
        val workers=links.flatMapIndexed { i,link ->
            List(STREAMS){launch(Dispatchers.IO){worker(link.network,upload,payload,w,acc[i])}} +
            launch(Dispatchers.IO){loadedProbe(link.network,w,acc[i])}
        }
        try {
            delay(maxOf(0L,w.end-SystemClock.elapsedRealtime()))
            // Freeze the accounting at the common deadline. Disconnect blocked
            // HTTP requests; the next phase never starts before all workers exit.
            withContext(Dispatchers.IO){closeConnections()}
            workers.joinAll()
            PhaseResult(MEASURE_SECONDS*1000L,acc.map{it.result()})
        } finally {
            withContext(NonCancellable+Dispatchers.IO){closeConnections()}
        }
    }

    fun report():String {
        fun phaseJson(p:PhaseResult)=JSONObject().put("elapsedMs",p.elapsedMs).put("complete",p.complete)
            .put("aggregateMbps",p.mbps).put("intervalsMbps",JSONArray(p.intervalsMbps)).put("links",JSONArray(p.links.map { l ->
                JSONObject().put("network",l.name).put("bytes",l.bytes).put("requests",l.requests)
                    .put("successful",l.successful).put("errors",l.errors).put("capHits",l.capHits)
                    .put("errorKinds",JSONObject(l.errorKinds)).put("retryAttempts",l.retryAttempts)
                    .put("workersStoppedEarly",l.workersStoppedEarly).put("probeErrors",l.probeErrors)
                    .put("bytesPerSecondWindow",JSONArray(l.bins)).put("loadedHttpsMs",JSONArray(l.loadedMs)).put("mbps",p.rate(l))
            }))
        return JSONObject().put("schema",3).put("appVersion",BuildConfig.VERSION_NAME)
            .put("kind","direct-bound-network-baseline").put("server","speed.cloudflare.com")
            .put("streamsPerNetwork",STREAMS).put("downloadBytesPerRequest",DOWN).put("uploadBytesPerRequest",UP)
            .put("warmupMs",WARMUP_MS).put("measureMs",MEASURE_SECONDS*1000L).put("requestCapPerStream",MAX_REQUESTS_PER_STREAM)
            .put("uploadMetric","HTTP-success requests started and completed inside window; conservative goodput")
            .put("groups",JSONArray(_results.value.map { g ->
                JSONObject().put("name",g.name)
                    .put("idleHttpsMs",JSONObject().also{ o->g.idleMs.forEach{(k,v)->o.put(k,v?:JSONObject.NULL)} })
                    .put("download",phaseJson(g.download)).put("upload",phaseJson(g.upload))
            })).toString(2)
    }
}
