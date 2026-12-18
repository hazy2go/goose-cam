import { DatabaseSync } from 'node:sqlite'
import type { WebSocket } from 'ws'
import { b64url, hashPassword, random, sha256, verifyPassword } from './crypto.ts'
import { allowedEndpoint, newVapid, sendPush, type Vapid } from './push.ts'

export interface Config {
  /** First password. Once changed in the app, the stored one wins. */
  setupPassword?: string
  turnKeyId?: string
  turnKeyToken?: string
}
type Session = { id: string; name: string; kind: string; created: number; seen: number }
type Role = 'camera' | 'viewer'
type Conn = { ws: WebSocket; id: string; sid: string; role: Role; name: string; ip: string; bye?: boolean; replaced?: boolean; lastSeen: number }
type Event = { id: string; kind: string; at: number; level?: number; clip?: string; pct?: number }

const DAY = 86_400_000
const SESSION_TTL = 180 * DAY
const COOKIE = '__Host-puppycam'
const VIEWER_TYPES = new Set(['watch', 'answer', 'ice', 'leave', 'set', 'cmd', 'levels', 'clips', 'talk'])
const CAMERA_TYPES = new Set(['offer', 'ice', 'busy', 'state', 'level', 'clips', 'toast', 'alert', 'bye'])
const STALE_AFTER = 130_000
const OFFLINE_GRACE = 3 * 60_000
/** A viewer that drops (Wi-Fi to LTE, tunnel restart) has this long to come back before the camera hangs up its call. */
const LEAVE_GRACE = 20_000
const NOISE_PUSH_GAP = 5 * 60_000
/** A phone that has not said where it is for this long no longer keeps alerts quiet. */
const PRESENCE_TTL = 3600_000
/** What a notification button or a widget may ask of the camera without a live connection. */
const HTTP_COMMANDS = new Set(['play', 'stop-sound'])

class HttpError extends Error {
  status: number
  constructor(status: number, message: string) { super(message); this.status = status }
}

export class Home {
  private db: DatabaseSync
  private conns = new Set<Conn>()
  private offlineTimer?: NodeJS.Timeout
  private leaving = new Map<string, NodeJS.Timeout>()
  private lastNoisePush = 0
  private env: Config

  constructor(path: string, env: Config) {
    this.env = env
    this.db = new DatabaseSync(path)
    this.db.exec(`
      PRAGMA journal_mode = WAL;
      CREATE TABLE IF NOT EXISTS kv (k TEXT PRIMARY KEY, v TEXT NOT NULL);
      CREATE TABLE IF NOT EXISTS sessions (hash TEXT PRIMARY KEY, id TEXT UNIQUE, name TEXT, kind TEXT, created INTEGER, seen INTEGER);
      CREATE TABLE IF NOT EXISTS push (endpoint TEXT PRIMARY KEY, sid TEXT, p256dh TEXT, auth TEXT, mute_until INTEGER DEFAULT 0);
      CREATE TABLE IF NOT EXISTS events (id TEXT PRIMARY KEY, at INTEGER, data TEXT);
      CREATE TABLE IF NOT EXISTS fails (ip TEXT, at INTEGER);
      CREATE TABLE IF NOT EXISTS presence (sid TEXT PRIMARY KEY, auto INTEGER, home INTEGER, held INTEGER DEFAULT 0, at INTEGER);
    `)
    // The Pi sits on the home network, so its own public addresses say what "home" looks like from outside.
    this.learnHome()
    setInterval(() => this.learnHome(), 30 * 60_000).unref()
    // Phones and tablets that lose Wi-Fi never say goodbye; every client pings each 50 s.
    setInterval(() => this.dropStale(), 30_000).unref()
    // After a restart nobody is connected yet; if the camera never comes back, that is worth knowing too.
    this.armOffline()
  }

  private all(q: string, ...a: (string | number)[]) { return this.db.prepare(q).all(...a) as Record<string, string | number>[] }
  private run(q: string, ...a: (string | number)[]) { this.db.prepare(q).run(...a) }

  // ---- small storage helpers
  private get(k: string): string | null {
    return (this.all('SELECT v FROM kv WHERE k=?', k)[0]?.v as string) ?? null
  }
  private put(k: string, v: string) { this.run('INSERT OR REPLACE INTO kv VALUES (?,?)', k, v) }

  private async vapid(): Promise<Vapid> {
    const have = this.get('vapid')
    if (have) return JSON.parse(have)
    const made = await newVapid()
    // Another request may have made one while we awaited; the first one wins.
    const raced = this.get('vapid')
    if (raced) return JSON.parse(raced)
    this.put('vapid', JSON.stringify(made))
    return made
  }

