package com.hazy.puppycam.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.Settings as AndroidSettings
import android.text.format.DateUtils
import android.util.Base64
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.material.icons.rounded.Pause
import kotlin.math.roundToInt
import androidx.compose.material.icons.rounded.FlashlightOff
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.hazy.puppycam.App
import com.hazy.puppycam.net.CamState
import com.hazy.puppycam.net.Clip
import com.hazy.puppycam.net.Event
import com.hazy.puppycam.net.bool
import com.hazy.puppycam.net.num
import com.hazy.puppycam.net.obj
import com.hazy.puppycam.net.str
import com.hazy.puppycam.push.Push
import com.hazy.puppycam.viewer.Call
import com.hazy.puppycam.viewer.Presence
import com.hazy.puppycam.viewer.Viewer
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.util.Calendar

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ViewerHome(pip: Boolean, signedOut: () -> Unit) {
    val call by Viewer.call.collectAsState()
    val track by Viewer.video.collectAsState()
    val state by Viewer.state.collectAsState()
    val camOn by Viewer.cameraOnline.collectAsState()
    val known by Viewer.known.collectAsState()
    val online by Viewer.online.collectAsState()
    val snack = remember { SnackbarHostState() }
    val snapper = remember { Snapper() }
    var full by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<String?>(null) }
    var playing by remember { mutableStateOf<Pair<Clip, File>?>(null) }
    LaunchedEffect(Unit) { Viewer.toasts.collect { snack.showSnackbar(it) } }
    LaunchedEffect(Unit) { if (call == Call.IDLE) Viewer.watch() }
    val live = call == Call.LIVE
    val play: (Clip, File) -> Unit = { c, f -> playing = c to f }
    val open: (String) -> Unit = { sheet = it }

    if (pip) { Stage(call, track, state, camOn, known, snapper, Modifier.fillMaxSize(), pip = true); return }

    // A dark room at night: a bright screen would dazzle, so the dark set is used while night view is live.
    PuppyTheme(dark = isSystemInDarkTheme() || (live && state?.cam?.nightActive == true)) {
        val p = pal
        BoxWithConstraints(Modifier.fillMaxSize().background(p.ground)) {
            val side = min(420.dp, maxOf(320.dp, maxWidth * .36f))
            val wide = maxWidth >= 600.dp
            val portrait = maxHeight > maxWidth
            when {
                full -> Box(Modifier.fillMaxSize().background(OnVideo.ground)) {
                    Stage(call, track, state, camOn, known, snapper, Modifier.fillMaxSize())
                    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(OnVideo.ground.copy(alpha = 0f), OnVideo.ground.copy(alpha = .78f))))
                        .navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Talk(live, OnVideo)
                        Tools(state, live, snapper, OnVideo, full = true, onFull = { full = false }, open = open)
                    }
                }
                wide && portrait -> Row(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    // Live things on the left, what happened on the right.
                    Column(Modifier.weight(1.25f).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Stage(call, track, state, camOn, known, snapper, Modifier.fillMaxWidth().aspectRatio(4f / 3f).clip(RoundedCornerShape(20.dp)))
                        Talk(live, p)
                        Tools(state, live, snapper, p, full = false, onFull = { full = true }, open = open)
                        Sound(state, online)
                    }
                    Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(28.dp)) { TopLine(state, online, open = open); History(state, play, 0.dp) }
                }
                wide -> Row(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Stage(call, track, state, camOn, known, snapper, Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(20.dp)))
                        Talk(live, p)
                        Tools(state, live, snapper, p, full = false, onFull = { full = true }, open = open)
                    }
                    Column(Modifier.width(side).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(32.dp)) {
                        TopLine(state, online, open = open)
                        Sound(state, online)
                        History(state, play, 0.dp)
                    }
                }
                // The folded cover screen: the picture scrolls with everything else, Talk stays under the thumb.
                else -> Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f)) {
                        Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState())) {
                            TopLine(state, online, Modifier.padding(horizontal = 16.dp, vertical = 14.dp), open)
                            Stage(call, track, state, camOn, known, snapper, Modifier.fillMaxWidth().aspectRatio(4f / 3f))
                            Column(Modifier.padding(horizontal = 16.dp).padding(top = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(32.dp)) {
                                Tools(state, live, snapper, p, full = false, onFull = { full = true }, open = open)
                                Sound(state, online)
                                History(state, play, 16.dp)
                            }
                        }
                        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(20.dp).background(Brush.verticalGradient(listOf(p.ground.copy(alpha = 0f), p.ground))))
                    }
                    Box(Modifier.fillMaxWidth().background(p.ground).navigationBarsPadding().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp)) { Talk(live, p) }
                }
            }
            SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp).padding(bottom = if (!wide && !full) 76.dp else 0.dp))
        }

        if (sheet != null) ModalBottomSheet({ sheet = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = p.surface) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                when (sheet) {
                    "sounds" -> Sounds(state)
                    "camera" -> CameraSheet(state)
                    "pause" -> PauseSheet { sheet = null }
                    else -> Settings(state, signedOut)
                }
            }
        }
        playing?.let { (c, f) -> Player(c, f) { playing = null } }
    }
}

