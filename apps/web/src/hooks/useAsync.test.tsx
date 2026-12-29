// @vitest-environment jsdom
import { act } from 'react'
import { createRoot } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { connection } from '../api/connection'
import { clearAsyncCache, useAsync, usePoll } from './useAsync'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

const tick = async () => {
  for (let i = 0; i < 10; i++) await Promise.resolve()
}

beforeEach(() => clearAsyncCache())
afterEach(() => vi.useRealTimers())

describe('reload()', () => {
  it('overtaken by a newer one, ends when the newer one has answered', async () => {
    const answers: ((v: string) => void)[] = []
    let reload: (silent?: boolean) => Promise<void> = async () => undefined
    let shown: string | null = null
    function Page() {
      const s = useAsync('k', () => new Promise<string>((res) => answers.push(res)))
      reload = s.reload
      shown = s.data
      return null
    }
    const root = createRoot(document.createElement('div'))
    await act(async () => root.render(<Page />))
    await act(async () => { answers[0]('first'); await tick() })

    let done = false
    let first: Promise<void> = Promise.resolve()
    act(() => {
      first = reload(true).then(() => { done = true })
      void reload(true) // a poll lands on top of it
    })
    await act(async () => { answers[1]('old'); await tick() })
    // The first reload's answer is dropped: the one that will be shown is still out.
    expect(done).toBe(false)
    await act(async () => { answers[2]('new'); await tick() })
    await first
    expect(done).toBe(true)
    expect(shown).toBe('new')
    act(() => root.unmount())
  })
})

// The menu and the phone's tabs both ask whether there is music, and manga, on every page.
describe('two that take a kept answer', () => {
  it('ask once between them; one that wants it fresh, and a reload, ask for themselves', async () => {
    const answers: ((v: string) => void)[] = []
    const shown: (string | null)[] = []
    let reload: (silent?: boolean) => Promise<void> = async () => undefined
    function One({ n, freshMs }: { n: number; freshMs: number }) {
      const s = useAsync('shared', () => new Promise<string>((ok) => answers.push(ok)), [], freshMs)
      shown[n] = s.data
      if (n === 0) reload = s.reload
      return null
    }
    const root = createRoot(document.createElement('div'))
    await act(async () => root.render(<><One n={0} freshMs={60_000} /><One n={1} freshMs={60_000} /><One n={2} freshMs={0} /></>))
    expect(answers.length).toBe(2)
    await act(async () => { answers[0]('a'); answers[1]('a'); await tick() })
    expect(shown).toEqual(['a', 'a', 'a'])
    await act(async () => { void reload(true) })
    expect(answers.length).toBe(3)
    await act(async () => { answers[2]('b'); await tick() })
    expect(shown[0]).toBe('b')
    act(() => root.unmount())
  })
})