  private async passwordHash(): Promise<string> {
    const have = this.get('password')
    if (have) return have
    if (!this.env.setupPassword) throw new HttpError(503, 'No password has been set on the server yet.')
    if (this.env.setupPassword.length < 12) throw new HttpError(503, 'The server\'s SETUP_PASSWORD is too short; use at least 12 characters.')
    return hashPassword(this.env.setupPassword)
  }

  // ---- http
  async handle(req: Request, ip: string): Promise<Response> {
    try {
      const res = await this.route(req, ip)
      res.headers.set('cache-control', 'no-store')
      return res
    } catch (e) {
      if (e instanceof HttpError) return Response.json({ error: e.message }, { status: e.status })
      console.error(e)
      return Response.json({ error: 'Something went wrong on the server.' }, { status: 500 })
    }
  }

  private async route(req: Request, ip: string): Promise<Response> {
    const url = new URL(req.url)
    const key = `${req.method} ${url.pathname}`
    const bearer = req.headers.get('authorization')?.match(/^Bearer (.+)$/)?.[1]

    if (!bearer && req.method !== 'GET') this.sameSite(req, url)

    if (key === 'POST /api/login') return this.login(req, ip)

    const token = bearer ?? this.cookieToken(req)
    const session = token ? await this.session(token) : null
    if (!session) throw new HttpError(401, 'Please sign in.')

    switch (key) {
      case 'GET /api/me': {
        const res = Response.json({ id: session.id, name: session.name, vapidKey: (await this.vapid()).publicKey, muteUntil: this.muteUntil(session.id) })
        if (!bearer) res.headers.set('set-cookie', this.cookie(token!, SESSION_TTL / 1000))
        return res
      }
      case 'GET /api/ice': return Response.json({ iceServers: await this.iceServers() })
      case 'GET /api/events': return Response.json({
        // The whole last day, for the 24-hour strip, and at least the last 100.
        events: this.all('SELECT data FROM events WHERE at>? OR id IN (SELECT id FROM events ORDER BY at DESC LIMIT 100) ORDER BY at DESC LIMIT 1000', Date.now() - DAY).map(r => JSON.parse(r.data as string)),
      })
      case 'DELETE /api/events': this.run('DELETE FROM events'); return Response.json({ ok: true })
      case 'POST /api/logout': {
        this.revoke(session.id)
        const res = Response.json({ ok: true })
        res.headers.set('set-cookie', this.cookie('', 0))
        return res
      }
      case 'GET /api/sessions': {
        const online = new Map(this.sockets().map(c => [c.sid, c.role]))
        const rows = this.all('SELECT id,name,kind,created,seen FROM sessions ORDER BY seen DESC') as unknown as Session[]
        const cam = this.get('camera_sid')
        return Response.json({ sessions: rows.map(s => ({ ...s, me: s.id === session.id, role: online.get(s.id) ?? null, camera: s.id === cam })) })
      }
      case 'POST /api/sessions/revoke': {
        const { id } = await body<{ id: string }>(req)
        this.revoke(String(id))
        return Response.json({ ok: true })
      }
      case 'POST /api/password': return this.changePassword(req, session)
      case 'POST /api/push': {
        const s = await body<{ endpoint: string; keys: { p256dh: string; auth: string } }>(req)
        if (typeof s.endpoint !== 'string' || !allowedEndpoint(s.endpoint) || !s.keys?.p256dh || !s.keys?.auth) throw new HttpError(400, 'That push subscription is not valid.')
        const mute = this.muteUntil(session.id)
        this.run('DELETE FROM push WHERE sid=?', session.id)
        this.run('INSERT OR REPLACE INTO push VALUES (?,?,?,?,?)', s.endpoint, session.id, s.keys.p256dh, s.keys.auth, mute)
        return Response.json({ ok: true })
      }
      case 'DELETE /api/push': this.run('DELETE FROM push WHERE sid=?', session.id); return Response.json({ ok: true })
      case 'POST /api/push/mute': {
        const { until } = await body<{ until: number }>(req)
        this.run('UPDATE push SET mute_until=? WHERE sid=?', Number(until) || 0, session.id)
        return Response.json({ ok: true })
      }
      case 'POST /api/presence': return this.presenceCheck(req, session, ip)
      case 'POST /api/cmd': {
        const m = await body<{ name: string; sound?: string }>(req)
        if (!HTTP_COMMANDS.has(m.name)) throw new HttpError(400, 'That is not something the camera can do from here.')
        const cam = this.camera()
        if (!cam) throw new HttpError(409, 'The camera is offline.')
        this.send(cam, { t: 'cmd', name: m.name, sound: typeof m.sound === 'string' ? m.sound.slice(0, 20) : undefined, from: 'http', by: session.name })
        return Response.json({ ok: true })
      }
      case 'POST /api/push/test': {
        const sent = await this.notify({ title: 'Goose Cam', body: 'Notifications work on this device.', kind: 'test' }, session.id)
        return Response.json({ sent })
      }
    }
    throw new HttpError(404, 'Not found.')
  }