/** The live picture with its state, and pinch to zoom straight into the tablet's camera. */
@Composable
private fun Stage(call: Call, track: org.webrtc.VideoTrack?, s: CamState?, camOn: Boolean, known: Boolean, snapper: Snapper, modifier: Modifier = Modifier, pip: Boolean = false) {
    val v = OnVideo
    val muted by Viewer.muted.collectAsState()
    val seen by Viewer.cameraSeen.collectAsState()
    val events by Viewer.events.collectAsState()
    var zoom by remember { mutableFloatStateOf(1f) }
    var cx by remember { mutableFloatStateOf(.5f) }
    var cy by remember { mutableFloatStateOf(.5f) }
    var sent by remember { mutableLongStateOf(0L) }
    val haptic = LocalHapticFeedback.current
    // Follow the tablet when someone else changes the view.
    LaunchedEffect(s?.cam?.zoom, s?.cam?.cx, s?.cam?.cy) { s?.cam?.let { if (System.currentTimeMillis() - sent > 800) { zoom = it.zoom; cx = it.cx; cy = it.cy } } }
    fun send(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (force || now - sent > 90) { sent = now; Viewer.set("zoom" to zoom, "cx" to cx, "cy" to cy) }
    }
    Box(modifier.background(v.ground)
        .pointerInput(s?.cam?.maxZoom) {
            val maxZ = s?.cam?.maxZoom ?: 8f
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                var moved = false
                do {
                    val e = awaitPointerEvent()
                    val z = e.calculateZoom(); val pan = e.calculatePan()
                    if (e.changes.size > 1 || (zoom > 1.01f && pan != Offset.Zero)) {
                        val before = zoom
                        zoom = (zoom * z).coerceIn(1f, maxZ)
                        val c = e.calculateCentroid()
                        // Keep the point under the fingers where it is.
                        if (c != Offset.Unspecified) {
                            val fx = c.x / size.width - .5f; val fy = c.y / size.height - .5f
                            cx += fx * (1 / before - 1 / zoom); cy += fy * (1 / before - 1 / zoom)
                        }
                        cx -= pan.x / size.width / zoom; cy -= pan.y / size.height / zoom
                        val h = .5f / zoom
                        cx = cx.coerceIn(h, 1 - h); cy = cy.coerceIn(h, 1 - h)
                        moved = true; send()
                        e.changes.forEach { if (it.positionChanged()) it.consume() }
                    }
                } while (e.changes.any { it.pressed })
                if (moved) send(true)
            }
        }
        .pointerInput(Unit) {
            detectTapGestures(onDoubleTap = { o ->
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                if (zoom > 1.2f) { zoom = 1f; cx = .5f; cy = .5f } else { zoom = 2.5f; cx = (o.x / size.width).coerceIn(.2f, .8f); cy = (o.y / size.height).coerceIn(.2f, .8f) }
                send(true)
            })
        }
        .semantics { contentDescription = "Live picture from home. Pinch or double tap to zoom." }) {
        if (track != null) VideoSurface(Viewer.egl(), track, Modifier.fillMaxSize(), snapper = snapper)
        val status = when {
            call == Call.LIVE -> null
            !known -> "Connecting"
            !camOn -> "offline"
            s?.paused == true -> "paused"
            call == Call.RETRYING -> "Reconnecting"
            call == Call.IDLE -> "idle"
            else -> "Waking the camera"
        }
        Crossfade(status, Modifier.align(Alignment.Center), animationSpec = motion(220), label = "stage") { st ->
            if (st != null) Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (st) {
                    "offline" -> {
                        Icon(Icons.Rounded.CloudOff, null, tint = v.muted, modifier = Modifier.size(28.dp))
                        Text("The camera is offline", style = Type.head, color = v.ink, textAlign = TextAlign.Center)
                        if (!pip) {
                            val last = seen ?: events.firstOrNull { it.kind == "offline" }?.at
                            Text("${last?.let { "Last seen ${ago(it)}. " } ?: ""}Check that the tablet is on, charging and on Wi-Fi.", style = Type.small, color = v.muted, textAlign = TextAlign.Center)
                        }
                    }
                    "paused" -> {
                        Icon(Icons.Rounded.Pause, null, tint = v.muted, modifier = Modifier.size(28.dp))
                        Text("The camera is paused", style = Type.head, color = v.ink, textAlign = TextAlign.Center)
                        if (!pip && s != null) {
                            Text("${s.pausedBy ?: "Someone"} paused it${if (s.pausedUntil > 0) " until ${clock(s.pausedUntil)}" else ""}. The camera and microphone are off for everyone.", style = Type.small, color = v.muted, textAlign = TextAlign.Center)
                            Press({ Viewer.resume() }) {
                                Box(Modifier.clip(RoundedCornerShape(16.dp)).background(v.coral).heightIn(min = 48.dp).padding(horizontal = 24.dp, vertical = 12.dp), contentAlignment = Alignment.Center) { Text("Resume", style = Type.strong, color = v.onCoral) }
                            }
                        }
                    }
                    "idle" -> {
                        Text("The camera is resting", style = Type.head, color = v.ink)
                        if (!pip) Press({ Viewer.watch() }) {
                            Box(Modifier.clip(RoundedCornerShape(16.dp)).background(v.coral).heightIn(min = 48.dp).padding(horizontal = 24.dp, vertical = 12.dp), contentAlignment = Alignment.Center) { Text("Look in", style = Type.strong, color = v.onCoral) }
                        }
                    }
                    else -> {
                        CircularProgressIndicator(Modifier.size(28.dp), color = v.coral, trackColor = v.raised, strokeWidth = 3.dp)
                        Text(st, style = Type.head, color = v.ink)
                    }
                }
            }
        }
        if (s != null && call == Call.LIVE && !pip) {
            Row(Modifier.align(Alignment.TopStart).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (s.recording) Tag("Recording", v, strong = true)
                if (s.cam.nightActive) Tag("Night view", v)
                if (zoom > 1.05f) Tag("${"%.1f".format(zoom)}x", v)
            }
            Row(Modifier.align(Alignment.TopEnd).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val others = s.watching.distinct().filter { it != App.it.account.name }
                if (others.isNotEmpty()) Tag("${others.joinToString(", ")} also here", v)
                Tag("${s.battery}%${if (s.charging) " charging" else ""}", v, strong = !s.charging && s.battery < 20)
            }
            Column(Modifier.align(Alignment.BottomCenter).padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                s.talking?.takeIf { it != App.it.account.name }?.let { Tag("$it is talking", v) }
                if (muted) Press({ Viewer.mute(false) }, Modifier.clip(RoundedCornerShape(24.dp))) {
                    Row(Modifier.background(v.ground.copy(alpha = .78f)).heightIn(min = 48.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.VolumeOff, null, tint = v.ink, modifier = Modifier.size(20.dp))
                        Text("Tap for sound", style = Type.small, color = v.ink)
                    }
                }
            }
        }
    }
}

