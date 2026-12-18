package com.hazy.puppycam

import android.app.PictureInPictureParams
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import com.hazy.puppycam.camera.CameraService
import com.hazy.puppycam.push.Push
import com.hazy.puppycam.ui.CameraHome
import com.hazy.puppycam.ui.PuppyTheme
import com.hazy.puppycam.ui.ViewerHome
import com.hazy.puppycam.ui.Welcome
import com.hazy.puppycam.ui.pal
import com.hazy.puppycam.viewer.Call
import com.hazy.puppycam.viewer.Presence
import com.hazy.puppycam.viewer.Viewer
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val pip = mutableStateOf(false)
    private var started = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        enableEdgeToEdge()
        handle(intent)
        lifecycleScope.launch {
            combine(Viewer.call, Viewer.video) { c, v -> c == Call.LIVE && v != null }.collect { live ->
                setPictureInPictureParams(PictureInPictureParams.Builder().setAspectRatio(Rational(4, 3)).setAutoEnterEnabled(live && App.it.account.role == "viewer").setSeamlessResizeEnabled(true).build())
            }
        }
        setContent {
            PuppyTheme {
                var tick by remember { mutableIntStateOf(0) }
                val out by Viewer.signedOut.collectAsState()
                val service by CameraService.state.collectAsState()
                val role = remember(tick, out, service == null) { if (App.it.account.token == null) "" else App.it.account.role }
                Box(Modifier.fillMaxSize().background(pal.ground)) {
                    when (role) {
                        "camera" -> CameraHome { tick++ }
                        "viewer" -> ViewerHome(pip.value) { tick++ }
                        else -> Welcome { tick++; if (started && App.it.account.role == "viewer") Viewer.show() }
                    }
                }
            }
        }
    }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); handle(i) }
    private fun handle(i: Intent) {
        // Only our own notifications carry the key; another app cannot open live view or wake the screen.
        val ours = i.getStringExtra("key") == App.it.intentKey
        if (ours && i.getBooleanExtra("resume", false) && App.it.account.role == "camera") { setShowWhenLocked(true); setTurnScreenOn(true) }
        if (ours && i.getBooleanExtra("live", false) && App.it.account.role == "viewer") Viewer.watch()
        i.removeExtra("resume"); i.removeExtra("live"); i.removeExtra("key")
    }
    override fun onStart() {
        super.onStart(); started = true
        val a = App.it.account
        if (a.token != null && a.role == "viewer") {
            Viewer.show()
            // Renew the alert subscription once per launch: if the server ever dropped it, alerts would stop without a sign.
            if (Push.wanted && !Push.renewed) { Push.renewed = true; lifecycleScope.launch { runCatching { Push.register(this@MainActivity) } } }
            // Opening the app tells home where this phone is at once, instead of at the next 15-minute check.
            if (Presence.auto) { Presence.setUp(this); lifecycleScope.launch { Presence.check() } }
        }
    }
    override fun onResume() {
        super.onResume()
        // The app is on screen now, which is the only moment Android allows a camera service to start.
        if (App.it.account.role == "camera" && App.it.account.token != null && CameraService.wanted && CameraService.current == null && CameraService.ready(this)) CameraService.start(this)
    }
    override fun onStop() {
        super.onStop(); started = false
        if (App.it.account.role == "viewer") Viewer.hide()
    }
    override fun onPictureInPictureModeChanged(on: Boolean, c: Configuration) { super.onPictureInPictureModeChanged(on, c); pip.value = on }
}
