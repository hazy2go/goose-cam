package com.hazy.puppycam.viewer

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import com.hazy.puppycam.App
import com.hazy.puppycam.net.CamState
import com.hazy.puppycam.net.Clip
import com.hazy.puppycam.net.Event
import com.hazy.puppycam.net.Link
import com.hazy.puppycam.net.bool
import com.hazy.puppycam.net.child
import com.hazy.puppycam.net.json
import com.hazy.puppycam.net.num
import com.hazy.puppycam.net.obj
import com.hazy.puppycam.net.str
import com.hazy.puppycam.rtc.PeerEvents
import com.hazy.puppycam.rtc.Rtc
import com.hazy.puppycam.rtc.answer
import com.hazy.puppycam.rtc.setLocal
import com.hazy.puppycam.rtc.setRemote
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.PeerConnection
import org.webrtc.RtpTransceiver
import org.webrtc.SessionDescription
import org.webrtc.VideoTrack
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer

enum class Call { IDLE, CONNECTING, LIVE, RETRYING }
data class Download(val id: String, val part: Float)

/** Everything the phone knows about the camera. One instance for the whole app; main thread only. */
object Viewer {
    private val ctx: Context get() = App.it
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var rtc: Rtc? = null

    val online = MutableStateFlow(false)
    val cameraOnline = MutableStateFlow(false)
    val known = MutableStateFlow(false)
    val state = MutableStateFlow<CamState?>(null)
    val call = MutableStateFlow(Call.IDLE)
    val video = MutableStateFlow<VideoTrack?>(null)
    val clips = MutableStateFlow<List<Clip>>(emptyList())
    val clipsLoaded = MutableStateFlow(false)
    val moreClips = MutableStateFlow(false)
    val events = MutableStateFlow<List<Event>>(emptyList())
    val level = MutableStateFlow(0)
    /** The last minute of loudness, newest last, five a second. */
    val history = MutableStateFlow(IntArray(0))
    val muted = MutableStateFlow(false)
    val talking = MutableStateFlow(false)
    val download = MutableStateFlow<Download?>(null)
    val toasts = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val signedOut = MutableStateFlow(0)
    /** When this phone last knew the camera to be online, if it does. */
    val cameraSeen = MutableStateFlow<Long?>(null)
    val isLive get() = call.value == Call.LIVE

