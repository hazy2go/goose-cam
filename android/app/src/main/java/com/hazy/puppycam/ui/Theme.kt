package com.hazy.puppycam.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.hazy.puppycam.R

@Immutable
data class Palette(
    val ground: Color, val surface: Color, val raised: Color, val rule: Color, val ink: Color, val muted: Color,
    val coral: Color, val onCoral: Color, val coralText: Color, val error: Color, val ok: Color,
)
private val Dark = Palette(Color(0xFF120D0B), Color(0xFF1D1715), Color(0xFF292220), Color(0xFF3B3330), Color(0xFFF2EEE9), Color(0xFFAEA6A1), Color(0xFFEF8B7B), Color(0xFF1D1614), Color(0xFFEF8B7B), Color(0xFFF47B74), Color(0xFF76C788))
private val Light = Palette(Color(0xFFF8F4F1), Color(0xFFFDFBF8), Color(0xFFF1ECE8), Color(0xFFD9D3CF), Color(0xFF1D1614), Color(0xFF615955), Color(0xFFEF8B7B), Color(0xFF1D1614), Color(0xFFBB3D31), Color(0xFFBE2323), Color(0xFF21763C))
val LocalPalette = staticCompositionLocalOf { Dark }
val pal @Composable get() = LocalPalette.current
/** Controls that sit on the video always use the dark set. */
val OnVideo = Dark

val Sans = FontFamily(Font(R.font.general_sans_regular, FontWeight.Normal), Font(R.font.general_sans_medium, FontWeight.Medium), Font(R.font.general_sans_semibold, FontWeight.SemiBold))
object Type {
    val title = TextStyle(fontFamily = Sans, fontWeight = FontWeight.SemiBold, fontSize = 26.sp, lineHeight = 30.sp, letterSpacing = (-.02).em)
    val head = TextStyle(fontFamily = Sans, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 23.sp, letterSpacing = (-.01).em)
    val body = TextStyle(fontFamily = Sans, fontSize = 16.sp, lineHeight = 23.sp)
    val strong = body.copy(fontWeight = FontWeight.Medium)
    val small = TextStyle(fontFamily = Sans, fontSize = 14.sp, lineHeight = 19.sp)
}

/** True when the system asks for no animations; motion then snaps. */
@Composable
fun reducedMotion(): Boolean {
    val cr = LocalContext.current.contentResolver
    return remember { android.provider.Settings.Global.getFloat(cr, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
}
@Composable fun <T> motion(ms: Int) = if (reducedMotion()) snap<T>() else tween<T>(ms)

@Composable
fun PuppyTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val p = if (dark) Dark else Light
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = p.coral, onPrimary = p.onCoral, background = p.ground, onBackground = p.ink, surface = p.surface, onSurface = p.ink,
        surfaceVariant = p.raised, onSurfaceVariant = p.muted, outline = p.rule, error = p.error, surfaceContainerLow = p.surface, surfaceContainer = p.surface,
        surfaceContainerHigh = p.raised, surfaceContainerHighest = p.raised, secondaryContainer = p.raised, onSecondaryContainer = p.ink, inverseSurface = p.ink, inverseOnSurface = p.ground)
    MaterialTheme(colorScheme = scheme, typography = Typography(bodyLarge = Type.body, bodyMedium = Type.body, labelLarge = Type.strong, bodySmall = Type.small)) {
        CompositionLocalProvider(LocalPalette provides p, LocalContentColor provides p.ink, content = content)
    }
}

@Composable
fun Press(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, role: Role = Role.Button, content: @Composable () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val down by src.collectIsPressedAsState()
    val s by animateFloatAsState(if (down && enabled) .965f else 1f, motion(120), label = "press")
    Box(modifier.scale(s).clickable(src, null, enabled, role = role, onClick = onClick), contentAlignment = Alignment.Center) { content() }
}

@Composable
fun BigButton(text: String, modifier: Modifier = Modifier, primary: Boolean = true, enabled: Boolean = true, onClick: () -> Unit) {
    val p = pal
    Press(onClick, modifier, enabled) {
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(if (primary && enabled) p.coral else p.raised).heightIn(min = 52.dp).padding(horizontal = 20.dp, vertical = 14.dp), contentAlignment = Alignment.Center) {
            Text(text, style = Type.strong, color = when { !enabled -> p.muted; primary -> p.onCoral; else -> p.ink }, textAlign = TextAlign.Center)
        }
    }
}

/** Round control with its name below, so nobody has to guess what an icon means. */
@Composable
fun Tool(icon: ImageVector, label: String, on: Boolean = false, enabled: Boolean = true, modifier: Modifier = Modifier, p: Palette = pal, description: String? = null, onClick: () -> Unit) {
    val fill by animateColorAsState(when { on && enabled -> p.ink; else -> p.raised }, motion(160), label = "tool")
    Press(onClick, modifier.semantics(mergeDescendants = true) { description?.let { contentDescription = it }; if (on) stateDescription = "On" }, enabled) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.defaultMinSize(minWidth = 60.dp).padding(vertical = 4.dp)) {
            Box(Modifier.size(52.dp).clip(CircleShape).background(fill), contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(24.dp), tint = when { !enabled -> p.muted; on -> p.ground; else -> p.ink })
            }
            Text(label, style = Type.small.copy(fontSize = 13.sp), color = if (on && enabled) p.ink else p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A text action, quiet but with a full 48dp touch area. */
@Composable
fun LinkButton(text: String, color: Color = pal.muted, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Press(onClick, modifier.clip(RoundedCornerShape(12.dp)).sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
        Text(text, style = Type.small.copy(fontWeight = FontWeight.Medium), color = color, modifier = Modifier.padding(horizontal = 12.dp))
    }
}

@Composable
fun <T> Choice(options: List<Pair<T, String>>, value: T, modifier: Modifier = Modifier, onPick: (T) -> Unit) {
    val p = pal
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.raised).padding(3.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        for ((v, name) in options) {
            val on = v == value
            Box(Modifier.weight(1f).clip(RoundedCornerShape(9.dp)).background(if (on) p.surface else Color.Transparent)
                .then(if (on) Modifier.border(BorderStroke(1.dp, p.rule), RoundedCornerShape(9.dp)) else Modifier)
                .clickable(role = Role.RadioButton) { onPick(v) }.heightIn(min = 48.dp).padding(horizontal = 6.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                Text(name, style = Type.small.copy(fontWeight = if (on) FontWeight.Medium else FontWeight.Normal), color = if (on) p.ink else p.muted, textAlign = TextAlign.Center, maxLines = 2)
            }
        }
    }
}

@Composable
fun SwitchRow(title: String, note: String? = null, value: Boolean, onChange: (Boolean) -> Unit) {
    val p = pal
    Row(Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, null, role = Role.Switch) { onChange(!value) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f)) { Text(title, style = Type.body); if (note != null) Text(note, style = Type.small, color = p.muted) }
        Switch(value, onChange, colors = SwitchDefaults.colors(checkedTrackColor = p.coral, checkedThumbColor = p.onCoral, uncheckedTrackColor = p.raised, uncheckedThumbColor = p.muted, uncheckedBorderColor = p.rule))
    }
}

@Composable
fun Field(title: String, note: String? = null, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column { Text(title, style = Type.body); if (note != null) Text(note, style = Type.small, color = pal.muted) }
        content()
    }
}
