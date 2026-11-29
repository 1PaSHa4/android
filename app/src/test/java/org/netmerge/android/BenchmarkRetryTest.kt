package org.netmerge.android

import java.io.IOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException
import org.junit.Assert.*
import org.junit.Test

class BenchmarkRetryTest {
    @Test fun transientErrorsHaveBoundedBackoff() {
        val e=SocketTimeoutException()
        assertEquals("timeout",BenchmarkRetry.kind(e))
        assertEquals(200L,BenchmarkRetry.delayMs(e,1))
        assertEquals(400L,BenchmarkRetry.delayMs(e,2))
        assertEquals(800L,BenchmarkRetry.delayMs(e,3))
        assertNull(BenchmarkRetry.delayMs(e,4))
        assertEquals(200L,BenchmarkRetry.delayMs(BenchmarkRetry.ShortRead(),1))
    }
    @Test fun respectsServerBackoffAndPermanentErrors() {
        for(status in listOf(400,403,404,429)) {
            val e=BenchmarkRetry.HttpFailure(status,false)
            assertEquals("http_$status",BenchmarkRetry.kind(e))
            assertNull(BenchmarkRetry.delayMs(e,1))
        }
        assertNull(BenchmarkRetry.delayMs(BenchmarkRetry.HttpFailure(503,true),1))
        assertEquals(200L,BenchmarkRetry.delayMs(BenchmarkRetry.HttpFailure(503,false),1))
        assertNull(BenchmarkRetry.delayMs(SSLException("hidden"),1))
        assertEquals("io",BenchmarkRetry.kind(IOException("must not leak")))
    }
}
