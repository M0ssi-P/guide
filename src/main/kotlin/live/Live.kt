package live

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.time.Duration
import java.util.concurrent.CompletionStage
import kotlin.concurrent.thread
import loadData
import saveData

/*
 * Live sharing, over up to three transports at once (see [LiveSharing]):
 *  - Wi-Fi (local network, no server): the host announces itself with a UDP broadcast every two seconds and pushes its
 *    position over a WebSocket five times a second; listeners report back (language, mode, lag) on the same socket.
 *  - Bluetooth: the place goes into a Bluetooth LE advertisement ([BleAdvertiser]) phones nearby can hear, no network.
 *  - Internet: the same messages as Wi-Fi through a relay room on the file store worker, for mobile data and public Wi-Fi.
 * Bluetooth and the internet only send when the place changes, plus once a second while playing ([worthSending]).
 */

private val gson = Gson()

/** Which transports live sharing uses, on this computer, saved in its own file. All on at first. */
object LiveSharing {
    private class Saved(val wifi: Boolean = true, val bluetooth: Boolean = true, val internet: Boolean = true) : java.io.Serializable
    private val saved = runCatching { loadData<Saved>("live_sharing") }.getOrNull() ?: Saved()
    val wifi = mutableStateOf(saved.wifi)
    val bluetooth = mutableStateOf(saved.bluetooth)
    val internet = mutableStateOf(saved.internet)

    fun set(wifi: Boolean = this.wifi.value, bluetooth: Boolean = this.bluetooth.value, internet: Boolean = this.internet.value) {
        // at least one way to share stays on
        if (!wifi && !bluetooth && !internet) return
        this.wifi.value = wifi; this.bluetooth.value = bluetooth; this.internet.value = internet
        thread(isDaemon = true) { saveData("live_sharing", Saved(wifi, bluetooth, internet)) }
    }
}

/** The host's socket to its internet relay room; reconnects while live. [onTaken] fires when another host has the code. */
private class RelayHost(private val code: () -> String, private val hostId: String, private val onMessage: (String) -> Unit, private val onTaken: () -> Unit) {
    @Volatile private var ws: WebSocket? = null
    @Volatile private var connecting = false
    val connected = mutableStateOf(false)

    @Volatile private var lastTry = 0L

    fun ensure() {
        // no internet (or no relay yet): try again every few seconds, not every push
        if (ws != null || connecting || System.currentTimeMillis() - lastTry < 5000) return
        lastTry = System.currentTimeMillis()
        connecting = true
        val buf = StringBuilder()
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build().newWebSocketBuilder()
            .buildAsync(URI(liveRelayUrl(code(), host = true, hostId = hostId)), object : WebSocket.Listener {
                override fun onOpen(webSocket: WebSocket) { ws = webSocket; connecting = false; connected.value = true; webSocket.request(1) }
                override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
                    buf.append(data)
                    if (last) { runCatching { onMessage(buf.toString()) }; buf.clear() }
                    webSocket.request(1)
                    return null
                }
                override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String): CompletionStage<*>? {
                    ws = null; connecting = false; connected.value = false
                    if (statusCode == RELAY_TAKEN) onTaken()
                    return null
                }
                override fun onError(webSocket: WebSocket, error: Throwable) { ws = null; connecting = false; connected.value = false }
            })
            .whenComplete { _, err -> if (err != null) { ws = null; connecting = false; connected.value = false } }
    }

    @Synchronized fun send(text: String) { runCatching { ws?.sendText(text, true)?.join() }.onFailure { ws = null; connected.value = false } }
    fun close() { runCatching { ws?.sendClose(WebSocket.NORMAL_CLOSURE, "bye") }; ws = null; connected.value = false }
}

data class ConnectedListener(val report: ListenerReport, val lastSeen: Long)

object LiveHost {
    val running = mutableStateOf(false)
    val listeners = mutableStateMapOf<String, ConnectedListener>()
    /** Four digits shown to people joining; typing it picks this host. */
    val joinCode = mutableStateOf("")
    @Volatile var state = LiveState()
        private set
    private var server: WsServer? = null
    private var relay: RelayHost? = null
    private var startedAt = 0L
    private var seq = 0
    /** Whether listeners can reach this host over each transport right now, for the Live panel. */
    val relayOn = mutableStateOf(false)

