package com.andrerinas.openheadunit.aap

import android.app.Application
import android.view.InputDevice
import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [32], manifest = Config.NONE)
class KeyCodeUnhandledTest {

    @Test
    fun `wheel media, voice and call keys reach Android Auto unchanged`() {
        for (code in listOf(
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_SEARCH,
            KeyEvent.KEYCODE_CALL, KeyEvent.KEYCODE_ENDCALL, KeyEvent.KEYCODE_HEADSETHOOK,
        )) {
            assertEquals(code, KeyCode.convert(code))
            assertTrue(code in KeyCode.supported)
        }
        assertEquals(KeyEvent.KEYCODE_SEARCH, KeyCode.convert(KeyEvent.KEYCODE_VOICE_ASSIST))
    }

    @Test
    fun `an unknown code is not sent, whatever event carried it`() {
        // 313: BYD's phone key on DiLink 3; not mapped without evidence from this car.
        KeyCode.noteKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, 313, 0, 0, 3, 231, 0, InputDevice.SOURCE_KEYBOARD), "projection")
        assertEquals(KeyEvent.KEYCODE_UNKNOWN, KeyCode.convert(313))
        assertEquals(KeyEvent.KEYCODE_UNKNOWN, KeyCode.convert(4242))
    }

    @Test
    fun `the unhandled line names code, scan code, source, device and route`() {
        val origin = KeyCode.KeyOrigin(scanCode = 231, source = InputDevice.SOURCE_KEYBOARD, deviceId = 3,
            device = "simulate-keys", path = "projection", atMs = 0L)
        assertEquals(
            "KeyCode: unhandled key 313 (KEYCODE_313), scancode=231, source=0x101 (keyboard), " +
                "device=3 'simulate-keys', via projection - not sent to Android Auto",
            KeyCode.describeUnhandled(313, "KEYCODE_313", origin),
        )
        val line = KeyCode.describeUnhandled(4242, "4242", null)
        assertTrue(line.startsWith("KeyCode: unhandled key 4242 (4242), scancode and source unknown"))
        assertFalse(Regex("(?i)\\b(password|passphrase|psk|token|payload|hex)\\b").containsMatchIn(line))
    }

    @Test
    fun `input sources are named`() {
        assertEquals("keyboard", KeyCode.sourceNames(InputDevice.SOURCE_KEYBOARD))
        assertEquals("keyboard+dpad", KeyCode.sourceNames(InputDevice.SOURCE_KEYBOARD or InputDevice.SOURCE_DPAD))
        assertEquals("rotary", KeyCode.sourceNames(0x00400000))
        assertEquals("none", KeyCode.sourceNames(0))
        assertEquals("other", KeyCode.sourceNames(0x8))
    }
}
