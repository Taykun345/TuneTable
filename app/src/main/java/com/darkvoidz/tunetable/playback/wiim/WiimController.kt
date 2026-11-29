package com.darkvoidz.tunetable.playback.wiim

import android.content.Context
import android.content.SharedPreferences
import com.darkvoidz.tunetable.R
import com.darkvoidz.tunetable.net.Lan
import com.darkvoidz.tunetable.playback.cast.CastController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.net.Inet4Address

/**
 * WiiM and other LinkPlay speakers on this network: which there are, and which
 * one the music is on. [CastController]'s counterpart, reporting in the same
 * [CastController.State] so the output picker shows both kinds the same way.
 *
 * Found by autodiscovery alone — there is nowhere to type an address. mDNS
 * (`_linkplay._tcp`), SSDP and the last address of every speaker seen before
 * are all tried at once, and a sweep of the subnet for open web ports follows
 * when those find nothing, which is what gets past a router that drops
 * multicast. Every candidate is confirmed by asking it for its status; the
 * `uuid` in the answer is the speaker's identity, so a new DHCP lease only
 * moves its address.
 *
 * Main thread, except where it says otherwise.
 */
object WiimController {

    @Serializable
    data class Device(val uuid: String, val name: String, val address: String, val tls: Boolean)

    /** What `getPlayerStatus` says, in the app's units. */
    data class PlayerStatus(val state: String, val positionMs: Long, val durationMs: Long, val volume: Int)

    private val _state = MutableStateFlow(CastController.State(supported = true))
    val state: StateFlow<CastController.State> = _state.asStateFlow()

    /** The speaker's own volume, 0..1. */
    private val _volume = MutableStateFlow(0.5f)
    val volume: StateFlow<Float> = _volume.asStateFlow()

    /** Set when a scan has run its course and found nothing: what to tell the listener. */
    private val _hint = MutableStateFlow<Int?>(null)
    val hint: StateFlow<Int?> = _hint.asStateFlow()

    private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
    private var prefs: SharedPreferences? = null
    private val known = LinkedHashMap<String, Device>()
    private val reachable = mutableSetOf<String>()
    private var connecting: String? = null
    private var connected: Device? = null
    private var playback: WiimPlayback? = null

    private fun init(context: Context) {
        if (prefs != null) return
        prefs = context.applicationContext.getSharedPreferences("wiim", Context.MODE_PRIVATE).also { p ->
            runCatching { Json.decodeFromString<List<Device>>(p.getString(KEY_DEVICES, null) ?: "[]") }
                .getOrDefault(emptyList())
                .forEach { known[it.uuid] = it }
        }
    }

    fun attach(target: WiimPlayback, context: Context) {
        init(context)
        playback = target
    }

    fun detach(target: WiimPlayback) {
        if (playback === target) playback = null
    }

    /** Looks for speakers until the returned function is called — while the picker is open. */
    fun discover(context: Context): () -> Unit {
        init(context)
        val job = scope.launch { scan() }
        return { job.cancel() }
    }

    private suspend fun scan(): Unit = Lan.withMulticast<Unit> {
        _hint.value = null
        // Whatever was here last time has to answer again to be listed.
        reachable.clear()
        publish()
        coroutineScope {
            val candidates = Channel<String>(Channel.UNLIMITED)
            launch(Dispatchers.IO) {
                val asked = mutableSetOf<String>()
                for (address in candidates) {
                    if (asked.add(address)) launch { probe(address)?.let { withContext(Dispatchers.Main) { found(it) } } }
                }
            }
            known.values.forEach { candidates.trySend(it.address) }
            launch {
                // IPv4 only: the relay is on this phone's IPv4 address and lets in the speaker's alone.
                Lan.browse("_linkplay._tcp").collect { (_, address) ->
                    if (address is Inet4Address) address.hostAddress?.let(candidates::trySend)
                }
            }
            launch {
                while (true) {
                    Lan.ssdp("urn:schemas-upnp-org:device:MediaRenderer:1").forEach(candidates::trySend)
                    delay(5_000)
                }
            }
            delay(4_000)
            if (reachable.isEmpty()) Lan.sweep(listOf(443, 80)).forEach(candidates::trySend)
            delay(3_000)
            if (reachable.isEmpty()) {
                _hint.value = if (withContext(Dispatchers.IO) { Lan.link() } == null) R.string.lan_no_wifi else R.string.lan_nothing_found
            }
            awaitCancellation()
        }
    }

