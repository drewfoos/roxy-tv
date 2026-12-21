// @vitest-environment jsdom
import { afterEach, describe, expect, it } from 'vitest'
import { ApiError, NetworkError, TimedOut } from '../api/client'
import { toast } from '../music/toast'
import { NOT_SAVED_MS, saveOrSay, whyNotSaved } from './saving'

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
  it('says nothing and answers true when the server takes it', async () => {
    expect(await saveOrSay('The song wasn\'t added to your likes', async () => undefined)).toBe(true)
    expect(toast.text()).toBeNull()
  })
  it('says what was not saved and why, for long enough to read, and answers false', async () => {
    const ok = await saveOrSay('The song wasn\'t added to your likes', async () => {
      throw new ApiError(500, 'Something went wrong on the server (reference fav500).')
    })
    expect(ok).toBe(false)
    expect(toast.text()).toBe("The song wasn't added to your likes. Something went wrong on the server (reference fav500).")
    const note = document.querySelector<HTMLElement>('.mtoast')!
    expect(note.style.animationDuration).toBe(NOT_SAVED_MS + 'ms')
  })
})
