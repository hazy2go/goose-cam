package com.hazy.puppycam.camera

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.util.Base64
import com.hazy.puppycam.net.Clip
import com.hazy.puppycam.net.json
import kotlinx.serialization.encodeToString
import java.io.ByteArrayOutputStream
import java.io.File

/** Clips live only on the tablet, in the app's private storage. Viewers fetch them over the encrypted call. */
class Clips(ctx: Context) {
    private val dir = File(ctx.filesDir, "clips").apply { mkdirs() }
    private val all = ArrayList<Clip>()

    init {
        for (f in dir.listFiles().orEmpty()) {
            if (f.extension == "json") runCatching { json.decodeFromString<Clip>(f.readText()) }.getOrNull()?.takeIf { file(it.id).exists() }?.let { all += it } ?: f.delete()
        }
        // A recording cut off by a crash or an empty battery has no index and cannot be played.
        for (f in dir.listFiles().orEmpty()) if (f.extension == "mp4" && all.none { it.id == f.nameWithoutExtension }) f.delete()
        all.sortByDescending { it.at }
    }

    /** Ids come from the network, so only names we could have made ourselves are turned into a path. */
    fun file(id: String): File { require(id.matches(Regex("[a-z0-9-]{1,40}"))) { "bad clip id" }; return File(dir, "$id.mp4") }
    @Synchronized fun find(id: String) = all.find { it.id == id }
    @Synchronized fun page(before: Long) = all.filter { it.at < before }.take(24)
    @Synchronized fun count() = all.size
    @Synchronized fun usedBytes() = all.sumOf { it.size }
    fun freeBytes() = dir.usableSpace

    fun add(id: String, at: Long, kind: String, level: Int) {
        val f = file(id)
        var thumb: String? = null; var ms = 0L
        runCatching {
            MediaMetadataRetriever().use { r ->
                r.setDataSource(f.path)
                ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0
                r.getScaledFrameAtTime(minOf(1500, ms / 2) * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 160, 120)?.let { b ->
                    thumb = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 45, it) }.let { Base64.encodeToString(it.toByteArray(), Base64.NO_WRAP) }
                }
            }
        }
        if (ms == 0L) { f.delete(); return }
        val c = Clip(id, at, ms, f.length(), kind, level, thumb)
        File(dir, "$id.json").writeText(json.encodeToString(c))
        synchronized(this) { all.add(0, c); all.sortByDescending { it.at } }
    }
    @Synchronized fun delete(id: String) { file(id).delete(); File(dir, "$id.json").delete(); all.removeAll { it.id == id } }

    /** Keeps clips within [maxBytes] by removing the oldest. Ones you recorded yourself go last. */
    @Synchronized fun trim(maxBytes: Long) {
        while (all.isNotEmpty() && usedBytes() > maxBytes) delete((all.lastOrNull { it.kind != "manual" } ?: all.last()).id)
    }

    /**
     * When the tablet itself runs low, removes the oldest automatic clips just until [need] bytes fit.
     * Never your own clips. False if there is still not enough room.
     */
    @Synchronized fun room(need: Long): Boolean {
        if (freeBytes() >= 1_000_000_000L) return true
        while (freeBytes() < need) delete((all.lastOrNull { it.kind != "manual" } ?: return false).id)
        return true
    }
}
