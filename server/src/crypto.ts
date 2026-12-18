import { timingSafeEqual } from 'node:crypto'

export const enc = new TextEncoder()
type Bytes = Uint8Array<ArrayBuffer>

export function b64url(buf: ArrayBuffer | Uint8Array): string {
  const b = buf instanceof Uint8Array ? buf : new Uint8Array(buf)
  let s = ''
  for (const x of b) s += String.fromCharCode(x)
  return btoa(s).replaceAll('+', '-').replaceAll('/', '_').replaceAll('=', '')
}
export function unb64url(s: string): Bytes {
  return Uint8Array.from(atob(s.replaceAll('-', '+').replaceAll('_', '/')), c => c.charCodeAt(0))
}
export const random = (n: number): Bytes => crypto.getRandomValues(new Uint8Array(n))
export const sha256 = async (s: string) => b64url(await crypto.subtle.digest('SHA-256', enc.encode(s)))

export function concat(...parts: Uint8Array[]): Bytes {
  const out = new Uint8Array(parts.reduce((n, p) => n + p.length, 0))
  let at = 0
  for (const p of parts) { out.set(p, at); at += p.length }
  return out
}

async function pbkdf2(password: string, salt: Bytes, iterations: number): Promise<Bytes> {
  const key = await crypto.subtle.importKey('raw', enc.encode(password.normalize('NFKC')), 'PBKDF2', false, ['deriveBits'])
  return new Uint8Array(await crypto.subtle.deriveBits({ name: 'PBKDF2', hash: 'SHA-256', salt, iterations }, key, 256))
}

// OWASP's current figure for PBKDF2-SHA256; guessing is stopped by the lockout as well.
const ITERATIONS = 600_000
export async function hashPassword(password: string): Promise<string> {
  const salt = random(16)
  return `${ITERATIONS}.${b64url(salt)}.${b64url(await pbkdf2(password, salt, ITERATIONS))}`
}
export async function verifyPassword(password: string, stored: string): Promise<boolean> {
  const [it, salt, hash] = stored.split('.')
  const a = await pbkdf2(password, unb64url(salt), Number(it))
  const b = unb64url(hash)
  return a.length === b.length && timingSafeEqual(a, b)
}
