// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

// Another quality without a break in the film (changeOver.ts): the new stream opens behind
// the picture from some seconds ahead, and takes its place when the film is there. The
// browser and the server are stand-ins that take their time (playerWorld.tsx).
vi.mock('../api/client', async () => (await import('./fakeServer')).client)
vi.mock('./subtitles', async () => (await import('./fakeServer')).subtitles)
vi.mock('./canPlay', () => ({ canPlayVideo: async () => true }))

import { act } from 'react'
import { prefs } from '../api/prefs'
import { DRY_MS, LATE_MS, LEAD_SEC, leadSec } from './changeOver'
import { Player } from './Player'
import { FakeVideo } from './fakeVideo'
import { DURATION, keyframe, server, subs } from './fakeServer'
import { begin, behind, comes, comesBehind, end, episode, film, host, key, leave, open, page, pick, plays, press, really, say, seen, turnTo, wait } from './playerWorld'

beforeEach(begin)
afterEach(end)

/** Opened on a slow line: a stream takes four seconds to have a picture. */
const openSlowly = async (o: Parameters<typeof episode>[1], sec = 60) => {
  await open(Player, episode('a', o))
  await wait(4000)
  await comes(sec)
}
/** An episode playing at 3:40, the file as it is, with a minute of it to come. */
const watching = async (o: Parameters<typeof episode>[1] = {}) => {
  await openSlowly({ at: 200, ...o })
  await plays(20)
  expect(seen().time).toBe(220)
}
const changing = () => /Changing to/.test(seen().notes)

describe('another quality while the film plays', () => {
  it('plays on until the new stream is where the film is, and changes there', async () => {
    await watching()
    const old = film()
    await pick('Settings', '480p')
    // The picture stays, and plays; the new stream is asked for from some seconds ahead.
    expect(film()).toBe(old)
    expect(old.paused).toBe(false)
    expect(behind()?.src).toContain('height=480&')
    expect(behind()?.base).toBe(220 + LEAD_SEC)
    expect(seen()).toMatchObject({ spinner: false, button: 'Pause', notes: 'Changing to 480p…' })
    await comesBehind()
    await plays(LEAD_SEC - 1)
    expect(film()).toBe(old)
    expect(behind()?.paused).toBe(true)
    await plays(2)
    expect(film()).not.toBe(old)
    expect(film().src).toContain('height=480&')
    expect(behind()).toBeNull()
    expect(Math.abs(really() - 229)).toBeLessThanOrEqual(1)
    expect(Math.abs(seen().time - really())).toBeLessThan(1)
    expect(seen()).toMatchObject({ spinner: false, button: 'Pause', notes: '' })
    expect(subs.offset).toBe(228)
    // The old one's connection is closed, for the line and for the server.
    expect(old.src).toBe('')
    expect(old.el.isConnected).toBe(false)
    // And the film goes on from there, its place saved.
    await plays(20)
    expect(Math.abs(seen().time - 249)).toBeLessThanOrEqual(1)
    leave()
    expect(Math.abs(server.saved.at(-1)!.ms / 1000 - 249)).toBeLessThanOrEqual(1)
  })

  it('back to the file itself: it is opened at a keyframe ahead, on the file\'s own clock', async () => {
    prefs.set({ quality: 480 })
    await openSlowly({ at: 203 })
    await plays(20)
    expect(film().kind).toBe('piped')
    await pick('Settings', 'Original')
    expect(behind()?.kind).toBe('file')
    await comesBehind()
    expect(behind()?.t).toBe(230) // (223 + 8, and the keyframe before that)
    await plays(LEAD_SEC + 1)
    expect(film().kind).toBe('file')
    expect(Math.abs(really() - 232)).toBeLessThanOrEqual(1)
    expect(subs.offset).toBe(0)
  })

  it('a copied picture begins at a keyframe: they change places there', async () => {
    prefs.set({ quality: 480 })
    await openSlowly({ at: 204, codec: 'ac3' })
    await plays(12) // 216: the keyframe before 224 is 4 s ahead, the last that will do
    await pick('Settings', 'Original')
    expect(behind()?.src).toContain('/remux?')
    const zero = keyframe(behind()!.base)
    expect(zero).toBe(220)
    await comesBehind()
    await plays(3)
    expect(film().src).toContain('height=480&')
    await plays(2)
    expect(film().src).toContain('/remux?')
    expect(Math.abs(seen().time - 221)).toBeLessThanOrEqual(1)
    expect(subs.offset).toBe(zero)
  })
  it('and at the next one, when that is too near', async () => {
    prefs.set({ quality: 480 })
    await openSlowly({ at: 203, codec: 'ac3' })
    await plays(8) // 211: the keyframe before 219 is 210
    await pick('Settings', 'Original')
    expect(keyframe(behind()!.base)).toBe(230)
    expect(film().src).toContain('height=480&')
  })

  it('the file itself does without one when the server does not say', async () => {
    prefs.set({ quality: 480 })
    await watching()
    server.up = false
    await pick('Settings', 'Original')
    server.up = true
    expect(behind()?.kind).toBe('file')
    expect(behind()?.el.currentTime).toBe(228)
  })

  it('at twice the speed it is asked for twice as far ahead, and plays on at that speed', async () => {
    await watching()
    await pick('Playback speed', '2x')
    await pick('Settings', '480p')
    expect(behind()?.base).toBe(220 + 2 * LEAD_SEC)
    await comesBehind()
    await plays(LEAD_SEC + 1)
    expect(film().src).toContain('height=480&')
    expect(film().rate).toBe(2)
  })

  it('keeps the volume and the speed, also as changed meanwhile, from its first moment', async () => {
    await watching()
    await pick('Settings', '480p')
    await comesBehind()
    key('m')
    await pick('Playback speed', '1.5x')
    const b = behind()!
    let first: unknown = null
    const play = b.play.bind(b)
    b.play = () => {
      first ??= [b.el.muted, b.rate]
      return play()
    }
    await plays(LEAD_SEC + 1)
    expect(film()).toBe(b)
    expect(first).toEqual([true, 1.5])
    expect([b.el.muted, b.rate]).toEqual([true, 1.5])
  })
})

