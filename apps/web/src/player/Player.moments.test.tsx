// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { prefs } from '../api/prefs'

// The moments between two states of the player, on a slow link: a new stream asked for and
// nothing of it there yet. The element is a stand-in with a browser's order of events
// (fakeVideo.ts), so what is read from it then is what a browser says then. Found by the
// player audit of 2026-12-26, in real Chrome over a link of 1 to 3 Mbit/s.
vi.mock('../api/client', async () => (await import('./fakeServer')).client)
vi.mock('./subtitles', async () => (await import('./fakeServer')).subtitles)
vi.mock('./canPlay', () => ({ canPlayVideo: async () => true }))

import { Player } from './Player'
import { FakeVideo } from './fakeVideo'
import { server } from './fakeServer'
import { begin, comes, end, episode, film, key, leave, open, plays, really, say, seen } from './playerWorld'

beforeEach(begin)
afterEach(end)

describe('a seek inside a stream the server makes', () => {
  // Chrome can seek nowhere in a piped stream but to its start: "back 10 seconds" twenty
  // minutes into a conversion went back all twenty, and that place was saved.
  for (const what of ['a conversion', 'a remux'] as const)
    it(`goes to the place asked for, not to where the stream was opened: ${what}`, async () => {
      if (what === 'a conversion') prefs.set({ quality: 480 })
      await open(Player, episode('a', { at: 200, codec: what === 'a remux' ? 'ac3' : 'aac' }))
      await comes(300)
      await plays(100)
      expect(seen().time).toBe(300)
      key('ArrowLeft')
      await say()
      await comes()
      expect(really()).toBe(290)
      expect(seen().time).toBe(290)
      leave()
      expect(server.saved.at(-1)?.ms).toBe(290_000)
    })

  it('stays in the stream where the browser can go anywhere in what it has (Firefox)', async () => {
    FakeVideo.browser = 'firefox'
    prefs.set({ quality: 480 })
    await open(Player, episode('a', { at: 200 }))
    await comes(300)
    await plays(100)
    key('ArrowLeft')
    await say()
    expect(film().opened).toHaveLength(1)
    expect(really()).toBe(290)
  })
})
