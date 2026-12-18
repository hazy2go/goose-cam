// Web Push: VAPID (RFC 8292) and aes128gcm payload encryption (RFC 8291).
// The same code reaches Safari on the iPhone and the Android app (through FCM's Web Push endpoint).
import { b64url, concat, enc, random, unb64url } from './crypto.ts'

export interface Vapid { publicKey: string; privateJwk: JsonWebKey }
export interface Subscription { endpoint: string; p256dh: string; auth: string }

const HOSTS = [/^fcm\.googleapis\.com$/, /^([\w-]+\.)*push\.apple\.com$/, /^([\w-]+\.)*push\.services\.mozilla\.com$/, /^([\w-]+\.)*notify\.windows\.com$/]
/** Only real push services, so a subscription can never point this server at something else. */
export function allowedEndpoint(endpoint: string): boolean {
  try {
    const u = new URL(endpoint)
    return u.protocol === 'https:' && !u.port && HOSTS.some(h => h.test(u.hostname))
  } catch { return false }
}

export async function newVapid(): Promise<Vapid> {
  const pair = await crypto.subtle.generateKey({ name: 'ECDSA', namedCurve: 'P-256' }, true, ['sign', 'verify']) as CryptoKeyPair
  return {
    publicKey: b64url(await crypto.subtle.exportKey('raw', pair.publicKey) as ArrayBuffer),
    privateJwk: await crypto.subtle.exportKey('jwk', pair.privateKey) as JsonWebKey,
  }
}

async function vapidHeader(endpoint: string, vapid: Vapid, subject: string): Promise<string> {
  const part = (o: unknown) => b64url(enc.encode(JSON.stringify(o)))
  const body = `${part({ typ: 'JWT', alg: 'ES256' })}.${part({
    aud: new URL(endpoint).origin, exp: Math.floor(Date.now() / 1000) + 12 * 3600, sub: subject,
  })}`
  const key = await crypto.subtle.importKey('jwk', vapid.privateJwk, { name: 'ECDSA', namedCurve: 'P-256' }, false, ['sign'])
  const sig = await crypto.subtle.sign({ name: 'ECDSA', hash: 'SHA-256' }, key, enc.encode(body))
  return `vapid t=${body}.${b64url(sig)}, k=${vapid.publicKey}`
}

async function hkdf(salt: BufferSource, ikm: BufferSource, info: BufferSource, len: number) {
  const key = await crypto.subtle.importKey('raw', ikm, 'HKDF', false, ['deriveBits'])
  return new Uint8Array(await crypto.subtle.deriveBits({ name: 'HKDF', hash: 'SHA-256', salt, info }, key, len * 8))
}

export async function encrypt(sub: Subscription, payload: string): Promise<Uint8Array<ArrayBuffer>> {
  const uaPublic = unb64url(sub.p256dh)
  const ours = await crypto.subtle.generateKey({ name: 'ECDH', namedCurve: 'P-256' }, true, ['deriveBits']) as CryptoKeyPair
  const asPublic = new Uint8Array(await crypto.subtle.exportKey('raw', ours.publicKey) as ArrayBuffer)
  const theirs = await crypto.subtle.importKey('raw', uaPublic, { name: 'ECDH', namedCurve: 'P-256' }, false, [])
  const shared = await crypto.subtle.deriveBits({ name: 'ECDH', public: theirs }, ours.privateKey, 256)
  const ikm = await hkdf(unb64url(sub.auth), shared, concat(enc.encode('WebPush: info\0'), uaPublic, asPublic), 32)
  const salt = random(16)
  const cek = await hkdf(salt, ikm, enc.encode('Content-Encoding: aes128gcm\0'), 16)
  const nonce = await hkdf(salt, ikm, enc.encode('Content-Encoding: nonce\0'), 12)
  const key = await crypto.subtle.importKey('raw', cek, 'AES-GCM', false, ['encrypt'])
  const body = new Uint8Array(await crypto.subtle.encrypt({ name: 'AES-GCM', iv: nonce }, key, concat(enc.encode(payload), new Uint8Array([2]))))
  const rs = new Uint8Array([0, 0, 16, 0])
  return concat(salt, rs, new Uint8Array([asPublic.length]), asPublic, body)
}

/** Returns false when the subscription is gone and should be forgotten. */
export async function sendPush(sub: Subscription, payload: object, vapid: Vapid, subject: string): Promise<boolean> {
  const res = await fetch(sub.endpoint, { redirect: 'error',
    method: 'POST',
    headers: {
      authorization: await vapidHeader(sub.endpoint, vapid, subject),
      'content-encoding': 'aes128gcm', 'content-type': 'application/octet-stream',
      ttl: '1800', urgency: 'high',
    },
    body: await encrypt(sub, JSON.stringify(payload)),
  })
  if (!res.ok) console.warn('push failed', res.status, (await res.text()).slice(0, 200))
  return res.status !== 404 && res.status !== 410
}
