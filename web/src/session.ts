import { useSyncExternalStore } from 'react'
import { api, type CamState, type Clip, type Event, type Me } from './api'
import { pushState } from './push'

export type Call = 'idle' | 'connecting' | 'live' | 'retrying'
type Snapshot = {
  me: Me | null; online: boolean; known: boolean; cameraOnline: boolean; state: CamState | null; call: Call
  stream: MediaStream | null; level: number; history: number[]; events: Event[]; clips: Clip[]; clipsLoaded: boolean; moreClips: boolean
  talking: boolean; download: { id: string; part: number } | null; toast: { text: string; n: number } | null; signedOut: boolean
  /** When the camera was last known to be online, if it is offline now. */
  camSeen: number | null
}
type Msg = Record<string, any>

/** This page load's viewer id. The server uses it to recognise our reconnects and keep the call alive across a network change. */
const CID = Array.from(crypto.getRandomValues(new Uint8Array(12)), b => 'abcdefghijklmnopqrstuvwxyz0123456789'[b % 36]).join('')
const CLIP_CACHE_BYTES = 150 * 1024 * 1024
const CLIP_CACHE_COUNT = 2

/** The one connection to home: a WebSocket for signalling and a WebRTC call for picture, sound and clips. */
class Session {
  snap: Snapshot = {
    me: null, online: false, known: false, cameraOnline: false, state: null, call: 'idle', stream: null, level: 0, history: [],
    events: [], clips: [], clipsLoaded: false, moreClips: false, talking: false, download: null, toast: null, signedOut: false,
    camSeen: Number(localStorage.getItem('camSeen')) || null,
  }
  private subs = new Set<() => void>()
  private ws: WebSocket | null = null
  private wsTimer = 0
  private wsTries = 0
  private pinger = 0
  private pc: RTCPeerConnection | null = null
  private audio: RTCRtpTransceiver | null = null
  private files: RTCDataChannel | null = null
  private early: RTCIceCandidateInit[] = []
  private wantLive = false
  private dataOnly = false
  private retryTimer = 0
  private tries = 0
  private callId: string | null = null
  private mic: MediaStream | null = null
  private micAsk: Promise<MediaStream> | null = null
  private micTimer = 0
  private lease = 0
  private press = 0
  private lastPatch = 0
  private running = false
  private hideTimer = 0

  subscribe = (f: () => void) => { this.subs.add(f); return () => { this.subs.delete(f) } }
  private set(p: Partial<Snapshot>) { this.snap = { ...this.snap, ...p }; this.subs.forEach(f => f()) }
  say(text: string) { this.set({ toast: { text, n: (this.snap.toast?.n ?? 0) + 1 } }) }

  async start() {
    if (this.running) return
    this.running = true
    try { this.set({ me: await api<Me>('/api/me') }) } catch (e: any) { if (e.status === 401) return this.out() }
    this.open()
    document.addEventListener('visibilitychange', this.visibility)
    window.addEventListener('pagehide', this.leaving)
    // With alerts already allowed, tell home about this phone again: it may have forgotten it (a password change, a new server).
    if (this.snap.me) pushState(this.snap.me.vapidKey)
    window.addEventListener('online', this.back)
  }
  private back = () => { if (this.running && !this.snap.online) { this.wsTries = 0; this.open() } }

  /** iOS freezes timers in the background, so the talk lease would never be released: let go at once. */
  private leaving = () => { this.talk(false); this.stopMic() }

  private visibility = () => {
    if (document.hidden) this.leaving()
    // A hidden tab lets the tablet's camera sleep, unless the picture floats in picture-in-picture.
    if (document.hidden && !document.pictureInPictureElement) {
      this.hideTimer = window.setTimeout(() => { this.hangUp(); this.set({ call: 'idle' }) }, 20_000)
    } else {
      clearTimeout(this.hideTimer)
      if (!this.ws || this.ws.readyState > 1) { this.wsTries = 0; this.open() }
      else {
        // iOS can hand back a socket that still says open but died while the app slept: prove it, or start a new one.
        const ws = this.ws, asked = Date.now()
        this.pongAt = 0; ws.send('ping')
        setTimeout(() => { if (this.ws === ws && this.pongAt < asked && this.running) { this.wsTries = 0; this.open() } }, 3000)
        if (this.wantLive && this.snap.call === 'idle') this.watch()
      }
    }
  }

