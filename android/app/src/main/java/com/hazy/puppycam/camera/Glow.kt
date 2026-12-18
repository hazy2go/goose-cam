package com.hazy.puppycam.camera

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * The gentlest light the tablet has: its own screen, warm and dim. The flash cannot go below its first step,
 * so everything below that is this glow. A uniform colour, so it does not mark the OLED panel.
 */
class Glow : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        // It shares a process with the camera, so nothing in here may ever crash it: any failure just closes the glow.
        try {
            setShowWhenLocked(true); setTurnScreenOn(true)
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            lifecycleScope.launch {
                level.collect { g ->
                    if (g <= 0f) { finish(); return@collect }
                    // Squared, so the bottom of the slider is very dark: 1% is barely a glow.
                    window.attributes = window.attributes.apply { screenBrightness = (0.004f + 0.996f * g * g).coerceIn(0.004f, 1f) }
                }
            }
            setContent {
                val g by level.collectAsState()
                val k = 0.12f + 0.88f * g
                Box(Modifier.fillMaxSize().background(Color(1f * k, 0.72f * k, 0.45f * k)))
            }
            // Only once the content is set does the window have a decor view to hide the bars on.
            runCatching { window.insetsController?.apply { hide(WindowInsets.Type.systemBars()); systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE } }
        } catch (e: Exception) { android.util.Log.e("PuppyCam", "glow", e); level.value = 0f; finish() }
    }

    @Deprecated("Back on the tablet itself turns the glow off.")
    override fun onBackPressed() { CameraService.current?.set(com.hazy.puppycam.net.obj("light" to 0)); super.onBackPressed() }

    companion object {
        val level = MutableStateFlow(0f)
        /** 0 turns the glow off. Showing it from the background needs "display over other apps", which the camera already asks for. */
        fun show(ctx: Context, g: Float): Boolean {
            val was = level.value
            level.value = g
            if (g <= 0f || was > 0f) return true
            if (!Settings.canDrawOverlays(ctx)) return false
            return runCatching { ctx.startActivity(Intent(ctx, Glow::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)) }.isSuccess
        }
    }
}
