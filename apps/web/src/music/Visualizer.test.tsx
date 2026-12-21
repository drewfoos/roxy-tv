// @vitest-environment jsdom
import { act, Component, type ReactNode } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

// The Milkdrop part's script answering 404, as it does in a tab left open across a deploy
// (the old build's script names are gone): it took the whole music bar away while the
// music played on, with nothing left to pause it with (audit 2026-12-20 WP-10).
const chunk = vi.hoisted(() => ({ fail: true }))
vi.mock('./Milkdrop', async () => {
  if (chunk.fail) throw new TypeError('Failed to fetch dynamically imported module: /assets/Milkdrop-0ld.js')
  return { Milkdrop: () => <div className="fake-milkdrop" /> }
})
vi.mock('./player', () => ({ player: { analyser: () => null } }))
vi.mock('./usePlayer', () => ({ usePlayer: () => ({ playing: true }) }))

import { musicPrefs } from './prefs'
import { VisualizerPanel } from './Visualizer'

/** The bar's own guard (MusicBarHost's Quiet): a failure that reaches it takes the bar away. */
class Bar extends Component<{ children: ReactNode }, { failed: boolean }> {
  state = { failed: false }
  static getDerivedStateFromError() {
    return { failed: true }
  }
  render() {
    return this.state.failed ? <p className="bar-gone" /> : <div className="mbar">{this.props.children}</div>
  }
}

let host: HTMLDivElement
let root: Root
const settle = async () => { for (let i = 0; i < 8; i++) await act(async () => { await new Promise((r) => setTimeout(r, 0)) }) }

beforeEach(() => {
  chunk.fail = true
  vi.spyOn(console, 'error').mockImplementation(() => undefined)
  vi.spyOn(console, 'warn').mockImplementation(() => undefined)
  musicPrefs.reset()
  musicPrefs.set({ visualizer: 'milkdrop' })
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
  musicPrefs.reset()
  vi.restoreAllMocks()
})

describe('the visualizer whose pictures cannot be loaded', () => {
  it('leaves the bar, says so in its own panel, and tries again when asked', async () => {
    await act(async () => root.render(<Bar><VisualizerPanel /></Bar>))
    await settle()
    expect(host.querySelector('.mbar'), 'the bar is still there').not.toBeNull()
    const note = host.querySelector('.mviz [role="alert"]')
    expect(note?.textContent).toContain('The pictures could not be loaded')
    expect(host.querySelector('button[aria-label="Visualizer style"]'), 'the other styles are still to be had').not.toBeNull()
    chunk.fail = false
    const again = Array.from(host.querySelectorAll('button')).find((b) => b.textContent === 'Try again')!
    await act(async () => { again.click() })
    await settle()
    expect(host.querySelector('.fake-milkdrop')).not.toBeNull()
    expect(host.querySelector('.mviz [role="alert"]')).toBeNull()
  })
})
