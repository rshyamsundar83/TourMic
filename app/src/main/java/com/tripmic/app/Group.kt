package com.tripmic.app

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.sqrt

/** G.711 mu-law: 16-bit -> 8-bit, so each singer needs only about 400 kbit/s on Wi-Fi. */
object Ulaw {
    private const val BIAS = 0x84
    private const val CLIP = 32635

    fun enc(pcm: Int): Byte {
        var s = pcm
        val sign = if (s < 0) { s = -s; 0x80 } else 0
        if (s > CLIP) s = CLIP
        s += BIAS
        var exp = 7
        var mask = 0x4000
        while (exp > 0 && (s and mask) == 0) { exp--; mask = mask shr 1 }
        val mant = (s shr (exp + 3)) and 0x0F
        return (sign or (exp shl 4) or mant).inv().toByte()
    }

    fun dec(b: Byte): Int {
        val u = b.toInt().inv() and 0xFF
        val exp = (u shr 4) and 7
        val mant = u and 0x0F
        val s = (((mant shl 3) + BIAS) shl exp) - BIAS
        return if ((u and 0x80) != 0) -s else s
    }
}

fun localIps(): List<String> = try {
    NetworkInterface.getNetworkInterfaces().toList().flatMap { ni ->
        ni.inetAddresses.toList().filter { !it.isLoopbackAddress && it.isSiteLocalAddress && it.hostAddress?.contains(':') == false }
            .mapNotNull { it.hostAddress }
    }
} catch (e: Exception) { emptyList() }

class RemoteSinger(val id: Int, var name: String, val ip: String, val out: BufferedWriter) {
    val ring = FloatArray(1 shl 15)
    @Volatile var wr = 0L
    @Volatile var rd = 0L
    @Volatile var started = false
    @Volatile var gainPct = 100
    @Volatile var muted = false
    @Volatile var level = 0f
    @Volatile var lastSeq = -1
    @Volatile var recv = 0
    @Volatile var lost = 0
    @Volatile var lossPct = 0
    @Volatile var reverbPct = 0
    @Volatile var bass = 0
    @Volatile var treble = 0
    @Volatile var rGain = 0        // remote mic settings chosen by the host (0 / -1 = singer's own)
    @Volatile var rLoud = -1
    @Volatile var rNoise = -1
    val hp = Biquad().also { it.highpass(48000, 100.0) }
    val lo = Biquad()
    val hi = Biquad()
    val rev = Reverb()
    var curGain = 1f
    var tmp = FloatArray(1024)
    var rms = 0f
}

data class SingerUi(val id: Int, val name: String, val level: Float, val gainPct: Int, val muted: Boolean, val loss: Int, val solo: Boolean,
    val reverb: Int = 0, val bass: Int = 0, val treble: Int = 0, val rGain: Int = 0, val rLoud: Int = -1, val rNoise: Int = -1)

/** The phone that is connected to the speaker: mixes every guest singer into the sound. */
object GroupHost {
    const val TCP_PORT = 47800
    const val UDP_PORT = 47801
    private const val MASK = (1 shl 15) - 1

    val running = MutableStateFlow(false)
    val singers = MutableStateFlow<List<SingerUi>>(emptyList())
    val address = MutableStateFlow("")
    @Volatile var pin = "0000"
    @Volatile var autoMix = true
    @Volatile var locked = false          // no new guests can join
    @Volatile var stage = false           // only the called singer is heard
    @Volatile var masterPct = 100         // volume of all guests together
    @Volatile private var soloId = 0
    val reaction = MutableStateFlow("")
    private var lastApplause = 0L

    private val map = ConcurrentHashMap<Int, RemoteSinger>()
    private var server: ServerSocket? = null
    private var udp: DatagramSocket? = null
    private var nsd: NsdManager? = null
    private var nsdListener: NsdManager.RegistrationListener? = null
    private val main by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var curTitle = ""
    @Volatile private var curLyrics = ""
    private var nextId = 1
    private var mix = FloatArray(1024)