    /** Set by the Projection screen: builds the current state on demand, every push. */
    @Volatile var source: (() -> LiveState)? = null

    fun update(next: LiveState) { state = next.copy(resync = state.resync, hostName = state.hostName) }
    fun resyncEveryone() { state = state.copy(resync = state.resync + 1) }

    /** Listeners not heard from for 6 seconds are dropped. */
    fun active(): List<ConnectedListener> {
        val cutoff = System.currentTimeMillis() - 6000
        listeners.entries.removeAll { it.value.lastSeen < cutoff }
        return listeners.values.sortedBy { it.report.name }
    }

    /** A listener's message, over Wi-Fi or through the relay; [reply] answers on the same link. */
    private fun onListener(text: String, reply: (String) -> Unit) {
        val o = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull() ?: return
        when (o.get("t")?.asString) {
            "hello" -> runCatching { gson.fromJson(o, ListenerReport::class.java) }.getOrNull()?.takeIf { it.id.isNotBlank() }
                ?.let { listeners[it.id] = ConnectedListener(it, System.currentTimeMillis()) }
            "ping" -> reply("""{"t":"pong","at":${o.get("at")?.asLong ?: 0}}""")
        }
    }

    /** Starts or stops each transport to match [LiveSharing], so a change in the Live panel applies at once. */
    private fun syncTransports() {
        val wifi = LiveSharing.wifi.value
        if (wifi && server == null) server = runCatching { WsServer(LIVE_WS_PORT) { client, text -> onListener(text) { client.send(it) } }.also { it.start() } }.getOrNull()
        if (!wifi && server != null) { server?.stop(); server = null }
        if (LiveSharing.internet.value) {
            val r = relay ?: RelayHost({ joinCode.value }, java.util.UUID.randomUUID().toString(), { onListener(it) {} }) {
                // another computer has this code online: take a new one everywhere
                joinCode.value = (1000..9999).random().toString()
            }.also { relay = it }
            r.ensure()
        } else relay?.let { it.close(); relay = null }
        relayOn.value = relay?.connected?.value == true
        if (!LiveSharing.bluetooth.value && BleAdvertiser.on.value) BleAdvertiser.stop()
    }

    fun start(hostName: String) {
        if (running.value) return
        state = state.copy(hostName = hostName)
        joinCode.value = (1000..9999).random().toString()
        startedAt = System.currentTimeMillis()
        running.value = true
        // push the position five times a second over Wi-Fi; Bluetooth and the internet only when it's worth it
        thread(isDaemon = true, name = "live-push") {
            var bleSent: LiveState? = null; var bleAt = 0L
            var netSent: LiveState? = null; var netAt = 0L
            var tick = 0
            while (running.value) {
                if (tick++ % 5 == 0) syncTransports()
                source?.let { f -> runCatching { update(f()) } }
                state = state.copy(seq = ++seq)
                val json by lazy { gson.toJsonTree(state).asJsonObject.apply { addProperty("t", "state") }.toString() }
                server?.broadcast(json)
                val now = System.currentTimeMillis()
                if (LiveSharing.bluetooth.value && BleAdvertiser.supported.value != false && worthSending(bleSent, state, now - bleAt)) {
                    if (BleAdvertiser.publish(state, joinCode.value, seq)) { bleSent = state; bleAt = now }
                }
                relay?.let { r -> if (worthSending(netSent, state, now - netAt)) { r.send(json); netSent = state; netAt = now } }
                Thread.sleep(200)
            }
        }
        thread(isDaemon = true, name = "live-announcer") {
            runCatching {
                DatagramSocket().use { socket ->
                    socket.broadcast = true
                    while (running.value) {
                        if (!LiveSharing.wifi.value) { Thread.sleep(2000); continue }
                        val msg = listOf(LIVE_MAGIC, "2", LIVE_WS_PORT, hostName, state.title, state.code, active().size, joinCode.value, startedAt)
                            .joinToString("|") { it.toString().replace("|", "/") }.toByteArray()
                        broadcastAddresses().forEach { addr -> runCatching { socket.send(DatagramPacket(msg, msg.size, addr, LIVE_DISCOVERY_PORT)) } }
                        Thread.sleep(2000)
                    }
                }
            }
        }
    }

