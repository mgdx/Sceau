package io.github.mgdx.sceau

import android.nfc.NfcAdapter
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import io.github.mgdx.sceau.core.AccessKey
import io.github.mgdx.sceau.session.SessionViewModel
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** Reader mode lost after a return to the foreground is armed again as soon as a document is awaited. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReaderModeRearmTest {
    private val context = ApplicationProvider.getApplicationContext<SceauApplication>()
    private val looper = shadowOf(Looper.getMainLooper())
    private val controller by lazy { Robolectric.buildActivity(MainActivity::class.java) }
    private lateinit var adapter: NfcAdapter

    @Before
    fun openApp() {
        shadowOf(context.packageManager).setSystemFeature("android.hardware.nfc", true)
        adapter = NfcAdapter.getDefaultAdapter(context)
        shadowOf(adapter).setEnabled(true)
        controller.setup()
        looper.idle()
    }

    private fun awaitDocument() = ViewModelProvider(controller.get())[SessionViewModel::class.java].prepare(AccessKey.Can("123456"))

    private fun leaveAndReturn() {
        controller.pause().stop()
        assertFalse(shadowOf(adapter).isInReaderMode)
        controller.start().resume()
        looper.idle()
        assertTrue(shadowOf(adapter).isInReaderMode)
    }

    /** The NFC service drops the request without telling the app. */
    private fun loseReaderMode() {
        adapter.disableReaderMode(controller.get())
        assertFalse(shadowOf(adapter).isInReaderMode)
    }

    @Test
    fun `reader mode lost on return is armed again when waiting for a document`() {
        leaveAndReturn()
        loseReaderMode()
        looper.idleFor(Duration.ofSeconds(3))
        assertFalse(shadowOf(adapter).isInReaderMode)

        awaitDocument()
        looper.idleFor(Duration.ofSeconds(1))
        assertTrue(shadowOf(adapter).isInReaderMode)
    }

    @Test
    fun `reader mode lost on return is armed again when already waiting for a document`() {
        awaitDocument()
        looper.idleFor(Duration.ofSeconds(1))
        leaveAndReturn()
        loseReaderMode()

        looper.idleFor(Duration.ofSeconds(1))
        assertTrue(shadowOf(adapter).isInReaderMode)
    }

    @Test
    fun `reader mode is not armed again once the app is paused`() {
        awaitDocument()
        controller.pause()
        looper.idleFor(Duration.ofSeconds(3))
        assertFalse(shadowOf(adapter).isInReaderMode)
    }
}