    fun start(ctx: Context, pinCode: String) {
        if (running.value) return
        pin = pinCode
        running.value = true
        address.value = localIps().joinToString("  ").ifEmpty { "?" } + "   PIN $pinCode"
        Thread {
            try {
                val ss = ServerSocket(TCP_PORT); server = ss
                while (running.value) { val s = ss.accept(); Thread { client(s) }.start() }
            } catch (e: Exception) { }
        }.start()
        Thread {
            try {
                val ds = DatagramSocket(UDP_PORT); udp = ds
                val buf = ByteArray(1500)
                val p = DatagramPacket(buf, buf.size)
                while (running.value) { ds.receive(p); audio(buf, p.length, p.address.hostAddress ?: "") }
            } catch (e: Exception) { }
        }.start()
        try {
            val m = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
            val info = NsdServiceInfo().apply { serviceName = "TripMic-" + Build.MODEL.replace(' ', '_'); serviceType = "_tripmic._tcp."; port = TCP_PORT }
            val l = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(i: NsdServiceInfo) {}
                override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) {}
                override fun onServiceUnregistered(i: NsdServiceInfo) {}
                override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
            }
            m.registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
            nsd = m; nsdListener = l
        } catch (e: Exception) { }
    }

    fun stop() {
        running.value = false
        runCatching { server?.close() }; runCatching { udp?.close() }
        runCatching { nsdListener?.let { nsd?.unregisterService(it) } }
        for (s in map.values) runCatching { s.out.close() }
        map.clear(); singers.value = emptyList()
        server = null; udp = null; nsd = null; nsdListener = null
    }

    private fun refresh() {
        singers.value = map.values.sortedBy { it.id }.map { SingerUi(it.id, it.name, it.level, it.gainPct, it.muted, it.lossPct, soloId == it.id, it.reverbPct, it.bass, it.treble, it.rGain, it.rLoud, it.rNoise) }
    }

    private fun send(s: RemoteSinger, j: JSONObject) {
        try { synchronized(s.out) { s.out.write(j.toString()); s.out.write("\n"); s.out.flush() } } catch (e: Exception) { }
    }

    private fun client(sock: Socket) {
        var me: RemoteSinger? = null
        try {
            sock.tcpNoDelay = true
            val rd = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
            val wr = BufferedWriter(OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8))
            val hello = JSONObject(rd.readLine() ?: return)
            if (hello.optString("t") != "hello" || hello.optString("pin") != pin || locked) {
                wr.write("{\"t\":\"deny\"}\n"); wr.flush(); sock.close(); return
            }
            val id = synchronized(this) { nextId++ and 0xFF }.let { if (it == 0) 1 else it }
            val s = RemoteSinger(id, hello.optString("name", "Singer").take(24), sock.inetAddress.hostAddress ?: "", wr)
            me = s; map[id] = s
            send(s, JSONObject().put("t", "welcome").put("id", id).put("udp", UDP_PORT))
            if (curTitle.isNotEmpty()) send(s, JSONObject().put("t", "lyrics").put("title", curTitle).put("text", curLyrics))
            refresh()
            while (true) {
                val line = rd.readLine() ?: break
                val j = JSONObject(line)
                when (j.optString("t")) {
                    "request" -> {
                        val song = j.optString("song"); val who = s.name
                        main.post { SingerQueue.items.add(SingerQueue.Entry(who, song)) }
                    }
                    "ping" -> send(s, JSONObject().put("t", "pong").put("ts", j.optLong("ts")))
                    "react" -> {
                        val e = j.optString("e")
                        reaction.value = s.name + " " + e
                        val now = System.currentTimeMillis()
                        if (e == "\uD83D\uDC4F" && now - lastApplause > 3000) { lastApplause = now; Chime.applause() }
                    }
                }
            }
        } catch (e: Exception) {
        } finally {
            me?.let { map.remove(it.id); refresh() }
            runCatching { sock.close() }
        }
    }

    private fun audio(b: ByteArray, len: Int, ip: String) {
        if (len < 6 || b[0] != 'T'.code.toByte() || b[1] != 'M'.code.toByte()) return
        val s = map[b[2].toInt() and 0xFF] ?: return
        if (s.ip != ip) return
        val seq = ((b[3].toInt() and 0xFF) shl 8) or (b[4].toInt() and 0xFF)
        if (s.lastSeq >= 0) { val gap = (seq - s.lastSeq - 1) and 0xFFFF; if (gap in 1..50) s.lost += gap }
        s.lastSeq = seq; s.recv++
        if (s.recv + s.lost >= 200) { s.lossPct = s.lost * 100 / (s.recv + s.lost); s.recv = 0; s.lost = 0 }
        if (s.muted) return
        var w = s.wr
        for (i in 5 until len) { s.ring[(w and MASK.toLong()).toInt()] = Ulaw.dec(b[i]) / 32768f; w++ }
        s.wr = w
    }

    /** Called on the audio thread: adds every singer to [out]. */
    fun mixInto(out: ShortArray, n: Int) {
        if (map.isEmpty()) return
        if (mix.size < n) mix = FloatArray(n)
        java.util.Arrays.fill(mix, 0, n, 0f)
        var maxRms = 0f
        for (s in map.values) {
            if (s.tmp.size < n) s.tmp = FloatArray(n)
            var avail = s.wr - s.rd
            if (avail > 12000) { s.rd = s.wr - 2400; avail = 2400 }
            if (!s.started && avail >= 1920) s.started = true
            if (s.started && avail < n) s.started = false
            var e = 0f
            if (s.started) {
                var r = s.rd
                for (i in 0 until n) { val v = s.ring[(r and MASK.toLong()).toInt()]; s.tmp[i] = v; e += v * v; r++ }
                s.rd = r
                s.rms = sqrt(e / n)
            } else { java.util.Arrays.fill(s.tmp, 0, n, 0f); s.rms = 0f }
            s.level = max(s.rms * 4f, s.level * 0.9f).coerceAtMost(1f)
            maxRms = max(maxRms, s.rms)
        }
        for (s in map.values) {
            var target = if (s.muted || (soloId != 0 && s.id != soloId)) 0f else s.gainPct / 100f * masterPct / 100f
            if (autoMix && maxRms > 0.01f && s.rms < 0.25f * maxRms) target *= 0.3f
            s.curGain += (target - s.curGain) * 0.2f
            val g = s.curGain
            val tone = s.bass != 0 || s.treble != 0
            for (i in 0 until n) {
                var v = s.hp.process(s.tmp[i])
                if (s.bass != 0) v = s.lo.process(v)
                if (s.treble != 0) v = s.hi.process(v)
                if (s.reverbPct > 0) v += s.rev.process(v) * s.reverbPct / 100f * 1.5f
                mix[i] += v * g
            }
        }
        for (i in 0 until n) out[i] = (softLimit(out[i] / 32768f + mix[i]) * 32767f).toInt().coerceIn(-32768, 32767).toShort()
    }

    /** Called about 4 times a second: tells every guest what is playing, so lyrics follow on their phones. */
    fun pushState(info: PlayerBridge.Info?, lyrics: String) {
        if (map.isEmpty()) { refresh(); return }
        val title = info?.title ?: ""
        if (title != curTitle || lyrics != curLyrics) {
            curTitle = title; curLyrics = lyrics
            val j = JSONObject().put("t", "lyrics").put("title", title).put("text", lyrics)
            for (s in map.values) send(s, j)
        }
        val st = JSONObject().put("t", "state").put("title", title).put("artist", info?.artist ?: "")
            .put("pos", info?.posMs ?: 0L).put("playing", info?.playing ?: false)
        for (s in map.values) send(s, st)
        refresh()
    }

    /** Sound of one singer, shaped by the host. */
    fun setTone(id: Int, reverb: Int, bass: Int, treble: Int) {
        map[id]?.let {
            it.reverbPct = reverb
            if (it.bass != bass) { it.bass = bass; it.lo.peaking(48000, 120.0, 0.8, bass.toDouble()) }
            if (it.treble != treble) { it.treble = treble; it.hi.peaking(48000, 6000.0, 0.8, treble.toDouble()) }
        }
        refresh()
    }

    /** The host changes the microphone settings on a guest's phone: sensitivity %, loudness 0..3, noise 0 off / 1 normal / 2 AI (-1 = leave as the guest has it). */
    fun setRemote(id: Int, gain: Int, loud: Int, noise: Int) {
        val s = map[id] ?: return
        s.rGain = gain; s.rLoud = loud; s.rNoise = noise
        send(s, JSONObject().put("t", "cfg").put("gain", gain).put("loud", loud).put("noise", noise))
        refresh()
    }

    fun message(text: String) { val j = JSONObject().put("t", "msg").put("text", text); for (s in map.values) send(s, j) }
    fun setGain(id: Int, pct: Int) { map[id]?.gainPct = pct; refresh() }
    fun setMuted(id: Int, m: Boolean) {
        map[id]?.let { it.muted = m; send(it, JSONObject().put("t", "mute").put("on", m)) }
        refresh()
    }
    /** Only this singer is heard (tap again to hear everyone). */
    fun solo(id: Int) { soloId = if (soloId == id) 0 else id; refresh() }
    fun soloByName(name: String): Boolean {
        val s = map.values.firstOrNull { it.name.equals(name.trim(), true) }
        return if (s != null) { soloId = s.id; refresh(); true } else false
    }
    fun clearSolo() { soloId = 0; refresh() }
    fun muteAll(m: Boolean) { for (s in map.values) setMuted(s.id, m) }

    /** The link inside the QR code: tripmic://join?host=...&pin=... */
    fun joinLink(): String {
        val ips = localIps()
        val ip = ips.firstOrNull { it.startsWith("192.168.") } ?: ips.firstOrNull() ?: ""
        return "tripmic://join?host=$ip&pin=$pin"
    }

    fun kick(id: Int) { map[id]?.let { runCatching { it.out.close() } } }
}

