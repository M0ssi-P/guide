package org.theguide.live

import android.content.Context
import android.net.wifi.WifiManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import live.Beacon
import live.LIVE_DISCOVERY_PORT
import live.VIA_BLUETOOTH
import live.VIA_INTERNET
import live.VIA_WIFI
import live.isNewerState
import live.liveRelayUrl
import live.packCode
import live.ListenerReport
import live.LiveHostInfo
import live.LiveState
import live.SyncAction
import live.decideSync
import live.parseAnnouncement
import live.sameRecording
import okHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.theguide.App
import org.theguide.audio.Audio
import org.theguide.data.Prefs
import org.theguide.data.Sentence
import org.theguide.data.Tables
import org.theguide.data.cumulativeShares
import org.theguide.data.isTimed
import org.theguide.data.locate
import org.theguide.data.locateTime
import org.theguide.data.sentences
import parsers.vgr.TimeMaps
import parsers.vgr.toRecording
import parsers.vgr.toTimeline
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.util.UUID
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * Following a desktop host from the phone or TV, over the same wire as the desktop listener. A host is heard over up to
 * three transports at once (see [Prefs.liveWifi] and friends): Wi-Fi (announcements, then a WebSocket five times a
 * second), Bluetooth (beacons from [BleScanner]) and the internet (the relay room for the join code). Every state
 * carries the host's seq, and only newer ones are taken ([isNewerState]), so hearing it three ways costs nothing.
 * The listener's own recording is kept on the host's sentence with the shared [decideSync]. Phones and TVs only join.
 */
object LiveClient {
    private val gson = Gson()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val id = UUID.randomUUID().toString()

    private var lanHosts by mutableStateOf<List<LiveHostInfo>>(emptyList())
    private var bleHosts by mutableStateOf<Map<String, LiveHostInfo>>(emptyMap())
    /** Hosts nearby, one per live ID: the Wi-Fi entry when there is one (it has the host's name), else Bluetooth's. */
    val hosts: List<LiveHostInfo> get() {
        val lan = if (Prefs.liveWifi) lanHosts else emptyList()
        val ble = if (Prefs.liveBluetooth) bleHosts.values.filter { b -> lan.none { it.joinCode == b.joinCode } } else emptyList()
        return lan + ble.sortedBy { it.joinCode }
    }
    var host by mutableStateOf<LiveHostInfo?>(null); private set
    var state by mutableStateOf<LiveState?>(null); private set
    var connected by mutableStateOf(false); private set
    /** The transport the newest state came over ([VIA_WIFI], [VIA_BLUETOOTH], [VIA_INTERNET]), for the screen. */
    var via by mutableStateOf<String?>(null); private set
    var listening by mutableStateOf(false); private set
    /** ISO3 of the language followed. */
    var lang by mutableStateOf(Prefs.readingLang); private set
    var textOnly by mutableStateOf(false)
    var lag by mutableDoubleStateOf(0.0); private set
    /** The followed sermon's sentences in [lang], for the words on screen. */
    var items by mutableStateOf<List<Sentence>>(emptyList()); private set
    private var lan: WebSocket? = null
    private var lanOpen = false
    private var relay: WebSocket? = null
    private var relayOpen = false
    private var receivedAt = 0L
    private var lastSeq: Int? = null
    private var lastSeqAt = 0L
    /** When each transport last brought anything from the followed host. */
    private val heardAt = mutableMapOf<String, Long>()
    private var loop: Job? = null
    @Volatile private var discovering = false
    private var screenOpen = false

    /** Listens for hosts' Wi-Fi announcements and Bluetooth beacons; hosts not heard for 6 seconds drop off. */
    fun discover() {
        screenOpen = true
        updateScan()
        if (discovering) return
        discovering = true
        thread(isDaemon = true, name = "live-discovery") {
            val wifi = App.context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val lock = wifi.createMulticastLock("guide-live").apply { setReferenceCounted(false); acquire() }
            runCatching {
                DatagramSocket(null).use { socket ->
                    socket.reuseAddress = true
                    socket.broadcast = true
                    socket.soTimeout = 2000
                    socket.bind(InetSocketAddress(LIVE_DISCOVERY_PORT))
                    val buf = ByteArray(2048)
                    val seen = mutableMapOf<String, LiveHostInfo>()
                    while (discovering) {
                        val packet = DatagramPacket(buf, buf.size)
                        val got = runCatching { socket.receive(packet) }.isSuccess
                        val now = System.currentTimeMillis()
                        if (got) parseAnnouncement(String(packet.data, 0, packet.length), packet.address.hostAddress ?: "", now)?.let { seen[it.address] = it }
                        seen.entries.removeAll { now - it.value.seenAt > 6000 }
                        val list = seen.values.sortedBy { it.name }
                        scope.launch { lanHosts = list; dropOldBeacons(now) }
                    }
                }
            }.onFailure { it.printStackTrace() }
            lock.release()
            discovering = false
        }
    }

