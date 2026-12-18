import { StrictMode, useEffect } from 'react'
import { createRoot } from 'react-dom/client'
import { Theme } from '@astryxdesign/core/theme'
import '@astryxdesign/core/reset.css'
import '@astryxdesign/core/astryx.css'
// Only the coral theme: the generated astryx-themes.ts also pulls in the neutral theme's CSS and Figtree fonts, which PuppyCam never shows.
import { coralTheme } from './themes/coral/coral.js'
import './themes/coral/coral.css'
import './styles.css'
import App from './App'
import { useSession } from './session'

/** At night with the picture live, the whole screen goes dark so it doesn't light up the room or wake anyone. */
function Root() {
  const s = useSession()
  const night = s.call === 'live' && !!s.state?.cam.nightActive
  useEffect(() => { document.documentElement.toggleAttribute('data-night', night) }, [night])
  return <Theme theme={coralTheme} mode={night ? 'dark' : 'system'}><App /></Theme>
}

createRoot(document.getElementById('root')!).render(<StrictMode><Root /></StrictMode>)
