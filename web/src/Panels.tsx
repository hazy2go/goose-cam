// The sheets and the clip player, loaded on first use so the live picture opens faster.
import { useEffect, useState, type RefObject } from 'react'
import { Button } from '@astryxdesign/core/Button'
import { TextInput } from '@astryxdesign/core/TextInput'
import { Switch } from '@astryxdesign/core/Switch'
import { Slider } from '@astryxdesign/core/Slider'
import { SegmentedControl, SegmentedControlItem } from '@astryxdesign/core/SegmentedControl'
import { Dialog, DialogHeader } from '@astryxdesign/core/Dialog'
import { api, type CamState, type Clip } from './api'
import { session, useSession } from './session'
import { enablePush, pushState, recheckPush, type PushState } from './push'
import { ago, clock, share } from './ui'

export type Panel = 'settings' | 'sounds' | 'camera'
const TITLES: Record<Panel, string> = { settings: 'Settings', sounds: 'Play a sound at home', camera: 'Camera' }

export function Sheet({ panel, close, state, live, video }: { panel: Panel | null; close: () => void; state: CamState | null; live: boolean; video: RefObject<HTMLVideoElement | null> }) {
  // Keep the last panel while the sheet animates closed.
  const [shown, setShown] = useState<Panel>(panel ?? 'settings')
  useEffect(() => { if (panel) setShown(panel) }, [panel])
  return (
    <Dialog isOpen={panel !== null} onOpenChange={o => { if (!o) close() }} width="min(560px, 100vw)" maxHeight="88dvh">
      <DialogHeader title={TITLES[shown]} onOpenChange={close} />
      <div className="sheet">
        {shown === 'sounds' ? <Sounds state={state} /> : shown === 'camera' ? <CameraPanel state={state} live={live} video={video} close={close} /> : <Settings state={state} />}
      </div>
    </Dialog>
  )
}

export function Player({ clip, url, close }: { clip: Clip; url: string; close: () => void }) {
  return (
    <Dialog isOpen onOpenChange={o => { if (!o) close() }} variant="fullscreen">
      <DialogHeader title={`${clock(clip.at)}, ${ago(clip.at)}`} onOpenChange={close}
        endContent={<Button label="Save" onClick={() => fetch(url).then(r => r.blob()).then(b => share(b, `GooseCam-${clip.id}.mp4`))} />} />
      <video className="player" src={url} controls playsInline autoPlay />
    </Dialog>
  )
}

function Choice<T extends string | number>({ label, value, options, onPick, help }: { label: string; value: T | null; options: [T, string][]; onPick: (v: T) => void; help?: string }) {
  // A phone fits about this many characters per segment; longer labels get a grid of options instead of being cut off.
  const fits = Math.max(...options.map(([, l]) => l.length)) <= ({ 2: 16, 3: 9 } as Record<number, number>)[options.length] ? true : options.every(([, l]) => l.length <= 6)
  return (
    <div className="field">
      <span>{label}</span>
      {fits ? (
        <SegmentedControl label={label} value={value === null ? '' : String(value)} layout="fill" onChange={v => onPick(options.find(([o]) => String(o) === v)![0])}>
          {options.map(([v, l]) => <SegmentedControlItem key={String(v)} value={String(v)} label={l} />)}
        </SegmentedControl>
      ) : (
        <div className="options" role="radiogroup" aria-label={label}>
          {options.map(([v, l]) => <button key={String(v)} type="button" role="radio" aria-checked={v === value} className="option" onClick={() => onPick(v)}>{l}</button>)}
        </div>
      )}
      {help && <span className="small muted">{help}</span>}
    </div>
  )
}

const SOUNDS: [string, string, string][] = [
  ['whistle', 'Whistle', 'Two short calls, to get attention'],
  ['squeak', 'Squeaky toy', 'Short squeaks'],
  ['heartbeat', 'Heartbeat', 'Slow and calm, for up to 10 minutes'],
  ['hush', 'Soft noise', 'Like rain, covers outside sounds, 10 minutes'],
]
function Sounds({ state }: { state: CamState | null }) {
  const [vol, setVol] = useState(state?.s.volume ?? 70)
  if (!state) return <p className="muted">Sounds can be played once the camera is online.</p>
  return <>
    <p className="muted">Plays through the tablet’s speakers. To talk, hold the button under the picture.</p>
    <ul className="list">
      {SOUNDS.map(([id, name, note]) => {
        const on = state.sound === id
        return <li key={id}><button className={on ? 'item on' : 'item'} aria-pressed={on} onClick={() => session.command(on ? 'stop-sound' : 'play', on ? {} : { sound: id })}>
          <span>{name}</span><span className="small muted">{on ? 'Playing. Tap to stop.' : note}</span>
        </button></li>
      })}
    </ul>
    <Slider label="Tablet volume" value={vol} onChange={setVol} onChangeEnd={(v: number) => session.set_({ volume: v })} min={0} max={100} valueDisplay="text" />
  </>
}

