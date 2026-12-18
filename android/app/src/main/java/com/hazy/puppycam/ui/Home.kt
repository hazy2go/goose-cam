package com.hazy.puppycam.ui

import android.graphics.BitmapFactory
import android.text.format.DateUtils
import android.util.Base64
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hazy.puppycam.R
import com.hazy.puppycam.net.CamState
import com.hazy.puppycam.net.Clip
import com.hazy.puppycam.net.Event
import kotlinx.coroutines.delay

private const val DAY = 24 * 60 * 60_000L

/** The current time, moving on once a minute, so "12 min ago" stays true while the screen is open. */
@Composable
fun minuteClock(): Long {
    val now by produceState(System.currentTimeMillis()) { while (true) { delay(30_000); value = System.currentTimeMillis() } }
    return now
}

fun ago(at: Long) = DateUtils.getRelativeTimeSpanString(at, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
fun clock(at: Long) = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(at)

/** "2 h 14 min", "35 min", "3 days". */
fun span(ms: Long): String {
    val min = ms / 60_000
    return when {
        min < 1 -> "a moment"
        min < 60 -> "$min min"
        min < 24 * 60 -> "${min / 60} h${if (min % 60 > 0) " ${min % 60} min" else ""}"
        else -> (min / (24 * 60)).let { "$it day${if (it > 1) "s" else ""}" }
    }
}

fun thumbOf(c: Clip?) = c?.thumb?.let { runCatching { Base64.decode(it, Base64.DEFAULT).let { b -> BitmapFactory.decodeByteArray(b, 0, b.size).asImageBitmap() } }.getOrNull() }

/** The goose mark: the app's icon, small. */
@Composable
fun GooseMark(size: Dp = 44.dp, pulse: Boolean = false) {
    val p = pal
    val still = reducedMotion()
    val beat = if (pulse && !still) rememberInfiniteTransition(label = "mark").animateFloat(1f, 1.08f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "beat").value else 1f
    Box(Modifier.size(size).scale(beat).clip(CircleShape).background(p.coral), contentAlignment = Alignment.Center) {
        Icon(painterResource(R.drawable.ic_goose), null, tint = p.onCoral, modifier = Modifier.size(size * .62f))
    }
}

/** One sentence about home right now, so opening the app answers "is everything all right?" before anything else. */
@Composable
fun Header(s: CamState?, online: Boolean, seen: Long?, events: List<Event>, modifier: Modifier = Modifier, onPause: (() -> Unit)? = null) {
    val p = pal
    val now = minuteClock()
    val lastNoise = events.filter { it.kind == "noise" }.maxOfOrNull { it.at }
    val noisy = lastNoise != null && now - lastNoise < 3 * 60_000
    val (title, sub) = when {
        !online -> "Can't reach home" to "No connection to the server. Trying again."
        s == null -> "The tablet is offline" to (seen?.let { "Last seen ${ago(it)}." } ?: "Waiting for the camera to connect.")
        s.paused -> "Camera paused" to "${s.pausedBy ?: "Someone"} paused it${if (s.pausedUntil > 0) " until ${clock(s.pausedUntil)}" else ""}. Nobody can watch or listen."
        s.recording && s.recSince > 0 -> "Recording now" to "Started ${ago(s.recSince)}."
        noisy -> "Goose is making noise" to "Loud ${ago(lastNoise!!)}. Look in to see what's up."
        lastNoise != null && now - lastNoise < 60 * 60_000 -> "Settling down" to "Last loud noise ${ago(lastNoise)}."
        else -> "All quiet at home" to (lastNoise?.let { "Nothing loud for ${span(now - it)}." } ?: "Nothing loud so far.")
    }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        GooseMark(pulse = noisy)
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.title.copy(fontSize = 24.sp, lineHeight = 28.sp), color = if (noisy || !online || s == null || s.paused) p.coralText else p.ink, modifier = Modifier.semantics { heading() })
            Text(sub, style = Type.small, color = p.muted)
        }
        if (s != null && onPause != null) Press(onPause, Modifier.size(48.dp).clip(CircleShape).background(if (s.paused) p.coral else p.raised).semantics { contentDescription = if (s.paused) "Resume the camera for everyone" else "Pause the camera for everyone" }) {
            Icon(if (s.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, null, tint = if (s.paused) p.onCoral else p.ink, modifier = Modifier.size(24.dp))
        }
        if (s != null && s.battery > 0) Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = "Tablet battery ${s.battery}%${if (s.charging) ", charging" else ""}" }) {
            Icon(if (s.charging) Icons.Rounded.BatteryChargingFull else Icons.Rounded.BatteryStd, null, tint = if (!s.charging && s.battery <= 15) p.error else p.muted, modifier = Modifier.size(20.dp))
            Text("${s.battery}%", style = Type.small, color = p.muted)
        }
    }
}

