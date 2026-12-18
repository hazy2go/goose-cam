// Decrypts our own Web Push body the way a phone would (RFC 8291).
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { createECDH, createDecipheriv, hkdfSync, randomBytes } from 'node:crypto'
import { encrypt, allowedEndpoint } from '../src/push.ts'

test('a phone can decrypt what we send', async () => {
  const ua = createECDH('prime256v1'); ua.generateKeys(); const auth = randomBytes(16)
  const out = Buffer.from(await encrypt({ endpoint: '', p256dh: ua.getPublicKey('base64url'), auth: auth.toString('base64url') }, '{"hi":"puppy"}'))
  const salt = out.subarray(0, 16), len = out[20], as = out.subarray(21, 21 + len), ct = out.subarray(21 + len)
  const h = (s, i, info, n) => Buffer.from(hkdfSync('sha256', i, s, info, n))
  const ikm = h(auth, ua.computeSecret(as), Buffer.concat([Buffer.from('WebPush: info\0'), ua.getPublicKey(), as]), 32)
  const d = createDecipheriv('aes-128-gcm', h(salt, ikm, 'Content-Encoding: aes128gcm\0', 16), h(salt, ikm, 'Content-Encoding: nonce\0', 12))
  d.setAuthTag(ct.subarray(-16))
  const plain = Buffer.concat([d.update(ct.subarray(0, -16)), d.final()])
  assert.equal(plain.at(-1), 2); assert.equal(plain.subarray(0, -1).toString(), '{"hi":"puppy"}')
  assert.ok(allowedEndpoint('https://web.push.apple.com/abc'))
})