  /** Browsers always send Origin on these; anything from another site stops here. */
  private sameSite(req: Request, url: URL) {
    const origin = req.headers.get('origin')
    if (origin && URL.parse(origin)?.host !== url.host) throw new HttpError(403, 'Wrong origin.')
  }

  private cookieToken(req: Request) { return req.headers.get('cookie')?.match(new RegExp(`(?:^|;\\s*)${COOKIE}=([\\w-]+)`))?.[1] }
  private cookie(v: string, maxAge: number) {
    return `${COOKIE}=${v}; Path=/; Max-Age=${maxAge}; HttpOnly; Secure; SameSite=Strict`
  }

  private async login(req: Request, ip: string): Promise<Response> {
    const { password, name, kind, role } = await body<{ password: string; name: string; kind: string; role?: string }>(req)
    if (typeof password !== 'string' || password.length > 200) throw new HttpError(400, 'Enter the password.')
    const now = Date.now()
    this.run('DELETE FROM fails WHERE at<?', now - 15 * 60_000)
    const count = (q: string, ...a: string[]) => this.all(q, ...a)[0].n as number
    // Counted per network, not per address: one IPv6 home or phone has billions of addresses to rotate through.
    const net = netOf(ip)
    // A network someone has signed in from before skips the global limit, so a flood of strangers cannot lock the owners out.
    const known = this.all('SELECT 1 FROM kv WHERE k=?', `net:${net}`).length > 0
    if (count('SELECT COUNT(*) n FROM fails WHERE ip=?', net) >= 6 || (!known && count('SELECT COUNT(*) n FROM fails') >= 300)) {
      throw new HttpError(429, 'Too many wrong passwords. Try again in 15 minutes.')
    }
    // Nothing is awaited between the check above and this line, so parallel guesses cannot slip past the limit.
    this.run('INSERT INTO fails VALUES (?,?)', net, now)
    if (!await verifyPassword(password, await this.passwordHash())) throw new HttpError(401, 'That password is not right.')
    this.run('DELETE FROM fails WHERE ip=?', net)
    this.put(`net:${net}`, String(now))

    const token = b64url(random(32))
    const cleanName = String(name ?? '').replace(/[\p{C}<>]/gu, '').trim().slice(0, 30) || 'Someone'
    const android = kind === 'android'
    this.run('DELETE FROM sessions WHERE seen<?', now - SESSION_TTL)
    this.run('DELETE FROM push WHERE sid NOT IN (SELECT id FROM sessions)')
    const sid = b64url(random(9))
    this.run('INSERT INTO sessions VALUES (?,?,?,?,?,?)', await sha256(token), sid, cleanName, android ? 'android' : 'web', now, now)
    // Signing a tablet in as the camera pairs it; only that session may ever connect as the camera.
    if (android && role === 'camera') {
      const old = this.get('camera_sid')
      this.put('camera_sid', sid)
      if (old && old !== sid) this.revoke(old)
    }
    const res = Response.json(android ? { token } : { ok: true })
    if (!android) res.headers.set('set-cookie', this.cookie(token, SESSION_TTL / 1000))
    return res
  }

  private async session(token: string): Promise<Session | null> {
    const hash = await sha256(token)
    const s = this.all('SELECT id,name,kind,created,seen FROM sessions WHERE hash=?', hash)[0] as unknown as Session | undefined
    if (!s || s.seen < Date.now() - SESSION_TTL) return null
    if (Date.now() - s.seen > 3600_000) this.run('UPDATE sessions SET seen=? WHERE hash=?', Date.now(), hash)
    return s
  }

