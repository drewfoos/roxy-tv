// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { MusicSourceAbout, MusicSourceSettings } from '../../api/musicDiscover'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

const DOTS = '••••••••'
const saved = vi.hoisted(() => ({ now: { url: '', apiKey: '', configured: false, on: false } as MusicSourceSettings }))
const api = vi.hoisted(() => ({
  source: vi.fn(async (): Promise<MusicSourceSettings> => saved.now),
  saveSource: vi.fn(async (url: string, apiKey: string): Promise<MusicSourceSettings> => {
    saved.now = url ? { url, apiKey: apiKey ? '••••••••' : '', configured: true, on: false } : { url: '', apiKey: '', configured: false, on: false }
    return saved.now
  }),
  testSource: vi.fn(async (_url: string, _key: string): Promise<MusicSourceAbout> => ({ name: 'A source', version: '1.2', protocol: 1, can: ['similar', 'search', 'fetch'] })),
}))
vi.mock('../../api/musicDiscover', () => ({ discover: api }))
const who = vi.hoisted(() => ({ refreshLogin: vi.fn(async () => undefined) }))
vi.mock('../../app/whoAmI', () => who)

import { SAVED_KEY } from '../../api/admin'
import { clearAsyncCache } from '../../hooks/useAsync'
import { MusicSourcePage } from './MusicSource'

let host: HTMLDivElement
let root: Root
beforeEach(() => {
  vi.clearAllMocks()
  saved.now = { url: '', apiKey: '', configured: false, on: false }
  clearAsyncCache()
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
})
const open = async () => {
  await act(async () => root.render(<MusicSourcePage />))
  for (let i = 0; i < 4; i++) await act(async () => {})
}
const notices = () => Array.from(host.querySelectorAll('.notice')).map((n) => n.textContent ?? '')
const button = (label: RegExp) => Array.from(host.querySelectorAll('button')).find((b) => label.test(b.textContent ?? '')) as HTMLButtonElement | undefined
const press = async (label: RegExp) => {
  const b = button(label)
  expect(b, String(label)).toBeTruthy()
  expect(b!.disabled, String(label) + ' can be pressed').toBe(false)
  await act(async () => b!.dispatchEvent(new MouseEvent('click', { bubbles: true })))
  for (let i = 0; i < 4; i++) await act(async () => {})
}
const fields = () => Array.from(host.querySelectorAll('input')) as HTMLInputElement[]
const type = async (input: HTMLInputElement, value: string) => {
  await act(async () => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, value)
    input.dispatchEvent(new Event('input', { bubbles: true }))
  })
}

describe('the music source\'s settings', () => {
  it('holds the masked key to the server\'s', () => {
    expect(SAVED_KEY).toBe(DOTS)
  })

  it('says none is set up, tests an address without saving it, and saves it', async () => {
    await open()
    expect(notices()[0]).toMatch(/^No music source is set up/)
    const [url, key] = fields()
    // Nothing to test or save without an address and a key.
    expect(button(/Test connection/)!.disabled).toBe(true)
    expect(button(/^Save$/)!.disabled).toBe(true)
    await type(url, ' http://192.168.1.10:8686 ')
    await type(key, ' the-key ')
    await press(/Test connection/)
    expect(api.testSource).toHaveBeenCalledWith('http://192.168.1.10:8686', 'the-key')
    expect(api.saveSource).not.toHaveBeenCalled()
    expect(notices().join(' ')).toMatch(/answers as a music source \(protocol 1\): suggests songs like a song, can be searched, fetches songs\./)
    await press(/^Save$/)
    expect(api.saveSource).toHaveBeenCalledWith('http://192.168.1.10:8686', 'the-key')
    // This browser shows Discover from now, not from its next visit; and the key is not kept in the page.
    expect(who.refreshLogin).toHaveBeenCalledTimes(1)
    expect(fields()[1].value).toBe('')
    expect(notices()[0]).toMatch(/has not answered yet/)
  })

  it('says a source that only suggests will have no Get', async () => {
    api.testSource.mockResolvedValueOnce({ name: 'Suggestions only', version: '1', protocol: 1, can: ['similar'] })
    await open()
    await type(fields()[0], 'http://192.168.1.10:8686')
    await type(fields()[1], 'k')
    await press(/Test connection/)
    expect(notices().join(' ')).toMatch(/It suggests, and does not fetch/)
  })

  it('uses the saved key for the saved address only: for another one it must be typed again', async () => {
    saved.now = { url: 'http://192.168.1.10:8686', apiKey: DOTS, configured: true, on: true }
    await open()
    expect(notices()[0]).toMatch(/set up and answers/)
    const [url, key] = fields()
    expect(url.value).toBe('http://192.168.1.10:8686')
    // The key is never shown back: the box is empty, and says one is saved.
    expect(key.value).toBe('')
    expect(key.placeholder).toMatch(/^Saved/)
    // The same address (however it is written): the dots stand for the saved key.
    await type(url, 'HTTP://192.168.1.10:8686/')
    await press(/Test connection/)
    expect(api.testSource).toHaveBeenLastCalledWith('HTTP://192.168.1.10:8686/', DOTS)
    // Another address: nothing is sent until a key is typed.
    await type(url, 'http://192.168.1.99:8686')
    expect(button(/Test connection/)!.disabled).toBe(true)
    expect(button(/^Save$/)!.disabled).toBe(true)
    expect(fields()[1].placeholder).toBe('')
    await type(fields()[1], 'its-own-key')
    await press(/^Save$/)
    expect(api.saveSource).toHaveBeenCalledWith('http://192.168.1.99:8686', 'its-own-key')
    for (const call of [...api.saveSource.mock.calls, ...api.testSource.mock.calls]) {
      if (call[0] === 'http://192.168.1.99:8686') expect(call[1]).not.toBe(DOTS)
    }
  })

  it('takes the source away with an empty address, and says what the server says when it refuses', async () => {
    saved.now = { url: 'http://192.168.1.10:8686', apiKey: DOTS, configured: true, on: true }
    await open()
    api.testSource.mockRejectedValueOnce(new Error('It answers, and refuses this key.'))
    await press(/Test connection/)
    expect(notices().join(' ')).toMatch(/It answers, and refuses this key\./)
    await type(fields()[0], '')
    await press(/Take the source away/)
    expect(api.saveSource).toHaveBeenCalledWith('', '')
    expect(notices()[0]).toMatch(/^No music source is set up/)
    expect(who.refreshLogin).toHaveBeenCalled()
  })
})
