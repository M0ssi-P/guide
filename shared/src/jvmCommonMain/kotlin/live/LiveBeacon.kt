package live

/*
 * Read-along over Bluetooth: the host puts its place in a Bluetooth LE advertisement (manufacturer data) that any number
 * of phones nearby can hear, with no pairing and no network. A legacy advertisement leaves 24 bytes for the data, so the
 * state is packed:
 *
 *  0      'G'
 *  1      flags: bit0 playing, bit1-2 resync (mod 4), bit3 has paragraph, bit4 has sentence, bit5-7 version
 *  2-3    join code (the four digits shown to listeners)
 *  4      seq (mod 256), to keep only the newest state across transports
 *  5-7    sermon: date code packed (bit 23 set) or a hash of an odd code; 0 = none
 *  8-9    paragraph
 *  10-12  sentence key [section, block, sentence]
 *  13     fraction of the paragraph, 0..255
 *  14     progress through the sentence, 0..255
 *  15-17  position in the host's recording, centiseconds
 *  18-20  timeline position, centiseconds
 *  21-22  Table language tag, two ASCII letters
 *  23     span of the sentence in the host's recording, deciseconds
 */

/** The Bluetooth SIG id kept for testing and internal use; the data's first byte tells our beacons apart. */
const val BEACON_COMPANY_ID = 0xFFFF
const val BEACON_SIZE = 24
private const val MAGIC = 'G'.code
private const val VERSION = 1

/** A state heard over Bluetooth. [code] is null when only [codeHash] is known (codes that aren't a plain date). */
data class Beacon(val joinCode: String, val seq: Int, val code: String?, val codeHash: Int, val state: LiveState)

private val dateCode = Regex("^(\\d{2})-(\\d{2})(\\d{2})([A-Z]?)$")

/** 24 bits for a sermon's date code: the date itself when it is one ("65-1127E"), else a hash. */
fun packCode(code: String): Int {
    if (code.isBlank()) return 0
    dateCode.matchEntire(code)?.destructured?.let { (yy, mm, dd, s) ->
        val m = mm.toInt(); val d = dd.toInt()
        if (m <= 15 && d <= 31) return 0x800000 or (yy.toInt() shl 14) or (m shl 10) or (d shl 5) or (if (s.isEmpty()) 0 else s[0] - 'A' + 1)
    }
    return (code.hashCode() and 0x7FFFFF).coerceAtLeast(1)
}

/** The date code back from [packCode], or null when it was a hash. */
fun unpackCode(v: Int): String? {
    if (v and 0x800000 == 0) return null
    val yy = (v shr 14) and 0x7F; val mm = (v shr 10) and 0xF; val dd = (v shr 5) and 0x1F; val s = v and 0x1F
    return "%02d-%02d%02d".format(yy, mm, dd) + (if (s == 0) "" else ('A' + s - 1).toString())
}

fun encodeBeacon(s: LiveState, joinCode: String, seq: Int): ByteArray {
    val b = ByteArray(BEACON_SIZE)
    fun u8(i: Int, v: Int) { b[i] = v.coerceIn(0, 255).toByte() }
    fun u16(i: Int, v: Int) { val x = v.coerceIn(0, 0xFFFF); b[i] = (x shr 8).toByte(); b[i + 1] = x.toByte() }
    fun u24(i: Int, v: Int) { val x = v.coerceIn(0, 0xFFFFFF); b[i] = (x shr 16).toByte(); b[i + 1] = (x shr 8).toByte(); b[i + 2] = x.toByte() }
    val key = s.sentence?.takeIf { k -> k.size == 3 && k.all { it in 0..255 } }
    b[0] = MAGIC.toByte()
    u8(1, (if (s.playing) 1 else 0) or ((s.resync and 3) shl 1) or (if (s.paragraph != null) 8 else 0) or (if (key != null) 16 else 0) or (VERSION shl 5))
    u16(2, joinCode.toIntOrNull() ?: 0)
    u8(4, seq and 0xFF)
    u24(5, packCode(s.code))
    u16(8, s.paragraph ?: 0)
    key?.forEachIndexed { i, v -> u8(10 + i, v) }
    u8(13, (s.fraction * 255).toInt())
    u8(14, (s.progress * 255).toInt())
    u24(15, (s.position * 100).toInt())
    u24(18, (s.timeline * 100).toInt())
    s.tableLanguage.take(2).forEachIndexed { i, c -> u8(21 + i, c.code) }
    u8(23, (s.span * 10).toInt())
    return b
}

/** A beacon from manufacturer data, or null when it isn't one of ours. */
fun decodeBeacon(b: ByteArray): Beacon? {
    if (b.size < BEACON_SIZE || b[0].toInt() != MAGIC || (b[1].toInt() and 0xFF) shr 5 != VERSION) return null
    fun u8(i: Int) = b[i].toInt() and 0xFF
    fun u16(i: Int) = (u8(i) shl 8) or u8(i + 1)
    fun u24(i: Int) = (u8(i) shl 16) or (u8(i + 1) shl 8) or u8(i + 2)
    val flags = u8(1)
    val join = u16(2).takeIf { it > 0 } ?: return null
    val packed = u24(5)
    val code = unpackCode(packed)
    val lang = buildString { for (i in 21..22) if (u8(i) != 0) append(u8(i).toChar()) }
    val state = LiveState(
        code = code ?: "",
        paragraph = if (flags and 8 != 0) u16(8) else null,
        fraction = u8(13) / 255f,
        sentence = if (flags and 16 != 0) listOf(u8(10), u8(11), u8(12)) else null,
        progress = u8(14) / 255f,
        span = u8(23) / 10.0,
        position = u24(15) / 100.0,
        timeline = u24(18) / 100.0,
        playing = flags and 1 != 0,
        resync = (flags shr 1) and 3,
        tableLanguage = lang,
        seq = u8(4),
    )
    return Beacon(join.toString().padStart(4, '0'), u8(4), code, if (code == null) packed else 0, state)
}

/**
 * Whether a state numbered [seq] (mod 256) should replace the last one taken, [last] at [lastAt]: only newer ones, so
 * the same state arriving over Wi-Fi, Bluetooth and the internet is used once. After [staleMs] of silence any other
 * number is taken, as the host may have restarted.
 */
fun isNewerState(last: Int?, lastAt: Long, seq: Int, now: Long, staleMs: Long = 3000): Boolean {
    if (last == null) return true
    val d = (seq - last) and 0xFF
    if (d == 0) return false
    return d < 128 || now - lastAt > staleMs
}

/**
 * Whether a slow transport (Bluetooth, the internet) should send [next] now: when the place changes (another sermon,
 * paragraph or sentence, play or pause, a resync), else once a second while playing so listeners can keep time, and a
 * heartbeat every five seconds otherwise.
 */
fun worthSending(prev: LiveState?, next: LiveState, sinceMs: Long): Boolean {
    if (prev == null) return true
    if (prev.code != next.code || prev.paragraph != next.paragraph || prev.sentence != next.sentence ||
        prev.playing != next.playing || prev.resync != next.resync || prev.title != next.title) return true
    return sinceMs >= if (next.playing) 1000 else 5000
}