@Composable
private fun Tag(text: String, v: Palette, modifier: Modifier = Modifier, strong: Boolean = false) =
    Text(text, style = Type.small, color = if (strong) v.onCoral else v.ink, modifier = modifier.clip(RoundedCornerShape(8.dp)).background(if (strong) v.coral else v.ground.copy(alpha = .72f)).padding(horizontal = 10.dp, vertical = 4.dp))

/** Hold to talk, like a walkie-talkie: nothing is sent unless the button is held. */
@Composable
private fun Talk(live: Boolean, p: Palette) {
    val ctx = LocalContext.current
    val talking by Viewer.talking.collectAsState()
    val haptic = LocalHapticFeedback.current
    val hasMic = { ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
    var blocked by remember { mutableStateOf(false) }
    val micAsk = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        // No dialog and no rationale means Android will not ask again: only Settings can change it.
        blocked = !ok && (ctx as? Activity)?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) == false
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME && hasMic()) blocked = false }
        owner.lifecycle.addObserver(o); onDispose { owner.lifecycle.removeObserver(o) }
    }
    val canTalk by rememberUpdatedState(live)
    fun start(): Boolean {
        if (!canTalk) return false
        if (!hasMic()) { micAsk.launch(Manifest.permission.RECORD_AUDIO); return false }
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        Viewer.talk(true)
        return Viewer.talking.value
    }
    val fill by animateColorAsState(if (talking) p.coral else p.raised, motion(140), label = "talk")
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.fillMaxWidth().heightIn(min = 60.dp).clip(RoundedCornerShape(20.dp)).background(fill)
            .pointerInput(Unit) { detectTapGestures(onPress = { if (start()) { tryAwaitRelease(); Viewer.talk(false) } }) }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = "Talk through the tablet"
                stateDescription = if (talking) "Talking" else if (live) "Not talking" else "Works once the picture is live"
                // TalkBack cannot hold, so a tap there starts and stops talking.
                onClick(if (talking) "Stop talking" else "Start talking") { if (talking) Viewer.talk(false) else start(); true }
            }, contentAlignment = Alignment.Center) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Rounded.Mic, null, tint = when { talking -> p.onCoral; live -> p.ink; else -> p.muted })
                Text(if (talking) "Talking. Let go to stop." else if (live) "Hold to talk" else "Talk works once the picture is live", style = Type.strong, color = when { talking -> p.onCoral; live -> p.ink; else -> p.muted })
            }
        }
        if (blocked) Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.surface).padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("The microphone is blocked for Goose Cam. Allow it in Settings.", style = Type.small, color = p.ink, modifier = Modifier.weight(1f))
            LinkButton("Open Settings", p.coralText) { ctx.startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))) }
        }
    }
}