  private revoke(sid: string) {
    this.run('DELETE FROM sessions WHERE id=?', sid)
    if (this.get('camera_sid') === sid) this.run("DELETE FROM kv WHERE k='camera_sid'")
    this.run('DELETE FROM push WHERE sid=?', sid)
    this.run('DELETE FROM presence WHERE sid=?', sid)
    const cam = this.camera()
    for (const c of this.sockets()) if (c.sid === sid) {
      // The video is peer to peer, so the camera has to hang up too.
      if (c.role === 'viewer' && cam) this.send(cam, { t: 'leave', from: c.id })
      c.ws.close(4001, 'signed out')
    }
  }

  private async changePassword(req: Request, me: Session): Promise<Response> {
    const { current, next } = await body<{ current: string; next: string }>(req)
    if (typeof next !== 'string' || next.length < 10 || next.length > 200) throw new HttpError(400, 'Use at least 10 characters.')
    if (typeof current !== 'string' || !await verifyPassword(current, await this.passwordHash())) throw new HttpError(403, 'The current password is not right.')
    this.put('password', await hashPassword(next))
    // Whoever changed it, and the paired tablet. Not whatever happens to be connected as a camera.
    const keep = new Set([me.id, this.get('camera_sid')])
    for (const r of this.all('SELECT id FROM sessions')) if (!keep.has(r.id as string)) this.revoke(r.id as string)
    return Response.json({ ok: true })
  }

  private async iceServers(): Promise<unknown[]> {
    const fallback = [{ urls: ['stun:stun.cloudflare.com:3478', 'stun:stun.l.google.com:19302'] }]
    if (!this.env.turnKeyId || !this.env.turnKeyToken) return fallback
    const cached = this.get('ice')
    if (cached) { const c = JSON.parse(cached); if (c.until > Date.now()) return c.servers }
    try {
      const res = await fetch(`https://rtc.live.cloudflare.com/v1/turn/keys/${this.env.turnKeyId}/credentials/generate-ice-servers`, {
        method: 'POST', headers: { authorization: `Bearer ${this.env.turnKeyToken}`, 'content-type': 'application/json' }, body: JSON.stringify({ ttl: 86400 }),
      })
      if (!res.ok) throw new Error(`turn ${res.status}`)
      const data = await res.json() as { iceServers: { urls: string | string[] }[] }
      // Port 53 is blocked in browsers and only slows the connection down.
      const servers = [data.iceServers].flat().map(s => ({ ...s, urls: [s.urls].flat().filter(u => !/:53(\?|$)/.test(u)) }))
      this.put('ice', JSON.stringify({ until: Date.now() + 6 * 3600_000, servers }))
      return servers
    } catch (e) { console.error(e); return fallback }
  }

  // ---- sockets
  private sockets(role?: Role) { return [...this.conns].filter(c => c.ws.readyState === 1 && (!role || c.role === role)) }
  private camera() { return this.sockets('camera').at(-1) }
  private presence() {
    // `cam` changes whenever the tablet reconnects, so viewers know to ask again for levels and clips.
    return { cameraOnline: !!this.camera(), cam: this.camera()?.id ?? null, viewers: this.sockets('viewer').map(({ id, name }) => ({ id, name })) }
  }
  private send(c: Conn, m: object) { c.ws.send(JSON.stringify(m)) }
  private broadcast(m: object, role?: Role) { const s = JSON.stringify(m); for (const c of this.sockets(role)) c.ws.send(s) }

  /** Who may open a WebSocket; null means no. Checked before the upgrade is accepted. */
  async authorize(req: Request): Promise<Session | null> {
    const bearer = req.headers.get('authorization')?.match(/^Bearer (.+)$/)?.[1]
    if (!bearer) try { this.sameSite(req, new URL(req.url)) } catch { return null }
    const token = bearer ?? this.cookieToken(req)
    return token ? this.session(token) : null
  }

