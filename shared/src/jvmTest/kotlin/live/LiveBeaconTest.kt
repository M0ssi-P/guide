package live

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LiveBeaconTest {
    private val state = LiveState(
        code = "65-1127E", paragraph = 214, fraction = 0.5f, sentence = listOf(3, 12, 4), progress = 0.25f,
        span = 4.3, position = 3725.47, timeline = 3701.12, playing = true, resync = 6, tableLanguage = "en",
    )

    @Test fun fitsALegacyAdvertisement() = assertEquals(BEACON_SIZE, encodeBeacon(state, "4821", 300).size)

    @Test fun roundTrips() {
        val b = decodeBeacon(encodeBeacon(state, "4821", 300))!!
        assertEquals("4821", b.joinCode)
        assertEquals(300 and 0xFF, b.seq)
        assertEquals("65-1127E", b.code)
        val s = b.state
        assertEquals(214, s.paragraph)
        assertEquals(listOf(3, 12, 4), s.sentence)
        assertEquals(3725.47, s.position, 0.011)
        assertEquals(3701.12, s.timeline, 0.011)
        assertEquals(4.3, s.span, 0.051)
        assertEquals(0.5f, s.fraction, 0.01f)
        assertEquals(0.25f, s.progress, 0.01f)
        assertTrue(s.playing)
        assertEquals(6 and 3, s.resync)
        assertEquals("en", s.tableLanguage)
    }

    @Test fun packsDateCodesAndHashesTheRest() {
        listOf("47-0412", "48-0000", "65-1127B", "60-1211M").forEach { assertEquals(it, unpackCode(packCode(it))) }
        val odd = packCode("CAB 99 - Patmos")
        assertNull(unpackCode(odd))
        assertEquals(odd, decodeBeacon(encodeBeacon(state.copy(code = "CAB 99 - Patmos"), "1234", 1))!!.codeHash)
        assertEquals(0, packCode(""))
    }

    @Test fun leavesOutWhatIsMissing() {
        val s = decodeBeacon(encodeBeacon(LiveState(), "1000", 0))!!.state
        assertNull(s.paragraph); assertNull(s.sentence); assertFalse(s.playing); assertEquals("", s.code)
    }

    @Test fun ignoresOtherData() {
        assertNull(decodeBeacon(ByteArray(24)))
        assertNull(decodeBeacon(byteArrayOf(0x47, 0x20)))
        assertNull(decodeBeacon(encodeBeacon(state, "0", 1)))
    }

    @Test fun keepsOnlyNewerStates() {
        assertTrue(isNewerState(null, 0, 5, 0))
        assertTrue(isNewerState(5, 0, 6, 100))
        assertFalse(isNewerState(6, 0, 6, 100)) // the same state heard again over another transport
        assertFalse(isNewerState(6, 0, 4, 100)) // an older one arriving late
        assertTrue(isNewerState(254, 0, 2, 100)) // wraps past 255
        assertTrue(isNewerState(6, 0, 4, 5000)) // silence: the host restarted
    }

    @Test fun sendsOnChangesAndKeepsTime() {
        assertTrue(worthSending(null, state, 0))
        assertFalse(worthSending(state, state.copy(position = 3725.6), 300))
        assertTrue(worthSending(state, state.copy(position = 3726.5), 1000))
        assertTrue(worthSending(state, state.copy(paragraph = 215), 10))
        assertTrue(worthSending(state, state.copy(playing = false), 10))
        assertFalse(worthSending(state.copy(playing = false), state.copy(playing = false), 2000))
        assertTrue(worthSending(state.copy(playing = false), state.copy(playing = false), 5000))
    }
}