// Every reload() a caller holds must end, whatever order the answers come in: a button
// that waits on it would otherwise stay busy for good.
describe('overlapping reloads', () => {
  type Answer = { ok: (v: string) => void; fail: (e: Error) => void }
  function mount(fn?: () => Promise<string>) {
    const answers: Answer[] = []
    const page = { reload: (async () => undefined) as (silent?: boolean) => Promise<void>, data: null as string | null, error: null as string | null, loading: false }
    const ask = fn ?? (() => new Promise<string>((ok, fail) => answers.push({ ok, fail })))
    function Page() {
      const s = useAsync('k', ask)
      page.reload = s.reload
      page.data = s.data
      page.error = s.error
      page.loading = s.loading
      return null
    }
    const root = createRoot(document.createElement('div'))
    return { answers, page, root, Page }
  }
  /** Three reloads on top of each other; returns which of them have ended. */
  function three(page: { reload: (silent?: boolean) => Promise<void> }) {
    const ended = [false, false, false]
    act(() => {
      for (let i = 0; i < 3; i++) void page.reload(true).then(() => { ended[i] = true })
    })
    return ended
  }

  it('three, answered oldest first: all end with the newest, which is shown', async () => {
    const { answers, page, root, Page } = mount()
    await act(async () => root.render(<Page />))
    await act(async () => { answers[0].ok('first'); await tick() })
    const ended = three(page)
    await act(async () => { answers[1].ok('a'); await tick() })
    await act(async () => { answers[2].ok('b'); await tick() })
    expect(ended).toEqual([false, false, false])
    expect(page.data).toBe('first')
    await act(async () => { answers[3].ok('c'); await tick() })
    expect(ended).toEqual([true, true, true])
    expect(page.data).toBe('c')
    act(() => root.unmount())
  })

  it('three, answered newest first: each older one ends as its own answer comes', async () => {
    const { answers, page, root, Page } = mount()
    await act(async () => root.render(<Page />))
    await act(async () => { answers[0].ok('first'); await tick() })
    const ended = three(page)
    await act(async () => { answers[3].ok('c'); await tick() })
    expect(ended).toEqual([false, false, true])
    await act(async () => { answers[1].ok('a'); await tick() })
    await act(async () => { answers[2].ok('b'); await tick() })
    expect(ended).toEqual([true, true, true])
    expect(page.data).toBe('c')
    act(() => root.unmount())
  })

  it('older ones fail, the newest answers: all end, no error is shown', async () => {
    const { answers, page, root, Page } = mount()
    await act(async () => root.render(<Page />))
    await act(async () => { answers[0].ok('first'); await tick() })
    const ended = three(page)
    await act(async () => { answers[1].fail(new Error('gone')); await tick() })
    await act(async () => { answers[2].fail(new Error('gone too')); await tick() })
    expect(ended).toEqual([false, false, false])
    expect(page.error).toBeNull()
    await act(async () => { answers[3].ok('c'); await tick() })
    expect(ended).toEqual([true, true, true])
    expect(page.data).toBe('c')
    expect(page.error).toBeNull()
    act(() => root.unmount())
  })

  it('the newest fails after older ones answered: all end, the error is shown over the old data', async () => {
    const { answers, page, root, Page } = mount()
    await act(async () => root.render(<Page />))
    await act(async () => { answers[0].ok('first'); await tick() })
    const ended = three(page)
    await act(async () => { answers[1].ok('a'); answers[2].ok('b'); await tick() })
    await act(async () => { answers[3].fail(new Error('no answer')); await tick() })
    expect(ended).toEqual([true, true, true])
    expect(page.error).toBe('no answer')
    expect(page.data).toBe('first')
    act(() => root.unmount())
  })

  it('an error, then a reload that answers: both end and the error is gone', async () => {
    const { answers, page, root, Page } = mount()
    await act(async () => root.render(<Page />))
    await act(async () => { answers[0].fail(new Error('down')); await tick() })
    expect(page.error).toBe('down')
    const ended = [false, false]
    act(() => {
      void page.reload(true).then(() => { ended[0] = true })
      void page.reload(true).then(() => { ended[1] = true })
    })
    await act(async () => { answers[1].fail(new Error('still down')); await tick() })
    expect(ended).toEqual([false, false])
    expect(page.error).toBe('down')
    await act(async () => { answers[2].ok('back'); await tick() })
    expect(ended).toEqual([true, true])
    expect(page.data).toBe('back')
    expect(page.error).toBeNull()
    act(() => root.unmount())
  })

  it('the page goes away with three out: all end when their answers come', async () => {
    const { answers, page, root, Page } = mount()
    await act(async () => root.render(<Page />))
    await act(async () => { answers[0].ok('first'); await tick() })
    const ended = three(page)
    act(() => root.unmount())
    await act(async () => { answers[2].ok('b'); await tick() })
    expect(ended).toEqual([false, false, false]) // waits for the newest, as on screen
    await act(async () => { answers[3].fail(new Error('late')); await tick() })
    await act(async () => { answers[1].ok('a'); await tick() })
    expect(ended).toEqual([true, true, true])
  })

  it('a load that throws before it starts counts as a failed one', async () => {
    let boom = false
    const answers: Answer[] = []
    const { page, root, Page } = mount(() => {
      if (boom) throw new Error('could not start')
      return new Promise<string>((ok, fail) => answers.push({ ok, fail }))
    })
    await act(async () => root.render(<Page />))
    await act(async () => { answers[0].ok('first'); await tick() })
    const ended = [false, false]
    let thrown: unknown = null
    act(() => {
      void page.reload(true).then(() => { ended[0] = true })
      boom = true
      try {
        void page.reload(true).then(() => { ended[1] = true })
      } catch (e) {
        thrown = e
      }
    })
    await act(async () => { answers[1].ok('a'); await tick() })
    expect(thrown).toBeNull()
    expect(ended).toEqual([true, true])
    expect(page.error).toBe('could not start')
    expect(page.loading).toBe(false)
    act(() => root.unmount())
  })
})

describe('usePoll', () => {
  it('skips a tick while the one before is unanswered', async () => {
    vi.useFakeTimers()
    const answers: (() => void)[] = []
    const reload = vi.fn(() => new Promise<void>((res) => answers.push(res)))
    function Page() {
      usePoll(reload, 5000)
      return null
    }
    const root = createRoot(document.createElement('div'))
    await act(async () => root.render(<Page />))
    await act(async () => { await vi.advanceTimersByTimeAsync(16000) })
    expect(reload).toHaveBeenCalledTimes(1)
    await act(async () => { answers[0](); await vi.advanceTimersByTimeAsync(5000) })
    expect(reload).toHaveBeenCalledTimes(2)
    act(() => root.unmount())
  })
})

