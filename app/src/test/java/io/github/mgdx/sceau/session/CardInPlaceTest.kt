package io.github.mgdx.sceau.session

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.mgdx.sceau.core.AccessKey
import io.github.mgdx.sceau.core.CardTransport
import io.github.mgdx.sceau.core.SceauException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Android announces a document only once while it stays against the phone: one laid down before
 * "Read" or "Try again" must be read without being presented again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class CardInPlaceTest {
    private val session = SessionViewModel(ApplicationProvider.getApplicationContext())
    private val key = AccessKey.Can("123456")

    /** Document whose chip never answers: each read started ends in [ReadState.Error]. */
    private class FakeDocument {
        @Volatile
        var present = true
        val opened = AtomicInteger()
        val reconnections = AtomicInteger()
        val exchanges = AtomicInteger()
        val closings = AtomicInteger()

        /** Closed gates block [CardTransport.reconnect] and the session's [CardTransport.close]. */
        @Volatile
        var reconnectGate = CountDownLatch(0)

        @Volatile
        var closeGate = CountDownLatch(0)

        fun open(): CardTransport {
            opened.incrementAndGet()
            return object : CardTransport {
                private val ownClosings = AtomicInteger()

                override val maxTransceiveLength = 261
                override var timeoutMillis = 1_000

                override fun transceive(apdu: ByteArray): ByteArray {
                    exchanges.incrementAndGet()
                    throw SceauException.ConnectionLost()
                }

                override fun reconnect() {
                    reconnections.incrementAndGet()
                    reconnectGate.await()
                    if (!present) throw SceauException.ConnectionLost()
                }

                override fun close() {
                    // The first one comes from `:core`, before the read ends; the session's own comes late.
                    if (ownClosings.incrementAndGet() > 1) closeGate.await()
                    closings.incrementAndGet()
                }
            }
        }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TIMEOUT_NANOS
        while (!condition()) {
            assertTrue("Timed out in state ${session.state.value}", System.nanoTime() < deadline)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(POLL_MILLIS)
        }
    }

    private fun awaitError() = await { session.state.value is ReadState.Error }

    @Test
    fun `a document laid down before Read is read`() {
        val document = FakeDocument()
        session.onCardDetected(document::open)
        assertEquals("nothing is opened without a key", 0, document.opened.get())

        session.prepare(key)
        awaitError()
        assertTrue(document.exchanges.get() > 0)
    }

    @Test
    fun `a document left in place is read again by Try again`() {
        val document = FakeDocument()
        session.prepare(key)
        session.onCardDetected(document::open)
        awaitError()
        val exchanges = document.exchanges.get()

        session.retry()
        assertEquals(ReadState.WaitingForCard, session.state.value)
        awaitError()
        assertTrue(document.exchanges.get() > exchanges)
    }

    @Test
    fun `a document removed before Read gives no error and the next one is read`() {
        val removed = FakeDocument()
        session.onCardDetected(removed::open)
        removed.present = false
        session.prepare(key)
        await { removed.reconnections.get() == 1 }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(ReadState.WaitingForCard, session.state.value)

        val next = FakeDocument()
        session.onCardDetected(next::open)
        awaitError()
        assertEquals(0, removed.exchanges.get())
        assertTrue(next.exchanges.get() > 0)
    }

    @Test
    fun `a document is forgotten in background`() {
        val document = FakeDocument()
        session.onCardDetected(document::open)
        session.onBackground()
        session.prepare(key)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, document.opened.get())
        assertEquals(ReadState.WaitingForCard, session.state.value)
    }

    @Test
    fun `going to the background during the reconnection starts no read`() {
        val document = FakeDocument().apply { reconnectGate = CountDownLatch(1) }
        session.onCardDetected(document::open)
        session.prepare(key)
        await { document.reconnections.get() == 1 }

        session.onBackground()
        document.reconnectGate.countDown()
        await { document.closings.get() == 1 }
        assertEquals(ReadState.WaitingForCard, session.state.value)
        assertEquals(0, document.exchanges.get())
    }

    @Test
    fun `a detection racing with Try again opens the document only once`() {
        session.prepare(key)
        val first = FakeDocument()
        session.onCardDetected(first::open)
        awaitError()

        // Detected on the NFC thread in Error: its start is queued behind the tap on "Try again".
        val again = FakeDocument().apply { reconnectGate = CountDownLatch(1) }
        thread { session.onCardDetected(again::open) }.join()
        session.retry()
        await { again.reconnections.get() == 1 }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(ReadState.WaitingForCard, session.state.value)
        assertEquals(1, again.opened.get())

        again.reconnectGate.countDown()
        awaitError()
        assertEquals(1, again.opened.get())
        assertTrue(again.exchanges.get() > 0)
    }

    @Test
    fun `the document is reopened only once the previous read is closed`() {
        val document = FakeDocument().apply { closeGate = CountDownLatch(1) }
        session.prepare(key)
        session.onCardDetected(document::open)
        awaitError()

        session.retry()
        repeat(20) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(POLL_MILLIS)
        }
        assertEquals(0, document.reconnections.get())

        document.closeGate.countDown()
        await { document.reconnections.get() == 1 }
        awaitError()
    }

    private companion object {
        const val TIMEOUT_NANOS = 60_000_000_000L
        const val POLL_MILLIS = 10L
    }
}