/** A guest phone: sends its microphone to the host and shows the host's lyrics. */
object GroupGuest {
    val status = MutableStateFlow("idle")       // idle, connecting, connected, denied, lost
    val title = MutableStateFlow("")
    val artist = MutableStateFlow("")
    val playing = MutableStateFlow(false)
    val lyrics = MutableStateFlow("")
    val hostMsg = MutableStateFlow("")
    val hostMuted = MutableStateFlow(false)
    val rtt = MutableStateFlow(0)
    val hostControls = MutableStateFlow(false)
    @Volatile var remoteGain = 0
    @Volatile var remoteLoud = -1
    @Volatile var remoteNoise = -1
    @Volatile private var wantConn = false
    @Volatile private var lastHost = ""
    @Volatile private var lastName = ""
    @Volatile private var lastPin = ""
    @Volatile private var retries = 0
    @Volatile private var posMs = 0L
    @Volatile private var posAt = 0L
    @Volatile private var sock: Socket? = null
    @Volatile private var writer: BufferedWriter? = null
    @Volatile private var udp: DatagramSocket? = null
    @Volatile private var hostAddr: InetAddress? = null
    @Volatile private var udpPort = GroupHost.UDP_PORT
    @Volatile private var myId = 0
    private var seq = 0
    private val pkt = ByteArray(5 + 480)