/** Mirrors the tablet: up to 39 % is a soft glow from its screen, from 40 % its flash in steps. */
const flashOf = (l: number, max: number) => max <= 0 || l <= 39 ? 0 : max === 1 ? 1 : Math.min(max, Math.max(1, 1 + Math.floor((l - 40) * max / 61)))

function LightControl({ c }: { c: CamState['cam'] }) {
  const [v, setV] = useState(c.light ?? 0)
  useEffect(() => setV(c.light ?? 0), [c.light])
  const step = flashOf(v, c.torchMax)
  const until = c.light && c.torchUntil ? ` On until ${clock(c.torchUntil)}.` : c.light ? ' On until you turn it off.' : ''
  return <>
    <Slider label="Light" value={v} onChange={setV} onChangeEnd={(n: number) => session.set_({ light: Math.round(n) })} min={0} max={100} valueDisplay="text" />
    <p className="small muted">{v === 0 ? 'Off.' : step ? `Flash, step ${step} of ${c.torchMax}.` : 'Soft glow from the tablet\'s screen.'}{until} The tablet has no infrared, so in total darkness the light is the only way to see.</p>
    <Choice label="Quick" value={[1, 3, 10, 25, 60, 100].includes(c.light ?? 0) ? (c.light ?? 0) : null} options={[[1, '1%'], [3, '3%'], [10, '10%'], [25, '25%'], [60, '60%'], [100, '100%']]} onPick={n => session.set_({ light: n })} />
    <Choice label="Turn the light off after" value={c.lightMin ?? 30} options={[[30, '30 min'], [120, '2 hours'], [480, '8 hours'], [0, 'Never']]} onPick={n => session.set_({ lightMin: n })} />
  </>
}

function CameraPanel({ state, live, video, close }: { state: CamState | null; live: boolean; video: RefObject<HTMLVideoElement | null>; close: () => void }) {
  const c = state?.cam
  if (!c) return <p className="muted">These work once the camera is online.</p>
  const pip = 'pictureInPictureEnabled' in document && document.pictureInPictureEnabled
  return <>
    <Choice label="Night view" value={c.night} options={[['auto', 'Auto'], ['on', 'Always'], ['off', 'Off']]} onPick={v => session.set_({ night: v })}
      help={c.nightActive ? 'On now. The room is dark, so the picture is brightened.' : 'Auto brightens the picture when the room gets dark.'} />
    <LightControl c={c} />
    <Choice label="Which camera" value={c.facing} options={[['back', 'Back'], ['front', 'Front']]} onPick={v => session.set_({ facing: v })} />
    {pip && <div className="field">
      <span>Float the picture</span>
      <span className="small muted">Keeps the picture in a small window while you use other apps.</span>
      <div className="row-left"><Button label="Float" isDisabled={!live} onClick={() => { video.current?.requestPictureInPicture().catch(() => {}); close() }} /></div>
    </div>}
  </>
}