    /** The Live screen closed: stop scanning for beacons unless a service is being followed. */
    fun screenClosed() { screenOpen = false; updateScan() }

    /** Scans for beacons only while they're wanted: Bluetooth on, and the Live screen open or a service followed. */
    fun updateScan() {
        if (Prefs.liveBluetooth && (screenOpen || listening)) BleScanner.start(::onBeacon) else BleScanner.stop()
    }

    private fun dropOldBeacons(now: Long) { if (bleHosts.values.any { now - it.seenAt > 6000 }) bleHosts = bleHosts.filterValues { now - it.seenAt <= 6000 } }

    /** A sermon's date code from a beacon: given, or found by its hash among this phone's sermons. */
    // beacons arrive several times a second: remember what each code and hash came to
    private val hashed = java.util.concurrent.ConcurrentHashMap<Int, String>()
    private val titles = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun codeOf(b: Beacon): String = b.code ?: hashed.getOrPut(b.codeHash) {
        Tables.installed().firstNotNullOfOrNull { iso3 -> Tables.sermons(iso3).firstOrNull { packCode(it.dateCode) == b.codeHash }?.dateCode } ?: ""
    }

    private fun titleOf(code: String): String = if (code.isBlank()) "" else titles.getOrPut("$lang/$code") {
        (Tables.sermon(lang, code) ?: Tables.installed().firstNotNullOfOrNull { Tables.sermon(it, code) })?.title ?: code
    }

    /** On a Bluetooth thread: the sermon is looked up here, off the UI thread. */
    private val beaconSeen = java.util.concurrent.ConcurrentHashMap<String, Pair<Int, Long>>()

    private fun onBeacon(b: Beacon) {
        // the same advertisement repeats many times a second: pass it on once a second at most
        val now = System.currentTimeMillis()
        val last = beaconSeen[b.joinCode]
        if (last != null && last.first == b.seq && now - last.second < 1000) return
        beaconSeen[b.joinCode] = b.seq to now
        val code = codeOf(b)
        val title = titleOf(code)
        val s = b.state.copy(code = code, title = title)
        scope.launch {
            val now = System.currentTimeMillis()
            val h = LiveHostInfo("", 0, "Nearby service", title, code, 0, now, b.joinCode, via = VIA_BLUETOOTH)
            bleHosts = bleHosts + (b.joinCode to h)
            if (host?.joinCode == b.joinCode) accept(s, VIA_BLUETOOTH)
        }
    }

    /** The host whose four-digit live ID this is: nearby, or else (with the internet on) its room online. */
    fun byCode(code: String) = hosts.firstOrNull { it.joinCode == code }
        ?: if (Prefs.liveInternet && code.length == 4) LiveHostInfo("", 0, "Online service", "", "", 0, System.currentTimeMillis(), code, via = VIA_INTERNET) else null

    /** Takes [s] from [via] when it is newer than the last state from any transport. On the main thread. */
    private fun accept(s: LiveState, via: String) {
        val now = System.currentTimeMillis()
        heardAt[via] = now
        // hosts from before the seq field send 0 every time
        val old = via == VIA_WIFI && s.seq == 0
        if (!old && !isNewerState(lastSeq, lastSeqAt, s.seq and 0xFF, now)) return
        lastSeq = s.seq and 0xFF; lastSeqAt = now
        val prev = state
        // a beacon has no room for names; keep what Wi-Fi or the internet said, or what this phone knows
        state = if (via == VIA_BLUETOOTH) s.copy(
            title = prev?.takeIf { it.code == s.code && it.title.isNotBlank() }?.title ?: s.title,
            location = prev?.takeIf { it.code == s.code }?.location ?: "",
            hostName = prev?.hostName ?: host?.name ?: "",
            language = prev?.language ?: "",
            // resync is only two bits over Bluetooth
            resync = s.resync and 3,
        ) else s.copy(resync = s.resync and 3)
        receivedAt = now
        this.via = via
        connected = true
    }

