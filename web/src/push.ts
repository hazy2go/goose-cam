import { api } from './api'

export type PushState = 'on' | 'off' | 'denied' | 'error' | 'install' | 'unsupported'

export const pushSupported = () => 'serviceWorker' in navigator && 'PushManager' in window && 'Notification' in window
/** iPhones only allow notifications for a site that was added to the Home Screen. */
export const needsInstall = () => /iPhone|iPad/.test(navigator.userAgent) && !(navigator as any).standalone && !matchMedia('(display-mode: standalone)').matches

function key(b64: string) {
  const s = atob(b64.replace(/-/g, '+').replace(/_/g, '/') + '='.repeat((4 - b64.length % 4) % 4))
  return Uint8Array.from(s, c => c.charCodeAt(0))
}
const same = (a: ArrayBuffer | null, b: Uint8Array) => !!a && a.byteLength === b.length && new Uint8Array(a).every((x, i) => x === b[i])

/** Makes sure this browser has a subscription for the current server key and that home knows about it. */
async function subscribe(vapidKey: string): Promise<PushState> {
  const reg = await navigator.serviceWorker.register('/sw.js')
  await navigator.serviceWorker.ready
  let sub = await reg.pushManager.getSubscription()
  if (sub && !same(sub.options.applicationServerKey, key(vapidKey))) { await sub.unsubscribe(); sub = null }
  sub ??= await reg.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: key(vapidKey) })
  // Idempotent on the server. If home can't be told, the browser's subscription alone isn't worth calling "on".
  try { await api('/api/push', sub.toJSON()) } catch { return 'error' }
  return 'on'
}

let current: Promise<PushState> | null = null

export function enablePush(vapidKey: string): Promise<PushState> {
  current = (async (): Promise<PushState> => {
    if (!pushSupported()) return needsInstall() ? 'install' : 'unsupported'
    if (await Notification.requestPermission() !== 'granted') return 'denied'
    return subscribe(vapidKey)
  })().catch(() => 'error' as const)
  return current
}

/** The state of alerts on this phone, checked once per page load. With permission already given, it re-sends the subscription to home. */
export function pushState(vapidKey?: string): Promise<PushState> {
  if (current) return current
  const check = (async (): Promise<PushState> => {
    if (!pushSupported()) return needsInstall() ? 'install' : 'unsupported'
    if (Notification.permission === 'denied') return 'denied'
    if (Notification.permission !== 'granted') return 'off'
    return vapidKey ? subscribe(vapidKey) : 'off'
  })().catch(() => 'error' as const)
  // Without the key nothing was confirmed with home, so don't remember the answer.
  if (vapidKey) current = check
  return check
}
export function recheckPush(vapidKey: string) { current = null; return pushState(vapidKey) }
