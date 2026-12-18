import { useEffect, useRef, useState } from 'react'
import type { CamState, Clip, Event } from './api'
import { session } from './session'
import { ago, clock } from './ui'

const DAY = 86_400_000
const MIN = 60_000

/** Re-renders once a minute, so "5 min ago" keeps up. */
function useMinute() {
  const [now, setNow] = useState(Date.now())
  useEffect(() => { const t = setInterval(() => setNow(Date.now()), MIN); return () => clearInterval(t) }, [])
  return now
}

function span(ms: number) {
  const m = Math.round(ms / MIN)
  if (m < 60) return `${m} min`
  const h = Math.round(m / 60)
  return h === 1 ? 'an hour' : `${h} hours`
}

export function Goose({ pulse = false }: { pulse?: boolean }) {
  return (
    <span className={pulse ? 'goose pulse' : 'goose'} aria-hidden="true">
      <svg viewBox="0 0 512 512"><g transform="translate(18 10)">
        <path fillRule="evenodd" d="M120 450 C112 372 150 334 172 306 C190 282 190 244 180 208 C170 170 172 124 198 98 C218 72 258 66 276 88 L338 106 C346 110 344 120 334 121 L274 124 C256 136 238 146 232 174 C226 206 238 240 256 266 C280 300 340 326 368 368 C388 400 388 432 380 450 Z M206 120 C212 104 234 104 242 116 L268 124 C258 136 246 146 236 156 C224 160 208 152 204 140 C201 132 202 126 206 120 Z M244.5 94 A7.5 7.5 0 1 0 259.5 94 A7.5 7.5 0 1 0 244.5 94 Z" />
      </g></svg>
    </span>
  )
}

/** One sentence about home right now, so opening the page answers "is everything all right?" first. */
export function Header({ s, online, camOn, seen, events }: { s: CamState | null; online: boolean; camOn: boolean; seen: number | null; events: Event[] }) {
  const now = useMinute()
  const last = Math.max(0, ...events.filter(e => e.kind === 'noise').map(e => e.at)) || null
  const noisy = !!last && now - last < 3 * MIN
  const [title, sub] =
    !online ? ["Can't reach home", 'No connection to the server. Trying again.']
    : !camOn || !s ? ['The tablet is offline', seen ? `Last seen ${ago(seen)}.` : 'Waiting for the camera to connect.']
    : s.paused ? ['Camera paused', `${s.pausedBy ?? 'Someone'} paused it${s.pausedUntil ? ` until ${clock(s.pausedUntil)}` : ''}. Nobody can watch or listen.`]
    : s.recording && s.recSince ? ['Recording now', `Started ${ago(s.recSince)}.`]
    : noisy ? ['Goose is making noise', `Loud ${ago(last!)}. Look in to see what's up.`]
    : last && now - last < 60 * MIN ? ['Settling down', `Last loud noise ${ago(last)}.`]
    : ['All quiet at home', last ? `Nothing loud for ${span(now - last)}.` : 'Nothing loud so far.']
  const alarm = noisy || !online || !camOn || !s || s.paused
  return (
    <header className="head">
      {/* Read out when the situation changes, not each minute the wording does. */}
      <span className="visually-hidden" role="status">{title}</span>
      <Goose pulse={noisy} />
      <div className="head-text">
        <h1 className={alarm ? 'hot-text' : undefined} aria-hidden="true">{title}</h1>
        <p className="small muted">{sub}</p>
      </div>
      {camOn && s && s.battery > 0 && <span className={!s.charging && s.battery <= 15 ? 'small hot-text' : 'small muted'} aria-label={`Tablet battery ${s.battery}%${s.charging ? ', charging' : ''}`}>{s.battery}%{s.charging ? ' charging' : ''}</span>}
    </header>
  )
}