/** The few tools used most, in a grid that never scrolls sideways. Night, light and flip live in the Camera sheet. */
@Composable
private fun Tools(s: CamState?, live: Boolean, snapper: Snapper, p: Palette, full: Boolean, onFull: () -> Unit, open: (String) -> Unit) {
    val muted by Viewer.muted.collectAsState()
    val haptic = LocalHapticFeedback.current
    val c = s?.cam
    val rec = s?.recording == true
    val tools = buildList<@Composable (Modifier) -> Unit> {
        add { m -> Tool(if (muted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp, "Sound", on = !muted, p = p, modifier = m, description = if (muted) "Sound is off. Turn it on" else "Sound is on. Turn it off") { Viewer.mute(!muted) } }
        add { m -> Tool(Icons.Rounded.PhotoCamera, "Photo", enabled = live, p = p, modifier = m) { snapper.take?.invoke { Viewer.savePhoto(it) }; haptic.performHapticFeedback(HapticFeedbackType.LongPress) } }
        if (c != null) add { m -> Tool(if (c.light > 0) Icons.Rounded.FlashlightOn else Icons.Rounded.FlashlightOff, if (c.light > 0) "Light ${c.light}%" else "Light", on = c.light > 0, p = p, modifier = m, description = if (c.light > 0) "Light is on at ${c.light} percent. Turn it off" else "Turn on the light at ${c.lastLight} percent") {
            // A tap brings back the last brightness someone chose; the Camera sheet has the rest.
            Viewer.set("light" to if (c.light > 0) 0 else c.lastLight)
        } }
        add { m -> Tool(if (rec) Icons.Rounded.Stop else Icons.Rounded.FiberManualRecord, if (rec) "Stop" else "Record", on = rec, enabled = s != null, p = p, modifier = m, description = if (rec) "Stop recording" else "Record a clip") { Viewer.command(if (rec) "stop-record" else "record") } }
        if (!full) {
            add { m -> Tool(Icons.Rounded.MusicNote, "Sounds", on = s?.sound != null, enabled = s != null, p = p, modifier = m) { open("sounds") } }
            add { m -> Tool(Icons.Rounded.Videocam, "Camera", on = c != null && (c.night == "on" || c.nightActive || c.light > 0), enabled = c != null, p = p, modifier = m, description = "Camera: night view, light and flip camera") { open("camera") } }
        }
        add { m -> Tool(if (full) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen, "Full screen", on = full, p = p, modifier = m, description = if (full) "Exit full screen" else "Full screen") { onFull() } }
        if (!full) add { m -> Tool(Icons.Rounded.Settings, "Settings", p = p, modifier = m) { open("settings") } }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = 8.dp
        val most = ((maxWidth + gap) / (72.dp + gap)).toInt().coerceAtLeast(3)
        val rows = (tools.size + most - 1) / most
        val per = (tools.size + rows - 1) / rows
        val slot: Dp = (maxWidth - gap * (per - 1)) / per
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (row in tools.chunked(per)) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap, Alignment.CenterHorizontally)) {
                for (t in row) t(Modifier.width(slot))
            }
        }
    }
}

@Composable
private fun Sound(s: CamState?, online: Boolean) {
    val p = pal
    val history by Viewer.history.collectAsState()
    val level by Viewer.level.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SoundMeter(history, level, s?.s?.threshold ?: 72, s?.s?.listen ?: true, { Viewer.set("threshold" to it) })
    }
}

@Composable
private fun SectionHead(title: String, action: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = Type.head, modifier = Modifier.weight(1f).semantics { heading() })
        action?.invoke()
    }
}

@Composable
private fun TopLine(s: CamState?, online: Boolean, modifier: Modifier = Modifier, open: (String) -> Unit) {
    val events by Viewer.events.collectAsState()
    val seen by Viewer.cameraSeen.collectAsState()
    Header(s, online, seen, events, modifier) { if (s?.paused == true) Viewer.resume() else open("pause") }
}