  private open() {
    clearTimeout(this.wsTimer); clearInterval(this.pinger)
    this.ws?.close()
    const ws = new WebSocket(`${location.protocol === 'https:' ? 'wss' : 'ws'}://${location.host}/api/ws?role=viewer&cid=${CID}`)
    this.ws = ws
    let pongDue = false
    ws.onopen = () => {
      this.wsTries = 0; this.set({ online: true })
      this.pinger = window.setInterval(() => { if (pongDue) return ws.close(); pongDue = true; ws.send('ping') }, 30_000)
    }
    ws.onmessage = e => { pongDue = false; this.pongAt = Date.now(); if (e.data !== 'pong') try { this.message(JSON.parse(e.data)) } catch { /* ignore */ } }
    ws.onclose = e => {
      if (this.ws !== ws) return
      clearInterval(this.pinger)
      this.set({ online: false })
      if (e.code === 4001) return this.out()
      // 4003: a newer socket of ours took over. Harmless; come back quietly in case this one was the newest after all.
      if (e.code === 4003) { this.wsTimer = window.setTimeout(() => this.open(), 1000); return }
      if (e.code === 1006 && this.wsTries > 1) api('/api/me').catch((x: any) => { if (x.status === 401) this.out() })
      const wait = [1, 2, 4, 8, 15, 30][Math.min(this.wsTries++, 5)] * 1000
      this.wsTimer = window.setTimeout(() => this.open(), wait)
    }
  }
  private send(m: Msg) { if (this.ws?.readyState === 1) this.ws.send(JSON.stringify(m)) }

  private pongAt = 0
  private out() {
    this.running = false; clearTimeout(this.wsTimer); clearInterval(this.pinger)
    const ws = this.ws; this.ws = null; ws?.close()
    this.hangUp(); this.stopMic(); this.set({ signedOut: true, me: null })
  }
  /** After changing alert settings on the server. */
  setMe(p: Partial<Me>) { if (this.snap.me) this.set({ me: { ...this.snap.me, ...p } }) }

  private greet() {
    this.send({ t: 'levels', on: true }); this.send({ t: 'clips' })
    api<{ events: Event[] }>('/api/events').then(r => { this.set({ events: r.events }); if (!this.snap.cameraOnline) this.camera(false) }).catch(() => {})
    if (this.wantLive && this.snap.call !== 'live') this.watch()
  }

  watch() {
    if (this.snap.state?.paused) return this.stop()
    this.wantLive = true
    if (!this.snap.online || !this.snap.cameraOnline) return this.set({ call: this.snap.known && !this.snap.cameraOnline ? 'idle' : 'connecting' })
    this.hangUp(false); this.dataOnly = false
    this.set({ call: this.tries > 0 ? 'retrying' : 'connecting' })
    this.send({ t: 'watch', media: true })
    this.retryIn(12_000)
  }
  stop() { this.wantLive = false; this.tries = 0; this.hangUp(); this.set({ call: 'idle' }) }

  private retryIn(ms: number) {
    clearTimeout(this.retryTimer)
    this.retryTimer = window.setTimeout(() => { if (this.wantLive && !document.hidden) { this.tries++; this.watch() } }, ms)
  }
  private hangUp(tell = true) {
    clearTimeout(this.retryTimer)
    if (this.snap.talking) this.talk(false)
    const pc = this.pc
    this.pc = null; this.audio = null; this.files = null; this.early = []; this.callId = null
    if (this.waiting) this.failDownload()
    if (pc) {
      if (tell) this.send({ t: 'leave' }); pc.close()
      // The tablet forgets our sound meter along with the call; ask for it again.
      if (tell && this.running) this.send({ t: 'levels', on: true })
    }
    this.set({ stream: null })
  }