  connect(ws: WebSocket, s: Session, role: Role, cid?: string | null, ip = '') {
    if (role === 'camera') {
      const paired = this.get('camera_sid')
      if (s.kind !== 'android' || (paired && paired !== s.id)) { ws.close(4005, 'not the camera'); return }
      // Sessions from before pairing existed: the first tablet to connect becomes the camera.
      if (!paired) this.put('camera_sid', s.id)
      for (const c of this.sockets('camera')) { c.bye = true; c.ws.close(4000, 'replaced') }
      clearTimeout(this.offlineTimer)
      if (ip) this.put('camera_ip', ip)
    }
    // A viewer keeps its id across reconnects, so its peer-to-peer call survives a dropped socket.
    const id = role === 'viewer' && cid && /^[a-z0-9]{8,24}$/.test(cid) ? `${s.id.slice(0, 6)}-${cid}` : b64url(random(6))
    if (role === 'viewer') {
      clearTimeout(this.leaving.get(id)); this.leaving.delete(id)
      for (const old of this.sockets('viewer')) if (old.id === id) { old.replaced = true; old.ws.close(4003, 'replaced') }
    }
    const c: Conn = { ws, id, sid: s.id, role, name: s.name, ip, lastSeen: Date.now() }
    this.conns.add(c)
    ws.on('message', (d, binary) => {
      c.lastSeen = Date.now()
      const raw = String(d)
      if (raw === 'ping') ws.send('pong')
      else if (!binary) this.message(c, raw).catch(e => console.error(e))
    })
    ws.on('close', () => this.gone(c))
    ws.on('error', () => ws.terminate())
    const state = this.get('state')
    const seen = this.get('camera_seen')
    this.send(c, { t: 'hello', id: c.id, state: state ? JSON.parse(state) : null, cameraSeen: this.camera() ? Date.now() : seen ? Number(seen) : null, ...this.presence() })
    this.broadcast({ t: 'presence', ...this.presence() })
  }

  private async message(c: Conn, raw: string) {
    let m: Record<string, unknown>
    try { m = JSON.parse(raw) } catch { return }
    if (!m || typeof m.t !== 'string') return

    if (c.role === 'viewer') {
      const cam = this.camera()
      // A privacy pause is also held here, from the stored state, so it holds even if the tablet were to slip.
      if (this.paused() && ((m.t === 'watch' && m.media !== false) || (m.t === 'talk' && m.on === true) || (m.t === 'levels' && m.on === true))) {
        if (m.t === 'watch') this.send(c, { t: 'busy', why: 'paused' })
        return
      }
      // Who sent it is stamped here, never taken from the message. A command's own name stays its name.
      if (cam && VIEWER_TYPES.has(m.t)) this.send(cam, m.t === 'cmd' ? { ...m, from: c.id, by: c.name } : { ...m, from: c.id, by: c.name, name: c.name })
      return
    }

    if (!CAMERA_TYPES.has(m.t) || c.bye) return
    if (m.t === 'alert') return this.alert(m)
    if (m.t === 'bye') {
      c.bye = true
      const st = this.get('state')
      if (st) this.put('state', JSON.stringify({ ...JSON.parse(st), watching: [], talking: null, recording: false }))
      return
    }
    if (m.t === 'state') this.put('state', JSON.stringify(m.state))
    if (typeof m.to === 'string') {
      const to = this.sockets('viewer').find(v => v.id === m.to)
      if (to) this.send(to, m)
    } else this.broadcast(m, 'viewer')
  }

  private state(): Record<string, unknown> | null {
    try { return JSON.parse(this.get('state') ?? 'null') } catch { return null }
  }
  private paused(): boolean {
    const v = this.state()
    return v?.paused === true && (!v.pausedUntil || Number(v.pausedUntil) > Date.now())
  }

  // ---- pause while someone is home
  private homeNets = new Set<string>()
  private async learnHome() {
    const nets = new Set<string>()
    for (const host of ['1.1.1.1', '[2606:4700:4700::1111]']) {
      try {
        const res = await fetch(`https://${host}/cdn-cgi/trace`, { signal: AbortSignal.timeout(5000) })
        const ip = (await res.text()).match(/^ip=(.+)$/m)?.[1]
        if (ip) nets.add(netOf(ip))
      } catch { /* no route for that family */ }
    }
    if (nets.size) this.homeNets = nets
  }
  private atHome(ip: string): boolean {
    const net = netOf(ip)
    const cam = this.get('camera_ip')
    return this.homeNets.has(net) || (!!cam && netOf(cam) === net)
  }

  private async presenceCheck(req: Request, me: Session, ip: string): Promise<Response> {
    const { auto } = await body<{ auto?: boolean }>(req)
    const home = this.atHome(ip)
    this.run('INSERT OR REPLACE INTO presence (sid,auto,home,held,at) VALUES (?,?,?,0,?)', me.id, auto ? 1 : 0, home ? 1 : 0, Date.now())
    return Response.json({ home, auto: !!auto })
  }

  /** Someone who asked for quiet is home: they can hear the dog themselves, so noise does not buzz phones. */
  private quietHome(): string[] {
    return this.all('SELECT s.name FROM presence p JOIN sessions s ON s.id=p.sid WHERE p.auto=1 AND p.home=1 AND p.at>?', Date.now() - PRESENCE_TTL).map(r => String(r.name))
  }

