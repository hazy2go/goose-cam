package com.hazy.puppycam.net

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

@Serializable
data class CamView(
    val facing: String = "back",
    val zoom: Float = 1f, val maxZoom: Float = 8f,
    val cx: Float = .5f, val cy: Float = .5f,
    /** The flash step in use (0 off); follows from light. */
    val torch: Int = 0, val torchMax: Int = 0,
    /** When the light turns itself off; 0 for no timer. */
    val torchUntil: Long = 0,
    /** The light, 0 to 100 %. Below the flash's first step it is a soft glow from the tablet's screen. */
    val light: Int = 0,
    /** The last light someone chose, for the quick Light button. */
    val lastLight: Int = 50,
    /** Turn the light off after this many minutes; 0 never. */
    val lightMin: Int = 30,
    /** auto, on, off */
    val night: String = "auto",
    val nightActive: Boolean = false,
    val live: Boolean = false,
)

@Serializable
data class CamSettings(
    val listen: Boolean = true,
    /** Estimated dB at the tablet. */
    val threshold: Int = 72,
    val holdMs: Int = 0,
    val cooldownS: Int = 60,
    /** off, noise, always */
    val record: String = "noise",
    val clipS: Int = 30,
    /** saver, auto, high */
    val quality: String = "auto",
    /** Sound played by itself after a loud noise; empty for none. */
    val soothe: String = "",
    val volume: Int = 70,
    val maxGb: Int = 5,
)

@Serializable
data class CamState(
    val battery: Int = 0, val charging: Boolean = false, val temp: Float = 0f,
    val watching: List<String> = emptyList(), val talking: String? = null,
    val recording: Boolean = false, val recSince: Long = 0,
    val cam: CamView = CamView(), val s: CamSettings = CamSettings(),
    val usedMb: Int = 0, val freeMb: Int = 0, val clips: Int = 0,
    val sound: String? = null, val since: Long = 0,
    /** Privacy pause: camera, microphone and recording off for everyone until pausedUntil (0: until resumed). */
    val paused: Boolean = false, val pausedBy: String? = null, val pausedUntil: Long = 0,
)

@Serializable
data class Clip(val id: String, val at: Long, val ms: Long, val size: Long, val kind: String, val level: Int = 0, val thumb: String? = null)

@Serializable
data class Event(val id: String, val kind: String, val at: Long, val level: Int = 0, val clip: String? = null, val pct: Int = 0)

@Serializable
data class Person(val id: String, val name: String)

fun obj(vararg p: Pair<String, Any?>): JsonObject = JsonObject(buildMap {
    for ((k, v) in p) when (v) {
        null -> {}
        is JsonElement -> put(k, v)
        is String -> put(k, JsonPrimitive(v))
        is Number -> put(k, JsonPrimitive(v))
        is Boolean -> put(k, JsonPrimitive(v))
        // A wrong value is a bug, but never one worth crashing the app over: leave the field out.
        else -> android.util.Log.e("PuppyCam", "obj: unsupported value for $k: ${v::class.java.simpleName}")
    }
})
fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
fun JsonObject.num(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull
fun JsonObject.bool(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull
fun JsonObject.child(k: String) = this[k] as? JsonObject