  private async accept(sdp: string, call: string | null) {
    const { iceServers } = await api<{ iceServers: RTCIceServer[] }>('/api/ice').catch(() => ({ iceServers: [{ urls: 'stun:stun.cloudflare.com:3478' }] }))
    this.pc?.close()
    const pc = new RTCPeerConnection({ iceServers, bundlePolicy: 'max-bundle' })
    this.pc = pc
    const stream = new MediaStream()
    pc.ontrack = e => {
      if (e.track.kind === 'audio' && this.snap.talking) e.track.enabled = false
      stream.addTrack(e.track); if (this.pc === pc && !this.dataOnly) this.set({ stream })
    }
    pc.onicecandidate = e => { if (e.candidate && this.pc === pc) this.send({ t: 'ice', candidate: e.candidate.toJSON(), ...(call ? { call } : {}) }) }
    pc.ondatachannel = e => { if (this.pc === pc) this.openFiles(e.channel) }
    pc.onconnectionstatechange = () => {
      if (this.pc !== pc) return
      const s = pc.connectionState
      if (s === 'connected') { clearTimeout(this.retryTimer); this.tries = 0; if (!this.dataOnly) this.set({ call: 'live', stream }) }
      if (s === 'disconnected' && this.wantLive) { this.set({ call: 'retrying' }); this.retryIn(5000) }
      if (s === 'failed') { if (this.wantLive) { this.tries++; this.set({ call: 'retrying' }); this.retryIn(Math.min(1000 * this.tries, 10_000)) } else this.hangUp() }
    }
    await pc.setRemoteDescription({ type: 'offer', sdp })
    for (const t of pc.getTransceivers()) if (t.receiver.track.kind === 'audio') { this.audio = t; t.direction = 'sendrecv' }
    const answer = await pc.createAnswer()
    if (this.pc !== pc) return
    await pc.setLocalDescription(answer)
    this.send({ t: 'answer', sdp: answer.sdp, ...(call ? { call } : {}) })
    for (const c of this.early) pc.addIceCandidate(c).catch(() => {})
    this.early = []
  }