/** The last day at a glance: every loud moment as a mark, taller when louder. */
export function DayStrip({ events }: { events: Event[] }) {
  const now = useMinute()
  // An event can be newer than this minute's clock, or the phone's clock can run behind: never leave it out.
  const end = Math.max(now, ...events.map(e => e.at))
  const day = events.filter(e => e.kind === 'noise' && end - e.at < DAY)
  const said = day.length === 0 ? 'Nothing loud' : day.length === 1 ? '1 loud moment' : `${day.length} loud moments`
  return (
    <div className="block">
      <div className="row"><h2>Last 24 hours</h2><span className={day.length ? 'small hot-text' : 'small muted'}>{said}</span></div>
      <svg className="strip" viewBox="0 0 1000 64" preserveAspectRatio="none" role="img" aria-label={`${said} in the last 24 hours`}>
        {[250, 500, 750].map(x => <line key={x} x1={x} x2={x} y1={8} y2={56} className="strip-rule" vectorEffect="non-scaling-stroke" />)}
        {day.map(e => {
          const x = 10 + 980 * (1 - (end - e.at) / DAY)
          const h = 48 * ((Math.min(50, Math.max(0, (e.level ?? 50) - 50)) / 50) * 0.75 + 0.25)
          return <line key={e.id} x1={x} x2={x} y1={56} y2={56 - h} className="strip-mark" vectorEffect="non-scaling-stroke" />
        })}
      </svg>
      <div className="row small muted"><span>{clock(end - DAY)}</span><span>{clock(end - DAY / 2)}</span><span>Now</span></div>
    </div>
  )
}

/** Clips as pictures first: the thumbnail is what tells them apart. */
export function ClipCards({ state, clips, loaded, more, download, open }: { state: CamState | null; clips: Clip[]; loaded: boolean; more: boolean; download: { id: string; part: number } | null; open: (c: Clip) => void }) {
  const [confirm, setConfirm] = useState<string | null>(null)
  const row = useRef<HTMLUListElement>(null)
  useEffect(() => { if (!confirm) return; const t = setTimeout(() => setConfirm(null), 3000); return () => clearTimeout(t) }, [confirm])
  return (
    <div className="block">
      <div className="row"><h2>Clips</h2>{state && <span className="small muted">{state.usedMb} MB on the tablet</span>}</div>
      {!loaded && <p className="muted">{state ? 'Loading clips' : 'Clips appear when the camera is online.'}</p>}
      {loaded && clips.length === 0 && <p className="muted">No clips yet. The tablet records by itself after a loud noise, or press Record.</p>}
      {clips.length > 0 && (
        <ul className="cards" ref={row}>
          {clips.map(c => {
            const title = c.kind === 'noise' ? `Loud noise${c.level ? `, ${c.level} dB` : ''}` : c.kind === 'manual' ? 'You recorded this' : 'Continuous'
            return (
              <li key={c.id} className="card">
                <button className="card-open" onClick={() => open(c)} aria-label={`Play: ${title}, ${clock(c.at)}`}>
                  <span className="card-pic">{c.thumb && <img src={`data:image/jpeg;base64,${c.thumb}`} alt="" />}</span>
                  <span className="card-len">{Math.round(c.ms / 1000)}s</span>
                  <span className="card-text">
                    <span className="card-title">{title}</span>
                    <span className="small">{download?.id === c.id ? `Loading ${Math.round(download.part * 100)}%` : `${clock(c.at)}, ${ago(c.at)}`}</span>
                  </span>
                </button>
                <button className={confirm === c.id ? 'link hot-text' : 'link'} aria-label={confirm === c.id ? `Tap again to delete the clip from ${clock(c.at)}` : `Delete the clip from ${clock(c.at)}`} onClick={() => confirm === c.id ? session.deleteClip(c.id) : setConfirm(c.id)}>{confirm === c.id ? 'Tap again to delete' : 'Delete'}</button>
              </li>
            )
          })}
          {more && <li className="card"><button className="card-more action" onClick={() => session.moreClipsPlease()}>Older clips</button></li>}
        </ul>
      )}
    </div>
  )
}