describe('the new stream takes longer than the film', () => {
  it('the last picture stands with the spinner until it is there', async () => {
    await watching()
    const old = film()
    await pick('Settings', '480p')
    await plays(LEAD_SEC + 1)
    expect(film()).toBe(old)
    expect(old.src).not.toBe('')
    expect(old.paused).toBe(true)
    expect(seen()).toMatchObject({ spinner: true, button: 'Pause' })
    expect(Math.abs(seen().time - 228)).toBeLessThanOrEqual(1)
    // (Nobody paused it: "Now playing" is not told so.)
    expect(server.saved.some((s) => s.state === 'paused')).toBe(false)
    await comesBehind()
    await wait(100)
    expect(film().src).toContain('height=480&')
    expect(film().paused).toBe(false)
    expect(seen()).toMatchObject({ spinner: false, button: 'Pause', notes: '' })
    expect(Math.abs(really() - 228)).toBeLessThanOrEqual(1)
  })
  it('and one of which nothing comes is opened as any other stream is', async () => {
    await watching()
    await pick('Settings', '480p')
    await plays(LEAD_SEC + 1)
    await wait(LATE_MS - 2000)
    behind()?.trickle() // something came: it has not stopped sending
    await say()
    await wait(LATE_MS - 1000)
    expect(behind()).not.toBeNull()
    await wait(2000)
    expect(behind()).toBeNull()
    expect(film().src).toContain('height=480&')
    expect(film().opened).toHaveLength(2)
    expect(Math.abs(film().base - 228)).toBeLessThanOrEqual(1)
    await comes()
    expect(seen()).toMatchObject({ spinner: false, button: 'Pause', notes: '' })
  })
  it('Pause while the picture stands holds: the new quality comes up paused, and plays when told', async () => {
    await watching()
    await pick('Settings', '480p')
    await plays(LEAD_SEC + 1)
    key(' ')
    expect(seen().button).toBe('Play')
    await comesBehind()
    await wait(100)
    expect(film().src).toContain('height=480&')
    expect(film().paused).toBe(true)
    expect(seen()).toMatchObject({ spinner: false, button: 'Play', notes: '' })
    key(' ')
    await say()
    expect(film().paused).toBe(false)
  })
})