/** The last day at a glance: every loud moment as a mark, taller when louder. */
@Composable
fun DayStrip(events: List<Event>) {
    val p = pal
    val now = minuteClock()
    val day = events.filter { it.kind == "noise" && now - it.at in 0 until DAY }
    val said = when (day.size) { 0 -> "Nothing loud"; 1 -> "1 loud moment"; else -> "${day.size} loud moments" }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Last 24 hours", style = Type.head, modifier = Modifier.weight(1f).semantics { heading() })
            Text(said, style = Type.small, color = if (day.isEmpty()) p.muted else p.coralText)
        }
        Canvas(Modifier.fillMaxWidth().height(64.dp).semantics { contentDescription = "$said in the last 24 hours" }) {
            val r = 14.dp.toPx()
            drawRoundRect(p.surface, cornerRadius = CornerRadius(r, r))
            val pad = 10.dp.toPx()
            val w = size.width - pad * 2
            // A faint line every six hours.
            for (i in 1..3) { val x = pad + w * i / 4f; drawLine(p.rule, Offset(x, pad), Offset(x, size.height - pad), 1.dp.toPx()) }
            val stroke = 4.dp.toPx()
            for (e in day) {
                val x = pad + w * (1f - (now - e.at).toFloat() / DAY)
                val k = ((e.level - 50).coerceIn(0, 50) / 50f) * .75f + .25f
                val h = (size.height - pad * 2) * k
                drawLine(p.coral, Offset(x, size.height - pad), Offset(x, size.height - pad - h), stroke, StrokeCap.Round)
            }
        }
        Row(Modifier.fillMaxWidth()) {
            Text(clock(now - DAY), style = Type.small, color = p.muted, modifier = Modifier.weight(1f))
            Text(clock(now - DAY / 2), style = Type.small, color = p.muted)
            Text("Now", style = Type.small, color = p.muted, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.End)
        }
    }
}

/** A clip as a picture first: the thumbnail is what tells clips apart. */
@Composable
fun ClipCard(c: Clip, part: Float?, selecting: Boolean = false, picked: Boolean = false, open: () -> Unit) {
    val v = OnVideo
    val thumb = remember(c.thumb) { thumbOf(c) }
    val title = when (c.kind) { "noise" -> "Loud noise${if (c.level > 0) ", ${c.level} dB" else ""}"; "manual" -> "You recorded this"; else -> "Continuous" }
    val p = pal
    Press(open, Modifier.width(232.dp).clip(RoundedCornerShape(18.dp)).background(p.raised)
        .then(if (picked) Modifier.border(3.dp, p.coral, RoundedCornerShape(18.dp)) else Modifier)
        .semantics(mergeDescendants = true) { contentDescription = "$title, ${clock(c.at)}. ${if (selecting) if (picked) "Selected" else "Not selected" else "Play"}" }) {
        Box(Modifier.fillMaxWidth().aspectRatio(4f / 3f)) {
            thumb?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to v.ground.copy(alpha = 0f), .45f to v.ground.copy(alpha = 0f), 1f to v.ground.copy(alpha = .88f))))
            Text("${c.ms / 1000}s", style = Type.small.copy(fontSize = 12.sp), color = v.ink, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).clip(RoundedCornerShape(8.dp)).background(v.ground.copy(alpha = .7f)).padding(horizontal = 7.dp, vertical = 2.dp))
            if (selecting) Box(Modifier.align(Alignment.TopStart).padding(10.dp).size(28.dp).clip(CircleShape).background(if (picked) p.coral else v.ground.copy(alpha = .55f)).border(2.dp, if (picked) p.coral else v.ink, CircleShape), contentAlignment = Alignment.Center) {
                if (picked) Icon(Icons.Rounded.Check, null, tint = p.onCoral, modifier = Modifier.size(18.dp))
            }
            else Box(Modifier.align(Alignment.Center).size(44.dp).clip(CircleShape).background(v.ground.copy(alpha = .55f)), contentAlignment = Alignment.Center) {
                if (part != null) CircularProgressIndicator({ part }, Modifier.size(26.dp), color = v.ink, trackColor = v.raised, strokeWidth = 3.dp)
                else Icon(Icons.Rounded.PlayArrow, null, tint = v.ink, modifier = Modifier.size(26.dp))
            }
            Column(Modifier.align(Alignment.BottomStart).padding(12.dp)) {
                Text(title, style = Type.strong, color = v.ink)
                Text("${clock(c.at)}, ${ago(c.at)}", style = Type.small, color = v.muted)
            }
        }
    }
}

/** The same "nothing here" voice everywhere, with the goose beside it. */
@Composable
fun Empty(text: String) {
    val p = pal
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.surface).padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(painterResource(R.drawable.ic_goose), null, tint = p.muted, modifier = Modifier.size(22.dp))
        Text(text, style = Type.body, color = p.muted)
    }
}

/** Lets a row run edge to edge past its parent's side padding. */
fun Modifier.bleed(by: Dp) = layout { m, c ->
    val extra = (by * 2).roundToPx()
    val pl = m.measure(c.copy(minWidth = c.minWidth + extra, maxWidth = c.maxWidth + extra))
    layout(pl.width - extra, pl.height) { pl.place(-by.roundToPx(), 0) }
}

fun dayLabel(at: Long): String = when {
    DateUtils.isToday(at) -> "Today"
    DateUtils.isToday(at + DAY) -> "Yesterday"
    else -> java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(at)
}