    private fun socket(url: String, via: String, onOpen: (Boolean) -> Unit): WebSocket =
        okHttpClient.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { scope.launch { onOpen(true) } }
            override fun onMessage(webSocket: WebSocket, text: String) {
                val o = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull() ?: return
                if (o.get("t")?.asString == "state") {
                    val s = runCatching { gson.fromJson(o, LiveState::class.java) }.getOrNull() ?: return
                    scope.launch { accept(s, via) }
                }
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { scope.launch { onOpen(false) } }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { scope.launch { onOpen(false) } }
        })

    /** Opens every link to [h] the settings allow: its Wi-Fi socket when it's on this network, and its internet room. */
    fun connect(h: LiveHostInfo) {
        if (host?.joinCode != h.joinCode) { lastSeq = null; heardAt.clear(); state = null; via = null }
        host = h
        val lanHost = lanHosts.firstOrNull { it.joinCode == h.joinCode } ?: h.takeIf { it.via == VIA_WIFI && it.address.isNotBlank() }
        if (Prefs.liveWifi && lanHost != null && !lanOpen) {
            lan?.close(1000, "bye")
            lan = socket("ws://${lanHost.address}:${lanHost.port}/live", VIA_WIFI) { lanOpen = it }
        }
        if (Prefs.liveInternet && !relayOpen) {
            relay?.close(1000, "bye")
            relay = socket(liveRelayUrl(h.joinCode, host = false), VIA_INTERNET) { relayOpen = it }
        }
        updateScan()
    }

    /** Whether anything came from the host lately, over any transport (a paused host's beacon keeps repeating). */
    private fun refreshConnected(now: Long) {
        connected = lanOpen || heardAt.values.any { now - it < 7000 }
        if (via != null && now - (heardAt[via] ?: 0) > 7000) via = heardAt.maxByOrNull { it.value }?.takeIf { now - it.value < 7000 }?.key
    }

    /** Starts listening in [iso3]: loads the host's sermon in that language and follows it. */
    fun join(iso3: String) {
        lang = iso3
        listening = true
        updateScan()
        jumpNext = true
        loadedFor = null
        loop?.cancel()
        loop = scope.launch {
            var tick = 0
            while (isActive) {
                step()
                if (tick % 5 == 0) { report(); refreshConnected(System.currentTimeMillis()) }
                // reopen whichever link dropped, every two seconds
                if (tick > 0 && tick % 10 == 0) host?.let { connect(it) }
                tick++
                delay(200)
            }
        }
        Audio.liveHost = {
            val s = state
            if (!listening || !connected || s == null || s.timeline <= 0) null
            else (s.timeline + if (s.playing) ((System.currentTimeMillis() - receivedAt) / 1000.0).coerceIn(0.0, 1.0) else 0.0) to s.playing
        }
    }

    /** Another language mid-service: the new voice picks up at the same sentence. */
    fun switchLanguage(iso3: String) { lang = iso3; loadedFor = null; jumpNext = true }

    fun resync() {
        jumpNext = true
        host?.let { lan?.close(1000, "resync"); lanOpen = false; relay?.close(1000, "resync"); relayOpen = false; connect(it) }
    }

    /** Leaves the host; with [keep] the sermon stays loaded to carry on alone. */
    fun leave(keep: Boolean) {
        listening = false
        loop?.cancel()
        Audio.liveHost = null
        Audio.liveDriven = false
        lan?.close(1000, "bye"); lan = null; lanOpen = false
        relay?.close(1000, "bye"); relay = null; relayOpen = false
        connected = false
        host = null
        state = null
        via = null
        lastSeq = null
        heardAt.clear()
        updateScan()
        if (!keep) Audio.pause() else Audio.liveRate(1.0)
    }

    private fun report() {
        val name = Prefs.liveName.ifBlank { "Listener" }
        val r = ListenerReport(id, name, Tables.localName(lang), if (textOnly) "Text only" else "Auto-center", lag, !textOnly)
        val hello = gson.toJsonTree(r).asJsonObject.apply { addProperty("t", "hello") }.toString()
        val ping = """{"t":"ping","at":${System.currentTimeMillis()}}"""
        // over Bluetooth the host can't hear back; Wi-Fi and the relay carry the report
        listOfNotNull(lan.takeIf { lanOpen }, relay.takeIf { relayOpen }).forEach { it.send(hello); it.send(ping) }
    }

    private var loadedFor: String? = null
    private var jumpNext = true
    private var holding = false
    private var rate = 1.0
    private var lastSeek = 0L
    private var lastHostPlaying: Boolean? = null
    private var lastHostPos = 0.0
    private var lastHostAt = 0L
    private var lastResync = -1

    /** The host's place in this language's sentences: by its timeline place, else its sentence index, else its paragraph. */
    fun locateHost(list: List<Sentence>, s: LiveState): Pair<Int, Float> =
        (if (s.timeline > 0 && isTimed(list)) locateTime(list, s.timeline, Double.MAX_VALUE) else null)
            ?: list.indexOfFirst { it.key != null && it.key == s.sentence }.takeIf { it >= 0 }?.let { it to s.progress }
            ?: locate(list, s.paragraph, s.fraction)

    /** One sync step: the desktop listener's, with ExoPlayer. */
    private suspend fun step() {
        val s = state ?: return
        // the host's sermon in our language
        if (loadedFor != "${s.code}/$lang" && s.code.isNotBlank()) {
            loadedFor = "${s.code}/$lang"
            val sermon = Tables.sermon(lang, s.code)
            if (sermon == null) { items = emptyList(); return }
            val full = Tables.full(lang, sermon)
            items = full.sentences()
            if (!textOnly) { Audio.liveDriven = true; Audio.play(lang, full, autoplay = s.playing); lastHostPlaying = null; jumpNext = true }
            return
        }
        if (textOnly) { if (Audio.playing) Audio.pause(); return }
        if (!connected) { Audio.liveRate(1.0); return }
        if (s.playing != lastHostPlaying) { if (s.playing) Audio.resume() else Audio.pause(); lastHostPlaying = s.playing; holding = false }
        val duration = Audio.duration
        if (duration <= 0) return
        val now = System.currentTimeMillis()
        val expected = if (s.playing) (now - lastHostAt) / 1000.0 else 0.0
        val hostJumped = lastHostAt > 0 && abs((s.position - lastHostPos) - expected) > 3.0
        lastHostPos = s.position; lastHostAt = now
        val resync = lastResync >= 0 && s.resync != lastResync
        lastResync = s.resync
        if (!s.playing) return
        if (now - lastSeek < 1200 && !resync) return
        val ourTime = Audio.position
        val inFlight = ((now - receivedAt) / 1000.0).coerceIn(0.0, 1.0)
        val src = Audio.track?.source
        val same = sameRecording(s.tableLanguage, s.code, Tables.tag(lang), Audio.track?.sermon?.dateCode)
        val action = if (same) {
            val target = s.position + inFlight
            val e = target - ourTime
            lag = abs(e)
            if (jumpNext || resync || hostJumped || abs(e) > 2.0) SyncAction.Seek(target, false) else SyncAction.Play(1.0 + (e * 0.1).coerceIn(-0.05, 0.05))
        } else {
            val map = TimeMaps.get(src)
            val tl = map.toTimeline(duration)
            val (i, p) = locateHost(items, s)
            val it = items.getOrNull(i) ?: return
            val (start, end) = if (it.start != null && isTimed(items)) it.start to (it.end ?: items.drop(i + 1).firstNotNullOfOrNull { n -> n.start } ?: (it.start + .1))
            else { val sh = cumulativeShares(items); ((sh.getOrNull(i - 1) ?: 0f) * tl).toDouble() to ((sh.getOrNull(i) ?: 1f) * tl).toDouble() }
            val tlTarget = if (s.timeline > 0 && isTimed(items)) s.timeline else start + p * (end - start)
            val rStart = map.toRecording(start); val rEnd = map.toRecording(end)
            val ratio = if (s.span > .05 && rEnd - rStart > .05) (rEnd - rStart) / s.span else 1.0
            val target = map.toRecording(tlTarget) + inFlight * ratio
            lag = abs(target - ourTime)
            val cur = if (isTimed(items)) items.getOrNull(locateTime(items, map.toTimeline(ourTime), tl).first)?.start?.let(map::toRecording) ?: 0.0 else rStart
            decideSync(ourTime, target, rEnd, (1 - s.progress) * s.span, ratio, cur, jumpNext || resync || hostJumped)
        }
        jumpNext = false
        when (action) {
            is SyncAction.Hold -> if (!holding) { holding = true; Audio.pause() }
            is SyncAction.Seek -> { if (holding) { holding = false; Audio.resume() }; Audio.seek(action.to.coerceIn(0.0, duration)); lastSeek = now }
            is SyncAction.Play -> { if (holding) { holding = false; Audio.resume() }; rate += (action.rate - rate) * .67; Audio.liveRate(rate) }
        }
    }
}
