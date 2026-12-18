import { Goose } from './Home'
import { useRef, useState } from 'react'
import { Button } from '@astryxdesign/core/Button'
import { TextInput } from '@astryxdesign/core/TextInput'
import { api } from './api'

export default function Login({ onIn }: { onIn: () => void }) {
  const [password, setPassword] = useState('')
  const [name, setName] = useState(() => localStorage.getItem('name') ?? '')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const sending = useRef(false)
  async function go() {
    // Enter can arrive both as the field's onEnter and as the form's submit.
    if (!password || sending.current) return
    sending.current = true; setBusy(true); setError(null)
    try {
      await api('/api/login', { password, name: name.trim() || 'iPhone', kind: 'web' })
      localStorage.setItem('name', name.trim())
      onIn()
    } catch (e: any) { setError(e.message) } finally { sending.current = false; setBusy(false) }
  }
  return (
    <main className="center login-screen">
      {/* A real form with a submit button, so Go on the iPhone keyboard signs in and iCloud Keychain offers to save the password. */}
      <form className="login" method="post" action="/api/login" onSubmit={e => { e.preventDefault(); go() }}>
        <div className="login-head">
          <Goose />
          <h1>Goose Cam</h1>
          <p className="muted">Look in on Goose, listen, and talk through the tablet at home.</p>
        </div>
        <TextInput label="Your name" value={name} onChange={setName} placeholder="Shown to the others" htmlName="username" autoComplete="username"
          autoCapitalize="words" hasAutoCorrect={false} enterKeyHint="next" />
        <TextInput label="Password" type="password" value={password} onChange={setPassword} htmlName="password" autoComplete="current-password"
          enterKeyHint="go" onEnter={go} status={error ? { type: 'error', message: error } : undefined} />
        <Button label={busy ? 'Signing in' : 'Sign in'} variant="primary" size="lg" type="submit" isLoading={busy} isDisabled={!password} />
      </form>
    </main>
  )
}
