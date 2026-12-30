package me.rerere.ai.provider.providers

import java.io.IOException
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class StreamFailureTest {
    @Test fun emptyHttpErrorCannotCompleteNormally() {
        assertEquals("Stream failed (HTTP 503)", streamFailure(null, 503) { null }.message)
        assertTrue(streamFailure(null, null) { null } is IOException)
    }

    @Test fun brokenErrorBodyDoesNotLeakOrHideTransportFailure() {
        val transport = IOException("disconnect")
        assertSame(transport, streamFailure(transport, null) { error("fixture") })
        assertEquals("Stream failed (HTTP 502)", streamFailure(null, 502) { error("fixture") }.message)
    }

    @Test fun preservesCancellationAndProviderDetails() {
        val cancelled = CancellationException()
        assertSame(cancelled, streamFailure(cancelled, null) { throw AssertionError() })
        assertSame(cancelled, streamFailure(null, null) { throw cancelled })
        val provider = IllegalArgumentException("model unavailable")
        assertSame(provider, streamFailure(null, 400) { provider })
    }
}
