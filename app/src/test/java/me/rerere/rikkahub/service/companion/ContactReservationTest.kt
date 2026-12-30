package me.rerere.rikkahub.service.companion

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class ContactReservationTest {
    private var count = 0
    private suspend fun send(first: Boolean, write: suspend () -> String?) =
        appendWithReservation(first, { count++ }, { count-- }, write)

    @Test fun confirmedFirstRejectionRefunds() = runBlocking {
        assertNull(send(true) { assertEquals(1, count); null })
        assertEquals(0, count)
    }

    @Test fun laterRejectionCannotRefundDeliveredBubble() = runBlocking {
        assertEquals("sent", send(true) { "sent" })
        assertNull(send(false) { null })
        assertEquals(1, count)
    }

    @Test fun uncertainWriteDoesNotReplay() = runBlocking {
        val failure = CancellationException()
        assertSame(failure, runCatching { send(true) { throw failure } }.exceptionOrNull())
        assertEquals(1, count)
    }
}
