package com.hazy.puppycam.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.app.Activity
import android.os.SystemClock
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.hazy.puppycam.App
import com.hazy.puppycam.camera.CameraService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The tablet's own screen. Mostly there to say the camera is on; it works the same with the screen off. */
@SuppressLint("BatteryLife")
@Composable
fun CameraHome(signedOut: () -> Unit) {
    val p = pal
    val ctx = LocalContext.current
    val state by CameraService.state.collectAsState()
    val online by CameraService.online.collectAsState()
    val msg by CameraService.message.collectAsState()
    val level by CameraService.level.collectAsState()
    val scope = rememberCoroutineScope()
    var preview by remember { mutableStateOf(false) }
    var resumed by remember { mutableStateOf(true) }
    val power = ctx.getSystemService(PowerManager::class.java)
    var unrestricted by remember { mutableStateOf(power.isIgnoringBatteryOptimizations(ctx.packageName)) }
    var overlay by remember { mutableStateOf(Settings.canDrawOverlays(ctx)) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) { resumed = true; unrestricted = power.isIgnoringBatteryOptimizations(ctx.packageName); overlay = Settings.canDrawOverlays(ctx) }
            if (e == Lifecycle.Event.ON_PAUSE) { resumed = false; preview = false }
        }
        owner.lifecycle.addObserver(o); onDispose { owner.lifecycle.removeObserver(o) }
    }
    val svc = CameraService.current
    DisposableEffect(svc, resumed) { svc?.levelOnScreen = resumed; onDispose { svc?.levelOnScreen = false } }
    // The preview costs power, so it switches itself off.
    LaunchedEffect(preview) { if (preview) { delay(120_000); preview = false } }

    // After 30 s without a touch the screen goes black at the lowest brightness, so it does not light up the room.
    var touched by remember { mutableLongStateOf(0L) }
    var dark by remember { mutableStateOf(false) }
    LaunchedEffect(touched, preview, dark) { if (!dark && !preview) { delay(30_000); dark = true } }
    val activity = ctx as? Activity
    DisposableEffect(dark, activity) {
        val w = activity?.window
        fun bright(v: Float) { w?.let { it.attributes = it.attributes.apply { screenBrightness = v } } }
        val bars = w?.let { WindowCompat.getInsetsController(it, it.decorView) }
        if (dark) { bright(0.01f); bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE; bars?.hide(WindowInsetsCompat.Type.systemBars()) }
        onDispose { bright(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE); bars?.show(WindowInsetsCompat.Type.systemBars()) }
    }

    Box(Modifier.fillMaxSize().pointerInput(Unit) {
        awaitPointerEventScope { while (true) { if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Press) touched = SystemClock.elapsedRealtime() } }
    }) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            val s = state
            GooseMark(56.dp)
            Text(when { s == null -> "Camera is off"; s.paused -> "Paused by ${s.pausedBy ?: "someone"}"; !online -> "Connecting"; s.watching.isNotEmpty() -> "${s.watching.distinct().joinToString(" and ")} watching"; else -> "Camera is on" }, style = Type.title)
            Text(when {
                s == null -> msg ?: "Turn it on and leave the tablet where it can see the room. Keep it on the charger."
                !online -> "The tablet is looking for the internet. It keeps trying by itself."
                else -> "You can turn the screen off. The camera wakes up when someone looks in, and the microphone listens for loud noises."
            }, style = Type.body, color = p.muted)

            if (s == null) BigButton("Turn the camera on") { if (CameraService.ready(ctx)) CameraService.start(ctx) }
            else {
                if (preview && svc != null) Box(Modifier.fillMaxWidth().aspectRatio(4f / 3f).clip(RoundedCornerShape(16.dp)).background(p.surface)) {
                    VideoSurface(svc.egl, null, Modifier.fillMaxSize(), attach = svc::addPreview, detach = svc::removePreview)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    BigButton(if (preview) "Hide the picture" else "Check the picture", Modifier.weight(1f), primary = false) { preview = !preview }
                    BigButton("Turn off", Modifier.weight(1f), primary = false) { CameraService.current?.off() }
                }
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.surface).padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Line("Battery", "${s.battery}%${if (s.charging) ", charging" else ", not charging"}", warn = !s.charging)
                    Line("Sound here", "about ${level.toInt()} dB, alerts above ${s.s.threshold}")
                    Line("Picture", when { !s.cam.live -> "asleep until someone looks in"; s.cam.nightActive -> "night view"; else -> "live" })
                    Line("Clips", "${s.clips} saved, ${s.usedMb} MB")
                    if (s.recording) Line("Recording", "now", warn = true)
                }
            }
            if (!unrestricted) Note("Let Goose Cam run all the time", "Without this, Android may pause the camera at night to save battery.", "Allow") {
                ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
            }
            if (!overlay) Note("Come back after a restart", "Lets Goose Cam turn itself back on when the tablet restarts or updates.", "Allow") {
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")))
            }
            BigButton("Sign this tablet out", primary = false) {
                CameraService.current?.off()
                scope.launch { App.it.account.logout(); signedOut() }
            }
        }
    }
    if (dark) Box(Modifier.fillMaxSize().background(Color.Black).semantics { contentDescription = "The screen is dark so it does not light the room. Tap to wake it." }
        .pointerInput(Unit) { detectTapGestures { dark = false } })
    }
}

@Composable
private fun Line(k: String, v: String, warn: Boolean = false) {
    Row(Modifier.fillMaxWidth()) {
        Text(k, style = Type.body, color = pal.muted, modifier = Modifier.weight(1f))
        Text(v, style = Type.body, color = if (warn) pal.coralText else pal.ink)
    }
}

@Composable
fun Note(title: String, text: String, action: String, onClick: () -> Unit) {
    val p = pal
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.surface).padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, style = Type.head)
        Text(text, style = Type.body, color = p.muted)
        BigButton(action, onClick = onClick)
    }
}