@Composable
private fun History(s: CamState?, play: (Clip, File) -> Unit, edge: Dp) {
    val p = pal
    val events by Viewer.events.collectAsState()
    val clips by Viewer.clips.collectAsState()
    val loaded by Viewer.clipsLoaded.collectAsState()
    val more by Viewer.moreClips.collectAsState()
    val dl by Viewer.download.collectAsState()
    var shown by remember { mutableIntStateOf(12) }
    // Non-null while picking clips to delete together.
    var picked by remember { mutableStateOf<Set<String>?>(null) }
    var sure by remember { mutableStateOf(false) }
    LaunchedEffect(sure) { if (sure) { delay(3000); sure = false } }
    LaunchedEffect(clips) { picked = picked?.filter { id -> clips.any { it.id == id } }?.toSet() }
    fun watch(c: Clip) = Viewer.fetch(c.id, c.size) { f -> if (f != null) play(c, f) }
    Column(verticalArrangement = Arrangement.spacedBy(32.dp)) {
        DayStrip(events)

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionHead("Clips") {
                when {
                    picked != null -> LinkButton("Done", p.ink) { picked = null; sure = false }
                    clips.isNotEmpty() -> Row(verticalAlignment = Alignment.CenterVertically) {
                        if (s != null) Text("${s.usedMb} MB", style = Type.small, color = p.muted)
                        LinkButton("Select", p.ink) { picked = emptySet() }
                    }
                    s != null -> Text("${s.usedMb} MB on the tablet", style = Type.small, color = p.muted)
                }
            }
            when {
                !loaded && s == null -> Empty("Clips appear when the camera is online.")
                !loaded -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = p.muted, trackColor = p.raised, strokeWidth = 2.dp)
                    Text("Loading clips", style = Type.body, color = p.muted)
                }
                clips.isEmpty() -> Empty("No clips yet. The tablet records by itself after a loud noise, or press Record.")
                else -> LazyRow(Modifier.fillMaxWidth().bleed(edge), contentPadding = PaddingValues(horizontal = edge), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(clips, key = { it.id }) { c ->
                        val sel = picked
                        ClipCard(c, dl?.takeIf { it.id == c.id }?.part, selecting = sel != null, picked = sel?.contains(c.id) == true) {
                            if (sel == null) watch(c) else { picked = if (c.id in sel) sel - c.id else sel + c.id; sure = false }
                        }
                    }
                    if (more && picked == null) item { Press({ Viewer.loadMoreClips() }, Modifier.width(120.dp).aspectRatio(.75f).clip(RoundedCornerShape(18.dp)).background(p.surface)) { Text("Older clips", style = Type.strong, color = p.ink) } }
                }
            }
            picked?.let { sel ->
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    LinkButton(if (sel.size == clips.size) "Select none" else "Select all", p.ink) { picked = if (sel.size == clips.size) emptySet() else clips.map { it.id }.toSet(); sure = false }
                    Box(Modifier.weight(1f)) {
                        BigButton(when { sel.isEmpty() -> "Pick clips to delete"; sure -> "Tap again to delete ${sel.size}"; else -> "Delete ${sel.size} clip${if (sel.size > 1) "s" else ""}" }, primary = sure, enabled = sel.isNotEmpty()) {
                            if (sure) { sel.forEach { Viewer.delete(it) }; picked = null; sure = false } else sure = true
                        }
                    }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionHead("What happened") { if (events.isNotEmpty()) LinkButton("Clear") { Viewer.clearEvents(); shown = 12 } }
            if (events.isEmpty()) Empty("All quiet. Loud noises and problems with the tablet show up here.")
            var lastDay = ""
            for (e in events.take(shown)) {
                val day = dayLabel(e.at)
                if (day != lastDay) { lastDay = day; Text(day, style = Type.small, color = p.muted, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)) }
                val clip = clips.find { it.id == e.clip }
                EventRow(e, e.clip != null, clip, dl?.takeIf { it.id == e.clip }?.part) {
                    // The clip may be older than the loaded page; the tablet finds it by id.
                    watch(clip ?: Clip(e.clip!!, e.at, 0, -1, "noise", e.level))
                }
            }
            if (events.size > shown) BigButton("Show older", primary = false) { shown += 12 }
        }
    }
}

@Composable
private fun EventRow(e: Event, hasClip: Boolean, clip: Clip?, part: Float?, open: () -> Unit) {
    val p = pal
    val row = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.surface)
    val body: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            val thumb = remember(clip?.thumb) { thumbOf(clip) }
            if (thumb != null) Image(thumb, null, Modifier.size(56.dp, 42.dp).clip(RoundedCornerShape(10.dp)), contentScale = ContentScale.Crop)
            else Box(Modifier.size(40.dp).clip(CircleShape).background(if (e.kind == "noise") p.coral.copy(alpha = .16f) else p.raised), contentAlignment = Alignment.Center) {
                Icon(when (e.kind) { "noise" -> Icons.Rounded.GraphicEq; "battery" -> Icons.Rounded.BatteryAlert; else -> Icons.Rounded.CloudOff }, null, tint = if (e.kind == "noise") p.coralText else p.muted, modifier = Modifier.size(22.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(when (e.kind) { "noise" -> "Loud noise, ${e.level} dB"; "battery" -> "Tablet battery at ${e.pct}%"; "offline" -> "Camera went offline"; else -> e.kind }, style = Type.body)
                Text(if (part != null) "Loading ${(part * 100).toInt()}%" else "${clock(e.at)}, ${ago(e.at)}", style = Type.small, color = p.muted)
            }
            if (hasClip) Icon(Icons.Rounded.PlayArrow, null, tint = p.muted)
        }
    }
    if (hasClip) Press(open, row) { body() } else Box(row) { body() }
}

@Composable
private fun Player(c: Clip, f: File, close: () -> Unit) {
    val v = OnVideo
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(confirm) { if (confirm) { delay(3000); confirm = false } }
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(v.ground).safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${clock(c.at)}, ${ago(c.at)}", style = Type.head, color = v.ink, modifier = Modifier.weight(1f))
                Press({ if (confirm) { Viewer.delete(c.id); close() } else confirm = true }, Modifier.clip(RoundedCornerShape(16.dp))) {
                    Text(if (confirm) "Delete?" else "Delete", style = Type.strong, color = if (confirm) v.coralText else v.ink, modifier = Modifier.background(v.raised).heightIn(min = 48.dp).padding(horizontal = 20.dp, vertical = 12.dp))
                }
                Press({ Viewer.saveClip(f) }, Modifier.clip(RoundedCornerShape(16.dp))) {
                    Text("Save", style = Type.strong, color = v.ink, modifier = Modifier.background(v.raised).heightIn(min = 48.dp).padding(horizontal = 20.dp, vertical = 12.dp))
                }
                Press(close, Modifier.size(48.dp).clip(CircleShape).background(v.raised)) { Icon(Icons.Rounded.Close, "Close", tint = v.ink) }
            }
            AndroidView({ ctx -> VideoView(ctx).apply { setVideoPath(f.path); setMediaController(MediaController(ctx).also { it.setAnchorView(this) }); setOnPreparedListener { it.start() } } }, Modifier.fillMaxWidth().weight(1f))
        }
    }
}

