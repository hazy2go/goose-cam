import { lazy, Suspense, useEffect, useRef, useState, type PointerEvent as RPointerEvent, type RefObject } from 'react'
import { api, type CamState, type Clip, type Event } from './api'
import { session, useSession, type Call } from './session'
import { ago, clock, share, when } from './ui'
import type { Panel } from './Panels'
import { ClipCards, DayStrip, Header } from './Home'

const Login = lazy(() => import('./Login'))
const loadPanels = () => import('./Panels')
const Sheet = lazy(() => loadPanels().then(m => ({ default: m.Sheet })))
const Player = lazy(() => loadPanels().then(m => ({ default: m.Player })))

export default function App() {
  const [phase, setPhase] = useState<'checking' | 'in' | 'out'>('checking')
  const s = useSession()
  useEffect(() => {
    // Only a real "please sign in" shows the sign-in screen; no signal or a server restart is tried again.
    let wait = 1000, t = 0
    const check = () => api('/api/me').then(() => setPhase('in'), (e: any) => { if (e.status === 401) setPhase('out'); else { t = window.setTimeout(check, wait); wait = Math.min(wait * 2, 15_000) } })
    check()
    return () => clearTimeout(t)
  }, [])
  useEffect(() => { if (s.signedOut) setPhase('out') }, [s.signedOut])
  if (phase === 'checking') return <main className="center"><p className="muted">Opening Goose Cam</p></main>
  if (phase === 'out') return <Suspense fallback={<main className="center" />}><Login onIn={() => { session.snap.signedOut = false; setPhase('in') }} /></Suspense>
  return <Viewer />
}

function Viewer() {
  const s = useSession()
  const [full, setFull] = useState(false)
  const [panel, setPanel] = useState<Panel | null>(null)
  const [sheetUsed, setSheetUsed] = useState(false)
  const [playing, setPlaying] = useState<{ clip: Clip; url: string } | null>(null)
  const [toast, setToast] = useState<string | null>(null)
  const [talkInView, setTalkInView] = useState(true)
  const video = useRef<HTMLVideoElement>(null)
  const talkRef = useRef<HTMLButtonElement>(null)

  useEffect(() => {
    session.start()
    session.watch()
    const live = (e: MessageEvent) => { if (e.data?.live) session.watch() }
    navigator.serviceWorker?.addEventListener('message', live)
    // Fetch the sheets while the phone is idle, so the first tap on Settings opens at once.
    const idle = window.requestIdleCallback ?? ((f: () => void) => setTimeout(f, 1500))
    idle(() => { loadPanels() })
    return () => navigator.serviceWorker?.removeEventListener('message', live)
  }, [])
  useEffect(() => {
    if (!s.toast) return
    setToast(s.toast.text)
    const t = setTimeout(() => setToast(null), 4000)
    return () => clearTimeout(t)
  }, [s.toast])
  useEffect(() => { if (!full) return; const k = (e: KeyboardEvent) => { if (e.key === 'Escape') setFull(false) }; addEventListener('keydown', k); return () => removeEventListener('keydown', k) }, [full])
  // Once the talk button under the picture scrolls away, a copy waits at the bottom of the screen.
  useEffect(() => {
    const el = talkRef.current
    if (!el) return
    const io = new IntersectionObserver(([e]) => setTalkInView(e.isIntersecting || e.boundingClientRect.top > 0))
    io.observe(el)
    return () => io.disconnect()
  }, [full])

  async function open(c: Clip) {
    const blob = await session.fetchClip(c)
    if (blob) setPlaying({ clip: c, url: URL.createObjectURL(blob) })
  }
  function showPanel(p: Panel) { setSheetUsed(true); setPanel(p) }
  const live = s.call === 'live'
  const dock = live && !full && !talkInView

  return (
    <div className={full ? 'shell full' : 'shell'}>
      <section className="watch" aria-label="Live picture">
        <Stage s={s.state} call={s.call} stream={s.stream} known={s.known} camOn={s.cameraOnline} seen={s.camSeen} video={video} />
        <Controls state={s.cameraOnline ? s.state : null} live={live} video={video} full={full} onFull={() => setFull(!full)} onPanel={showPanel} talkRef={talkRef} />
      </section>
      {!full && (
        <section className="side">
          <Header s={s.state} online={s.online} camOn={s.cameraOnline} seen={s.camSeen} events={s.events} />
          <DayStrip events={s.events} />
          <ClipCards state={s.state} clips={s.clips} loaded={s.clipsLoaded} more={s.moreClips} download={s.download} open={open} />
          <Meter history={s.history} level={s.level} state={s.state} />
          <Events events={s.events} open={open} />
        </section>
      )}
      <div className="dock" data-shown={dock || undefined} inert={!dock}>
        <TalkButton live={live} />
      </div>
      {sheetUsed && <Suspense fallback={null}><Sheet panel={panel} close={() => setPanel(null)} state={s.state} live={live} video={video} /></Suspense>}
      {playing && <Suspense fallback={null}><Player clip={playing.clip} url={playing.url} close={() => { URL.revokeObjectURL(playing.url); setPlaying(null) }} /></Suspense>}
      <div className="toast" role="status" aria-live="polite">{toast}</div>
    </div>
  )
}