    private val link by lazy {
        Link(ctx, App.it.account, "viewer", scope, ::onMessage) { code -> if (code == 4001) { App.it.account.forget(); stop(); signedOut.value++ } }
    }
    private var pc: PeerConnection? = null
    private var wantLive = false
    private var dataOnly = false
    private var sender: RtpTransceiver? = null
    private var myVoice: AudioTrack? = null
    private var remoteAudio: AudioTrack? = null
    private var files: DataChannel? = null
    private val early = ArrayList<IceCandidate>()
    private var retry: Job? = null
    private var tries = 0
    private var visible = false
    private var closing: Job? = null
    private var lastPatch = 0L
    /** The camera's id for the offer being answered; its other signalling is stale. */
    private var callId: String? = null
    private var lease: Job? = null
    private val focus by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()).build()
    }

    fun egl() = (rtc ?: Rtc(ctx).also { rtc = it }).egl.eglBaseContext

    init { scope.launch { link.connected.collect { online.value = it; if (it) greet() else if (call.value != Call.LIVE) cameraOnline.value = false } } }

    /** The app came on screen. */
    fun show() {
        visible = true; closing?.cancel()
        link.start(); if (link.connected.value) greet()
    }
    /** The app left the screen (and is not in picture-in-picture): let the tablet's camera go to sleep. */
    fun hide() {
        visible = false; talk(false)
        closing = scope.launch { delay(1500); hangUp(); call.value = Call.IDLE; link.stop(); history.value = IntArray(0) }
    }
    private fun greet() {
        link.send("t" to "levels", "on" to true)
        link.send("t" to "clips")
        scope.launch { runCatching { events.value = App.it.account.events() } }
        if (wantLive && call.value != Call.LIVE) watch()
    }

    fun watch() {
        if (state.value?.paused == true) { stop(); return }
        wantLive = true
        if (!link.connected.value || !cameraOnline.value) { call.value = if (known.value && !cameraOnline.value) Call.IDLE else Call.CONNECTING; return }
        hangUp(false); dataOnly = false
        call.value = if (tries > 0) Call.RETRYING else Call.CONNECTING
        link.send("t" to "watch", "media" to true)
        retryIn(12_000)
    }
    fun stop() { wantLive = false; tries = 0; hangUp(); call.value = Call.IDLE }

    private fun retryIn(ms: Long) {
        retry?.cancel()
        retry = scope.launch { delay(ms); if (wantLive && visible) { tries++; call.value = Call.RETRYING; watch() } }
    }
    private fun hangUp(tell: Boolean = true) {
        retry?.cancel()
        if (talking.value) talk(false)
        val p = pc; pc = null
        video.value = null; remoteAudio = null; sender = null; files?.unregisterObserver(); files = null; early.clear()
        waiting?.let { failDownload() }
        // The tablet forgets our sound meter along with the call; ask for it again.
        if (p != null) { if (tell) { link.send("t" to "leave"); if (visible) link.send("t" to "levels", "on" to true) }; p.dispose() }
        myVoice?.dispose(); myVoice = null
        ctx.getSystemService(AudioManager::class.java).abandonAudioFocusRequest(focus)
    }

    private suspend fun accept(sdp: String, c: String?) {
        val r = rtc ?: Rtc(ctx).also { rtc = it }
        val ice = App.it.account.iceServers()
        // A newer offer arrived while we waited: that one wins, and this one must not touch its connection.
        if (c != callId) return
        pc?.dispose(); pc = null
        lateinit var self: PeerConnection
        self = r.factory.createPeerConnection(r.config(ice), object : PeerEvents() {
            override fun onIceCandidate(cand: IceCandidate) { scope.launch { link.send("t" to "ice", "call" to c, "candidate" to obj("candidate" to cand.sdp, "sdpMid" to cand.sdpMid, "sdpMLineIndex" to cand.sdpMLineIndex)) } }
            override fun onConnectionChange(s: PeerConnection.PeerConnectionState) { scope.launch { if (pc === self) connection(s) } }
            override fun onDataChannel(d: DataChannel) { scope.launch { if (pc === self) openFiles(d) } }
        }) ?: return
        pc = self
        self.setRemote(SessionDescription(SessionDescription.Type.OFFER, sdp))
        if (pc !== self) return
        for (t in self.transceivers) when (val track = t.receiver.track()) {
            is VideoTrack -> video.value = track
            is AudioTrack -> { remoteAudio = track; sender = t; t.direction = RtpTransceiver.RtpTransceiverDirection.SEND_RECV; volume() }
        }
        val a = self.answer()
        if (pc !== self) return
        self.setLocal(a)
        link.send("t" to "answer", "call" to c, "sdp" to a.description)
        early.forEach(self::addIceCandidate); early.clear()
    }

    private fun connection(s: PeerConnection.PeerConnectionState) {
        when (s) {
            PeerConnection.PeerConnectionState.CONNECTED -> {
                retry?.cancel(); tries = 0
                if (!dataOnly) { call.value = Call.LIVE; if (!muted.value) ctx.getSystemService(AudioManager::class.java).requestAudioFocus(focus) }
            }
            PeerConnection.PeerConnectionState.DISCONNECTED -> if (wantLive) { call.value = Call.RETRYING; retryIn(5000) }
            PeerConnection.PeerConnectionState.FAILED -> if (wantLive) { tries++; call.value = Call.RETRYING; retryIn(minOf(1000L * tries, 10_000)) } else hangUp()
            else -> {}
        }
    }

    // ---- sound
    fun mute(on: Boolean) {
        muted.value = on; volume()
        val am = ctx.getSystemService(AudioManager::class.java)
        if (on) am.abandonAudioFocusRequest(focus) else if (isLive) am.requestAudioFocus(focus)
    }
    private fun volume() { remoteAudio?.let { it.setEnabled(!muted.value); it.setVolume(if (talking.value) 0.0 else 1.0) } }

    /** The phone's microphone is only opened while talking. Needs the microphone permission. */
    fun talk(on: Boolean) {
        if (on == talking.value) return
        val s = sender
        if (on && (s == null || !isLive)) return
        // The tablet only opens its speaker once it knows; without the server it never would.
        if (on && !link.send("t" to "talk", "on" to true)) { toasts.tryEmit("No connection to the server right now, so talking does not work. Try again in a moment."); return }
        if (!on) link.send("t" to "talk", "on" to false)
        talking.value = on
        // A lease: the tablet stops listening 5 s after the last renewal, so a lost "off" cannot leave the speaker open.
        lease?.cancel()
        lease = if (on) scope.launch { while (true) { delay(2000); link.send("t" to "talk", "on" to true) } } else null
        runCatching {
            if (on) {
                val r = rtc!!
                val v = myVoice ?: r.factory.createAudioTrack("me", r.factory.createAudioSource(r.audioConstraints())).also { myVoice = it }
                s!!.sender.setTrack(v, false)
            } else s?.sender?.setTrack(null, false)
        }.onFailure { Log.w("PuppyCam", "talk", it) }
        volume()
    }

    // ---- control
    fun set(vararg p: Pair<String, Any?>) {
        lastPatch = SystemClock.elapsedRealtime()
        val patch = obj(*p)
        link.send("t" to "set", "patch" to patch)
        // Show it at once; the tablet confirms a moment later.
        state.value = state.value?.let { st ->
            fun merge(o: JsonObject) = JsonObject(o + patch.filterKeys { it in o })
            runCatching {
                val o = json.encodeToJsonElement(CamState.serializer(), st).jsonObject
                json.decodeFromJsonElement<CamState>(JsonObject(o + mapOf("cam" to merge(o.child("cam")!!), "s" to merge(o.child("s")!!))))
            }.getOrDefault(st)
        }
    }
    fun command(name: String, vararg p: Pair<String, Any?>) { link.send(obj("t" to "cmd", "name" to name, *p)) }
    /** Camera and microphone off for everyone; 0 minutes means until someone resumes. */
    fun pause(minutes: Int) { stop(); command("pause", "minutes" to minutes) }
    fun resume() = command("resume")
    fun loadMoreClips() { clips.value.lastOrNull()?.let { link.send("t" to "clips", "before" to it.at) } }
    fun delete(id: String) { command("delete", "clip" to id); clips.value = clips.value.filter { it.id != id }; cached(id).delete() }
    fun clearEvents() { events.value = emptyList(); scope.launch { runCatching { App.it.account.call("DELETE", "/api/events") } } }

    private fun decodeState(o: JsonObject) = runCatching { json.decodeFromJsonElement<CamState>(o) }.getOrNull()
    private fun onMessage(m: JsonObject) {
        when (m.str("t")) {
            "hello" -> {
                known.value = true
                m.num("cameraSeen")?.toLong()?.takeIf { it > 0 }?.let { cameraSeen.value = it }
                (m["state"] as? JsonObject)?.let { state.value = decodeState(it) }
                camId = m.str("cam")
                camera(m.bool("cameraOnline") == true)
            }
            "presence" -> camera(m.bool("cameraOnline") == true, m.str("cam"))
            "state" -> m.child("state")?.let { o ->
                // Ignore echoes while a slider is still moving, so it does not jump back.
                // The server drops level requests during a pause; ask again once it ends.
                if (state.value?.paused == true && decodeState(o)?.paused == false) link.send("t" to "levels", "on" to true)
                if (SystemClock.elapsedRealtime() - lastPatch > 600) state.value = decodeState(o)
                if (decodeState(o)?.paused == true && wantLive) stop()
                else scope.launch { delay(650); if (SystemClock.elapsedRealtime() - lastPatch > 600) state.value = decodeState(o) }
            }
            "offer" -> m.str("sdp")?.let { sdp ->
                val c = m.str("call"); callId = c; early.clear()
                scope.launch { runCatching { accept(sdp, c) }.onFailure { Log.w("PuppyCam", "offer", it); if (wantLive) retryIn(1500) } } }
            "ice" -> m.child("candidate")?.takeIf { m.str("call").let { it == null || it == callId } }?.let { c ->
                val i = IceCandidate(c.str("sdpMid") ?: "", c.num("sdpMLineIndex")?.toInt() ?: 0, c.str("candidate") ?: return)
                if (pc?.remoteDescription != null) pc?.addIceCandidate(i) else early += i
            }
            "level" -> { val v = m.num("v")?.toInt() ?: return; level.value = v; history.value = (history.value + v).let { if (it.size > 300) it.copyOfRange(it.size - 300, it.size) else it } }
            "clips" -> m["list"]?.let { l ->
                val list = runCatching { json.decodeFromJsonElement<List<Clip>>(l) }.getOrNull() ?: return
                clipsLoaded.value = true
                val page = m.bool("more") == true
                if (page) moreClips.value = list.size >= 24
                // A page adds older clips; a push after recording replaces the newest ones.
                clips.value = if (page && clips.value.isNotEmpty() && list.isNotEmpty() && list.first().at < clips.value.last().at) (clips.value + list).distinctBy { it.id }
                else (list + clips.value.filter { old -> list.isNotEmpty() && old.at < list.last().at }).distinctBy { it.id }
            }
            "event" -> m["event"]?.let { e -> runCatching { json.decodeFromJsonElement<Event>(e) }.getOrNull()?.let { events.value = listOf(it) + events.value } }
            "toast" -> m.str("text")?.let(toasts::tryEmit)
            "busy" -> { toasts.tryEmit(if (m.str("why") == "paused") "The camera is paused." else "Too many people are watching already."); stop() }
        }
    }
    private var camId: String? = null
    private fun camera(on: Boolean, cam: String? = camId) {
        // A tablet that reconnects quickly never looks offline, but it forgot who wanted levels and clips.
        val fresh = cam != camId; camId = cam
        val was = cameraOnline.value && !fresh
        cameraOnline.value = on
        if (on || was) cameraSeen.value = System.currentTimeMillis()
        if (on && !was) { link.send("t" to "levels", "on" to true); link.send("t" to "clips"); tries = 0; if (wantLive && call.value != Call.LIVE) watch() }
        if (!on && call.value != Call.LIVE) call.value = Call.IDLE
    }

    // ---- clips, fetched straight from the tablet over the encrypted call
    private var waiting: String? = null
    private var incoming: FileOutputStream? = null
    private var got = 0L; private var total = 1L
    private var ready: ((File?) -> Unit)? = null
    fun cached(id: String) = File(File(ctx.cacheDir, "clips").apply { mkdirs() }, "$id.mp4")

    /** [size] is unknown (-1) when only an event names the clip; the cache only ever holds finished files. */
    fun fetch(id: String, size: Long, done: (File?) -> Unit) {
        cached(id).takeIf { it.exists() && (size < 0 || it.length() == size) }?.let { return done(it) }
        if (!cameraOnline.value) { toasts.tryEmit("The tablet is offline, so clips can't be opened right now."); return done(null) }
        failDownload()
        waiting = id; ready = done; download.value = Download(id, 0f)
        val f = files
        if (f != null && f.state() == DataChannel.State.OPEN) ask(f)
        else if (pc == null) { dataOnly = true; link.send("t" to "watch", "media" to false) }
        scope.launch { delay(20_000); if (waiting == id && got == 0L) { failDownload(); toasts.tryEmit("The clip could not be loaded.") } }
    }
    private fun ask(f: DataChannel) { waiting?.let { f.send(DataChannel.Buffer(ByteBuffer.wrap(obj("get" to it).toString().toByteArray()), false)) } }
    private fun openFiles(d: DataChannel) {
        files = d
        d.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(p: Long) {}
            override fun onStateChange() { scope.launch { if (files === d && d.state() == DataChannel.State.OPEN) ask(d) } }
            override fun onMessage(b: DataChannel.Buffer) {
                val bytes = ByteArray(b.data.remaining()).also(b.data::get)
                scope.launch { if (files === d) chunk(bytes, b.binary) }
            }
        })
        if (d.state() == DataChannel.State.OPEN) ask(d)
    }
    private fun chunk(bytes: ByteArray, binary: Boolean) {
        val id = waiting ?: return
        if (binary) {
            incoming?.write(bytes); got += bytes.size
            val part = got.toFloat() / total
            if (part - (download.value?.part ?: 0f) > .02f) download.value = Download(id, part)
            return
        }
        val m = runCatching { json.parseToJsonElement(String(bytes)).jsonObject }.getOrNull() ?: return
        if (m.str("id") == id) { incoming?.close(); got = 0; total = m.num("size")?.toLong()?.coerceAtLeast(1) ?: 1; incoming = FileOutputStream(File(cached(id).path + ".part")) }
        if (m.str("error") == id) { failDownload(); toasts.tryEmit("That clip is no longer on the tablet.") }
        if (m.str("done") == id) {
            incoming?.close(); incoming = null
            File(cached(id).path + ".part").renameTo(cached(id))
            // Keep the phone tidy: only the latest clips stay in the cache.
            cached(id).parentFile?.listFiles()?.sortedByDescending { it.lastModified() }?.drop(12)?.forEach { it.delete() }
            val r = ready; waiting = null; ready = null; download.value = null; got = 0
            if (dataOnly) { dataOnly = false; hangUp() }
            r?.invoke(cached(id))
        }
    }
    private fun failDownload() {
        val r = ready; waiting = null; ready = null; download.value = null; got = 0
        incoming?.close(); incoming = null
        r?.invoke(null)
    }

    // ---- gallery
    fun savePhoto(b: Bitmap) = save("GooseCam-${System.currentTimeMillis()}.jpg", "image/jpeg", MediaStore.Images.Media.EXTERNAL_CONTENT_URI, Environment.DIRECTORY_PICTURES, "Photo saved to your gallery.") { out -> b.compress(Bitmap.CompressFormat.JPEG, 93, out) }
    fun saveClip(f: File) = save("GooseCam-${f.name}", "video/mp4", MediaStore.Video.Media.EXTERNAL_CONTENT_URI, Environment.DIRECTORY_MOVIES, "Clip saved to your gallery.") { out -> f.inputStream().use { it.copyTo(out) } }
    private fun save(name: String, mime: String, where: android.net.Uri, folder: String, said: String, write: (java.io.OutputStream) -> Unit) {
        scope.launch(Dispatchers.IO) {
            val ok = runCatching {
                val cr = ctx.contentResolver
                val uri = cr.insert(where, ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, mime); put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/Goose Cam") })!!
                cr.openOutputStream(uri)!!.use(write)
            }.isSuccess
            toasts.tryEmit(if (ok) said else "It could not be saved.")
        }
    }
}