    fun position(): Long = if (playing.value) posMs + (System.currentTimeMillis() - posAt) else posMs

    fun wantsConnection() = wantConn

    /** After a dropped connection: try again (about every 3 s, up to 40 times). */
    fun retry(onConnected: () -> Unit) {
        if (!wantConn || status.value != "lost" || retries >= 40) { if (retries >= 40) wantConn = false; return }
        retries++
        connect(lastHost, lastName, lastPin, true, onConnected)
    }

    fun connect(host: String, name: String, pin: String, retrying: Boolean = false, onConnected: () -> Unit) {
        if (status.value == "connecting" || status.value == "connected") return
        wantConn = true; lastHost = host; lastName = name; lastPin = pin
        if (!retrying) retries = 0
        status.value = "connecting"
        Thread {
            try {
                val s = Socket(); s.connect(InetSocketAddress(host, GroupHost.TCP_PORT), 6000); s.tcpNoDelay = true
                sock = s
                val rd = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                val wr = BufferedWriter(OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8))
                writer = wr
                wr.write(JSONObject().put("t", "hello").put("name", name).put("pin", pin).toString() + "\n"); wr.flush()
                val first = JSONObject(rd.readLine() ?: throw Exception("closed"))
                if (first.optString("t") != "welcome") { status.value = "denied"; wantConn = false; s.close(); return@Thread }
                myId = first.optInt("id"); udpPort = first.optInt("udp", GroupHost.UDP_PORT)
                hostAddr = InetAddress.getByName(host); udp = DatagramSocket()
                status.value = "connected"
                retries = 0
                Thread {
                    while (status.value == "connected" && sock === s) {
                        send(JSONObject().put("t", "ping").put("ts", System.nanoTime()))
                        try { Thread.sleep(2000) } catch (e: Exception) { }
                    }
                }.start()
                onConnected()
                while (true) {
                    val j = JSONObject(rd.readLine() ?: break)
                    when (j.optString("t")) {
                        "state" -> {
                            title.value = j.optString("title"); artist.value = j.optString("artist")
                            posMs = j.optLong("pos"); posAt = System.currentTimeMillis(); playing.value = j.optBoolean("playing")
                        }
                        "lyrics" -> lyrics.value = j.optString("text")
                        "msg" -> hostMsg.value = j.optString("text")
                        "mute" -> hostMuted.value = j.optBoolean("on")
                        "cfg" -> {
                            remoteGain = j.optInt("gain", 0); remoteLoud = j.optInt("loud", -1); remoteNoise = j.optInt("noise", -1)
                            hostControls.value = remoteGain > 0 || remoteLoud >= 0 || remoteNoise >= 0
                        }
                        "pong" -> rtt.value = ((System.nanoTime() - j.optLong("ts")) / 1_000_000L).toInt().coerceIn(0, 9999)
                    }
                }
                if (status.value == "connected") status.value = "lost"
            } catch (e: Exception) {
                if (retrying) { try { Thread.sleep(3000) } catch (x: Exception) { }; status.value = "lost" }
                else if (status.value != "denied") {
                    if (status.value != "connected") wantConn = false
                    status.value = if (status.value == "connected") "lost" else "idle"
                }
            } finally { closeAll() }
        }.start()
    }

    private fun closeAll() {
        runCatching { sock?.close() }; runCatching { udp?.close() }
        sock = null; udp = null; writer = null
    }

    private fun send(j: JSONObject) {
        val w = writer ?: return
        try { synchronized(w) { w.write(j.toString()); w.write("\n"); w.flush() } } catch (e: Exception) { }
    }

    fun react(emoji: String) { Thread { send(JSONObject().put("t", "react").put("e", emoji)) }.start() }

    fun disconnect() { wantConn = false; status.value = "idle"; closeAll(); lyrics.value = ""; title.value = "" }

    fun sendRequest(song: String) {
        val w = writer ?: return
        Thread { try { synchronized(w) { w.write(JSONObject().put("t", "request").put("song", song).toString() + "\n"); w.flush() } } catch (e: Exception) { } }.start()
    }

    /** 480 samples (10 ms at 48 kHz). */
    fun sendAudio(frame: ShortArray) {
        val u = udp ?: return
        val a = hostAddr ?: return
        pkt[0] = 'T'.code.toByte(); pkt[1] = 'M'.code.toByte(); pkt[2] = myId.toByte()
        pkt[3] = (seq shr 8).toByte(); pkt[4] = seq.toByte(); seq = (seq + 1) and 0xFFFF
        for (i in 0 until 480) pkt[5 + i] = Ulaw.enc(frame[i].toInt())
        try { u.send(DatagramPacket(pkt, pkt.size, a, udpPort)) } catch (e: Exception) { }
    }
}