    fun stop() {
        running.value = false
        server?.stop()
        server = null
        relay?.close()
        relay = null
        relayOn.value = false
        thread(isDaemon = true) { BleAdvertiser.stop() }
        listeners.clear()
    }

    private fun broadcastAddresses(): List<InetAddress> =
        (runCatching {
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
                .flatMap { it.interfaceAddresses }.mapNotNull { it.broadcast }
        }.getOrNull() ?: emptyList()).ifEmpty { listOf(InetAddress.getByName("255.255.255.255")) }
}

object LiveDiscovery {
    private val _hosts = MutableStateFlow<List<LiveHostInfo>>(emptyList())
    /** Hosts heard on the network in the last 6 seconds (this machine's own host left out). */
    val hosts: StateFlow<List<LiveHostInfo>> = _hosts.asStateFlow()
    val chosen = mutableStateOf<LiveHostInfo?>(null)
    @Volatile private var started = false

    fun start() {
        if (started) return
        started = true
        thread(isDaemon = true, name = "live-discovery") {
            runCatching {
                DatagramSocket(null).use { socket ->
                    socket.reuseAddress = true
                    socket.soTimeout = 2000
                    socket.bind(InetSocketAddress(LIVE_DISCOVERY_PORT))
                    val buf = ByteArray(2048)
                    val seen = mutableMapOf<String, LiveHostInfo>()
                    val own = runCatching { NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }.map { it.hostAddress }.toSet() }.getOrDefault(emptySet())
                    while (true) {
                        val packet = DatagramPacket(buf, buf.size)
                        val got = runCatching { socket.receive(packet) }.isSuccess
                        val now = System.currentTimeMillis()
                        if (got) {
                            val address = packet.address.hostAddress
                            val info = parseAnnouncement(String(packet.data, 0, packet.length), address, now)
                            if (info != null && !(LiveHost.running.value && address in own)) seen[address] = info
                        }
                        seen.entries.removeAll { now - it.value.seenAt > 6000 }
                        _hosts.value = seen.values.sortedBy { it.name }
                    }
                }
            }
            started = false
        }
    }
}

/**
 * The listener's socket to a host. [onState] gets every pushed state; [onPong] the round trip in ms;
 * [onClosed] fires when the link drops so the caller can retry.
 */
class LiveConnection(val host: LiveHostInfo, private val onState: (LiveState) -> Unit, private val onPong: (Long) -> Unit, private val onClosed: () -> Unit) {
    @Volatile private var ws: WebSocket? = null
    val open get() = ws != null

    fun connect() {
        val buf = StringBuilder()
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build().newWebSocketBuilder()
            .buildAsync(URI(if (host.via == VIA_INTERNET) liveRelayUrl(host.joinCode, host = false) else "ws://${host.address}:${host.port}/live"), object : WebSocket.Listener {
                override fun onOpen(webSocket: WebSocket) { ws = webSocket; webSocket.request(1) }
                override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
                    buf.append(data)
                    if (last) {
                        val text = buf.toString(); buf.clear()
                        runCatching {
                            val o = JsonParser.parseString(text).asJsonObject
                            when (o.get("t")?.asString) {
                                "state" -> onState(gson.fromJson(o, LiveState::class.java))
                                "pong" -> onPong(System.currentTimeMillis() - (o.get("at")?.asLong ?: 0))
                            }
                        }
                    }
                    webSocket.request(1)
                    return null
                }
                override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String): CompletionStage<*>? { ws = null; onClosed(); return null }
                override fun onError(webSocket: WebSocket, error: Throwable) { ws = null; onClosed() }
            })
            .whenComplete { _, err -> if (err != null) { ws = null; onClosed() } }
    }

    // the JDK socket allows one outstanding send at a time
    @Synchronized private fun send(text: String) { runCatching { ws?.sendText(text, true)?.join() } }
    fun report(r: ListenerReport) = send(gson.toJsonTree(r).asJsonObject.apply { addProperty("t", "hello") }.toString())
    fun ping() = send("""{"t":"ping","at":${System.currentTimeMillis()}}""")
    fun close() { runCatching { ws?.sendClose(WebSocket.NORMAL_CLOSURE, "bye") }; ws = null }
}