// clearAsyncCache() stops everything on screen from handing out its data (it is from
// before the clear), but nothing asked again: a component that stayed on screen (the
// footer, while a profile was being saved) showed nothing until the page was left.
describe('after the cache is cleared', () => {
  const signIn = async (on: boolean) => {
    const { session } = await import('../api/session')
    session.set(on ? { token: 't', userId: 'u', userName: 'drew', isAdmin: true, profileId: 'p', profileName: 'Drew', profileHasAvatar: false, profileAvatarKey: '' } : null)
  }
  afterEach(() => signIn(false))

  it('what is on screen asks again and shows the new answer', async () => {
    await signIn(true)
    const answers: ((v: string) => void)[] = []
    let state = { data: null as string | null, loading: false }
    function Footer() {
      const s = useAsync('system-info', () => new Promise<string>((res) => answers.push(res)))
      state = { data: s.data, loading: s.loading }
      return null
    }
    const root = createRoot(document.createElement('div'))
    await act(async () => root.render(<Footer />))
    await act(async () => { answers[0]('Roxy 1.0'); await tick() })
    expect(state.data).toBe('Roxy 1.0')

    await act(async () => { clearAsyncCache(); await tick() })
    expect(answers).toHaveLength(2) // it asked again by itself
    expect(state).toEqual({ data: null, loading: true }) // and does not show what was there before
    await act(async () => { answers[1]('Roxy 1.1'); await tick() })
    expect(state).toEqual({ data: 'Roxy 1.1', loading: false })
    act(() => root.unmount())
  })

  it('nothing asks once it has left the screen', async () => {
    await signIn(true)
    let calls = 0
    function Page() {
      useAsync('k2', async () => { calls++; return 'x' })
      return null
    }
    const root = createRoot(document.createElement('div'))
    await act(async () => { root.render(<Page />); await tick() })
    act(() => root.unmount())
    const before = calls
    await act(async () => { clearAsyncCache(); await tick() })
    expect(calls).toBe(before)
  })

  it('nothing asks while signed out: the pages are on their way out', async () => {
    await signIn(true)
    let calls = 0
    function Page() {
      useAsync('k3', async () => { calls++; return 'x' })
      return null
    }
    const root = createRoot(document.createElement('div'))
    await act(async () => { root.render(<Page />); await tick() })
    const before = calls
    await act(async () => { await signIn(false); await tick() }) // signing out clears the cache itself
    expect(calls).toBe(before)
    act(() => root.unmount())
  })
})

// A page opened while one of its calls got no answer and the app's other calls were
// answered (a server restarting mid-load, a proxy's 502 page): the answered call brought
// the server's "back" before React had drawn the failed load, so the page was not failed
// yet when "back" came, nothing asked again, and it said "Can't reach your Roxy server"
// for good while the server answered (audit 2026-12-20 WG-5, 4 of 4 in a real browser).
describe('a load that got no answer while another call was answered', () => {
  const noAnswer = () => Object.assign(new Error("Can't reach your Roxy server"), { status: 0 })
  beforeEach(() => connection.reset())
  afterEach(() => connection.reset())

  it('loads again by itself when the server answered before the failure was drawn', async () => {
    let calls = 0
    let fail: (e: Error) => void = () => undefined
    const page = { data: null as string | null, error: null as string | null }
    function Page() {
      const s = useAsync('wg5', () => {
        calls++
        return calls === 1 ? new Promise<string>((_, no) => (fail = no)) : Promise.resolve('the page')
      })
      page.data = s.data
      page.error = s.error
      return null
    }
    const root = createRoot(document.createElement('div'))
    await act(async () => root.render(<Page />))
    await act(async () => {
      // As the client does: the call that got no answer marks the server away, then throws.
      connection.failed()
      fail(noAnswer())
      await tick() // the failure is taken, not drawn yet
      connection.answered() // another of the page's calls is answered: the server is back
    })
    await act(tick)
    expect(calls).toBe(2)
    expect(page).toEqual({ data: 'the page', error: null })
    act(() => root.unmount())
  })

  it('asks the server itself when the failure comes after the server was back', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => ({ ok: true, json: async () => ({ status: 'ok' }) })))
    let calls = 0
    let fail: (e: Error) => void = () => undefined
    const page = { data: null as string | null }
    function Page() {
      const s = useAsync('wg5b', () => {
        calls++
        return calls === 1 ? new Promise<string>((_, no) => (fail = no)) : Promise.resolve('the page')
      })
      page.data = s.data
      return null
    }
    const root = createRoot(document.createElement('div'))
    await act(async () => root.render(<Page />))
    // The server is 'ok' (another call was answered first) when this one's failure is taken.
    await act(async () => { fail(noAnswer()); await tick() })
    await act(tick)
    expect(calls).toBe(2)
    expect(page.data).toBe('the page')
    act(() => root.unmount())
    vi.unstubAllGlobals()
  })
})