/** Finds hosts on the same Wi-Fi / hotspot (no internet needed). */
class HostFinder(private val ctx: Context, private val onList: (List<Pair<String, String>>) -> Unit) {
    private val found = ConcurrentHashMap<String, String>()
    private val nsd = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val main = Handler(Looper.getMainLooper())
    private val listener = object : NsdManager.DiscoveryListener {
        override fun onStartDiscoveryFailed(t: String, e: Int) {}
        override fun onStopDiscoveryFailed(t: String, e: Int) {}
        override fun onDiscoveryStarted(t: String) {}
        override fun onDiscoveryStopped(t: String) {}
        override fun onServiceFound(i: NsdServiceInfo) {
            @Suppress("DEPRECATION")
            nsd.resolveService(i, object : NsdManager.ResolveListener {
                override fun onResolveFailed(s: NsdServiceInfo, e: Int) {}
                override fun onServiceResolved(s: NsdServiceInfo) {
                    val ip = s.host?.hostAddress ?: return
                    found[s.serviceName] = ip
                    main.post { onList(found.entries.map { it.key to it.value }) }
                }
            })
        }
        override fun onServiceLost(i: NsdServiceInfo) { found.remove(i.serviceName); main.post { onList(found.entries.map { it.key to it.value }) } }
    }
    fun start() { try { nsd.discoverServices("_tripmic._tcp.", NsdManager.PROTOCOL_DNS_SD, listener) } catch (e: Exception) { } }
    fun stop() { runCatching { nsd.stopServiceDiscovery(listener) } }
}
