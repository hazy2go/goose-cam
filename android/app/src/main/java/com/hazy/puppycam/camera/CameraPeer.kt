package com.hazy.puppycam.camera

import com.hazy.puppycam.net.json
import com.hazy.puppycam.net.obj
import com.hazy.puppycam.net.str
import com.hazy.puppycam.rtc.PeerEvents
import com.hazy.puppycam.rtc.Rtc
import com.hazy.puppycam.rtc.offer
import com.hazy.puppycam.rtc.setLocal
import com.hazy.puppycam.rtc.setRemote
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.RtpTransceiver
import org.webrtc.SessionDescription
import org.webrtc.VideoTrack
import java.nio.ByteBuffer

/** One viewer's call. The camera makes the offer because it knows what there is to send. */
class CameraPeer(
    val id: String, val name: String, val media: Boolean,
    private val rtc: Rtc, private val scope: CoroutineScope, private val clips: Clips,
    private val send: (JsonObject) -> Unit, private val onGone: (CameraPeer) -> Unit,
) {
    private var pc: PeerConnection? = null
    private var files: DataChannel? = null
    private var transfer: Job? = null
    private var giveUp: Job? = null
    private val early = ArrayList<IceCandidate>()
    private var answered = false
    /** New per offer; signalling for any other call is stale and dropped. */
    private val call = (1..8).map { "abcdefghijklmnopqrstuvwxyz0123456789".random() }.joinToString("")
    val connected get() = pc?.connectionState() == PeerConnection.PeerConnectionState.CONNECTED

    suspend fun start(ice: List<PeerConnection.IceServer>, video: VideoTrack?, audio: AudioTrack?, bitrate: Int) {
        val p = rtc.factory.createPeerConnection(rtc.config(ice), object : PeerEvents() {
            override fun onIceCandidate(c: IceCandidate) = send(obj("t" to "ice", "to" to id, "call" to call, "candidate" to obj("candidate" to c.sdp, "sdpMid" to c.sdpMid, "sdpMLineIndex" to c.sdpMLineIndex)))
            override fun onConnectionChange(s: PeerConnection.PeerConnectionState) {
                scope.launch {
                    when (s) {
                        PeerConnection.PeerConnectionState.CONNECTED -> giveUp?.cancel()
                        // Wi-Fi to mobile data takes a few seconds; only then is the viewer really gone.
                        PeerConnection.PeerConnectionState.DISCONNECTED -> hangUpIn(15_000)
                        PeerConnection.PeerConnectionState.FAILED -> onGone(this@CameraPeer)
                        else -> {}
                    }
                }
            }
        }) ?: return onGone(this)
        pc = p
        hangUpIn(25_000)
        if (media) {
            p.addTransceiver(video, RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY, listOf("cam")))?.let { t ->
                val codecs = rtc.factory.getRtpSenderCapabilities(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO).codecs
                // H.264 first: both ends have it in hardware, which is what keeps the batteries happy.
                t.setCodecPreferences(codecs.sortedBy { if (it.name.equals("H264", true)) 0 else 1 })
                limit(bitrate)
            }
            p.addTransceiver(audio, RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_RECV, listOf("cam")))
        }
        files = p.createDataChannel("files", DataChannel.Init())?.also { it.registerObserver(fileRequests(it)) }
        val o = p.offer()
        if (pc !== p) return
        p.setLocal(o)
        send(obj("t" to "offer", "to" to id, "call" to call, "sdp" to o.description))
    }

    fun limit(bitrate: Int) {
        val s = pc?.senders?.firstOrNull { it.track()?.kind() == "video" } ?: return
        s.parameters = s.parameters.apply { encodings.forEach { it.maxBitrateBps = bitrate } }
    }

    /** A missing call id comes from an older viewer and is still accepted. */
    private fun ours(c: String?) = c == null || c == call

    suspend fun answer(sdp: String, c: String?) {
        val p = pc ?: return
        if (answered || !ours(c)) return
        answered = true
        p.setRemote(SessionDescription(SessionDescription.Type.ANSWER, sdp))
        early.forEach(p::addIceCandidate); early.clear()
    }
    fun ice(c: IceCandidate, callId: String?) { if (!ours(callId)) return; if (pc?.remoteDescription != null) pc?.addIceCandidate(c) else early += c }

    private fun hangUpIn(ms: Long) { giveUp?.cancel(); giveUp = scope.launch { delay(ms); onGone(this@CameraPeer) } }

    private fun fileRequests(ch: DataChannel) = object : DataChannel.Observer {
        override fun onBufferedAmountChange(previous: Long) {}
        override fun onStateChange() {}
        override fun onMessage(b: DataChannel.Buffer) {
            val bytes = ByteArray(b.data.remaining()).also(b.data::get)
            val wanted = runCatching { json.parseToJsonElement(String(bytes)).jsonObject.str("get") }.getOrNull() ?: return
            transfer?.cancel()
            transfer = scope.launch(Dispatchers.IO) { sendFile(ch, wanted) }
        }
    }
    private suspend fun sendFile(ch: DataChannel, clip: String) {
        fun say(o: JsonObject) = ch.send(DataChannel.Buffer(ByteBuffer.wrap(o.toString().toByteArray()), false))
        val c = clips.find(clip) ?: run { say(obj("error" to clip)); return }
        say(obj("id" to c.id, "size" to c.size, "mime" to "video/mp4"))
        clips.file(c.id).inputStream().use { f ->
            val buf = ByteArray(16_000)
            while (true) {
                while (ch.bufferedAmount() > 1_000_000) delay(10)
                val n = f.read(buf)
                if (n < 0) break
                if (!ch.send(DataChannel.Buffer(ByteBuffer.wrap(buf, 0, n), true))) return
            }
        }
        say(obj("done" to c.id))
    }

    fun close() {
        giveUp?.cancel(); transfer?.cancel()
        val p = pc ?: return
        pc = null
        files?.unregisterObserver(); files = null
        p.dispose()
    }
}