describe('nothing to play on', () => {
  it('a paused film: the picture stands, and the new one comes up in its place, paused', async () => {
    await watching()
    key(' ')
    await say()
    const old = film()
    await pick('Settings', '480p')
    expect(film()).toBe(old)
    expect(old.src).not.toBe('')
    expect(behind()?.base).toBe(220)
    await comesBehind()
    expect(film().src).toContain('height=480&')
    expect(film().paused).toBe(true)
    expect(seen()).toMatchObject({ time: 220, spinner: false, button: 'Play', notes: '' })
  })
  it('the old stream has run dry already: the new one begins where the viewer is', async () => {
    await openSlowly({ at: 200 }, 5)
    await plays(5)
    expect(seen()).toMatchObject({ time: 205, spinner: true })
    await pick('Settings', '480p')
    expect(behind()?.base).toBe(205)
    await comesBehind()
    await wait(100)
    expect(film().src).toContain('height=480&')
    expect(seen()).toMatchObject({ time: 205, spinner: false })
  })
  it('nor is the film paused by it, when it had not got going again yet', async () => {
    await openSlowly({ at: 200 }, 5)
    await plays(5)
    key(' ')
    await say()
    key(' ')
    await say()
    await pick('Settings', '480p')
    await say()
    expect(seen().button).toBe('Pause')
    await comesBehind()
    await wait(100)
    expect(film().src).toContain('height=480&')
    expect(film().paused).toBe(false)
  })
  it('it runs dry before it gets there: no second of the film is left out', async () => {
    await openSlowly({ at: 200 }, 5)
    await plays(2)
    await pick('Settings', '480p')
    expect(behind()?.base).toBe(210)
    await plays(3)
    expect(seen().time).toBe(205)
    await wait(DRY_MS)
    expect(behind()?.base).toBe(205)
    await comesBehind()
    await wait(100)
    expect(film().src).toContain('height=480&')
    expect(seen()).toMatchObject({ time: 205, spinner: false })
  })
  it('it runs dry for a moment only: the change goes on', async () => {
    await openSlowly({ at: 200 }, 5)
    await plays(2)
    await pick('Settings', '480p')
    await plays(3)
    await wait(DRY_MS - 500)
    film().data(60)
    await say()
    await wait(DRY_MS)
    expect(behind()?.base).toBe(210)
  })
  it('near the film\'s end the new one begins where the viewer is', async () => {
    await openSlowly({ at: DURATION - 45 })
    await plays(25)
    await pick('Settings', '480p')
    expect(behind()?.base).toBe(DURATION - 20)
  })
})