    private fun found(device: Device) {
        _hint.value = null
        reachable += device.uuid
        if (known[device.uuid] != device) {
            known[device.uuid] = device
            prefs?.edit()?.putString(KEY_DEVICES, Json.encodeToString(known.values.toList()))?.apply()
        }
        publish()
    }

    fun connect(uuid: String) {
        val device = known[uuid] ?: return
        val target = playback ?: return
        if (connected?.uuid == uuid) return
        connecting = uuid
        publish()
        target.start(device)
    }

    /** Ends the session; [resumeHere] carries on playing on the phone. */
    fun disconnect(resumeHere: Boolean) {
        playback?.stop(resumeHere)
    }

    fun setVolume(level: Float) {
        _volume.value = level.coerceIn(0f, 1f)
        playback?.setVolume(_volume.value)
    }

    internal fun onVolume(level: Float) {
        _volume.value = level
    }

    /** From [WiimPlayback]: the session began (a device), failed or ended (null). */
    internal fun onSession(device: Device?) {
        connecting = null
        connected = device
        publish()
    }

    private fun publish() {
        _state.value = CastController.State(
            supported = true,
            devices = known.values.filter { it.uuid in reachable || it.uuid == connected?.uuid }
                .map { CastController.Device(it.uuid, it.name, it.uuid == connecting, it.uuid == connected?.uuid) }
                .sortedBy { it.name.lowercase() },
            connectedName = connected?.name,
            connecting = connecting != null,
        )
    }

    // ---- The LinkPlay HTTP API ----------------------------------------------

    /**
     * Whether [address] is a LinkPlay speaker, and how to talk to it: HTTPS on
     * 443 (current firmware), else plain HTTP on 80 (older units, the original
     * Mini among them); `getStatusEx`, else the older `getStatus`. IO thread.
     */
    internal fun probe(address: String): Device? {
        for (tls in listOf(true, false)) {
            for (command in listOf("getStatusEx", "getStatus")) {
                val body = runCatching { Lan.get(address, if (tls) 443 else 80, "/httpapi.asp?command=$command", tls, 1_500).body }
                    .getOrNull() ?: break
                parseStatus(body)?.let { (uuid, name) -> return Device(uuid, name, address, tls) }
            }
        }
        return null
    }

    /** One httpapi command, or null when the speaker did not answer. IO thread. */
    internal fun command(device: Device, command: String): String? = runCatching {
        Lan.get(device.address, if (device.tls) 443 else 80, "/httpapi.asp?command=$command", device.tls).body
    }.getOrNull()

    /** (uuid, name) from a status reply, or null when it is not a LinkPlay device's. */
    internal fun parseStatus(body: String): Pair<String, String>? {
        val json = jsonOf(body) ?: return null
        val uuid = json.text("uuid")?.takeIf { it.isNotBlank() } ?: return null
        if (listOf("project", "firmware", "hardware").none { json.text(it) != null }) return null
        return uuid to (json.text("DeviceName") ?: json.text("ssid") ?: "WiiM")
    }

    internal fun parsePlayer(body: String): PlayerStatus? {
        val json = jsonOf(body) ?: return null
        return PlayerStatus(
            state = json.text("status") ?: return null,
            positionMs = json.text("curpos")?.toLongOrNull() ?: 0L,
            durationMs = json.text("totlen")?.toLongOrNull() ?: 0L,
            volume = json.text("vol")?.toIntOrNull() ?: -1,
        )
    }

    private fun jsonOf(body: String): JsonObject? = runCatching { Json.parseToJsonElement(body.trim()).jsonObject }.getOrNull()

    private fun JsonObject.text(key: String): String? = (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull

    private const val KEY_DEVICES = "devices"
}