/** The live picture. Pinch or double tap to zoom; the tablet's camera does the zooming, so detail is real. */
function Stage({ s, call, stream, known, camOn, seen, video }: { s: CamState | null; call: Call; stream: MediaStream | null; known: boolean; camOn: boolean; seen: number | null; video: RefObject<HTMLVideoElement | null> }) {
  const [muted, setMuted] = useState(true)
  const [pinching, setPinching] = useState(false)
  const view = useRef({ zoom: 1, cx: 0.5, cy: 0.5, sent: 0 })
  const touches = useRef(new Map<number, { x: number; y: number }>())
  const lastTap = useRef(0)
  const box = useRef<HTMLDivElement>(null)

  useEffect(() => {
    const v = video.current
    if (!v) return
    v.srcObject = stream
    if (stream) v.play().catch(() => { v.muted = true; setMuted(true); v.play().catch(() => {}) })
  }, [stream, video])
  useEffect(() => { if (video.current) video.current.muted = muted }, [muted, video])
  useEffect(() => { if (s && Date.now() - view.current.sent > 800) Object.assign(view.current, { zoom: s.cam.zoom, cx: s.cam.cx, cy: s.cam.cy }) }, [s?.cam.zoom, s?.cam.cx, s?.cam.cy])
  // Safari's own pinch would zoom the whole page instead of the camera.
  useEffect(() => {
    const el = box.current
    if (!el) return
    const stop = (e: globalThis.Event) => e.preventDefault()
    const wheel = (e: WheelEvent) => { if (e.ctrlKey || view.current.zoom > 1.01) e.preventDefault() }
    el.addEventListener('gesturestart', stop); el.addEventListener('gesturechange', stop); el.addEventListener('wheel', wheel, { passive: false })
    return () => { el.removeEventListener('gesturestart', stop); el.removeEventListener('gesturechange', stop); el.removeEventListener('wheel', wheel) }
  }, [])

  function send(force = false) {
    const v = view.current
    if (force || Date.now() - v.sent > 90) { v.sent = Date.now(); session.set_({ zoom: v.zoom, cx: v.cx, cy: v.cy }) }
  }
  function clampView() {
    const v = view.current, h = 0.5 / v.zoom
    v.cx = Math.min(1 - h, Math.max(h, v.cx)); v.cy = Math.min(1 - h, Math.max(h, v.cy))
  }
  function down(e: RPointerEvent) {
    if ((e.target as Element).closest('button')) return
    touches.current.set(e.pointerId, { x: e.clientX, y: e.clientY })
    e.currentTarget.setPointerCapture?.(e.pointerId)
    if (touches.current.size >= 2) setPinching(true)
    if (touches.current.size === 1) {
      const now = Date.now()
      if (now - lastTap.current < 300) {
        const r = box.current!.getBoundingClientRect(), v = view.current
        if (v.zoom > 1.2) Object.assign(v, { zoom: 1, cx: 0.5, cy: 0.5 })
        else Object.assign(v, { zoom: 2.5, cx: (e.clientX - r.left) / r.width, cy: (e.clientY - r.top) / r.height })
        clampView(); send(true); lastTap.current = 0
      } else lastTap.current = now
    }
  }
  function move(e: RPointerEvent) {
    const t = touches.current, before = t.get(e.pointerId)
    if (!before) return
    const r = box.current!.getBoundingClientRect(), v = view.current, max = s?.cam.maxZoom ?? 8
    if (t.size >= 2) {
      const [a, b] = [...t.values()]
      const d0 = Math.hypot(a.x - b.x, a.y - b.y)
      t.set(e.pointerId, { x: e.clientX, y: e.clientY })
      const [a2, b2] = [...t.values()]
      const d1 = Math.hypot(a2.x - b2.x, a2.y - b2.y)
      const z0 = v.zoom
      v.zoom = Math.min(max, Math.max(1, v.zoom * (d1 / (d0 || 1))))
      const fx = ((a2.x + b2.x) / 2 - r.left) / r.width - 0.5, fy = ((a2.y + b2.y) / 2 - r.top) / r.height - 0.5
      v.cx += fx * (1 / z0 - 1 / v.zoom); v.cy += fy * (1 / z0 - 1 / v.zoom)
    } else if (v.zoom > 1.01) {
      t.set(e.pointerId, { x: e.clientX, y: e.clientY })
      v.cx -= (e.clientX - before.x) / r.width / v.zoom; v.cy -= (e.clientY - before.y) / r.height / v.zoom
    } else return
    clampView(); send()
  }
  function up(e: RPointerEvent) {
    if (touches.current.delete(e.pointerId) && touches.current.size === 0) { setPinching(false); send(true) }
  }
  function wheel(e: React.WheelEvent) {
    // A trackpad pinch arrives as a wheel with ctrl held; a plain scroll only pans the page, unless you have zoomed in.
    if (!e.ctrlKey && view.current.zoom <= 1.01) return
    const v = view.current
    v.zoom = Math.min(s?.cam.maxZoom ?? 8, Math.max(1, v.zoom * Math.exp(-e.deltaY / 400))); clampView(); send()
  }

  const others = (s?.watching ?? []).filter(n => n !== session.snap.me?.name)
  const zoom = s?.cam.zoom ?? 1
  // The page scrolls past the picture with one finger, until you zoom in: then one finger moves around the picture.
  const locked = pinching || zoom > 1.01
  return (
    <div className={locked ? 'stage locked' : 'stage'} ref={box} onPointerDown={down} onPointerMove={move} onPointerUp={up} onPointerCancel={up} onWheel={wheel}
      role="region" aria-label="Live picture from home. Pinch or double tap to zoom." aria-busy={call === 'connecting' || call === 'retrying'}>
      <video ref={video} playsInline autoPlay muted className={call === 'live' ? 'on' : ''} />
      {call !== 'live' && (
        <div className="stage-note">
          <p className="stage-head">{!known ? 'Connecting' : !camOn ? 'The camera is offline' : s?.paused ? 'The camera is paused' : call === 'retrying' ? 'Reconnecting' : call === 'idle' ? 'The picture is paused' : 'Waking the camera'}</p>
          {known && !camOn && <p>{seen ? `Last seen ${when(seen)}. ` : ''}Check that the tablet is on, charging and on Wi-Fi.</p>}
          {known && camOn && s?.paused && <p>{s.pausedBy ?? 'Someone'} paused it{s.pausedUntil ? ` until ${new Date(s.pausedUntil).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' })}` : ''}. The camera and microphone are off.</p>}
          {known && camOn && !s?.paused && call === 'idle' && <button className="action primary" onClick={() => session.watch()}>Look in</button>}
        </div>
      )}
      {s && call === 'live' && <>
        <div className="tags start">
          {s.recording && <span className="tag hot">Recording</span>}
          {s.cam.nightActive && <span className="tag">Night view</span>}
          {zoom > 1.05 && <span className="tag">{zoom.toFixed(1)}x</span>}
        </div>
        <div className="tags end">
          {others.length > 0 && <span className="tag">{others.join(', ')} also here</span>}
          <span className={!s.charging && s.battery < 20 ? 'tag hot' : 'tag'}>{s.battery}%{s.charging ? ' charging' : ''}</span>
        </div>
        {s.talking && s.talking !== session.snap.me?.name && <span className="tag talker">{s.talking} is talking</span>}
        {muted && <button className="unmute" onClick={() => setMuted(false)}>Tap for sound</button>}
        {!muted && <button className="unmute quiet" onClick={() => setMuted(true)}>Mute</button>}
      </>}
    </div>
  )
}

