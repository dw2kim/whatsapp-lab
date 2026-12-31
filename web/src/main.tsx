import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import '@fontsource/press-start-2p'
import '@fontsource/vt323'
import App from './App'
import { Connection } from './connection'
import './index.css'
import { Lab } from './lab'

const url = import.meta.env.VITE_WS_URL || `${location.origin.replace(/^http/, 'ws')}/ws`

/** Throws when the visitor blocks storage. Then a refresh starts fresh. */
function storage(): Storage | null {
  try {
    return window.sessionStorage
  } catch {
    return null
  }
}

const lab = new Lab({ connect: (userId) => new Connection(userId, url), storage: storage() })

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <App lab={lab} />
  </StrictMode>,
)
