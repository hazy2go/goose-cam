export const clock = (t: number) => new Date(t).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' })

export function ago(t: number) {
  const m = Math.round((Date.now() - t) / 60000)
  if (m < 1) return 'just now'
  if (m < 60) return `${m} min ago`
  const h = Math.round(m / 60)
  return h < 24 ? `${h} h ago` : new Date(t).toLocaleDateString([], { weekday: 'short', day: 'numeric', month: 'short' })
}

/** "at 3:40 pm" today, otherwise the day as well. */
export function when(t: number) {
  const d = new Date(t), today = new Date()
  if (d.toDateString() === today.toDateString()) return `at ${clock(t)}`
  return `${d.toLocaleDateString([], { weekday: 'long', day: 'numeric', month: 'short' })} at ${clock(t)}`
}

export async function share(b: Blob, name: string) {
  const file = new File([b], name, { type: b.type })
  if (navigator.canShare?.({ files: [file] })) { await navigator.share({ files: [file] }).catch(() => {}); return }
  const a = document.createElement('a'); a.href = URL.createObjectURL(b); a.download = name; a.click()
  setTimeout(() => URL.revokeObjectURL(a.href), 5000)
}