describe('in the middle of a change', () => {
  const midway = async () => {
    await watching()
    await pick('Settings', '480p')
    await comesBehind()
    await plays(3)
    expect(behind()).not.toBeNull()
    expect(changing()).toBe(true)
  }
  it('Pause holds the film, and the change is made once it goes on', async () => {
    await midway()
    key(' ')
    await say()
    await wait(60_000)
    expect(film().kind).toBe('file')
    expect(seen()).toMatchObject({ time: 223, button: 'Play', spinner: false, notes: '' })
    key(' ')
    await say()
    await plays(6)
    expect(film().src).toContain('height=480&')
  })
  it('a seek goes on in the new quality, at the new place', async () => {
    await midway()
    key('ArrowLeft')
    expect(behind()).toBeNull()
    expect(film().src).toContain('height=480&')
    expect(film().base).toBe(213)
    expect(changing()).toBe(false)
  })
  it('another pick takes over; the one before is given up', async () => {
    await midway()
    const given = behind()!
    await pick('Settings', '720p')
    expect(given.src).toBe('')
    expect(host.querySelectorAll('video')).toHaveLength(2)
    expect(behind()?.src).toContain('height=720&')
    expect(behind()?.base).toBeGreaterThan(223)
  })
  it('a pick of what is on the screen leaves the film as it is', async () => {
    await midway()
    await pick('Settings', 'Original')
    expect(behind()).toBeNull()
    expect(film().opened).toHaveLength(1)
    expect(film().paused).toBe(false)
    expect(changing()).toBe(false)
    await plays(10)
    expect(seen()).toMatchObject({ time: 233, spinner: false })
  })
  it('and lets a film that stood waiting for it play on', async () => {
    await watching()
    await pick('Settings', '480p')
    await plays(LEAD_SEC + 1)
    expect(film().paused).toBe(true)
    await pick('Settings', 'Original')
    await say()
    expect(film().paused).toBe(false)
    expect(film().opened).toHaveLength(1)
    expect(seen()).toMatchObject({ spinner: false, button: 'Pause' })
  })
  it('another sound is had in the new quality', async () => {
    await midway()
    await pick('Audio and subtitles', 'English')
    expect(behind()).toBeNull()
    expect(film().src).toMatch(/height=480&.*audio=2/)
  })
  it('the next episode starts by itself, with nothing left of the change', async () => {
    await midway()
    const given = behind()!
    await turnTo(episode('b', { at: 0 }))
    expect(given.src).toBe('')
    expect(behind()).toBeNull()
    expect(film().src).toContain('src-b')
    expect(changing()).toBe(false)
  })
  it('the player closed: both streams are', async () => {
    await midway()
    const both = [film(), behind()!]
    await end()
    begin()
    expect(both.map((v) => v.src)).toEqual(['', ''])
  })
  it('and after one, the stream that took over is', async () => {
    await midway()
    await plays(LEAD_SEC)
    const now = film()
    expect(now.src).toContain('height=480&')
    await end()
    begin()
    expect(now.src).toBe('')
  })
  it('the new stream refused: it is asked about, as one on the screen is', async () => {
    await midway()
    server.status = 503
    behind()!.fail(4)
    await say()
    expect(behind()).toBeNull()
    expect(film().src).toContain('height=480&')
    expect(film().base).toBe(223)
  })
  it('the old stream breaks off: the film goes on in the new quality where it broke', async () => {
    prefs.set({ quality: 480 })
    await watching()
    await pick('Settings', 'Original')
    await comesBehind()
    act(() => film().cut())
    await say()
    expect(film().kind).toBe('piped')
    act(() => film().pass(60)) // it plays what it has, and ends
    await say()
    expect(behind()).toBeNull()
    expect(film().kind).toBe('file')
    expect(film().el.isConnected).toBe(true)
    expect(page.ended).toBe(0)
  })
  it('the browser lets no other video play by itself: the one that may takes the stream', async () => {
    await midway()
    FakeVideo.blocked = true
    const old = film()
    await plays(LEAD_SEC)
    FakeVideo.blocked = false
    await say()
    expect(film()).toBe(old)
    expect(film().src).toContain('height=480&')
    expect(behind()).toBeNull()
  })
})

describe('on a fast line', () => {
  it('three seconds ahead are enough', async () => {
    expect([null, 0, 300, 1000, 2000, 9000].map(leadSec)).toEqual([8, 3, 3, 5, 8, 8])
    await open(Player, episode('a', { at: 200 }))
    await comes()
    await plays(20)
    await pick('Settings', '480p')
    expect(behind()?.base).toBe(223)
  })
  it('the file itself begins there too, whatever keyframe is near', async () => {
    prefs.set({ quality: 480 })
    await open(Player, episode('a', { at: 202 }))
    await comes()
    await plays(20)
    await pick('Settings', 'Original')
    expect(behind()?.el.currentTime).toBe(225)
  })
  it('a change that took long is made from further ahead the next time', async () => {
    await open(Player, episode('a', { at: 200 }))
    await comes()
    await plays(20)
    await pick('Settings', '480p')
    await plays(4)
    await comesBehind()
    await wait(100)
    expect(film().src).toContain('height=480&')
    const at = seen().time
    await pick('Settings', '720p')
    expect(behind()!.base - at).toBeGreaterThanOrEqual(LEAD_SEC - 1)
  })
})

it('changes made one after another leave one video, and its controls work', async () => {
  await watching()
  for (const [q, has] of [['480p', 'height=480&'], ['720p', 'height=720&'], ['Original', '/v1/stream/']] as const) {
    await pick('Settings', q)
    await comesBehind()
    await plays(LEAD_SEC + 13)
    expect(film().src).toContain(has)
    expect(host.querySelectorAll('video')).toHaveLength(1)
  }
  await press(film().el)
  await say()
  expect(film().paused).toBe(true)
  expect(seen().button).toBe('Play')
  expect(server.saved.at(-1)?.state).toBe('paused')
})
