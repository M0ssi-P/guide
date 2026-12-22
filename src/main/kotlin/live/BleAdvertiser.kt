package live

import androidx.compose.runtime.mutableStateOf
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import kotlin.concurrent.thread

/**
 * Read-along over Bluetooth LE on Windows. Java has no Bluetooth API, so a small PowerShell script (resources/live)
 * drives Windows' own advertiser. It runs only while sharing over Bluetooth; this side writes lines to it.
 */
object BleAdvertiser {
    /** null until checked; false when this PC can't advertise. */
    val supported = mutableStateOf<Boolean?>(null)
    /** True while Windows says it is advertising. */
    val on = mutableStateOf(false)
    /** Why Bluetooth isn't working, for the setting's hint. */
    val problem = mutableStateOf<String?>(null)
    private var proc: Process? = null
    private var out: BufferedWriter? = null
    private val windows = System.getProperty("os.name").orEmpty().startsWith("Windows")

    private fun script(): File = File(System.getProperty("java.io.tmpdir"), "theguide-ble-advertise.ps1").apply {
        val text = BleAdvertiser::class.java.getResourceAsStream("/live/ble-advertise.ps1")!!.readBytes()
        if (!isFile || !readBytes().contentEquals(text)) writeBytes(text)
    }

    private fun fail(why: String): Boolean { supported.value = false; problem.value = why; on.value = false; return false }

    /** Starts the advertiser if needed. Blocks while PowerShell starts (about a second): call it off the UI thread. */
    @Synchronized private fun ensure(): Boolean {
        if (proc?.isAlive == true) return true
        if (!windows) return fail("Bluetooth sharing needs Windows")
        val p = runCatching {
            ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", script().absolutePath)
                .redirectErrorStream(true).start()
        }.getOrElse { return fail("Couldn't start Windows' Bluetooth") }
        val r = p.inputStream.bufferedReader()
        if (runCatching { r.readLine() }.getOrNull() != "OK") { p.destroy(); return fail("This PC has no Bluetooth LE") }
        proc = p
        out = p.outputStream.bufferedWriter()
        listen(p, r)
        return true
    }

    private fun listen(p: Process, r: BufferedReader) = thread(isDaemon = true, name = "ble-advertise-out") {
        runCatching {
            while (true) {
                val line = r.readLine() ?: break
                when {
                    line == "ON" -> { on.value = true; supported.value = true; problem.value = null }
                    line == "OFF" -> on.value = false
                    line.startsWith("ERR") -> fail(line.removePrefix("ERR").trim().take(120).ifBlank { "Bluetooth didn't start" })
                }
            }
        }
        if (proc === p) { proc = null; out = null; on.value = false }
    }

    @Synchronized private fun send(line: String) {
        runCatching { out?.apply { write(line); newLine(); flush() } }.onFailure { proc?.destroy(); proc = null; out = null }
    }

    /** Checks whether this PC can advertise, so the setting can say so before anyone goes live. Off the UI thread. */
    fun probe(again: Boolean = false) {
        if (supported.value != null && !again) return
        thread(isDaemon = true, name = "ble-probe") {
            if (again) { supported.value = null; problem.value = null }
            val wasLive = proc?.isAlive == true
            if (!ensure()) return@thread
            if (!wasLive) {
                send("P " + encodeBeacon(LiveState(), "1000", 0).hex())
                for (i in 0 until 8) { if (on.value || supported.value == false) break; Thread.sleep(250); send("?") }
                if (supported.value == null) fail("Bluetooth is off, or this PC can't advertise")
                stop()
            }
        }
    }

    /** Advertises [s], replacing what was advertised. Call it from the live thread. False when Bluetooth can't be used. */
    fun publish(s: LiveState, joinCode: String, seq: Int): Boolean {
        if (supported.value == false || !ensure()) return false
        send("P " + encodeBeacon(s, joinCode, seq).hex())
        send("?")
        return true
    }

    /** Stops advertising and ends the helper, so nothing is left running while not live. */
    fun stop() {
        send("S"); send("Q")
        proc = null; out = null; on.value = false
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
}