function TalkButton({ live, ref }: { live: boolean; ref?: RefObject<HTMLButtonElement | null> }) {
  const { talking } = useSession()
  return (
    <button ref={ref} className={talking ? 'talk on' : 'talk'} disabled={!live}
      onPointerDown={e => { e.preventDefault(); (e.target as Element).setPointerCapture(e.pointerId); session.talk(true) }}
      onPointerUp={() => session.talk(false)} onPointerCancel={() => session.talk(false)} onContextMenu={e => e.preventDefault()}
      onKeyDown={e => { if ((e.key === ' ' || e.key === 'Enter') && !e.repeat) { e.preventDefault(); session.talk(true) } }} onKeyUp={() => session.talk(false)} onBlur={() => session.talk(false)}>
      {talking ? 'Talking. Let go to stop.' : live ? 'Hold to talk' : 'Talk works once the picture is live'}
    </button>
  )
}

/** Marks which ends of a scrolling row have more to see, for the edge fade. */
function useEdges(ref: RefObject<HTMLElement | null>) {
  useEffect(() => {
    const el = ref.current
    if (!el) return
    const mark = () => {
      const start = el.scrollLeft > 2, end = el.scrollLeft + el.clientWidth < el.scrollWidth - 2
      el.dataset.fade = start && end ? 'both' : start ? 'start' : end ? 'end' : ''
    }
    mark()
    el.addEventListener('scroll', mark, { passive: true })
    const ro = new ResizeObserver(mark); ro.observe(el)
    return () => { el.removeEventListener('scroll', mark); ro.disconnect() }
  }, [ref])
}

