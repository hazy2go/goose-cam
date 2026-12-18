export class ApiError extends Error {
  status: number
  constructor(status: number, message: string) { super(message); this.status = status }
}

export async function api<T = Record<string, unknown>>(path: string, body?: unknown, method = body === undefined ? 'GET' : 'POST'): Promise<T> {
  const res = await fetch(path, {
    method, credentials: 'same-origin',
    headers: body === undefined ? undefined : { 'content-type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  const data = await res.json().catch(() => ({}))
  if (!res.ok) throw new ApiError(res.status, data.error ?? `The server answered ${res.status}.`)
  return data as T
}

export type CamView = { facing: string; zoom: number; maxZoom: number; cx: number; cy: number; torch: number; torchMax: number; torchUntil?: number; light?: number; lastLight?: number; lightMin?: number; night: string; nightActive: boolean; live: boolean }
export type CamSettings = { listen: boolean; threshold: number; holdMs: number; cooldownS: number; record: string; clipS: number; quality: string; soothe: string; volume: number; maxGb: number }
export type CamState = {
  battery: number; charging: boolean; temp: number; watching: string[]; talking: string | null; recording: boolean; recSince: number; paused?: boolean; pausedBy?: string | null; pausedUntil?: number
  cam: CamView; s: CamSettings; usedMb: number; freeMb: number; clips: number; sound: string | null; since: number
}
export type Clip = { id: string; at: number; ms: number; size: number; kind: string; level: number; thumb?: string | null }
export type Event = { id: string; kind: string; at: number; level?: number; clip?: string; pct?: number }
export type Me = { id: string; name: string; vapidKey: string; muteUntil: number }
