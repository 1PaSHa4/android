package org.netmerge.android

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.ProtocolException
import javax.net.ssl.SSLException

/** Stable diagnostic categories; never export exception messages, URLs or addresses. */
internal object BenchmarkRetry {
    class HttpFailure(val status: Int, val retryAfter: Boolean): IOException()
    class ShortRead: IOException()

    fun kind(e: Exception): String = when(e) {
        is HttpFailure -> "http_${e.status}"
        is ShortRead -> "short_read"
        is SocketTimeoutException -> "timeout"
        is UnknownHostException -> "dns"
        is SSLException -> "tls"
        is ProtocolException -> "protocol"
        is IOException -> "io"
        else -> "unexpected"
    }

    // A server asking us to back off is not an invitation to increase traffic.
    fun delayMs(e: Exception, consecutiveFailures: Int): Long? {
        if(consecutiveFailures !in 1..3) return null
        val retryable = when(e) {
            is HttpFailure -> !e.retryAfter && e.status in setOf(408,500,502,503,504)
            is SSLException, is ProtocolException -> false
            is IOException -> true
            else -> false
        }
        return if(retryable) 200L shl (consecutiveFailures-1) else null
    }
}