@Composable
private fun Sounds(s: CamState?) {
    val p = pal
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Play a sound at home", style = Type.title)
        Text("Plays through the tablet's speaker. To talk, hold the button on the main screen.", style = Type.body, color = p.muted)
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((id, name, note) in listOf(
            Triple("whistle", "Whistle", "Two short calls, to get attention"),
            Triple("squeak", "Squeaky toy", "Short squeaks"),
            Triple("heartbeat", "Heartbeat", "Slow and calm, for up to 10 minutes"),
            Triple("hush", "Soft noise", "Like rain, covers outside sounds, 10 minutes"),
        )) {
            val on = s?.sound == id
            Press({ if (on) Viewer.command("stop-sound") else Viewer.command("play", "sound" to id) }, Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(if (on) p.raised else p.ground)) {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text(name, style = Type.body); Text(note, style = Type.small, color = p.muted) }
                    Text(if (on) "Stop" else "Play", style = Type.strong, color = if (on) p.coralText else p.ink)
                }
            }
        }
    }
    Field("Tablet volume") {
        var vol by remember(s?.s?.volume) { mutableFloatStateOf((s?.s?.volume ?: 70).toFloat()) }
        Slider(vol, { vol = it }, valueRange = 0f..100f, onValueChangeFinished = { Viewer.set("volume" to vol.toInt()) }, colors = sliderColors())
    }
}

/** What the camera sees and how: kept out of the main row so the tools you use most stay in reach. */
@Composable
private fun PauseSheet(done: () -> Unit) {
    val p = pal
    Text("Pause the camera", style = Type.title)
    Text("Turns the camera and microphone off for everyone, including the web page. Nobody can watch, listen or record, and noise alerts stop. Old clips stay viewable.", style = Type.body, color = p.muted)
    BigButton("For 1 hour") { Viewer.pause(60); done() }
    BigButton("For 3 hours", primary = false) { Viewer.pause(180); done() }
    BigButton("Until I turn it back on", primary = false) { Viewer.pause(0); done() }
}

@Composable
private fun CameraSheet(s: CamState?) {
    val p = pal
    Text("Camera", style = Type.title)
    val c = s?.cam
    if (c == null) { Text("These appear when the camera is online.", style = Type.body, color = p.muted); return }
    Field("Night view", "Auto brightens the picture when the room gets dark. The tablet has no infrared, so in total darkness use the light.") {
        Choice(listOf("auto" to "Auto", "on" to "Always", "off" to "Off"), c.night) { Viewer.set("night" to it) }
    }
    run {
        val on = c.light > 0
        val until = if (on && c.torchUntil > 0) "On until ${clock(c.torchUntil)}." else if (on) "On until you turn it off." else "Off."
        Field("Light", "${if (c.torchMax > 0) "Low settings glow softly from the tablet's screen; higher ones use its flash." else "A soft glow from the tablet's screen."} It stays on with the camera off. $until") {
            var v by remember(c.light) { mutableFloatStateOf(c.light.toFloat()) }
            val n = v.roundToInt()
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (n == 0) "Off" else "$n%", style = Type.strong, modifier = Modifier.weight(1f))
                Text(when { n == 0 -> ""; com.hazy.puppycam.camera.flashOf(n, c.torchMax) > 0 -> "Flash, step ${com.hazy.puppycam.camera.flashOf(n, c.torchMax)} of ${c.torchMax}"; else -> "Soft glow from the screen" }, style = Type.small, color = p.muted)
            }
            Slider(v, { v = it }, valueRange = 0f..100f, colors = sliderColors(),
                onValueChangeFinished = { Viewer.set("light" to v.roundToInt()) },
                modifier = Modifier.semantics { contentDescription = "Light, ${v.roundToInt()} percent" })
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // Small steps at the bottom, where the difference matters at night.
                for (k in listOf(1, 3, 10, 25, 60, 100)) Box(Modifier.weight(1f)) { Choice(listOf(k to "$k%"), if (c.light == k) k else -1) { Viewer.set("light" to k) } }
            }
        }
        Field("Turn the light off after") {
            Choice(listOf(30 to "30 min", 120 to "2 hours", 480 to "8 hours", 0 to "Never"), c.lightMin) { Viewer.set("lightMin" to it) }
        }
    }
    Field("Flip camera", "Now using the ${if (c.facing == "front") "front" else "back"} camera.") {
        BigButton("Flip camera", primary = false) { Viewer.set("facing" to if (c.facing == "front") "back" else "front") }
    }
    if (c.zoom > 1.05f) BigButton("Reset zoom", primary = false) { Viewer.set("zoom" to 1f, "cx" to .5f, "cy" to .5f) }
}