  private gone(c: Conn) {
    if (!this.conns.delete(c)) return
    const cam = this.camera()
    if (c.role === 'viewer') {
      clearTimeout(this.leaving.get(c.id))
      if (!c.replaced) this.leaving.set(c.id, setTimeout(() => {
        this.leaving.delete(c.id)
        const now = this.camera()
        if (now && !this.sockets('viewer').some(v => v.id === c.id)) this.send(now, { t: 'leave', from: c.id })
      }, LEAVE_GRACE))
    } else {
      this.put('camera_seen', String(Date.now()))
      if (!c.bye && !cam) this.armOffline()
    }
    this.broadcast({ t: 'presence', ...this.presence() })
  }

  private armOffline() {
    clearTimeout(this.offlineTimer)
    this.offlineTimer = setTimeout(() => {
      if (this.camera()) return
      this.record({ kind: 'offline' })
      this.notify({ title: 'Camera is offline', body: 'The tablet lost its connection. Check its battery and the Wi-Fi.', kind: 'offline' }).catch(e => console.error(e))
    }, OFFLINE_GRACE)
    this.offlineTimer.unref?.()
  }

  private dropStale() {
    for (const c of this.conns) if (Date.now() - c.lastSeen > STALE_AFTER) c.ws.terminate()
  }

  // ---- activity and notifications
  private record(e: Omit<Event, 'id' | 'at'>): Event {
    const event: Event = { id: b64url(random(9)), at: Date.now(), ...e }
    this.run('INSERT INTO events VALUES (?,?,?)', event.id, event.at, JSON.stringify(event))
    this.run('DELETE FROM events WHERE at<?', Date.now() - 30 * DAY)
    this.broadcast({ t: 'event', event }, 'viewer')
    return event
  }

  private async alert(m: Record<string, unknown>) {
    if (m.kind === 'noise') {
      const level = Math.round(Number(m.level) || 0)
      this.record({ kind: 'noise', level, clip: typeof m.clip === 'string' ? m.clip : undefined })
      // A barking hour is one alert every few minutes, not dozens; every event is still in the list.
      if (Date.now() - this.lastNoisePush < NOISE_PUSH_GAP) return
      if (this.quietHome().length) return
      this.lastNoisePush = Date.now()
      await this.notify({ title: 'Loud noise at home', body: `It reached ${level} on the meter. Tap to look in.`, kind: 'noise' })
    } else if (m.kind === 'battery') {
      const pct = Math.round(Number(m.pct) || 0)
      this.record({ kind: 'battery', pct })
      await this.notify({ title: 'Tablet battery is low', body: `${pct}% left and not charging.`, kind: 'battery' })
    }
  }

  private muteUntil(sid: string): number {
    return (this.all('SELECT mute_until m FROM push WHERE sid=?', sid)[0]?.m as number) ?? 0
  }

  private async notify(payload: { title: string; body: string; kind: string }, only?: string): Promise<number> {
    const rows = only
      ? this.all('SELECT * FROM push WHERE sid=?', only)
      : this.all('SELECT * FROM push WHERE mute_until<?', Date.now())
    if (!rows.length) return 0
    const vapid = await this.vapid()
    const results = await Promise.allSettled(rows.map(async r => {
      const sub = { endpoint: r.endpoint as string, p256dh: r.p256dh as string, auth: r.auth as string }
      if (!await sendPush(sub, { ...payload, at: Date.now() }, vapid, 'https://puppycam.invalid')) {
        console.warn('push subscription gone, removed it', String(r.sid).slice(0, 4))
        this.run('DELETE FROM push WHERE endpoint=?', sub.endpoint)
        return false
      }
      return true
    }))
    return results.filter(r => r.status === 'fulfilled' && r.value).length
  }
}

/** IPv4 as is; IPv6 by its /64, which is the home network's prefix. */
export function netOf(ip: string): string {
  const a = ip.trim().replace(/^::ffff:/i, '').replace(/^\[|\]$/g, '')
  if (!a.includes(':')) return a
  const [head, tail = ''] = a.split('::')
  const h = head ? head.split(':') : [], t = tail ? tail.split(':') : []
  const full = a.includes('::') ? [...h, ...Array(8 - h.length - t.length).fill('0'), ...t] : h
  return full.slice(0, 4).map(g => parseInt(g || '0', 16).toString(16)).join(':')
}

async function body<T>(req: Request): Promise<T> {
  try { return await req.json() as T } catch { throw new HttpError(400, 'That request was not valid.') }
}
