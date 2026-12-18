package com.hazy.puppycam.rtc

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaRecorder
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.JavaAudioDeviceModule
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

/** WebRTC setup shared by the camera and the viewer. */
class Rtc(
    ctx: Context,
    onSamples: ((JavaAudioDeviceModule.AudioSamples) -> Unit)? = null,
    onMicState: ((Boolean) -> Unit)? = null,
    camera: Boolean = onSamples != null,
) {
    val egl: EglBase = EglBase.create()
    private val adm: JavaAudioDeviceModule
    val factory: PeerConnectionFactory

    init {
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(ctx.applicationContext).createInitializationOptions())
        adm = JavaAudioDeviceModule.builder(ctx.applicationContext)
            // The camera uses VOICE_RECOGNITION, the flat, calibrated path with no vendor filter that would hide a whimper.
            // A phone only records to talk, so it takes the voice path with the phone's own echo canceller.
            .setAudioSource(if (camera) MediaRecorder.AudioSource.VOICE_RECOGNITION else MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            .setUseHardwareAcousticEchoCanceler(!camera).setUseHardwareNoiseSuppressor(!camera)
            // Media usage plays through the loudspeakers instead of an earpiece.
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .apply {
                if (onSamples != null) setSamplesReadyCallback { onSamples(it) }
                if (onMicState != null) setAudioRecordStateCallback(object : JavaAudioDeviceModule.AudioRecordStateCallback {
                    override fun onWebRtcAudioRecordStart() = onMicState(true)
                    override fun onWebRtcAudioRecordStop() = onMicState(false)
                })
            }
            .createAudioDeviceModule()
        factory = PeerConnectionFactory.builder().setAudioDeviceModule(adm)
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory()
    }

    fun config(ice: List<PeerConnection.IceServer>) = PeerConnection.RTCConfiguration(ice).apply {
        sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
        continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.DISABLED
    }

    fun audioConstraints() = MediaConstraints().apply {
        mandatory += MediaConstraints.KeyValuePair("googEchoCancellation", "true")
        mandatory += MediaConstraints.KeyValuePair("googNoiseSuppression", "false")
        mandatory += MediaConstraints.KeyValuePair("googAutoGainControl", "true")
        mandatory += MediaConstraints.KeyValuePair("googHighpassFilter", "true")
    }

    fun dispose() { factory.dispose(); adm.release(); egl.release() }
}

suspend fun PeerConnection.offer(): SessionDescription = sdp { createOffer(it, MediaConstraints()) }!!
suspend fun PeerConnection.answer(): SessionDescription = sdp { createAnswer(it, MediaConstraints()) }!!
suspend fun PeerConnection.setLocal(d: SessionDescription) { sdp { setLocalDescription(it, d) } }
suspend fun PeerConnection.setRemote(d: SessionDescription) { sdp { setRemoteDescription(it, d) } }

private suspend fun sdp(f: (SdpObserver) -> Unit): SessionDescription? = suspendCoroutine { c ->
    f(object : SdpObserver {
        override fun onCreateSuccess(d: SessionDescription) = c.resume(d)
        override fun onSetSuccess() = c.resume(null)
        override fun onCreateFailure(e: String?) = c.resumeWithException(IllegalStateException(e))
        override fun onSetFailure(e: String?) = c.resumeWithException(IllegalStateException(e))
    })
}

open class PeerEvents : PeerConnection.Observer {
    override fun onSignalingChange(s: PeerConnection.SignalingState) {}
    override fun onIceConnectionChange(s: PeerConnection.IceConnectionState) {}
    override fun onIceConnectionReceivingChange(b: Boolean) {}
    override fun onIceGatheringChange(s: PeerConnection.IceGatheringState) {}
    override fun onIceCandidate(c: IceCandidate) {}
    override fun onIceCandidatesRemoved(c: Array<out IceCandidate>) {}
    override fun onAddStream(s: MediaStream) {}
    override fun onRemoveStream(s: MediaStream) {}
    override fun onDataChannel(d: DataChannel) {}
    override fun onRenegotiationNeeded() {}
}