@Composable private fun sliderColors() = SliderDefaults.colors(thumbColor = pal.ink, activeTrackColor = pal.coral, inactiveTrackColor = pal.raised)

/** A titled group in a sheet, with a hairline above so the groups scan quickly. */
@Composable
private fun Group(title: String, content: @Composable () -> Unit) {
    val p = pal
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(p.rule))
        Text(title, style = Type.head, modifier = Modifier.semantics { heading() })
        content()
    }
}

@Composable
private fun Settings(s: CamState?, signedOut: () -> Unit) {
    val p = pal
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    Text("Settings", style = Type.title)
    if (s == null) Text("Camera settings appear when the camera is online.", style = Type.body, color = p.muted)
    else {
        val o = s.s
        Group("Noise alerts") {
            SwitchRow("Listen for loud noises", "Set the level with the line on the sound graph.", o.listen) { Viewer.set("listen" to it) }
            Field("How long it must last", "Short sounds like a door can be ignored.") {
                Choice(listOf(0 to "Any noise", 2000 to "2 seconds", 5000 to "5 seconds"), o.holdMs) { Viewer.set("holdMs" to it) }
            }
            Field("Quiet time after an alert") {
                Choice(listOf(60 to "1 min", 300 to "5 min", 900 to "15 min", 1800 to "30 min"), o.cooldownS) { Viewer.set("cooldownS" to it) }
            }
            Field("After a loud noise, play") {
                Choice(listOf("" to "Nothing", "heartbeat" to "Heartbeat", "hush" to "Soft noise", "whistle" to "Whistle"), o.soothe) { Viewer.set("soothe" to it) }
            }
        }
        Group("Recording") {
            Field("Record by itself") { Choice(listOf("off" to "Never", "noise" to "On noise", "always" to "All the time"), o.record) { Viewer.set("record" to it) } }
            if (o.record == "noise") Field("Clip length", "Keeps going while it stays loud, up to 3 minutes.") {
                Choice(listOf(20 to "20 s", 30 to "30 s", 60 to "1 min", 120 to "2 min"), o.clipS) { Viewer.set("clipS" to it) }
            }
            if (o.record == "always") Text("Recording all the time keeps the camera on and uses much more battery and space.", style = Type.small, color = p.coralText)
            Field("Space for clips", "The oldest clips are removed first, yours last. ${s.freeMb / 1000} GB free on the tablet.") {
                Choice(listOf(2 to "2 GB", 5 to "5 GB", 10 to "10 GB", 25 to "25 GB"), o.maxGb) { Viewer.set("maxGb" to it) }
            }
        }
        Group("Picture") {
            Field("Quality", "Lower quality saves the tablet's battery and works better on mobile data.") {
                Choice(listOf("saver" to "Saver", "auto" to "Balanced", "high" to "Sharp"), o.quality) { Viewer.set("quality" to it) }
            }
        }
    }
    Group("This phone") { Alerts(); HomePause() }
    Group("Signed in") { Devices() }
    Group("Account") {
        Password()
        BigButton("Sign out", primary = false) { scope.launch { Push.unregister(ctx); Presence.auto = false; runCatching { App.it.account.call("POST", "/api/presence", obj("auto" to false)) }; Presence.setUp(ctx); Viewer.stop(); App.it.account.logout(); signedOut() } }
    }
}

private fun nextEight(): Long = Calendar.getInstance().apply {
    val now = timeInMillis
    set(Calendar.HOUR_OF_DAY, 8); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    if (timeInMillis <= now) add(Calendar.DAY_OF_YEAR, 1)
}.timeInMillis

@Composable
private fun Alerts() {
    val p = pal
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var on by remember { mutableStateOf(Push.wanted) }
    var until by remember { mutableLongStateOf(0L) }
    var pick by remember { mutableStateOf<String?>(null) }
    var said by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { runCatching { App.it.account.call("GET", "/api/me") }.onSuccess { until = it.num("muteUntil")?.toLong() ?: 0 } }
    val paused = on && until > System.currentTimeMillis()
    val status = when {
        !on -> "Off. Nothing from Goose Cam buzzes this phone."
        paused -> "Alerts paused until ${clock(until)}"
        Push.status == null || Push.status == "ok" -> "On. Loud noises and problems with the tablet reach this phone."
        else -> "On, but not working yet (${Push.status}). Send a test to check."
    }
    SwitchRow("Alerts", status, on) { v ->
        on = v; Push.wanted = v
        scope.launch {
            if (v) runCatching { Push.register(ctx) }
            else { Push.unregister(ctx); runCatching { App.it.account.call("DELETE", "/api/push") } }
        }
    }
    if (on) {
        Field("Pause alerts") {
            Choice(listOf("off" to "Off", "1h" to "1 hour", "8am" to "Until 8 am", "8h" to "8 hours"), if (paused) pick ?: "" else "off") { k ->
                val t = when (k) { "1h" -> System.currentTimeMillis() + 3_600_000; "8am" -> nextEight(); "8h" -> System.currentTimeMillis() + 8 * 3_600_000L; else -> 0L }
                scope.launch {
                    runCatching { App.it.account.call("POST", "/api/push/mute", obj("until" to t)) }
                        .onSuccess { until = t; pick = k; said = null }.onFailure { said = it.message }
                }
            }
        }
        BigButton("Send a test notification", primary = false) {
            scope.launch {
                said = runCatching { Push.register(ctx); delay(2500); App.it.account.call("POST", "/api/push/test") }
                    .map { if ((it.num("sent")?.toInt() ?: 0) > 0) "Sent. It should arrive in a few seconds." else "This phone is not set up for notifications yet (${Push.status ?: "waiting for Google Play services"}). Try again in a minute." }
                    .getOrElse { it.message }
            }
        }
    }
    said?.let { Text(it, style = Type.small, color = p.muted) }
}

