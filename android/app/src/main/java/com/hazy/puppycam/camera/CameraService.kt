package com.hazy.puppycam.camera

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.edit
import com.hazy.puppycam.App
import com.hazy.puppycam.MainActivity
import com.hazy.puppycam.R
import com.hazy.puppycam.net.CamSettings
import com.hazy.puppycam.net.CamState
import com.hazy.puppycam.net.CamView
import com.hazy.puppycam.net.Link
import com.hazy.puppycam.net.bool
import com.hazy.puppycam.net.child
import com.hazy.puppycam.net.json
import com.hazy.puppycam.net.num
import com.hazy.puppycam.net.obj
import com.hazy.puppycam.net.str
import com.hazy.puppycam.rtc.Rtc
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.IceCandidate
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet

/**
 * The tablet side. Keeps running with the screen off. The camera itself is only open while somebody watches
 * or a clip is being recorded; the rest of the time just the microphone listens for loud noises.
 * All state is touched on the main thread.
 */
class CameraService : Service() {
    companion object {
        val state = MutableStateFlow<CamState?>(null)
        val level = MutableStateFlow(0f)
        val online = MutableStateFlow(false)
        val message = MutableStateFlow<String?>(null)
        var current: CameraService? = null; private set
        /** Why the server signed this tablet out, for the sign-in screen. */
        var signedOutWhy: String? = null
        private const val NOTE = 1

        fun start(ctx: Context) = ctx.startForegroundService(Intent(ctx, CameraService::class.java))
        fun ready(ctx: Context) = listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO).all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        /** Whether it should be on; survives restarts. */
        var wanted: Boolean
            get() = App.it.getSharedPreferences("camera", MODE_PRIVATE).getBoolean("wanted", false)
            set(v) = App.it.getSharedPreferences("camera", MODE_PRIVATE).edit { putBoolean("wanted", v) }
    }

    // A failed disk write or a clip deleted mid-transfer must never take the camera down with it.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e -> Log.e("PuppyCam", "camera task", e) })
    private lateinit var link: Link
    private lateinit var rtc: Rtc
    private lateinit var cam: CamSource
    private lateinit var clips: Clips
    private lateinit var source: VideoSource
    private lateinit var video: VideoTrack
    private lateinit var micSource: AudioSource
    private lateinit var audio: AudioTrack
    private lateinit var wake: PowerManager.WakeLock
    private lateinit var wifi: WifiManager.WifiLock
    private val mic = Mic(::heard)
    private val sounds = Sounds { n -> scope.launch { update { it.copy(sound = n) }; quietUntil = SystemClock.elapsedRealtime() + 1500; if (n == null) volume() } }
    private val peers = LinkedHashMap<String, CameraPeer>()
    private val previews = CopyOnWriteArraySet<VideoSink>()
    private val levelWatchers = HashSet<String>()
    private val trigger = NoiseTrigger()
    private var lampOff: Job? = null
    private val meter = LoudnessMeter(::loudness)

    private var s = CamState()
    private var up = false
    private var recorder: Recorder? = null
    private var recJob: Job? = null
    private var recId = ""; private var recKind = ""; private var recLevel = 0; private var recUntil = 0L
    @Volatile private var callMic = false
    private var lastLevelSent = 0L
    private var peakSinceSent = 0f
    /** Who is talking, with when they last renewed it. */
    private val talkers = HashMap<String, Long>()
    @Volatile private var quietUntil = 0L
    private var stateJob: Job? = null
    private var camOff: Job? = null
    private var batteryTold: Int
        get() = prefs.getInt("batteryTold", 101)
        set(v) = prefs.edit { putInt("batteryTold", v) }
    private var recStarted = 0L
    private var fullTold = false
    private var alwaysWait = 0L
    private var alwaysAt = 0L
    private var leaving = false
    private var speakerWas = -1
    private val prefs by lazy { getSharedPreferences("camera", MODE_PRIVATE) }

    private val power = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = battery(i) }

    override fun onBind(i: Intent?) = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (up) return START_STICKY
        try {
            startForeground(NOTE, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: Exception) {
            // Android only lets the camera start while the app is on screen.
            Log.w("PuppyCam", "not allowed to start from the background", e)
            BootReceiver.resume(this); stopSelf(); return START_NOT_STICKY
        }
        if (!ready(this) || App.it.account.token == null) { stopSelf(); return START_NOT_STICKY }
        up = true; current = this; wanted = true
        setUp()
        return START_STICKY
    }

    private fun setUp() {
        val saved = prefs.getString("settings", null)?.let { runCatching { json.decodeFromString<CamSettings>(it) }.getOrNull() } ?: CamSettings()
        val view = prefs.getString("view", null)?.let { runCatching { json.decodeFromString<CamView>(it) }.getOrNull() } ?: CamView()
        clips = Clips(this)
        rtc = Rtc(this, ::callSamples, onMicState = { on -> scope.launch { callMic = on; mics() } })
        source = rtc.factory.createVideoSource(false)
        video = rtc.factory.createVideoTrack("v", source)
        micSource = rtc.factory.createAudioSource(rtc.audioConstraints())
        audio = rtc.factory.createAudioTrack("a", micSource)
        cam = CamSource(this, rtc.egl.eglBaseContext,
            onFrame = { f -> source.capturerObserver.onFrameCaptured(f); recorder?.frame(f); for (p in previews) p.onFrame(f) },
            onNight = { on -> scope.launch { update { it.copy(cam = it.cam.copy(nightActive = on)) } } },
            onProblem = { why -> scope.launch { toast(why) } })
        source.capturerObserver.onCapturerStarted(true)
        val caps = cam.caps(view.facing)
        // A light that was on comes back after a restart, unless its timer ran out meanwhile.
        val keep = view.light > 0 && (if (view.lightMin == 0) true else view.torchUntil > System.currentTimeMillis())
        val light = if (keep) view.light else 0
        s = CamState(s = saved, cam = view.copy(light = light, torch = flashOf(light, caps.torchMax), torchUntil = if (keep) view.torchUntil else 0,
            live = false, nightActive = false, maxZoom = caps.maxZoom, torchMax = caps.torchMax), since = System.currentTimeMillis())
        // A pause outlasts a restart: nobody should be able to look in just because the tablet rebooted.
        prefs.getString("pause", null)?.split("|", limit = 2)?.let { p ->
            val until = p[0].toLongOrNull() ?: 0
            if (until == 0L || until > System.currentTimeMillis()) s = s.copy(paused = true, pausedBy = p.getOrNull(1), pausedUntil = until)
            else prefs.edit { remove("pause") }
        }
        timeUnpause()
        lightTimer(s.cam); glow(s.cam)
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "puppycam:listen").apply { acquire() }
        @Suppress("DEPRECATION") // the replacement only works while the screen is on
        wifi = getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "puppycam:live").apply { setReferenceCounted(false) }
        val am = getSystemService(AudioManager::class.java)
        // Remembered across a crash too, so the volume we found is the one that comes back.
        speakerWas = prefs.getInt("speakerWas", -1).takeIf { it >= 0 } ?: am.getStreamVolume(AudioManager.STREAM_MUSIC)
        prefs.edit { putInt("speakerWas", speakerWas) }
        link = Link(this, App.it.account, "camera", scope, ::onMessage) { code ->
            message.value = when (code) {
                4002 -> "Another device took over as the camera."
                4005 -> "This tablet is no longer the camera. Sign in again on it to make it the camera."
                else -> "This tablet was signed out."
            }
            if (code == 4001 || code == 4005) { signedOutWhy = message.value; App.it.account.forget() }
            off()
        }
        registerReceiver(power, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let(::battery)
        scope.launch {
            link.connected.collect {
                online.value = it
                if (!it) { levelWatchers.clear(); return@collect }
                // Talk renewals may have been lost while away; nobody keeps the speaker open from before.
                talkers.clear(); audio.setEnabled(true); volume()
                update { st -> st.copy(talking = null) }
                pushState()
                // Calls already running peer to peer outlive the server link; only half-made ones are redone.
                for (p in peers.values.toList()) if (!p.connected) drop(p.id)
            }
        }
        scope.launch {
            while (true) {
                delay(1000)
                val now = SystemClock.elapsedRealtime()
                if (talkers.values.removeAll { now - it > 5000 }) talkersChanged()
            }
        }
        link.start()
        apply(); volume(); storage()
        update { it }
    }

    /** Turned off on purpose, here or from the notification. */
    fun off() {
        wanted = false
        if (up && !leaving) {
            leaving = true; stateJob?.cancel()
            link.send("t" to "state", "state" to json.encodeToJsonElement(s.copy(watching = emptyList(), talking = null, recording = false, recSince = 0)))
            link.send("t" to "bye")
        }
        scope.launch { delay(150); stopSelf() }
    }

    override fun onDestroy() {
        if (up) {
            up = false; current = null
            link.stop(); mic.stop(); sounds.stop(); Glow.show(this, 0f)
            val r = recorder; val id = recId; val kind = recKind; val lv = recLevel
            recorder = null
            peers.values.forEach { it.close() }; peers.clear()
            cam.release()
            if (r != null && r.finish()) clips.add(id, r.startedAt, kind, lv)
            video.dispose(); source.dispose(); audio.dispose(); micSource.dispose(); rtc.dispose()
            runCatching { unregisterReceiver(power) }
            runCatching { getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_MUSIC, speakerWas, 0) }
            prefs.edit { remove("speakerWas") }
            if (wake.isHeld) wake.release()
            if (wifi.isHeld) wifi.release()
            state.value = null; online.value = false; level.value = 0f
        }
        scope.cancel()
        super.onDestroy()
    }

    // ---- state
    private fun update(f: (CamState) -> CamState) {
        val before = s
        s = f(s)
        state.value = s
        if (before.cam.light != s.cam.light || before.cam.torchMax != s.cam.torchMax) glow(s.cam)
        if (before.watching != s.watching || before.recording != s.recording || before.cam.live != s.cam.live || before.paused != s.paused) getSystemService(NotificationManager::class.java).notify(NOTE, note())
        if (before != s || stateJob == null) stateJob = stateJob?.takeIf { it.isActive } ?: scope.launch { delay(120); pushState() }
    }
    private fun pushState() { if (!leaving) link.send("t" to "state", "state" to json.encodeToJsonElement(s)) }
    private fun toast(text: String, to: String? = null) { if (to == null) message.value = text; link.send("t" to "toast", "to" to to, "text" to text) }
    private fun storage() = update { it.copy(usedMb = (clips.usedBytes() / 1_000_000).toInt(), freeMb = (clips.freeBytes() / 1_000_000).toInt(), clips = clips.count()) }

    private fun battery(i: Intent) {
        val pct = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val was = s.battery
        val temp = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f
        // The battery broadcast fires on every tenth of a degree; only a real change is worth sending to every viewer.
        if (pct != s.battery || plugged != s.charging || kotlin.math.abs(temp - s.temp) >= 1f) update { it.copy(battery = pct, charging = plugged, temp = temp) }
        if (plugged) { if (batteryTold != 101) batteryTold = 101 }
        else for (mark in listOf(5, 15)) if (pct <= mark && batteryTold > mark) { batteryTold = mark; link.send("t" to "alert", "kind" to "battery", "pct" to pct); break }
        if ((was > 10) != (pct > 10)) apply()
    }

    fun set(patch: JsonObject) {
        val c = s.cam; val o = s.s
        var view = c.copy(
            facing = patch.str("facing")?.takeIf { it == "back" || it == "front" } ?: c.facing,
            zoom = patch.num("zoom")?.toFloat()?.coerceIn(1f, c.maxZoom) ?: c.zoom,
            cx = patch.num("cx")?.toFloat()?.coerceIn(0f, 1f) ?: c.cx, cy = patch.num("cy")?.toFloat()?.coerceIn(0f, 1f) ?: c.cy,
            night = patch.str("night")?.takeIf { it in setOf("auto", "on", "off") } ?: c.night,
        )
        if (view.facing != c.facing) cam.caps(view.facing).let { view = view.copy(zoom = 1f, cx = .5f, cy = .5f, maxZoom = it.maxZoom, torchMax = it.torchMax) }
        // Older apps send a flash step; newer ones a percentage.
        val light = patch.num("light")?.toInt()?.coerceIn(0, 100) ?: patch.num("torch")?.toInt()?.let { t -> lightOfFlash(t.coerceIn(0, c.torchMax), c.torchMax) }
        val mins = (patch.num("lightMin") ?: patch.num("torchMin"))?.toInt()?.coerceIn(0, 12 * 60)
        if (light != null || mins != null) {
            val l = light ?: view.light
            val m = mins ?: view.lightMin
            view = view.copy(light = l, torch = flashOf(l, view.torchMax), lastLight = if (l > 0) l else view.lastLight, lightMin = m,
                // The light turns itself off after a while, so a forgotten lamp does not burn all night.
                torchUntil = if (l > 0 && m > 0) System.currentTimeMillis() + m * 60_000L else 0)
            lightTimer(view)
        }
        val settings = o.copy(
            listen = patch.bool("listen") ?: o.listen,
            threshold = patch.num("threshold")?.toInt()?.coerceIn(35, 110) ?: o.threshold,
            holdMs = patch.num("holdMs")?.toInt()?.coerceIn(0, 10_000) ?: o.holdMs,
            cooldownS = patch.num("cooldownS")?.toInt()?.coerceIn(10, 3600) ?: o.cooldownS,
            record = patch.str("record")?.takeIf { it in setOf("off", "noise", "always") } ?: o.record,
            clipS = patch.num("clipS")?.toInt()?.coerceIn(10, 300) ?: o.clipS,
            quality = patch.str("quality")?.takeIf { it in setOf("saver", "auto", "high") } ?: o.quality,
            soothe = patch.str("soothe")?.takeIf { it in setOf("", "whistle", "squeak", "heartbeat", "hush") } ?: o.soothe,
            volume = patch.num("volume")?.toInt()?.coerceIn(0, 100) ?: o.volume,
            maxGb = patch.num("maxGb")?.toInt()?.coerceIn(1, 100) ?: o.maxGb,
        )
        update { it.copy(cam = view, s = settings) }
        prefs.edit { putString("settings", json.encodeToString(settings)); putString("view", json.encodeToString(view)) }
        if (settings.volume != o.volume) volume()
        if (settings.record != o.record) { alwaysWait = 0; alwaysAt = 0 }
        apply()
    }

    private val quality get() = if (s.battery <= 10 && !s.charging) "saver" else s.s.quality

    /** Brings camera, microphone and recorder in line with the state. */
    private fun lightTimer(v: CamView) {
        lampOff?.cancel(); lampOff = null
        if (v.light > 0 && v.torchUntil > 0) lampOff = scope.launch { delay(v.torchUntil - System.currentTimeMillis()); lampOff = null; set(obj("light" to 0)) }
    }
    /** Shows, dims or hides the screen glow to match the light. */
    private fun glow(v: CamView) {
        val g = glowOf(v.light, v.torchMax)
        if (!Glow.show(this, g)) toast("The soft glow needs \"Display over other apps\" for Goose Cam on the tablet.")
    }

    private fun apply() {
        if (!up) return
        trigger.threshold = s.s.threshold.toFloat(); trigger.holdMs = s.s.holdMs.toLong(); trigger.cooldownMs = s.s.cooldownS * 1000L
        val c = s.cam
        cam.configure(c.facing, quality, c.zoom, c.cx, c.cy, c.torch, c.night)
        peers.values.forEach { it.limit(Quality.of(quality).bitrate) }
        if (s.s.record == "always" && recorder == null && SystemClock.elapsedRealtime() >= alwaysAt) record("always", 0)
        if (s.s.record != "always" && recKind == "always" && recorder != null) stopRecording()
        val need = !s.paused && (peers.values.any { it.media } || recorder != null || previews.isNotEmpty())
        if (need) {
            camOff?.cancel(); camOff = null
            if (!s.cam.live) { cam.start(); wifi.acquire(); update { it.copy(cam = it.cam.copy(live = true)) } }
        } else if (s.cam.live && camOff == null) camOff = scope.launch {
            // A short grace period, so a quick reconnect does not restart the camera. A pause closes it at once.
            if (!s.paused) delay(2500); camOff = null
            cam.stop(); if (wifi.isHeld) wifi.release()
            update { it.copy(cam = it.cam.copy(live = false, nightActive = false)) }
        }
        mics()
    }
    private fun mics() {
        mic.quick = levelWatchers.isNotEmpty() || recorder != null || levelOnScreen
        if (up && !s.paused && !callMic && (s.s.listen || recorder != null || mic.quick)) mic.start() else mic.stop()
    }
    /** The speaker stays silent unless someone is talking or a sound plays, so nothing else in the room comes out of it. */
    private fun volume(open: Boolean = talkers.isNotEmpty() || sounds.playing != null) {
        val am = getSystemService(AudioManager::class.java)
        val v = if (open) (s.s.volume * am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) + 50) / 100 else 0
        runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0) }
    }

    // ---- what this tablet's own screen shows
    var levelOnScreen = false
        set(v) { field = v; mics() }
    fun addPreview(v: VideoSink) { previews += v; apply() }
    fun removePreview(v: VideoSink) { previews -= v; apply() }
    val egl get() = rtc.egl.eglBaseContext

    // ---- sound in
    private val callPcm = ShortArray(4800)
    private fun callSamples(a: org.webrtc.audio.JavaAudioDeviceModule.AudioSamples) {
        val b = ByteBuffer.wrap(a.data).order(ByteOrder.nativeOrder()).asShortBuffer()
        val n = minOf(b.remaining() / a.channelCount, callPcm.size)
        for (i in 0 until n) callPcm[i] = b.get(i * a.channelCount)
        heard(callPcm, n, a.sampleRate)
    }
    private fun heard(pcm: ShortArray, n: Int, rate: Int) { recorder?.samples(pcm, n, rate); meter.feed(pcm, n, rate) }

    /** Ten times a second, on an audio thread. */
    private fun loudness(db: Float) {
        val now = SystemClock.elapsedRealtime()
        // Our own voice or a sound from this speaker is not the puppy.
        val ours = sounds.playing != null || talkers.isNotEmpty() || now < quietUntil
        val peak = if (ours) null else trigger.level(db, now)
        if (peak == null && levelWatchers.isEmpty() && !levelOnScreen) return
        scope.launch {
            level.value = db
            peakSinceSent = maxOf(peakSinceSent, db)
            if (now - lastLevelSent >= 200) {
                for (id in levelWatchers) link.send("t" to "level", "to" to id, "v" to Math.round(peakSinceSent))
                lastLevelSent = now; peakSinceSent = 0f
            }
            if (peak != null && s.s.listen) loud(Math.round(peak))
        }
    }

    private fun loud(db: Int) {
        val clip = when {
            recKind == "noise" && recorder != null -> { recLevel = maxOf(recLevel, db); recId }
            recorder != null -> null
            s.s.record == "noise" -> record("noise", db)
            else -> null
        }
        link.send("t" to "alert", "kind" to "noise", "level" to db, "clip" to clip)
        if (s.s.soothe.isNotEmpty()) scope.launch { delay(800); volume(true); sounds.play(s.s.soothe) }
    }

    // ---- recording
    private fun record(kind: String, lv: Int): String? {
        if (recorder != null || s.paused) return null
        val rate = if (kind == "always") 1_200_000 else 2_500_000
        val longest = if (kind == "noise") maxOf(s.s.clipS, 190) * 1000L else 10 * 60_000L
        clips.trim(s.s.maxGb * 1_000_000_000L)
        // Room for the longest this clip can get, plus some for the tablet itself.
        if (!clips.room((rate + 96_000L) / 8 * longest / 1000 + 300_000_000L)) {
            if (!fullTold) { fullTold = true; toast("The tablet is nearly full, so it is not recording. Delete some of your own clips to make room.") }
            if (kind == "always") alwaysFailed(tell = false)
            return null
        }
        fullTold = false
        recId = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + "-" + (100..999).random()
        recKind = kind; recLevel = lv
        recorder = Recorder(clips.file(recId), rtc.egl.eglBaseContext, rate)
        val started = SystemClock.elapsedRealtime()
        recStarted = started
        recUntil = started + if (kind == "noise") s.s.clipS * 1000L else 10 * 60_000L
        recJob = scope.launch {
            while (true) {
                delay(500)
                val now = SystemClock.elapsedRealtime()
                // Keep going while it is still noisy, up to three minutes.
                if (recKind == "noise" && recUntil - now < 5000 && now - trigger.loudAt < 4000 && now - started < 180_000) recUntil = now + 8000
                if (now >= recUntil || recorder?.failed == true) break
            }
            stopRecording()
        }
        update { it.copy(recording = true, recSince = System.currentTimeMillis()) }
        apply()
        return recId
    }

    private fun stopRecording() {
        val r = recorder ?: return
        recorder = null
        val me = recJob; recJob = null
        val id = recId; val kind = recKind; val lv = recLevel
        val early = r.failed
        if (kind == "always" && early) alwaysFailed()
        update { it.copy(recording = false, recSince = 0) }
        scope.launch(Dispatchers.IO) {
            val ok = r.finish()
            if (ok) clips.add(id, r.startedAt, kind, lv)
            scope.launch {
                if (kind == "always") { if (ok) alwaysWait = 0 else if (!early) alwaysFailed() }
                else if (!ok) toast("That recording could not be saved.")
                storage(); link.send("t" to "clips", "list" to json.encodeToJsonElement(clips.page(Long.MAX_VALUE)))
            }
        }
        apply()
        me?.cancel()
    }

    /** Recording all the time keeps failing: wait 1 minute, then twice as long each time, up to 30. */
    private fun alwaysFailed(tell: Boolean = true) {
        if (alwaysWait == 0L && tell) toast("A recording could not be saved. The tablet tries again in a minute, then less often.")
        alwaysWait = if (alwaysWait == 0L) 60_000 else minOf(alwaysWait * 2, 30 * 60_000L)
        alwaysAt = SystemClock.elapsedRealtime() + alwaysWait
        scope.launch { delay(alwaysWait + 50); apply() }
    }

    // ---- messages
    private var viewerIds = emptySet<String>()
    private fun onMessage(m: JsonObject) {
        val from = m.str("from")
        when (m.str("t")) {
            "hello", "presence" -> (m["viewers"] as? kotlinx.serialization.json.JsonArray)?.let { list ->
                viewerIds = list.mapNotNull { (it as? JsonObject)?.str("id") }.toSet()
                // A call whose viewer is gone from the server (signed out, removed) ends after a short grace, even if peer to peer it still works.
                for (id in peers.keys.filter { it !in viewerIds }) scope.launch { delay(25_000); if (id !in viewerIds) drop(id) }
            }
            "watch" -> from?.let { watch(it, m.str("by") ?: m.str("name") ?: "Someone", m.bool("media") != false) }
            "answer" -> { val p = peers[from] ?: return; val sdp = m.str("sdp") ?: return; scope.launch { runCatching { p.answer(sdp, m.str("call")) }.onFailure { Log.w("PuppyCam", "answer", it); drop(p.id) } } }
            "ice" -> m.child("candidate")?.let { c -> peers[from]?.ice(IceCandidate(c.str("sdpMid") ?: "", c.num("sdpMLineIndex")?.toInt() ?: 0, c.str("candidate") ?: return), m.str("call")) }
            "leave" -> from?.let { levelWatchers -= it; drop(it); mics() }
            "set" -> m.child("patch")?.let(::set)
            "levels" -> from?.let { if (m.bool("on") == true) levelWatchers += it else levelWatchers -= it; mics() }
            "clips" -> link.send("t" to "clips", "to" to from, "more" to true, "list" to json.encodeToJsonElement(clips.page(m.num("before")?.toLong() ?: Long.MAX_VALUE)))
            "talk" -> from?.let {
                if (m.bool("on") == true) {
                    // Renewed every 2 s while the button is held.
                    if (talkers.put(it, SystemClock.elapsedRealtime()) != null) return
                    sounds.stop(); volume(true)
                } else if (talkers.remove(it) == null) return
                talkersChanged()
            }
            "cmd" -> command(m)
        }
    }

    fun command(m: JsonObject) {
        when (m.str("name")) {
            "record" -> { if (recorder != null && recKind == "noise") recKind = "manual".also { recUntil = recStarted + 10 * 60_000L } else if (recorder == null) record("manual", 0) }
            "stop-record" -> if (recKind != "always") stopRecording()
            "play" -> { volume(true); sounds.play(m.str("sound") ?: return) }
            "stop-sound" -> sounds.stop()
            "delete" -> { m.str("clip")?.let { id -> runCatching { clips.delete(id) } }; storage() }
            // The server stamps who asked in "by"; "name" is the command itself.
            "pause" -> pause(m.str("by") ?: "Someone", m.num("minutes")?.toInt()?.coerceIn(0, 24 * 60) ?: 0)
            "resume" -> resume()
        }
    }

    // ---- privacy pause: nobody can watch, listen or record until it ends
    private var unpause: Job? = null
    private fun pause(by: String, minutes: Int) {
        val until = if (minutes > 0) System.currentTimeMillis() + minutes * 60_000L else 0L
        prefs.edit { putString("pause", "$until|$by") }
        update { it.copy(paused = true, pausedBy = by, pausedUntil = until) }
        for (id in peers.filterValues { it.media }.keys.toList()) { link.send("t" to "busy", "to" to id, "why" to "paused"); drop(id) }
        talkers.clear(); sounds.stop(); volume()
        if (recorder != null) stopRecording()
        timeUnpause()
        apply()
    }
    private fun resume() {
        unpause?.cancel(); unpause = null
        prefs.edit { remove("pause") }
        update { it.copy(paused = false, pausedBy = null, pausedUntil = 0) }
        apply()
    }
    private fun timeUnpause() {
        unpause?.cancel()
        val until = s.pausedUntil
        unpause = if (s.paused && until > 0) scope.launch { delay((until - System.currentTimeMillis()).coerceAtLeast(0)); unpause = null; resume() } else null
    }

    private fun watch(id: String, name: String, media: Boolean) {
        drop(id)
        // Fetching an old clip is still fine while paused; seeing or hearing the room is not.
        if (media && s.paused) { link.send("t" to "busy", "to" to id, "why" to "paused"); return }
        if (peers.size >= 5) { link.send("t" to "busy", "to" to id); return }
        val p = CameraPeer(id, name, media, rtc, scope, clips, { m -> scope.launch { link.send(m) } }) { gone -> if (peers[gone.id] === gone) drop(gone.id) }
        peers[id] = p
        watchersChanged()
        scope.launch {
            val ice = App.it.account.iceServers()
            if (peers[id] !== p) return@launch
            runCatching { p.start(ice, video, audio, Quality.of(quality).bitrate) }.onFailure { Log.w("PuppyCam", "offer", it); drop(id) }
        }
    }
    /** Half duplex, like a walkie-talkie: while someone talks, this microphone would only send their own voice back. */
    private fun talkersChanged() {
        if (talkers.isEmpty()) {
            quietUntil = SystemClock.elapsedRealtime() + 700
            scope.launch { delay(400); if (talkers.isEmpty()) { audio.setEnabled(true); volume() } }
        } else audio.setEnabled(false)
        update { st -> st.copy(talking = talkers.keys.firstNotNullOfOrNull { t -> peers[t]?.name }) }
    }
    private fun drop(id: String) {
        if (talkers.remove(id) != null && talkers.isEmpty()) { audio.setEnabled(true); volume() }
        val p = peers.remove(id) ?: return
        p.close(); watchersChanged()
    }
    private fun watchersChanged() {
        update { st -> st.copy(watching = peers.values.filter { it.media }.map { it.name }, talking = talkers.keys.firstNotNullOfOrNull { t -> peers[t]?.name }) }
        apply()
    }

    private fun note(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val who = s.watching.distinct()
        return Notification.Builder(this, App.CH_CAMERA).setSmallIcon(R.drawable.ic_goose).setColor(getColor(R.color.coral))
            .setContentTitle(when { s.paused -> "Goose Cam is paused"; who.isNotEmpty() -> "${who.joinToString(" and ")} watching"; s.recording -> "Recording"; else -> "Goose Cam is on" })
            .setContentText(if (s.paused) "Camera and microphone are off for everyone." else if (s.cam.live) "Camera and microphone are on" else if (s.s.listen) "Listening for loud noises. Camera is off until someone looks in." else "Camera is off until someone looks in.")
            .setContentIntent(open).setOngoing(true).setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE).build()
    }
}

/** Light percentages: below the flash's first step, the screen glows; from there the flash steps up to its brightest. */
private const val GLOW_TOP = 39
fun flashOf(light: Int, max: Int): Int = when {
    max <= 0 || light <= GLOW_TOP -> 0
    max == 1 -> 1
    else -> (1 + (light - GLOW_TOP - 1) * max / (100 - GLOW_TOP)).coerceIn(1, max)
}
fun glowOf(light: Int, max: Int): Float = when {
    light <= 0 -> 0f
    max <= 0 -> light / 100f
    light <= GLOW_TOP -> light / GLOW_TOP.toFloat()
    else -> 0f
}
fun lightOfFlash(t: Int, max: Int): Int = if (t <= 0 || max <= 0) 0 else if (max == 1) 100 else GLOW_TOP + 1 + (t - 1) * (100 - GLOW_TOP - 1) / (max - 1)