function Controls({ state: s, live, video, full, onFull, onPanel, talkRef }: { state: CamState | null; live: boolean; video: RefObject<HTMLVideoElement | null>; full: boolean; onFull: () => void; onPanel: (p: Panel) => void; talkRef: RefObject<HTMLButtonElement | null> }) {
  const tools = useRef<HTMLDivElement>(null)
  useEdges(tools)
  const c = s?.cam
  function photo() {
    const v = video.current
    if (!v?.videoWidth) return
    const cv = document.createElement('canvas'); cv.width = v.videoWidth; cv.height = v.videoHeight
    cv.getContext('2d')!.drawImage(v, 0, 0)
    cv.toBlob(b => b && share(b, `GooseCam-${Date.now()}.jpg`), 'image/jpeg', 0.93)
  }
  return (
    <div className="controls">
      <TalkButton live={live} ref={talkRef} />
      <div className="tools" ref={tools}>
        <Tool label="Photo" onClick={photo} disabled={!live} />
        <Tool label={s?.recording ? 'Stop recording' : 'Record'} on={s?.recording} disabled={!s} onClick={() => session.command(s?.recording ? 'stop-record' : 'record')} />
        <Tool label="Sounds" disabled={!s} onClick={() => onPanel('sounds')} />
        <Tool label="Camera" disabled={!c} on={!!c && ((c.light ?? c.torch) > 0 || c.night === 'on')} onClick={() => onPanel('camera')} />
        <Tool label={full ? 'Smaller' : 'Full screen'} onClick={onFull} />
        {!full && <Tool label="Settings" onClick={() => onPanel('settings')} />}
      </div>
    </div>
  )
}

function Tool({ label, on, disabled, onClick }: { label: string; on?: boolean; disabled?: boolean; onClick: () => void }) {
  return <button className={on ? 'tool on' : 'tool'} disabled={disabled} onClick={onClick}>{label}</button>
}

const WORDS: [number, string][] = [[42, 'a quiet room'], [55, 'soft talking'], [66, 'normal talking'], [75, 'a raised voice or whining'], [88, 'barking'], [999, 'very loud barking']]
const word = (db: number) => WORDS.find(([max]) => db < max)![1]
const LOW = 30, HIGH = 105, MIN = 35, MAX = 105