@Composable
private fun HomePause() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var on by remember { mutableStateOf(Presence.auto) }
    val home by Presence.home.collectAsState()
    LaunchedEffect(on) { if (on) Presence.check() }
    val status = when {
        !on -> "While this phone is on the home Wi-Fi, loud noises do not buzz anyone. You can still look in, talk and record."
        home == true -> "You are home, so noise alerts are quiet. Battery and offline alerts still come."
        home == false -> "You are away, so noise alerts are on. They go quiet when this phone joins the home Wi-Fi."
        else -> "Checking where this phone is"
    }
    SwitchRow("Quiet alerts while I'm home", status, on) { v ->
        on = v; Presence.auto = v; Presence.setUp(ctx)
        scope.launch { Presence.check() }
    }
}

@Composable
private fun Devices() {
    val p = pal
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf<List<JsonObject>?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<String?>(null) }
    suspend fun load() {
        runCatching { (App.it.account.call("GET", "/api/sessions")["sessions"] as JsonArray).map { it.jsonObject } }
            .onSuccess { list = it; failed = null }.onFailure { failed = it.message ?: "The list could not be loaded." }
    }
    LaunchedEffect(Unit) { load() }
    LaunchedEffect(confirm) { if (confirm != null) { delay(4000); confirm = null } }
    Text("Remove anything you do not recognise. It loses access at once.", style = Type.small, color = p.muted)
    val l = list
    when {
        l == null && failed != null -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(failed!!, style = Type.body, color = p.coralText)
            BigButton("Try again", primary = false) { failed = null; scope.launch { load() } }
        }
        l == null -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator(Modifier.size(18.dp), color = p.muted, trackColor = p.raised, strokeWidth = 2.dp)
            Text("Loading", style = Type.body, color = p.muted)
        }
        else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (d in l) {
                val id = d.str("id") ?: continue
                val me = d.bool("me") == true
                val camera = d.bool("camera") == true || d.str("role") == "camera"
                val asking = confirm == id
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.ground).padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${d.str("name")}${if (me) " (this phone)" else ""}", style = Type.body)
                            Text("${if (d.str("kind") == "web") "Web page" else "App"}${d.str("role")?.let { ", online as $it" } ?: ""}, last seen ${ago(d.num("seen")?.toLong() ?: 0)}", style = Type.small, color = p.muted)
                        }
                        if (!me) LinkButton(if (asking) "Remove?" else "Remove", p.coralText) {
                            if (!asking) confirm = id
                            else scope.launch {
                                confirm = null
                                runCatching { App.it.account.call("POST", "/api/sessions/revoke", obj("id" to id)) }.onFailure { failed = it.message }
                                load()
                            }
                        }
                    }
                    if (asking && camera) Text("This signs out the tablet. You will need to sign in on it again.", style = Type.small, color = p.coralText, modifier = Modifier.padding(end = 12.dp, bottom = 4.dp))
                }
            }
            failed?.let { Text(it, style = Type.small, color = p.coralText) }
        }
    }
}

@Composable
private fun Password() {
    val p = pal
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var cur by remember { mutableStateOf("") }; var next by remember { mutableStateOf("") }
    var said by remember { mutableStateOf<String?>(null) }
    if (!open) { BigButton("Change the password", primary = false) { open = true }; return }
    val colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = p.coral, unfocusedBorderColor = p.rule, cursorColor = p.coral)
    Field("Change the password", "Everyone else is signed out and signs in with the new one. The camera stays on.") {
        OutlinedTextField(cur, { cur = it }, label = { Text("Current password") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), colors = colors, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp))
        OutlinedTextField(next, { next = it }, label = { Text("New password, at least 10 characters") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), colors = colors, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp))
        BigButton("Save the new password", enabled = next.length >= 10 && cur.isNotEmpty()) {
            scope.launch { said = runCatching { App.it.account.call("POST", "/api/password", obj("current" to cur, "next" to next)) }.map { cur = ""; next = ""; "Changed." }.getOrElse { it.message } }
        }
        said?.let { Text(it, style = Type.small, color = p.muted) }
    }
}
