import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { BrowserRouter } from 'react-router'
import App from './app/App'
import { ConnectionStrip } from './components/Connection'
import { MusicBarHost } from './music/MusicBarHost'
import { ListenBarHost } from './listen/ListenBarHost'
import '@fontsource-variable/figtree'
import './styles/tokens.css'
import './styles/app.css'
import './styles/title.css'

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <BrowserRouter>
      <App />
      <MusicBarHost />
      <ListenBarHost />
      <ConnectionStrip />
    </BrowserRouter>
  </StrictMode>,
)
