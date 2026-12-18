// Runs against a fresh server. Covers sign-in, lockout, signalling, push encryption and revocation.
import { after, before, test } from 'node:test'
import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { mkdtempSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import WebSocket from 'ws'

const PORT = 8799, B = `http://localhost:${PORT}`
let proc
before(async () => {
  proc = spawn(process.execPath, ['src/main.ts'], { stdio: 'inherit', env: { ...process.env, PORT: String(PORT), DATA: mkdtempSync(join(tmpdir(), 'pc-')), SETUP_PASSWORD: 'puppy-test-password' } })
  for (let i = 0; i < 80; i++) {
    try { if ((await fetch(`${B}/api/me`)).status === 401) return } catch {}
    await new Promise(r => setTimeout(r, 100))
  }
  throw new Error('server did not start')
})
after(() => { proc.kill() })

const post = (p, body, h = {}) => fetch(B + p, { method: 'POST', headers: { 'content-type': 'application/json', ...h }, body: JSON.stringify(body) })
const login = async (name, password = 'puppy-test-password', role) => (await post('/api/login', { password, name, kind: 'android', role })).json()
const auth = t => ({ authorization: `Bearer ${t}` })
function socket(token, role, cid = '') {
  const ws = new WebSocket(`ws://localhost:${PORT}/api/ws?role=${role}${cid && `&cid=${cid}`}`, { headers: auth(token) })
  const seen = [], waiting = []
  ws.on('message', d => { const s = String(d); const m = s === 'pong' ? { t: 'pong' } : JSON.parse(s); seen.push(m); for (const w of [...waiting]) w() })
  ws.next = (t, ms = 4000) => new Promise((ok, no) => {
    const look = () => { const i = seen.findIndex(m => m.t === t); if (i >= 0) { const [m] = seen.splice(i, 1); waiting.splice(waiting.indexOf(look), 1); clearTimeout(k); ok(m) } }
    const k = setTimeout(() => { waiting.splice(waiting.indexOf(look), 1); no(new Error(`no ${t}; saw ${seen.map(m => m.t)}`)) }, ms)
    waiting.push(look); look()
  })
  ws.seen = seen
  ws.say = m => ws.send(JSON.stringify(m))
  ws.closed = new Promise(r => ws.on('close', r))
  return ws
}

let cam, dad, camT, dadT
test('everything needs a sign-in', async () => {
  for (const p of ['/api/me', '/api/ice', '/api/events', '/api/sessions', '/api/ws']) assert.equal((await fetch(B + p)).status, 401)
  assert.equal((await fetch(`${B}/api/me`, { headers: auth('nope') })).status, 401)
})
test('web sign-in sets a locked-down cookie', async () => {
  const r = await post('/api/login', { password: 'puppy-test-password', name: 'W', kind: 'web' })
  const c = r.headers.get('set-cookie')
  assert.match(c, /^__Host-puppycam=/); assert.match(c, /HttpOnly; Secure; SameSite=Strict/)
  assert.deepEqual(await r.json(), { ok: true })
})
test('other sites are refused', async () => {
  assert.equal((await post('/api/login', { password: 'x' }, { origin: 'https://evil.example' })).status, 403)
})
test('a web page on another site cannot open the socket, our own can', async () => {
  const r = await post('/api/login', { password: 'puppy-test-password', name: 'W', kind: 'web' })
  const cookie = r.headers.get('set-cookie').split(';')[0]
  const tryFrom = origin => new Promise(ok => { const w = new WebSocket(`ws://localhost:${PORT}/api/ws`, { headers: { cookie, origin } }); w.on('open', () => { w.close(); ok(true) }); w.on('error', () => ok(false)) })
  assert.equal(await tryFrom('https://evil.example'), false); assert.equal(await tryFrom(B), true)
})
test('files outside the site cannot be read and big bodies are refused', async () => {
  const { request } = await import('node:http')
  const raw = path => new Promise(ok => request({ port: PORT, path }, r => { let s = ''; r.on('data', d => s += d); r.on('end', () => ok(s)) }).end())
  for (const p of ['/../../server/package.json', '/..%2f..%2fserver%2fpackage.json']) assert.doesNotMatch(await raw(p), /puppycam-server/)
  assert.equal((await post('/api/login', { password: 'x'.repeat(30_000) })).status, 413)
})
test('calls are routed between one viewer and the camera', async () => {
  camT = (await login('Tablet')).token; dadT = (await login('Dad')).token
  cam = socket(camT, 'camera'); await cam.next('hello')
  dad = socket(dadT, 'viewer'); const hello = await dad.next('hello'); assert.equal(hello.cameraOnline, true)
  const other = socket(dadT, 'viewer'); await other.next('hello')
  dad.say({ t: 'watch', media: true, from: 'spoofed' })
  const w = await cam.next('watch'); assert.equal(w.from, hello.id); assert.equal(w.name, 'Dad')
  cam.say({ t: 'offer', to: w.from, sdp: 'x' }); assert.equal((await dad.next('offer')).sdp, 'x')
  await assert.rejects(other.next('offer', 300)); other.close()
  dad.say({ t: 'alert', kind: 'noise' }); await assert.rejects(cam.next('alert', 300))
  dad.send('ping'); await dad.next('pong')
})
test('state is kept for later viewers and noise becomes an event', async () => {
  cam.say({ t: 'state', state: { battery: { pct: 80 } } }); await dad.next('state')
  const late = socket(dadT, 'viewer'); assert.equal((await late.next('hello')).state.battery.pct, 80); late.close()
  cam.say({ t: 'alert', kind: 'noise', level: 71.6, clip: 'c1' })
  const { event } = await dad.next('event'); assert.equal(event.level, 72); assert.equal(event.clip, 'c1')
  assert.equal((await (await fetch(`${B}/api/events`, { headers: auth(dadT) })).json()).events.length, 1)
})
test('a privacy pause is held by the server too', async () => {
  cam.say({ t: 'state', state: { paused: true, pausedBy: 'Dad', pausedUntil: 0 } }); await dad.next('state')
  dad.say({ t: 'watch', media: true }); assert.equal((await dad.next('busy')).why, 'paused')
  dad.say({ t: 'talk', on: true })
  // Fetching a clip still works: it is the first thing the tablet hears, so the live request above never reached it.
  dad.say({ t: 'watch', media: false }); assert.equal((await cam.next('watch')).media, false)
  await assert.rejects(cam.next('talk', 300))
  dad.say({ t: 'cmd', name: 'resume', by: 'Mallory' }); const r = await cam.next('cmd'); assert.equal(r.name, 'resume'); assert.equal(r.by, 'Dad')
  cam.say({ t: 'state', state: { paused: false } }); await dad.next('state')
  dad.say({ t: 'watch', media: true }); assert.equal((await cam.next('watch')).media, true)
})
test('noise alerts stay quiet while someone who asked for it is home', async () => {
  // Everything here talks from the same machine as the camera, so this phone counts as home.
  const where = async auto => (await post('/api/presence', { auto }, auth(dadT))).json()
  assert.deepEqual(await where(true), { home: true, auto: true })
  // Live view still works at home.
  dad.say({ t: 'watch', media: true }); assert.equal((await cam.next('watch')).media, true)
  cam.say({ t: 'alert', kind: 'noise', level: 80 }); assert.equal((await dad.next('event')).event.level, 80)
  assert.deepEqual(await where(false), { home: true, auto: false })
})
test('a notification button can play a sound, and nothing else', async () => {
  assert.equal((await post('/api/cmd', { name: 'play', sound: 'hush' }, auth(dadT))).status, 200)
  const c = await cam.next('cmd'); assert.equal(c.name, 'play'); assert.equal(c.sound, 'hush'); assert.equal(c.by, 'Dad')
  assert.equal((await post('/api/cmd', { name: 'resume' }, auth(dadT))).status, 400)
  assert.equal((await post('/api/cmd', { name: 'play' })).status, 401)
})
test('push only goes to real push services', async () => {
  const keys = { p256dh: 'BA', auth: 'AA' }
  for (const endpoint of ['http://localhost/x', 'https://evil.example/x', 'https://fcm.googleapis.com.evil.example/x', 'https://fcm.googleapis.com:8443/x'])
    assert.equal((await post('/api/push', { endpoint, keys }, auth(dadT))).status, 400, endpoint)
  assert.equal((await post('/api/push', { endpoint: 'https://fcm.googleapis.com/fcm/send/x', keys }, auth(dadT))).status, 200)
  assert.equal((await fetch(`${B}/api/push`, { method: 'DELETE', headers: auth(dadT) })).status, 200)
})
test('removing a device ends its connection at once', async () => {
  const t = (await login('Old phone')).token, ws = socket(t, 'viewer'); const { id } = await ws.next('hello')
  while (cam.seen.some(m => m.t === 'leave')) await cam.next('leave')
  const { sessions } = await (await fetch(`${B}/api/sessions`, { headers: auth(dadT) })).json()
  await post('/api/sessions/revoke', { id: sessions.find(s => s.name === 'Old phone').id }, auth(dadT))
  assert.equal((await cam.next('leave')).from, id)
  assert.equal(await ws.closed, 4001)
  assert.equal((await fetch(`${B}/api/me`, { headers: auth(t) })).status, 401)
})
test('changing the password signs out everyone but the camera and me', async () => {
  const t = (await login('Guest')).token
  assert.equal((await post('/api/password', { current: 'wrong', next: 'a-new-password' }, auth(dadT))).status, 403)
  assert.equal((await post('/api/password', { current: 'puppy-test-password', next: 'a-new-password' }, auth(dadT))).status, 200)
  assert.equal((await fetch(`${B}/api/me`, { headers: auth(t) })).status, 401)
  for (const k of [dadT, camT]) assert.equal((await fetch(`${B}/api/me`, { headers: auth(k) })).status, 200)
  assert.ok((await login('Dad', 'a-new-password')).token)
})
test('a viewer that reconnects keeps its id and its call', async () => {
  const a = socket(dadT, 'viewer', 'abcdefgh1234'); const { id } = await a.next('hello')
  a.terminate()
  const b = socket(dadT, 'viewer', 'abcdefgh1234'); assert.equal((await b.next('hello')).id, id)
  await assert.rejects(cam.next('leave', 600))
  const c = socket(dadT, 'viewer', 'abcdefgh1234'); await c.next('hello')
  assert.equal(await b.closed, 4003)
  c.close()
})
test('only the paired tablet can be the camera', async () => {
  const thief = (await login('Thief', 'a-new-password')).token
  const fake = socket(thief, 'camera'); assert.equal(await fake.closed, 4005)
  const r = await post('/api/login', { password: 'a-new-password', name: 'W', kind: 'web' })
  const cookie = r.headers.get('set-cookie').split(';')[0]
  const web = new WebSocket(`ws://localhost:${PORT}/api/ws?role=camera`, { headers: { cookie, origin: B } })
  assert.equal(await new Promise(ok => web.on('close', ok)), 4005)
  assert.equal(cam.readyState, 1)
  // A password change keeps the paired tablet, not whoever claims to be a camera.
  assert.equal((await post('/api/password', { current: 'a-new-password', next: 'a-newer-password' }, auth(dadT))).status, 200)
  assert.equal((await fetch(`${B}/api/me`, { headers: auth(thief) })).status, 401)
  assert.equal((await fetch(`${B}/api/me`, { headers: auth(camT) })).status, 200)
  // Signing a new tablet in as the camera signs the old one out.
  const fresh = (await login('New tablet', 'a-newer-password', 'camera')).token
  assert.equal(await cam.closed, 4001)
  const cam2 = socket(fresh, 'camera'); await cam2.next('hello'); cam2.close()
})
test('guessing locks out, even in parallel', async () => {
  const codes = await Promise.all(Array.from({ length: 12 }, () => post('/api/login', { password: 'guess', name: 'x' }).then(r => r.status)))
  assert.equal(codes.filter(c => c === 401).length, 6); assert.equal(codes.filter(c => c === 429).length, 6)
  assert.equal((await post('/api/login', { password: 'a-newer-password' })).status, 429)
  cam.close(); dad.close()
})