  /** Hold to talk. The microphone stays open for a little while after letting go, so the next press is instant. */
  async talk(on: boolean): Promise<void> {
    if (on === this.snap.talking) return
    if (on && (!this.audio || this.snap.call !== 'live')) return
    const press = ++this.press
    this.set({ talking: on })
    clearTimeout(this.micTimer); clearInterval(this.lease)
    this.hearHome(!on)
    if (!on) {
      this.send({ t: 'talk', on: false })
      this.audio?.sender.replaceTrack(null).catch(() => {})
      return this.stopMicLater()
    }
    try {
      const mic = await this.getMic()
      // Let go (or pressed again) while the phone was still asking for the microphone.
      if (press !== this.press || !this.snap.talking) return document.hidden ? this.stopMic() : this.stopMicLater()
      this.send({ t: 'talk', on: true })
      // The camera drops a talker it hasn't heard from in 5 s, so a frozen or vanished phone can't keep the speaker open.
      this.lease = window.setInterval(() => this.send({ t: 'talk', on: true }), 2000)
      await this.audio?.sender.replaceTrack(mic.getAudioTracks()[0])
    } catch (e: any) {
      if (press !== this.press) return
      this.set({ talking: false }); this.hearHome(true)
      clearInterval(this.lease); this.send({ t: 'talk', on: false })
      this.say(e?.name === 'NotAllowedError' || e?.name === 'SecurityError'
        ? 'The microphone is blocked. Allow it for this site in your browser settings.'
        : 'The microphone could not be opened. Another app may be using it.')
    }
  }
  /** One request at a time, so a quick press, release and press never opens two microphones. */
  private getMic(): Promise<MediaStream> {
    if (this.mic?.getAudioTracks().some(t => t.readyState === 'live')) return Promise.resolve(this.mic)
    this.micAsk ??= navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true } })
      .then(m => { this.mic = m; return m })
      .finally(() => { this.micAsk = null })
    return this.micAsk
  }
  private stopMicLater() { clearTimeout(this.micTimer); this.micTimer = window.setTimeout(() => this.stopMic(), 20_000) }
  private stopMic() {
    clearTimeout(this.micTimer)
    if (this.snap.talking) return
    this.mic?.getTracks().forEach(t => t.stop()); this.mic = null
  }
  /** While you talk, the sound from home is silenced so the phone doesn't feed your voice back to the tablet. */
  private hearHome(on: boolean) {
    for (const r of this.pc?.getReceivers() ?? []) if (r.track?.kind === 'audio') r.track.enabled = on
  }

  set_(patch: Record<string, unknown>) {
    this.lastPatch = Date.now()
    this.send({ t: 'set', patch })
    const st = this.snap.state
    if (!st) return
    const pick = (o: Record<string, unknown>) => Object.fromEntries(Object.entries(patch).filter(([k]) => k in o))
    this.set({ state: { ...st, cam: { ...st.cam, ...pick(st.cam) }, s: { ...st.s, ...pick(st.s) } } })
  }
  command(name: string, extra: Record<string, unknown> = {}) { this.send({ t: 'cmd', name, ...extra }) }
  moreClipsPlease() { const last = this.snap.clips.at(-1); if (last) this.send({ t: 'clips', before: last.at }) }
  deleteClip(id: string) { this.command('delete', { clip: id }); this.set({ clips: this.snap.clips.filter(c => c.id !== id) }); this.cache.delete(id) }
  clearEvents() { this.set({ events: [] }); api('/api/events', undefined, 'DELETE').catch(() => {}) }

  private message(m: Msg) {
    switch (m.t) {
      case 'hello': this.set({ known: true, state: m.state ?? this.snap.state }); this.camId = m.cam ?? null; this.camera(!!m.cameraOnline, m.cameraSeen); this.greet(); break
      case 'presence': this.camera(!!m.cameraOnline, m.cameraSeen, m.cam); break
      case 'state': {
        // The server drops level requests during a privacy pause; ask again once it ends.
        if (this.snap.state?.paused && m.state && !m.state.paused) this.send({ t: 'levels', on: true })
        const apply = () => { if (Date.now() - this.lastPatch > 600) this.set({ state: m.state }) }
        if (Date.now() - this.lastPatch > 600) apply(); else setTimeout(apply, 650)
        break
      }
      case 'offer': {
        const call = typeof m.call === 'string' ? m.call : null
        this.callId = call; this.early = []
        this.accept(m.sdp, call).catch(() => { if (this.wantLive) this.retryIn(1500) })
        break
      }
      case 'ice':
        // Candidates from an older offer would only confuse the new call.
        if (m.call && this.callId && m.call !== this.callId) break
        if (this.pc?.remoteDescription) this.pc.addIceCandidate(m.candidate).catch(() => {}); else this.early.push(m.candidate)
        break
      case 'level': this.set({ level: m.v, history: [...this.snap.history.slice(-299), m.v] }); break
      case 'clips': {
        const list: Clip[] = m.list ?? []
        const old = this.snap.clips
        const page = !!m.more
        const clips = page && old.length && list.length && list[0].at < old.at(-1)!.at ? [...old, ...list] : [...list, ...old.filter(c => list.length && c.at < list.at(-1)!.at)]
        this.set({ clips: clips.filter((c, i, a) => a.findIndex(x => x.id === c.id) === i), clipsLoaded: true, ...(page ? { moreClips: list.length >= 24 } : {}) })
        break
      }
      case 'event': this.set({ events: [m.event, ...this.snap.events] }); break
      case 'toast': this.say(m.text); break
      case 'busy': this.say(m.why === 'paused' ? 'The camera is paused.' : 'Too many people are watching already.'); this.stop(); break
    }
  }
  private camId: string | null = null
  private camera(on: boolean, seen?: number, cam?: string | null) {
    // A tablet that reconnects quickly never looks offline, but it forgot who wanted levels and clips.
    const fresh = cam !== undefined && cam !== this.camId
    if (cam !== undefined) this.camId = cam
    const was = this.snap.cameraOnline && !fresh
    // The server notes "offline" a few minutes after the tablet actually went away.
    // Any alert from the camera proves it was there at that moment.
    const gone = this.snap.events.find(e => e.kind === 'offline')
    const heard = this.snap.events.find(e => e.kind !== 'offline')
    const hints = [typeof seen === 'number' ? seen : 0, was ? Date.now() : 0, this.snap.camSeen ?? 0, gone ? gone.at - 3 * 60_000 : 0, heard?.at ?? 0]
    const camSeen = on ? null : Math.max(...hints) || null
    if (camSeen) localStorage.setItem('camSeen', String(camSeen)); else if (on) localStorage.removeItem('camSeen')
    this.set({ cameraOnline: on, camSeen })
    if (on && !was) { this.send({ t: 'levels', on: true }); this.send({ t: 'clips' }); this.tries = 0; if (this.wantLive && this.snap.call !== 'live') this.watch() }
    if (!on && this.snap.call !== 'live') this.set({ call: 'idle' })
  }

  // ---- clips, straight from the tablet over the encrypted call
  private cache = new Map<string, Blob>()
  private waiting: string | null = null
  private parts: ArrayBuffer[] = []
  private got = 0
  private total = 1
  private ready: ((b: Blob | null) => void) | null = null

  fetchClip(c: Clip): Promise<Blob | null> {
    const have = this.cache.get(c.id)
    if (have) return Promise.resolve(have)
    this.failDownload()
    if (!this.snap.online || !this.snap.cameraOnline) {
      this.say(this.snap.online ? 'The tablet is offline, so its clips can’t be opened right now.' : 'There’s no connection to home right now. Try again in a moment.')
      return Promise.resolve(null)
    }
    return new Promise(done => {
      this.waiting = c.id; this.ready = done; this.parts = []; this.got = 0
      this.set({ download: { id: c.id, part: 0 } })
      if (this.files?.readyState === 'open') this.ask()
      else if (!this.pc) { this.dataOnly = true; this.send({ t: 'watch', media: false }) }
      this.stall(c.id)
    })
  }
  private stallTimer = 0
  /** Gives up when nothing arrives for 20 seconds, at the start or halfway through. */
  private stall(id: string) {
    clearTimeout(this.stallTimer)
    this.stallTimer = window.setTimeout(() => { if (this.waiting === id) { this.failDownload(); this.say('The clip didn’t arrive. Check that the tablet is online and try again.') } }, 20_000)
  }
  private ask() { if (this.waiting) this.files?.send(JSON.stringify({ get: this.waiting })) }
  private openFiles(d: RTCDataChannel) {
    this.files = d
    d.binaryType = 'arraybuffer'
    d.onopen = () => this.ask()
    d.onmessage = e => this.chunk(e.data)
    if (d.readyState === 'open') this.ask()
  }
  private chunk(data: ArrayBuffer | string) {
    const id = this.waiting
    if (!id) return
    if (typeof data !== 'string') {
      this.parts.push(data); this.got += data.byteLength; this.stall(id)
      const part = this.got / this.total
      if (part - (this.snap.download?.part ?? 0) > 0.02) this.set({ download: { id, part } })
      return
    }
    const m = JSON.parse(data)
    if (m.id === id) { this.parts = []; this.got = 0; this.total = m.size || 1 }
    if (m.error === id) { this.failDownload(); this.say('That clip is no longer on the tablet.') }
    if (m.done === id) {
      const blob = new Blob(this.parts, { type: 'video/mp4' })
      this.cache.set(id, blob)
      this.trimCache(id)
      const r = this.ready
      this.waiting = null; this.ready = null; this.parts = []; this.got = 0
      this.set({ download: null })
      if (this.dataOnly) { this.dataOnly = false; this.hangUp() }
      r?.(blob)
    }
  }
  /** Clips live in memory, so keep at most two and about 150 MB; the oldest goes first, never the one just opened. */
  private trimCache(keep: string) {
    let bytes = [...this.cache.values()].reduce((n, b) => n + b.size, 0)
    for (const [id, b] of this.cache) {
      if (id === keep || (this.cache.size <= CLIP_CACHE_COUNT && bytes <= CLIP_CACHE_BYTES)) continue
      this.cache.delete(id); bytes -= b.size
    }
  }
  private failDownload() {
    const r = this.ready
    this.waiting = null; this.ready = null; this.parts = []; this.got = 0
    this.set({ download: null })
    r?.(null)
  }
}

export const session = new Session()
export function useSession() { return useSyncExternalStore(session.subscribe, () => session.snap) }