function Settings({ state }: { state: CamState | null }) {
  const me = useSession().me
  const o = state?.s
  return <>
    {!state || !o ? <p className="muted">Camera settings appear when the camera is online.</p> : <>
      <h3>Noise alerts</h3>
      <Switch label="Listen for loud noises" value={o.listen} onChange={v => session.set_({ listen: v })} />
      <span className="small muted">Set the level with the line on the sound graph.</span>
      <Choice label="How long it must last" value={o.holdMs} options={[[0, 'Any noise'], [2000, '2 seconds'], [5000, '5 seconds']]} onPick={v => session.set_({ holdMs: v })}
        help="Short noises like a dropped toy or a door are ignored." />
      <Choice label="Quiet time after an alert" value={o.cooldownS} options={[[60, '1 min'], [300, '5 min'], [900, '15 min'], [1800, '30 min']]} onPick={v => session.set_({ cooldownS: v })} />
      <Choice label="After a loud noise, play" value={o.soothe} options={[['', 'Nothing'], ['heartbeat', 'Heartbeat'], ['hush', 'Soft noise'], ['whistle', 'Whistle']]} onPick={v => session.set_({ soothe: v })} />
      <h3>Recording</h3>
      <Choice label="Record by itself" value={o.record} options={[['off', 'Never'], ['noise', 'On noise'], ['always', 'Always']]} onPick={v => session.set_({ record: v })} />
      {o.record === 'noise' && <Choice label="Clip length" value={o.clipS} options={[[20, '20 s'], [30, '30 s'], [60, '1 min'], [120, '2 min']]} onPick={v => session.set_({ clipS: v })}
        help="Keeps going while it stays loud, up to 3 minutes." />}
      {o.record === 'always' && <p className="small hot-text">Recording all the time keeps the camera on and uses much more battery and space.</p>}
      <Choice label={`Space for clips (${Math.round(state.freeMb / 1000)} GB free)`} value={o.maxGb} options={[[2, '2 GB'], [5, '5 GB'], [10, '10 GB'], [25, '25 GB']]} onPick={v => session.set_({ maxGb: v })}
        help="Oldest clips are removed first when space runs out." />
      <h3>Picture</h3>
      <Choice label="Quality" value={o.quality} options={[['saver', 'Saver'], ['auto', 'Balanced'], ['high', 'Sharp']]} onPick={v => session.set_({ quality: v })}
        help="Sharp uses more data. Saver is easier on the tablet’s battery and works better on mobile data." />
      <p className="small muted">Night view, the light and which camera to use are under Camera, below the picture.</p>
    </>}
    <h3>This phone</h3>
    <Notifications vapidKey={me?.vapidKey} muteUntil={me?.muteUntil ?? 0} />
    <Devices />
    <Password />
    <Button label="Sign out" onClick={async () => { await api('/api/logout', {}).catch(() => {}); location.reload() }} />
  </>
}

type Pause = 'off' | '1h' | '8am' | '8h'
function pauseUntil(p: Pause) {
  const now = new Date()
  if (p === 'off') return 0
  if (p === '1h') return now.getTime() + 3600_000
  if (p === '8h') return now.getTime() + 8 * 3600_000
  const at = new Date(now); at.setHours(8, 0, 0, 0)
  if (at <= now) at.setDate(at.getDate() + 1)
  return at.getTime()
}

function Notifications({ vapidKey, muteUntil }: { vapidKey?: string; muteUntil: number }) {
  const [st, setSt] = useState<PushState | 'checking'>('checking')
  useEffect(() => { if (vapidKey) pushState(vapidKey).then(setSt) }, [vapidKey])
  if (st === 'install') return <div className="note"><strong>Get noise alerts on this iPhone</strong><p className="small">Tap the Share button in Safari, then Add to Home Screen. Open Goose Cam from the new icon and turn alerts on here.</p></div>
  if (st === 'unsupported') return <p className="small muted">This browser can’t show notifications.</p>
  const text = {
    checking: 'Checking alerts on this phone',
    on: 'Noise alerts reach this phone.',
    off: 'Noise alerts are off on this phone.',
    denied: 'Notifications are blocked for this site. Allow them in the phone’s settings.',
    error: 'Home couldn’t confirm alerts for this phone. Try again in a moment.',
  }[st]
  return <>
    <div className="field">
      <span className={st === 'checking' ? 'muted' : undefined}>{text}</span>
      <div className="row-left">
        {(st === 'off' || st === 'denied') && <Button label="Turn on alerts" variant="primary" isDisabled={!vapidKey} clickAction={async () => setSt(await enablePush(vapidKey!))} />}
        {st === 'error' && <Button label="Try again" clickAction={async () => setSt(await recheckPush(vapidKey!))} />}
        {st === 'on' && <Button label="Send a test" clickAction={async () => {
          try { const r = await api<{ sent: number }>('/api/push/test', {}); session.say(r.sent ? 'Sent. It should arrive in a few seconds.' : 'Nothing was sent. Turn alerts off and on again.') }
          catch (e: any) { session.say(e.message) }
        }} />}
      </div>
    </div>
    {st === 'on' && <PauseAlerts muteUntil={muteUntil} />}
  </>
}

