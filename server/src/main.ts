import { createServer, type IncomingMessage } from 'node:http'
import { readFile, stat } from 'node:fs/promises'
import { extname, join, normalize } from 'node:path'
import { WebSocketServer } from 'ws'
import { Home } from './home.ts'

const { PORT = '8790', DATA = './data', WEB = '../web/dist', SETUP_PASSWORD, TURN_KEY_ID, TURN_KEY_TOKEN } = process.env
const home = new Home(join(DATA, 'puppycam.db'), { setupPassword: SETUP_PASSWORD, turnKeyId: TURN_KEY_ID, turnKeyToken: TURN_KEY_TOKEN })

const TYPES: Record<string, string> = {
  '.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8', '.css': 'text/css; charset=utf-8', '.svg': 'image/svg+xml',
  '.png': 'image/png', '.woff2': 'font/woff2', '.webmanifest': 'application/manifest+json', '.ico': 'image/x-icon',
}
const SECURITY = {
  'content-security-policy': "default-src 'self'; img-src 'self' data: blob:; media-src 'self' blob: mediastream:; style-src 'self' 'unsafe-inline'; connect-src 'self'; object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'",
  'strict-transport-security': 'max-age=31536000', 'x-content-type-options': 'nosniff', 'referrer-policy': 'no-referrer', 'x-robots-tag': 'noindex, nofollow',
  'permissions-policy': 'camera=(), geolocation=(), microphone=(self)', 'cross-origin-opener-policy': 'same-origin',
}

// Only the Cloudflare Tunnel on this machine can reach the port, so its header is trustworthy; from anywhere else it is ignored.
const loopback = (a = '') => a === '::1' || a.startsWith('127.') || a.startsWith('::ffff:127.')
const ipOf = (req: IncomingMessage) => String((loopback(req.socket.remoteAddress) && req.headers['cf-connecting-ip']) || req.socket.remoteAddress)

function toRequest(req: IncomingMessage, body?: Buffer<ArrayBuffer>): Request {
  const headers = new Headers()
  for (const [k, v] of Object.entries(req.headers)) if (v && !k.startsWith(':')) headers.set(k, [v].flat().join(', '))
  return new Request(`http://${req.headers.host ?? 'localhost'}${req.url}`, { method: req.method, headers, body: body?.length && req.method !== 'GET' && req.method !== 'HEAD' ? body : undefined })
}

async function readBody(req: IncomingMessage): Promise<Buffer<ArrayBuffer> | null> {
  const parts: Buffer[] = []
  let size = 0
  for await (const p of req) { size += p.length; if (size > 20_000) return null; parts.push(p) }
  return Buffer.concat(parts)
}

const server = createServer(async (req, res) => {
  try {
    const path = new URL(req.url ?? '/', 'http://x').pathname
    if (path.startsWith('/api/')) {
      const body = await readBody(req)
      if (!body) return res.writeHead(413, { connection: 'close' }).end()
      const r = await home.handle(toRequest(req, body), ipOf(req))
      return res.writeHead(r.status, { ...SECURITY, ...Object.fromEntries(r.headers) }).end(Buffer.from(await r.arrayBuffer()))
    }
    if (req.method !== 'GET' && req.method !== 'HEAD') return res.writeHead(405).end()
    let file = join(WEB, normalize(decodeURIComponent(path)))
    if (!file.startsWith(join(WEB)) || !(await stat(file).catch(() => null))?.isFile()) {
      if (extname(path)) return res.writeHead(404, SECURITY).end()
      file = join(WEB, 'index.html')
    }
    res.writeHead(200, {
      ...SECURITY, 'content-type': TYPES[extname(file)] ?? 'application/octet-stream',
      'cache-control': path.startsWith('/assets/') ? 'public, max-age=31536000, immutable' : 'no-cache',
    }).end(req.method === 'HEAD' ? undefined : await readFile(file))
  } catch (e) {
    console.error(e)
    if (!res.headersSent) res.writeHead(400)
    res.end()
  }
})

const wss = new WebSocketServer({ noServer: true, maxPayload: 512_000 })  // a page of 24 clip thumbnails can pass 100 KB
server.on('upgrade', async (req, socket, head) => {
  socket.on('error', () => socket.destroy())
  try {
    const url = new URL(req.url ?? '/', 'http://x')
    const session = url.pathname === '/api/ws' ? await home.authorize(toRequest(req)) : null
    if (!session) return socket.end('HTTP/1.1 401 Unauthorized\r\nConnection: close\r\n\r\n')
    wss.handleUpgrade(req, socket, head, ws => home.connect(ws, session, url.searchParams.get('role') === 'camera' ? 'camera' : 'viewer', url.searchParams.get('cid'), ipOf(req)))
  } catch { socket.destroy() }
})
server.listen(Number(PORT), process.env.HOST ?? "127.0.0.1", () => console.log(`Goose Cam on ${PORT}`))
for (const s of ['SIGTERM', 'SIGINT'] as const) process.on(s, () => process.exit(0))
