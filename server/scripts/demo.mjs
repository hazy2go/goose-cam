// Try the web viewer without a tablet: a local server with made-up history and a stand-in camera.
// Run from server/: node scripts/demo.mjs [thumb.jpg ...]   then open http://localhost:8791 (password: goose-demo-password)
// The stand-in camera has no real picture; live view stays on "Waking the camera".
import { spawn } from 'node:child_process'
import { mkdtempSync, readFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { DatabaseSync } from 'node:sqlite'
import WebSocket from 'ws'

const PORT = 8791, B = `http://localhost:${PORT}`, PASSWORD = 'goose-demo-password'
const DATA = mkdtempSync(join(tmpdir(), 'goose-demo-'))
const server = spawn(process.execPath, ['src/main.ts'], { stdio: 'inherit', env: { ...process.env, PORT: String(PORT), DATA, WEB: '../web/dist', SETUP_PASSWORD: PASSWORD } })
process.on('exit', () => server.kill())
for (const s of ['SIGINT', 'SIGTERM']) process.on(s, () => process.exit(0))
for (let i = 0; i < 80; i++) {
  try { if ((await fetch(`${B}/api/me`)).status === 401) break } catch {}
  await new Promise(r => setTimeout(r, 100))
}

const now = Date.now(), min = 60_000
// A night and a morning: a few barks, then quiet.
const db = new DatabaseSync(join(DATA, 'puppycam.db'))
const noises = [[22 * 60, 78], [21 * 60 + 50, 84], [14 * 60, 71], [9 * 60, 90], [8 * 60 + 55, 76], [6 * 60, 73], [95, 82], [38, 74]]
for (const [ago, level] of noises) {
  const at = now - ago * min, id = `demo${ago}`
  db.prepare('INSERT INTO events VALUES (?,?,?)').run(id, at, JSON.stringify({ id, kind: 'noise', at, level, clip: `clip${ago}` }))
}
db.close()

const thumbs = process.argv.slice(2).map(f => readFileSync(f).toString('base64'))
const clips = noises.slice(-5).reverse().map(([ago, level], i) => ({ id: `clip${ago}`, at: now - ago * min, ms: 30_000 + i * 7000, size: 4_000_000, kind: 'noise', level, thumb: thumbs[i % (thumbs.length || 1)] }))
const state = {
  battery: 78, charging: true, temp: 27, watching: [], talking: null, recording: false, recSince: 0, usedMb: 412, freeMb: 61_000, clips: clips.length, sound: null, since: now - 26 * 3600_000,
  cam: { facing: 'back', zoom: 1, maxZoom: 8, cx: 0.5, cy: 0.5, torch: 0, torchMax: 5, torchUntil: 0, night: 'auto', nightActive: false, live: false },
  s: { listen: true, threshold: 72, holdMs: 0, cooldownS: 60, record: 'noise', clipS: 30, quality: 'auto', soothe: 'hush', volume: 70, maxGb: 5 },
  paused: false,
}

const { token } = await (await fetch(`${B}/api/login`, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ password: PASSWORD, name: 'Tablet', kind: 'android', role: 'camera' }) })).json()
const cam = new WebSocket(`ws://localhost:${PORT}/api/ws?role=camera`, { headers: { authorization: `Bearer ${token}` } })
let levels = 0
cam.on('open', () => {
  cam.send(JSON.stringify({ t: 'state', state }))
  setInterval(() => cam.send('ping'), 30_000)
  setInterval(() => { if (levels) cam.send(JSON.stringify({ t: 'level', v: Math.round(40 + Math.random() * 6 + (Math.random() < 0.04 ? 30 : 0)) })) }, 250)
  console.log(`\nGoose Cam demo on ${B}  (password: ${PASSWORD})`)
})
cam.on('message', d => {
  const s = String(d)
  if (s === 'pong') return
  const m = JSON.parse(s)
  if (m.t === 'clips') cam.send(JSON.stringify({ t: 'clips', to: m.from, more: false, list: clips }))
  if (m.t === 'levels') levels = m.on ? 1 : 0
  if (m.t === 'set') { Object.assign(state.s, m.patch); cam.send(JSON.stringify({ t: 'state', state })) }
})