function Meter({ history, level, state }: { history: number[]; level: number; state: CamState | null }) {
  const limit = state?.s.threshold ?? 72, listening = state?.s.listen ?? true
  const [drag, setDrag] = useState<number | null>(null)
  const shown = drag ?? limit
  const el = useRef<HTMLDivElement>(null)
  const y = (db: number) => 100 * (1 - Math.min(1, Math.max(0, (db - LOW) / (HIGH - LOW))))
  const bars = Array.from({ length: 60 }, (_, i) => {
    const end = history.length - (59 - i) * 5
    return end <= 0 ? null : Math.max(...history.slice(Math.max(0, end - 5), end))
  })
  const clampDb = (db: number) => Math.round(Math.min(MAX, Math.max(MIN, db)))
  function at(e: RPointerEvent) {
    const r = el.current!.getBoundingClientRect()
    return clampDb(LOW + (1 - (e.clientY - r.top) / r.height) * (HIGH - LOW))
  }
  function commit() { if (drag !== null) { session.set_({ threshold: drag }); setDrag(null) } }
  function key(e: React.KeyboardEvent) {
    const step = { ArrowUp: 1, ArrowRight: 1, ArrowDown: -1, ArrowLeft: -1, PageUp: 5, PageDown: -5 }[e.key]
    if (e.key === 'Home' || e.key === 'End') { e.preventDefault(); setDrag(e.key === 'Home' ? MIN : MAX); return }
    if (!step) return
    e.preventDefault(); setDrag(clampDb(shown + step))
  }
  const heard = history.length > 0
  return (
    <div className="block">
      <div className="row"><h2>Sound at home</h2><span className={listening && heard && level >= shown ? 'hot-text' : 'muted'}>{heard ? `about ${level} dB` : 'waiting'}</span></div>
      <div className="meter" ref={el}>
        {bars.map((v, i) => v === null ? <span key={i} /> : <span key={i} className={listening && v >= shown ? 'bar hot' : 'bar'} style={{ height: `${100 - y(v)}%` }} />)}
        {listening && <>
          <div className="limit" style={{ top: `${y(shown)}%` }} />
          <div className="handle" style={{ top: `${y(shown)}%` }} role="slider" tabIndex={0} aria-label="Alert limit" aria-orientation="vertical"
            aria-valuemin={MIN} aria-valuemax={MAX} aria-valuenow={shown} aria-valuetext={`${shown} dB, about as loud as ${word(shown)}`}
            onPointerDown={e => { e.preventDefault(); (e.currentTarget as Element).setPointerCapture(e.pointerId); setDrag(at(e)) }}
            onPointerMove={e => { if (drag !== null && e.buttons) setDrag(at(e)) }}
            onPointerUp={commit} onPointerCancel={commit} onKeyDown={key} onKeyUp={commit} onBlur={commit}>
            <span className="knob">{shown}</span>
          </div>
        </>}
      </div>
      <p className="small muted">{listening ? `Alerts above ${shown} dB, about as loud as ${word(shown)}. Drag the handle to change it.` : 'Noise alerts are off. Turn them on in Settings.'}</p>
    </div>
  )
}

function Events({ events, open }: { events: Event[]; open: (c: Clip) => void }) {
  const [count, setCount] = useState(12)
  return (
    <div className="block">
      <div className="row"><h2>What happened</h2>{events.length > 0 && <button className="link" onClick={() => session.clearEvents()}>Clear</button>}</div>
      {events.length === 0 && <p className="muted">Nothing yet. Loud noises and problems with the tablet show up here.</p>}
      <ul className="list">
        {events.slice(0, count).map(e => {
          const text = e.kind === 'noise' ? `Loud noise, ${e.level} dB` : e.kind === 'battery' ? `Tablet battery at ${e.pct}%` : e.kind === 'offline' ? 'Camera went offline' : e.kind
          // The clip may not be in the loaded page of clips; it is asked for by id.
          const clip: Clip | null = e.clip ? { id: e.clip, at: e.at, ms: 0, size: 0, kind: e.kind, level: e.level ?? 0 } : null
          return (
            <li key={e.id}>
              {clip ? <button className="item" onClick={() => open(clip)}><span>{text}</span><span className="small muted">{clock(e.at)}, {ago(e.at)}. Tap to watch.</span></button>
                : <div className="item"><span>{text}</span><span className="small muted">{clock(e.at)}, {ago(e.at)}</span></div>}
            </li>
          )
        })}
      </ul>
      {events.length > count && <div className="row-left"><button className="action" onClick={() => setCount(count + 12)}>Show older</button></div>}
    </div>
  )
}
