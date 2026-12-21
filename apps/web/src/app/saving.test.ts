// @vitest-environment jsdom
import { afterEach, describe, expect, it } from 'vitest'
import { ApiError, NetworkError, TimedOut } from '../api/client'
import { toast } from '../music/toast'
import { NOT_SAVED_MS, notSavedWords, saveOrSay, whyNotSaved } from './saving'

// A one-press change (a heart, the Watchlist, watched, Continue Watching) is said when the
// server does not take it, in words that say why (audit 2026-12-20 WG-1, WP-12, EC-1).
afterEach(() => document.querySelectorAll('.mtoast').forEach((t) => t.remove()))

describe('why a change was not saved', () => {
  it('names no answer in time, no answer at all, and the server\'s own words with its reference', () => {
    expect(whyNotSaved(new TimedOut("Can't reach your Roxy server"))).toBe("Roxy didn't answer in time. Try again.")
    expect(whyNotSaved(new NetworkError("Can't reach your Roxy server"))).toBe("Can't reach your Roxy server. Try again when it's back.")
    expect(whyNotSaved(new ApiError(500, "Something went wrong on the server (reference fav500). The server's log says what."))).toBe("Something went wrong on the server (reference fav500). The server's log says what.")
    expect(whyNotSaved(new ApiError(400, 'that is not a title'))).toBe('That is not a title.')
  })
  it('never shows the client\'s bare status line', () => {
    expect(whyNotSaved(new ApiError(502, '502 POST /v1/me/favorite/x'))).toBe('Roxy refused it (error 502). Try again.')
  })
})

describe('saveOrSay', () => {
  const change = { what: 'The song', done: 'added to your likes' }
  it('says nothing and answers true when the server takes it', async () => {
    expect(await saveOrSay(change, async () => undefined)).toBe(true)
    expect(toast.text()).toBeNull()
  })
  it('says what was not saved and why, for long enough to read, and answers false', async () => {
    const ok = await saveOrSay(change, async () => {
      throw new ApiError(500, 'Something went wrong on the server (reference fav500).')
    })
    expect(ok).toBe(false)
    expect(toast.text()).toBe("The song wasn't added to your likes. Something went wrong on the server (reference fav500).")
    const note = document.querySelector<HTMLElement>('.mtoast')!
    expect(note.style.animationDuration).toBe(NOT_SAVED_MS + 'ms')
  })
})

// A call given up on at its limit may still have reached the server and been taken there
// (seen in a real browser: a hung Watchlist save, given up on, was taken two seconds
// later). "Wasn't added" was then untrue: it may not have been.
describe('a change given up on', () => {
  it('may not have been saved, and says so, not that it was not', () => {
    const c = { what: '"Long"', done: 'added to your Watchlist' }
    expect(notSavedWords(c, new TimedOut("Can't reach your Roxy server"))).toBe('"Long" may not have been added to your Watchlist: Roxy didn\'t answer in time. Try again.')
    expect(notSavedWords(c, new NetworkError("Can't reach your Roxy server"))).toBe('"Long" wasn\'t added to your Watchlist. Can\'t reach your Roxy server. Try again when it\'s back.')
  })
})