function PauseAlerts({ muteUntil }: { muteUntil: number }) {
  const [, tick] = useState(0)
  const [pick, setPick] = useState<Pause | null>(() => localStorage.getItem('pausePick') as Pause | null)
  const paused = muteUntil > Date.now()
  useEffect(() => { if (!paused) return; const t = setInterval(() => tick(n => n + 1), 30_000); return () => clearInterval(t) }, [paused])
  async function choose(p: Pause) {
    const until = pauseUntil(p)
    try {
      await api('/api/push/mute', { until })
      session.setMe({ muteUntil: until }); setPick(p); localStorage.setItem('pausePick', p)
    } catch (e: any) { session.say(e.message) }
  }
  return <Choice<Pause> label="Pause alerts" value={paused ? pick ?? null : 'off'} options={[['off', 'Off'], ['1h', '1 hour'], ['8am', 'Until 8 am'], ['8h', '8 hours']]}
    onPick={choose} help={paused ? `Alerts paused until ${clock(muteUntil)}${new Date(muteUntil).toDateString() !== new Date().toDateString() ? ' tomorrow' : ''}.` : 'For a nap or a night when you’re home anyway.'} />
}

type Device = { id: string; name: string; kind: string; seen: number; me: boolean; role: string | null; camera?: boolean }
function Devices() {
  const [list, setList] = useState<Device[] | null>(null)
  const [failed, setFailed] = useState(false)
  const [confirm, setConfirm] = useState<string | null>(null)
  const load = () => { setFailed(false); api<{ sessions: Device[] }>('/api/sessions').then(r => setList(r.sessions), () => setFailed(true)) }
  useEffect(() => { load() }, [])
  useEffect(() => { if (!confirm) return; const t = setTimeout(() => setConfirm(null), 4000); return () => clearTimeout(t) }, [confirm])
  async function remove(d: Device) {
    try { await api('/api/sessions/revoke', { id: d.id }); setConfirm(null); load() } catch (e: any) { session.say(e.message) }
  }
  return <div className="field">
    <span>Signed in</span>
    <span className="small muted">Remove anything you don’t recognise. It loses access at once.</span>
    {!list && !failed && <p className="small muted">Loading the list</p>}
    {failed && <p className="small hot-text">The list couldn’t be loaded. <button className="link inline" onClick={load}>Try again</button></p>}
    {list && <ul className="list">
      {list.map(d => {
        const isCamera = d.camera === true || d.role === 'camera'
        const asking = confirm === d.id
        return <li key={d.id} className="item-row">
          <span className="clip-text">
            <span>{d.name}{d.me ? ' (this phone)' : isCamera ? ' (the camera)' : ''}</span>
            <span className="small muted">{asking && isCamera ? 'This signs the tablet out and the camera stops until someone signs in on it again.'
              : `${d.kind === 'web' ? 'Web page' : 'App'}${d.role ? `, online as ${d.role}` : ''}, last seen ${ago(d.seen)}`}</span>
          </span>
          {!d.me && <button className={asking ? 'link hot-text' : 'link'} onClick={() => asking ? remove(d) : setConfirm(d.id)}>{asking ? 'Remove?' : 'Remove'}</button>}
        </li>
      })}
    </ul>}
  </div>
}

function Password() {
  const [open, setOpen] = useState(false)
  const [cur, setCur] = useState(''); const [next, setNext] = useState('')
  const [said, setSaid] = useState<string | null>(null)
  if (!open) return <Button label="Change the password" onClick={() => setOpen(true)} />
  return <form className="field" onSubmit={e => e.preventDefault()}>
    <span>Change the password</span>
    <span className="small muted">Everyone else is signed out and signs in with the new one. The camera stays on.</span>
    <TextInput label="Current password" type="password" value={cur} onChange={setCur} htmlName="current-password" autoComplete="current-password" />
    <TextInput label="New password, at least 10 characters" type="password" value={next} onChange={setNext} htmlName="new-password" autoComplete="new-password" />
    <Button label="Save the new password" variant="primary" isDisabled={next.length < 10 || !cur}
      clickAction={async () => { try { await api('/api/password', { current: cur, next }); setCur(''); setNext(''); setSaid('Changed.') } catch (e: any) { setSaid(e.message) } }} />
    {said && <p className="small muted">{said}</p>}
  </form>
}
