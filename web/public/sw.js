// Shows Goose Cam alerts. Push payloads are encrypted end to end by the Web Push standard.
self.addEventListener('install', () => self.skipWaiting())
self.addEventListener('activate', e => e.waitUntil(self.clients.claim()))
self.addEventListener('push', e => {
  let d = {}
  try { d = e.data.json() } catch { d = { title: 'Goose Cam', body: e.data ? e.data.text() : '' } }
  e.waitUntil((async () => {
    const open = await self.clients.matchAll({ type: 'window', includeUncontrolled: true })
    // Someone looking at the live picture does not need a buzz for noise. Safari still requires a notification for every
    // push, or it cancels the subscription, so show a silent one and take it away again.
    const quiet = d.kind === 'noise' && open.some(c => c.visibilityState === 'visible')
    if (quiet) {
      await self.registration.showNotification(d.title || 'Goose Cam', { body: d.body || '', tag: 'seen', silent: true })
      for (const n of await self.registration.getNotifications({ tag: 'seen' })) n.close()
      return
    }
    await self.registration.showNotification(d.title || 'Goose Cam', {
      body: d.body || '', tag: d.kind || 'puppycam', renotify: true, icon: '/icon-192.png', badge: '/icon-192.png',
      timestamp: d.at || Date.now(), data: { kind: d.kind },
    })
  })())
})
self.addEventListener('notificationclick', e => {
  e.notification.close()
  e.waitUntil((async () => {
    const all = await self.clients.matchAll({ type: 'window', includeUncontrolled: true })
    const c = all.find(x => new URL(x.url).origin === location.origin)
    if (c) { await c.focus(); c.postMessage({ live: true }) } else await self.clients.openWindow('/?live=1')
  })())
})
