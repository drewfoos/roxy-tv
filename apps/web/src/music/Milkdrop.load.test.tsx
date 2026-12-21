// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

// Milkdrop's drawing code (butterchurn) answering 404, the same deploy case as its own
// script: it was blamed on the browser ("This browser cannot draw these"), in a browser
// that drew them a minute before (audit 2026-12-20 WP-11).
vi.mock('butterchurn', () => {
  throw new TypeError('Failed to fetch dynamically imported module: /assets/butterchurn-0ld.js')
})
vi.mock('butterchurn-presets/dist/minimal.min.js', () => ({ default: {} }))
vi.mock('./player', () => ({ player: { analyser: () => ({ context: { sampleRate: 48000 } }) } }))
vi.mock('./usePlayer', () => ({ usePlayer: () => ({ playing: true }) }))

import { musicPrefs } from './prefs'
import { VisualizerPanel } from './Visualizer'

let host: HTMLDivElement
let root: Root
const settle = async () => { for (let i = 0; i < 8; i++) await act(async () => { await new Promise((r) => setTimeout(r, 0)) }) }

beforeEach(() => {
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

describe('Milkdrop whose drawing code cannot be loaded', () => {
  it('says the pictures could not be loaded, with Try again, and does not blame the browser', async () => {
    await act(async () => root.render(<VisualizerPanel />))
    await settle()
    const text = host.textContent ?? ''
    expect(text).toContain('The pictures could not be loaded')
    expect(text).not.toContain('This browser cannot')
    expect(Array.from(host.querySelectorAll('button')).some((b) => b.textContent === 'Try again')).toBe(true)
  })
})
