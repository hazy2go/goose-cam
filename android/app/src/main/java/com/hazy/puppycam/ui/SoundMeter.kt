package com.hazy.puppycam.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp

const val LOW = 30f
const val HIGH = 105f

fun loudnessWord(db: Int) = when {
    db < 42 -> "a quiet room"
    db < 55 -> "soft talking"
    db < 66 -> "normal talking"
    db < 75 -> "a raised voice or whining"
    db < 88 -> "barking"
    else -> "very loud barking"
}

/** The last minute of sound at home, with the alert limit as a line you can drag. */
@Composable
fun SoundMeter(history: IntArray, level: Int, limit: Int, listening: Boolean, onLimit: (Int) -> Unit, modifier: Modifier = Modifier) {
    val p = pal
    var drag by remember { mutableStateOf<Float?>(null) }
    val shown = drag?.toInt() ?: limit
    val start by rememberUpdatedState(limit); val commit by rememberUpdatedState(onLimit)
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Sound at home", style = Type.head)
            Spacer(Modifier.weight(1f))
            Text(if (history.isEmpty()) "waiting for sound" else "about $level dB", style = Type.small, color = if (listening && level >= shown && history.isNotEmpty()) p.coralText else p.muted)
        }
        Canvas(Modifier.padding(top = 10.dp).fillMaxWidth().height(116.dp).clip(RoundedCornerShape(16.dp)).background(p.surface)
            .semantics {
                contentDescription = "Alert limit"; progressBarRangeInfo = ProgressBarRangeInfo(shown.toFloat(), 35f..105f)
                setProgress { v -> commit(v.toInt().coerceIn(35, 105)); true }
            }
            .pointerInput(listening) {
                if (listening) detectVerticalDragGestures(
                    onDragStart = { drag = start.toFloat() }, onDragCancel = { drag = null },
                    onDragEnd = { drag?.let { commit(it.toInt()) }; drag = null },
                ) { c, dy -> c.consume(); drag = ((drag ?: start.toFloat()) - dy / size.height * (HIGH - LOW)).coerceIn(35f, 105f) }
            }) {
            val n = 100; val gap = 2.dp.toPx(); val bw = (size.width - gap * (n - 1)) / n
            fun y(db: Float) = size.height * (1 - ((db - LOW) / (HIGH - LOW)).coerceIn(0f, 1f))
            // Three readings per bar, so a minute fits on a phone.
            for (b in 0 until n) {
                val end = history.size - (n - 1 - b) * 3
                if (end <= 0) continue
                var v = 0; for (i in maxOf(0, end - 3) until end) v = maxOf(v, history[i])
                val top = minOf(y(v.toFloat()), size.height - 3.dp.toPx())
                drawRoundRect(if (listening && v >= shown) p.coral else p.muted.copy(alpha = .55f), Offset(b * (bw + gap), top), Size(bw, size.height - top), CornerRadius(bw / 2))
            }
            if (listening) {
                val ly = y(shown.toFloat())
                drawLine(p.ink, Offset(0f, ly), Offset(size.width, ly), (if (drag != null) 2.5f else 1.5f).dp.toPx())
                drawRoundRect(p.ink, Offset(size.width - 44.dp.toPx(), ly - 9.dp.toPx()), Size(32.dp.toPx(), 18.dp.toPx()), CornerRadius(9.dp.toPx()))
                for (k in -1..1) drawLine(p.ground, Offset(size.width - 34.dp.toPx(), ly + k * 4.dp.toPx()), Offset(size.width - 22.dp.toPx(), ly + k * 4.dp.toPx()), 1.5.dp.toPx())
            }
        }
        Text(if (listening) "Alerts above $shown dB, about as loud as ${loudnessWord(shown)}. Drag the line to change it." else "Noise alerts are off. Turn them on in settings.", style = Type.small, color = p.muted, modifier = Modifier.padding(top = 8.dp))
    }
}
