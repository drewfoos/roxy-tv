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

import { act } from 'react'
import { connection } from '../api/connection'
import { BUSY_WAIT_SEC } from './look'
import { IN_THE_NEW_FILE, LOOKING_FOR_NEW_FILE, NEW_FILE_LATER_MS, NEW_FILE_LOOKS_MS, NO_ANSWER_WAIT_SEC, Player, QUIET_TRIES, REMUX_ZERO_WAIT_MS, STALL_MS, WAITING_FOR_SERVER } from './Player'
import { FakeVideo } from './fakeVideo'
import { DURATION, server, subs } from './fakeServer'
import { answer, begin, comes, comesBehind, end, episode, film, gives, host, key, leave, open, page, pick, plays, really, say, seen, settle, turnTo, wait } from './playerWorld'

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

// Where the viewer is was read from the element also while no stream held the place yet: a
// new item's before its file was asked for, a file's before its header was in, a lost
// stream's after it was given up. It said 0:00 then, or the last episode's place.
describe('the place while no stream holds it yet', () => {
  it('an episode that goes on from 3:20 says so from the first moment', async () => {
    server.quick = false
    await open(Player, episode('a', { at: 200 }))
    expect(page.first).toMatchObject({ time: 200, skip: null, spinner: true })
    expect(seen()).toMatchObject({ time: 200, skip: null })
    await answer() // its token: the file is asked for
    await say()
    expect(seen()).toMatchObject({ time: 200, skip: null })
    await comes()
    expect(really()).toBe(200)
    expect(seen().time).toBe(200)
  })

  it('the next episode says its own place, not 0:00 nor the last one\'s', async () => {
    for (const quality of ['original', 480] as const) {
      prefs.set({ quality })
      await open(Player, episode('a', { at: 480 }))
      await comes()
      await plays(20)
      expect(seen().time).toBe(500)
      server.quick = false
      await turnTo(episode('b', { at: 120 }))
      expect(page.first, String(quality)).toMatchObject({ time: 120, skip: null })
      expect(seen(), String(quality)).toMatchObject({ time: 120, skip: null })
      await say()
      expect(seen(), String(quality)).toMatchObject({ time: 120, skip: null })
      await answer()
      await say()
      await comes()
      expect(really(), String(quality)).toBe(120)
      expect(seen().time, String(quality)).toBe(120)
      expect(server.saved.filter((r) => r.item === 'b')).toEqual([])
      await end()
      begin()
    }
  })

  // It opened the next episode at the last one's place, plus ten seconds.
  it('a skip made at once on the next episode is from its own place', async () => {
    prefs.set({ quality: 480 })
    await open(Player, episode('a', { at: 480 }))
    await comes()
    server.quick = false
    await turnTo(episode('b', { at: 120 }))
    key('ArrowRight')
    await say()
    key('ArrowRight')
    expect(seen().time).toBe(140)
    await answer()
    await say()
    await comes()
    expect(film().src).toContain('/src-b/')
    expect(really()).toBe(140)
  })

  it('another quality picked at once on the next episode goes on from its own place', async () => {
    await open(Player, episode('a', { at: 480 }))
    await comes()
    server.quick = false
    await turnTo(episode('b', { at: 120 }))
    await pick('Settings', '720p')
    await answer()
    await say()
    await comes()
    expect(film().src).toContain('height=720')
    expect(really()).toBe(120)
  })

  // A remux begins at the keyframe before the place, and its element at 0: each press was
  // counted from that keyframe, so quick presses went nowhere (keyframes 10 s apart).
  // The file is told where to start before its header is in, and the element keeps that for
  // the next stream too: a conversion opened then, from that very place, was read as twice as
  // far in until its header came, and Firefox began it as far on as it had data.
  for (const browser of ['chrome', 'firefox'] as const)
    it(`another quality picked before the file's header is in goes on from its place, not further on: ${browser}`, async () => {
      FakeVideo.browser = browser
      await open(Player, episode('a', { at: 200 }))
      await say()
      await pick('Settings', '480p')
      await say()
      expect(film().src).toContain('start=200&')
      expect(seen().time).toBe(200)
      leave()
      expect(server.saved.filter((s) => s.ms > 200_000)).toEqual([])
    })
  for (const browser of ['chrome', 'firefox'] as const)
    it(`and is not played from further on, nor a skip counted from there: ${browser}`, async () => {
      FakeVideo.browser = browser
      await open(Player, episode('a', { at: 200 }))
      await say()
      await pick('Settings', '480p')
      await say()
      key('ArrowRight')
      await say()
      await comes(30)
      expect(really()).toBe(210)
      expect(seen().time).toBe(210)
    })

  it('skips made before a remux shows anything are each ten seconds on', async () => {
    await open(Player, episode('a', { at: 205, codec: 'ac3' }))
    await comes()
    await plays(5) // (from its keyframe at 200)
    for (let i = 1; i <= 4; i++) {
      key('ArrowRight')
      await settle()
      await say()
      expect(seen().time).toBe(205 + 10 * i)
    }
    await comes()
    expect(film().src).toContain('start=245')
  })

  describe('with the stream lost', () => {
    const lose = async () => {
      server.up = false
      act(() => film().fail(2))
      await say()
    }
    const back = async () => {
      server.up = true
      await act(async () => { await connection.check() })
      await settle()
      await say()
      await comes()
    }

    // It went on where the file had been opened, when that was further on.
    it('goes on where it was after a seek back', async () => {
      await open(Player, episode('a', { at: 600 }))
      await comes()
      for (let i = 0; i < 5; i++) key('ArrowLeft')
      await say()
      film().data(60)
      await say()
      await plays(10)
      expect(seen().time).toBe(560)
      await lose()
      expect(seen().notes).toContain(WAITING_FOR_SERVER)
      await back()
      expect(really()).toBe(560)
      expect(seen()).toMatchObject({ time: 560, notes: '', button: 'Pause' })
    })

    it('a seek made meanwhile is where it goes on', async () => {
      await open(Player, episode('a', { at: 600 }))
      await comes()
      await lose()
      for (let i = 0; i < 5; i++) key('ArrowRight')
      expect(seen().time).toBe(650)
      await back()
      expect(really()).toBe(650)
      expect(seen().time).toBe(650)
    })

    it('another sound or quality picked meanwhile is what it goes on with', async () => {
      await open(Player, episode('a', { at: 600 }))
      await comes()
      await lose()
      await pick('Audio and subtitles', 'English')
      await say()
      expect(seen().notes).toContain(WAITING_FOR_SERVER)
      await back()
      expect(film().src).toContain('/remux?start=600&audio=2')
    })

    it('a seek made while a refused stream is asked for again is where it opens', async () => {
      prefs.set({ quality: 480 })
      await open(Player, episode('a', { at: 600 }))
      server.status = 503 // every conversion place taken
      act(() => film().fail(4))
      await say()
      server.status = 200
      key('ArrowRight')
      expect(seen().time).toBe(610)
      await wait(BUSY_WAIT_SEC * 1000)
      await say()
      await comes()
      expect(really()).toBe(610)
    })

    it('a seek made while the server is asked about a stall is where it opens', async () => {
      await open(Player, episode('a', { at: 600 }))
      await comes(10)
      await plays(10)
      let answers: (() => void)[] = []
      vi.stubGlobal('fetch', () => new Promise((ok) => answers.push(() => ok({ ok: true, status: 200, headers: new Headers(), json: async () => ({ status: 'ok' }) }))))
      await wait(STALL_MS)
      expect(answers).toHaveLength(1)
      key('ArrowRight')
      await say()
      answers.splice(0).forEach((go) => go())
      await settle()
      expect(seen().time).toBe(620)
      await say()
      await comes()
      expect(really()).toBe(620)
    })

    it('a stream that goes on by itself while it is to be asked for again is left alone', async () => {
      await open(Player, episode('a', { at: 600 }))
      await comes(10)
      await plays(10)
      server.status = 503
      await wait(STALL_MS - 4000) // (it ran out of picture five seconds ago)
      server.status = 200
      film().data(60)
      await say()
      await plays(10)
      await wait(BUSY_WAIT_SEC * 1000)
      expect(film().opened).toHaveLength(1)
      expect(seen()).toMatchObject({ time: 620, error: null })
    })

    // A link that only dropped packets: the stream goes on by itself before the server is
    // looked at again, up to 15 s later. It then went back to where it had stopped.
    it('a stream that goes on by itself is left alone when the server is back', async () => {
      await open(Player, episode('a', { at: 600 }))
      await comes(10)
      await plays(10)
      server.up = false
      await wait(STALL_MS)
      expect(seen().notes).toContain(WAITING_FOR_SERVER)
      film().data(60)
      await say()
      await plays(10)
      expect(seen()).toMatchObject({ time: 620, notes: '' })
      server.up = true
      await act(async () => { await connection.check() })
      await say()
      expect(film().opened).toHaveLength(1)
      expect(seen().time).toBe(620)
    })
  })
})

describe('what the player says and does while a stream opens', () => {
  // The three waits before a browser has anything: the server's word on the stream (its
  // token), on where a remux begins, and the stream's own header.
  const opening = {
    'the token is waited for': async () => {
      server.quick = false
      await open(Player, episode('a', { at: 200 }))
    },
    'a remux\'s start is waited for': async () => {
      await open(Player, episode('a', { at: 200, codec: 'ac3' }))
      await comes()
      await plays(5)
      server.quick = false
      key('ArrowRight')
      await say()
    },
    'the file\'s header is waited for': async () => {
      await open(Player, episode('a', { at: 200 }))
      await say()
    },
  }
  const opens = async () => {
    await answer()
    await say()
    await comes()
  }
  for (const [what, begins] of Object.entries(opening)) {
    it(`the spinner turns and the button says Pause, until it plays: ${what}`, async () => {
      await begins()
      expect(seen()).toMatchObject({ spinner: true, button: 'Pause' })
      await opens()
      expect(film().paused).toBe(false)
      expect(seen()).toMatchObject({ spinner: false, button: 'Pause' })
    })

    it(`paused meanwhile, it opens paused, and its picture ends the spinner: ${what}`, async () => {
      await begins()
      key(' ')
      await say()
      expect(seen().button).toBe('Play')
      await opens()
      expect(film().paused).toBe(true)
      expect(seen()).toMatchObject({ spinner: false, button: 'Play' })
      key(' ')
      await say()
      expect(film().paused).toBe(false)
      expect(seen().button).toBe('Pause')
    })

    it(`paused and played again meanwhile, it plays: ${what}`, async () => {
      await begins()
      key(' ')
      await say(1)
      key(' ')
      await opens()
      expect(film().paused).toBe(false)
      expect(seen()).toMatchObject({ spinner: false, button: 'Pause' })
    })

    it(`the speed picked meanwhile is the one it plays at: ${what}`, async () => {
      await begins()
      await pick('Playback speed', '1.5')
      await opens()
      expect(seen().speed).toContain('1.5')
      expect(film().rate).toBe(1.5)
    })
  }

  it('paused with its picture there and not started yet, it has no spinner', async () => {
    await open(Player, episode('a', { at: 200, codec: 'ac3' }))
    await comes()
    server.quick = false
    key('ArrowRight') // (where that remux begins is waited for, up to a second)
    await say()
    await comes()
    expect(film().paused).toBe(true)
    key(' ')
    await say()
    expect(seen()).toMatchObject({ spinner: false, button: 'Play' })
    await answer()
    expect(film().paused).toBe(true)
    expect(seen()).toMatchObject({ spinner: false, button: 'Play' })
  })

  it('a paused film moved past what it has loads under the spinner, and stays paused', async () => {
    prefs.set({ quality: 480 })
    await open(Player, episode('a', { at: 200 }))
    await comes()
    await plays(5)
    key(' ')
    await say()
    key('ArrowRight')
    await say()
    expect(seen()).toMatchObject({ time: 215, spinner: true, button: 'Play' })
    await comes()
    expect(film().paused).toBe(true)
    expect(seen()).toMatchObject({ time: 215, spinner: false, button: 'Play' })
  })

  it('a browser that will not play by itself shows Play, and no spinner', async () => {
    FakeVideo.blocked = true
    await open(Player, episode('a', { at: 200 }))
    await say()
    await comes()
    expect(seen()).toMatchObject({ time: 200, spinner: false, button: 'Play' })
    FakeVideo.blocked = false
    key(' ')
    await say()
    expect(film().paused).toBe(false)
    expect(seen().button).toBe('Pause')
  })

  describe('and while the server is waited for', () => {
    const lose = async () => {
      server.up = false
      act(() => film().fail(2))
      await say()
    }
    const back = async () => {
      server.up = true
      await act(async () => { await connection.check() })
      await say()
      await comes()
    }
    it('paused meanwhile, it stays paused when the server is back', async () => {
      await open(Player, episode('a', { at: 200 }))
      await comes()
      await lose()
      expect(seen()).toMatchObject({ button: 'Pause', spinner: false })
      key(' ')
      await say()
      expect(seen().button).toBe('Play')
      await back()
      expect(film().paused).toBe(true)
      expect(seen()).toMatchObject({ time: 200, button: 'Play', spinner: false, notes: '' })
    })

    it('Play asks for the stream again, without waiting for the next look at the server', async () => {
      await open(Player, episode('a', { at: 200 }))
      await comes()
      key(' ')
      await say()
      await lose()
      expect(seen().button).toBe('Play')
      server.up = true
      key(' ')
      await settle()
      await say()
      await comes()
      expect(film().paused).toBe(false)
      expect(seen()).toMatchObject({ time: 200, button: 'Pause', notes: '' })
    })

    it('Play after an error is Try again', async () => {
      await open(Player, episode('a', { at: 200 }))
      await comes()
      act(() => film().fail(1))
      await say()
      expect(seen()).toMatchObject({ button: 'Play', spinner: false })
      expect(seen().error).toContain('Try again')
      key(' ')
      await settle()
      await say()
      await comes()
      expect(film().paused).toBe(false)
      expect(seen()).toMatchObject({ time: 200, error: null, button: 'Pause' })
    })
  })
})

// A stream that sends nothing for STALL_MS is opened again. On a link too slow for the film
// one that was coming all along was, every fifteen seconds: what had come was thrown away,
// and after a few in a row the viewer was told the server had stopped sending.
describe('the watch on a stream that stands still', () => {
  const trickles = async (sec: number) => {
    for (let i = 0; i < sec; i++) {
      film().trickle()
      await say()
      await wait(1000)
    }
  }

  it('leaves one alone that is coming, however slowly, and opens it again once it stops', async () => {
    prefs.set({ quality: 480 })
    await open(Player, episode('a', { at: 200 }))
    await say()
    await trickles(60)
    expect(film().opened).toHaveLength(1)
    expect(seen()).toMatchObject({ spinner: true, error: null, time: 200 })
    await wait(STALL_MS)
    expect(film().opened).toHaveLength(2)
    expect(film().base).toBe(200)
  })

  for (const [what, goesOn] of [['plays', () => film().data(60)], ['sends', () => film().trickle()]] as const)
    it(`leaves one alone that ${what} again while the server is asked about it`, async () => {
      await open(Player, episode('a', { at: 200 }))
      await comes(10)
      await plays(10) // (nothing left at 210)
      const answers: (() => void)[] = []
      vi.stubGlobal('fetch', () => new Promise((ok) => answers.push(() => ok({ ok: true, status: 200, headers: new Headers() }))))
      await wait(STALL_MS)
      expect(answers).toHaveLength(1)
      goesOn()
      await say()
      answers[0]()
      await settle()
      expect(film().opened).toHaveLength(1)
      expect(seen()).toMatchObject({ error: null, notes: '', time: 210 })
      if (what === 'plays') return
      await wait(STALL_MS) // nothing more came
      expect(answers).toHaveLength(2)
    })

  it('looks after one that opens paused too: its spinner turned for good', async () => {
    prefs.set({ quality: 480 })
    await open(Player, episode('a', { at: 200 }))
    await comes()
    key(' ')
    await say()
    key('ArrowRight')
    await say()
    server.up = false
    await wait(STALL_MS)
    expect(seen()).toMatchObject({ time: 210, spinner: false, button: 'Play' })
    expect(seen().notes).toContain(WAITING_FOR_SERVER)
    server.up = true
    await act(async () => { await connection.check() })
    await say()
    await comes()
    expect(film().paused).toBe(true)
    expect(seen()).toMatchObject({ time: 210, spinner: false, button: 'Play', notes: '' })
  })

  it('asks nothing about a stream a paused browser chose not to fetch', async () => {
    prefs.set({ quality: 480 })
    await open(Player, episode('a', { at: 200 }))
    await comes()
    key(' ')
    await say()
    key('ArrowRight')
    await say()
    film().header(DURATION)
    film().suspend()
    await say()
    expect(seen()).toMatchObject({ time: 210, spinner: false, button: 'Play' })
    await wait(STALL_MS * 6)
    expect(film().opened).toHaveLength(2)
    expect(seen().error).toBeNull()
  })
})

describe('a seek, at the moment it is made', () => {
  const opening = [{ type: 'intro', startMs: 200_000, endMs: 290_000 }] as const

  // Up until the new place played, seconds on a slow link; pressed then, it went back.
  it('takes the Skip button away when it leaves the opening, and leaves it when it does not', async () => {
    for (const quality of ['original', 480] as const) {
      prefs.set({ quality })
      await open(Player, episode('a', { at: 200, segments: [...opening] }))
      await comes()
      await plays(2)
      expect(seen().skip, String(quality)).toContain('Skip intro')
      key('ArrowRight')
      expect(seen().skip, String(quality)).toContain('Skip intro')
      await say()
      expect(seen().skip, String(quality)).toContain('Skip intro')
      for (let i = 0; i < 9; i++) key('ArrowRight')
      expect(seen(), String(quality)).toMatchObject({ time: 302, skip: null })
      await say()
      expect(seen(), String(quality)).toMatchObject({ time: 302, skip: null })
      await end()
      begin()
    }
  })

  // The second press was handled before the browser had said anything of the new stream: the
  // time played of the old one was added to the new one's start.
  it('counts from the one before it, however quickly they follow each other', async () => {
    prefs.set({ quality: 480 })
    await open(Player, episode('a', { at: 200 }))
    await comes()
    await plays(25)
    key('ArrowRight')
    await settle()
    key('ArrowRight')
    await settle()
    expect(seen().time).toBe(245)
    await say()
    await comes()
    expect(film().base).toBe(245)
    expect(really()).toBe(245)
  })
})

// Found by the random evenings (Player.random.test.tsx), each made short.
describe('a stream that breaks', () => {
  it('while it is paused is opened again paused, whatever it goes on as', async () => {
    for (const [codec, breaks] of [['ac3', 2], ['aac', 4]] as const) {
      await open(Player, episode('a', { at: 200, codec }))
      await say()
      if (breaks === 2) film().header(DURATION) // (4: not open yet; a conversion is tried)
      key(' ')
      await say()
      expect(seen().button, codec).toBe('Play')
      act(() => film().fail(breaks))
      await say()
      expect(film().opened, codec).toHaveLength(2)
      await comes()
      expect(film().paused, codec).toBe(true)
      expect(seen(), codec).toMatchObject({ time: 200, button: 'Play', spinner: false })
      await end()
      begin()
    }
  })

  it('before it showed anything is opened again where it was to start, not at the keyframe before', async () => {
    await open(Player, episode('a', { at: 205, codec: 'ac3' }))
    await say()
    film().header(DURATION)
    act(() => film().fail(2))
    await say()
    expect(film().src).toContain('start=205&')
    expect(seen().time).toBe(205)
  })

  it('in the moment of a seek back goes on where the viewer went, not where it had played to', async () => {
    FakeVideo.browser = 'firefox' // (it goes back inside what it has)
    prefs.set({ quality: 480 })
    await open(Player, episode('a', { at: 200 }))
    await comes()
    await plays(20)
    key('ArrowLeft')
    act(() => film().fail(2))
    await say()
    expect(film().src).toContain('start=210&')
    expect(seen().time).toBe(210)
  })

  // The subtitles are drawn when a picture is: the last line stood over the black of a stream
  // that was opening, for as long as that took.
  it('or is given up for another takes its last line with it; a seek in the file and another quality keep line and picture', async () => {
    await open(Player, episode('a', { at: 200 }))
    await comes()
    await plays(5)
    const before = subs.cleared
    key('ArrowRight')
    await say()
    expect(film().opened).toHaveLength(1)
    expect(subs.cleared).toBe(before)
    await comes()
    await pick('Settings', '480p')
    await comesBehind()
    await plays(10)
    expect(film().src).toContain('height=480&')
    expect(subs.cleared).toBe(before)
    key('ArrowRight')
    await say()
    expect(film().opened).toHaveLength(2)
    expect(subs.cleared).toBe(before + 1)
  })

  // Asked for once: lost on a bad link, the subtitles ran up to ten seconds early (and the
  // time as far ahead) for as long as that stream played.
  it('or a lost word on where a remux begins does not leave its subtitles early', async () => {
    await open(Player, episode('a', { at: 200, codec: 'ac3' }))
    await comes()
    await plays(5)
    server.up = false
    key('ArrowRight')
    await say()
    server.up = true
    await wait(REMUX_ZERO_WAIT_MS)
    await comes()
    await plays(5)
    await plays(1)
    expect(film().src).toContain('start=215')
    expect(subs.offset).toBe(210)
    expect(seen().time).toBe(216) // (six seconds on from the keyframe at 210)
  })

  it('while the server is away goes on with the sound picked by then', async () => {
    prefs.set({ quality: 480 })
    await open(Player, episode('a', { at: 200 }))
    await comes(10)
    await plays(10)
    server.up = false
    await wait(STALL_MS)
    expect(seen().notes).toContain(WAITING_FOR_SERVER)
    await pick('Audio and subtitles', 'English')
    act(() => film().cut()) // the stream that stood still ends as well
    await say()
    expect(film().src).toContain('audio=2')
    expect(seen().time).toBe(210)
  })

  it('is not the end of the episode, though the browser says the time there twice', async () => {
    prefs.set({ quality: 480 })
    await open(Player, episode('a', { at: 200 }))
    await comes(10)
    film().cut()
    await plays(10)
    await say()
    expect(page.ended).toBe(0)
    expect(seen().time).toBe(209) // (the last time said before it ran out at 210)
    expect(film().base).toBe(209.75)
    expect(Math.max(...server.saved.map((r) => r.ms))).toBeLessThanOrEqual(210_000)
  })

  // A hidden tab's clock is read once a minute: where the stream is then looks like a jump.
  it('is told from a film paused from outside in a tab nobody looks at', async () => {
    prefs.set({ quality: 480 })
    await open(Player, episode('a', { at: 200 }))
    await comes(120)
    await plays(5)
    film().t += 50 // (no time update said for it)
    act(() => film().pause()) // a media key
    act(() => film().say())
    expect(seen().button).toBe('Play')
    key(' ')
    await say()
    expect(film().paused).toBe(false)
    expect(seen().button).toBe('Pause')
  })

  it('at its real end says Play', async () => {
    await open(Player, episode('a', { at: 1200 }))
    await comes(200)
    await plays(205)
    expect(page.ended).toBe(1)
    expect(seen().button).toBe('Play')
  })

  it('with an error said, shows Play, whatever is answered after it', async () => {
    await open(Player, episode('a', { at: 205, codec: 'ac3' }))
    server.quick = false
    key('ArrowRight') // (where that remux begins is asked for)
    await settle()
    server.status = 404
    act(() => film().fail(4))
    await say()
    expect(seen()).toMatchObject({ button: 'Play', spinner: false })
    expect(seen().error).not.toBeNull()
    await answer()
    expect(seen()).toMatchObject({ button: 'Play', spinner: false })
  })

  it('after an error that said the server could not be reached, stays paused if it was', async () => {
    await open(Player, episode('a', { at: 200 }))
    await comes()
    await plays(5)
    key(' ')
    await say()
    vi.stubGlobal('fetch', async (url: string) => {
      if (url === '/healthz') return { ok: true, status: 200, json: async () => ({ status: 'ok' }) }
      throw new TypeError('Failed to fetch')
    })
    for (let i = 0; i <= QUIET_TRIES; i++) {
      act(() => film().fail(film().readyState ? 2 : 4))
      await say()
      await wait(NO_ANSWER_WAIT_SEC * 1000)
    }
    expect(seen().error).toContain('reach the server')
    connection.failed()
    await act(async () => { await connection.check() })
    await settle()
    await say()
    await comes()
    expect(seen()).toMatchObject({ time: 205, error: null, button: 'Play' })
    expect(film().paused).toBe(true)
  })
})

// The file that plays is deleted or replaced on the server (audit of 2026-12-27). It was
// said that the video is no longer there, and that was the end of it, though a better copy
// of the same episode had just taken its place.
describe('the file goes while it plays', () => {
  const another = (o: { at?: number; size?: number; id?: string } = {}) => {
    const it = episode('a', { at: o.at })
    it.mediaSources![0] = { ...it.mediaSources![0], id: o.id ?? 'src-new', size: o.size ?? 2_000 }
    return it
  }
  /** The library has another file of it from the [nth] look on. */
  const comesAt = (nth: number, it = another()) => {
    let looks = 0
    page.onOtherFile = async () => {
      if (++looks < nth) return false
      gives(it)
      return true
    }
    return () => looks
  }
  const gone = async (status = 404, code = 'file_gone') => {
    server.status = status
    server.code = code
    act(() => film().fail(2))
    await say()
    await wait(10)
  }
  const opens = async () => {
    server.status = 200
    server.code = ''
    await say()
    await comes()
  }
  const playing = async (at = 600) => {
    await open(Player, episode('a', { at }))
    await comes()
    await plays(10)
  }

  it('goes on in the one that took its place, where it was', async () => {
    comesAt(1)
    await playing()
    await gone()
    expect(film().src).toContain('/v1/stream/src-new')
    await opens()
    expect(really()).toBe(610)
    expect(seen()).toMatchObject({ time: 610, button: 'Pause' })
    expect(seen().notes).toContain(IN_THE_NEW_FILE)
    expect(page.ended).toBe(0)
  })

  // Seen on a TV (2026-12-28): a dub was replaced by a file with both, whose first track is
  // the Japanese, and the choice of "track 1" was read as that; the settings ask for it too.
  it('goes on in the language it was in, whatever is saved by the old file\'s numbers', async () => {
    const sound = (index: number, language: string, title?: string) => ({ index, type: 'audio', codec: 'aac', language, title }) as const
    const dub = episode('a', { at: 600 })
    dub.userData!.audioIndex = 1
    dub.mediaSources![0] = { ...dub.mediaSources![0], size: 1_000, streams: [dub.mediaSources![0].streams![0], sound(1, 'eng', 'English Dub')] }
    const both = another()
    both.userData!.audioIndex = 1
    both.mediaSources![0].streams = [both.mediaSources![0].streams![0], sound(1, 'jpn'), sound(2, 'eng', 'Commentary'), sound(3, 'eng')]
    comesAt(1, both)
    await open(Player, dub)
    await comes()
    await plays(20)
    expect(server.saved.at(-1)).toMatchObject({ audio: 1, of: 'src-a 1000' })
    await gone()
    await wait(100)
    expect(film().src).toContain('/v1/sources/src-new/remux')
    expect(film().src).toContain('audio=3')
    await opens()
    await plays(20)
    expect(server.saved.at(-1)).toMatchObject({ audio: 3, of: 'src-new 2000' })
  })

  it('looks a while for it: an import takes the old one away first', async () => {
    const looks = comesAt(3)
    await playing()
    await gone()
    expect(looks()).toBe(1)
    expect(seen().notes).toContain(LOOKING_FOR_NEW_FILE)
    await wait(NEW_FILE_LOOKS_MS[1] + NEW_FILE_LOOKS_MS[2])
    await opens()
    expect(film().src).toContain('/v1/stream/src-new')
    expect(really()).toBe(610)
  })

  it('and says so when there is none, with nothing turning', async () => {
    const looks = comesAt(99)
    await playing()
    await gone()
    await wait(NEW_FILE_LOOKS_MS.reduce((a, b) => a + b) + 100)
    expect(looks()).toBe(NEW_FILE_LOOKS_MS.length)
    expect(host.querySelector('.player__error')?.textContent).toContain('no longer on the server')
    expect(host.querySelector('.player__error button')).toBeNull()
    expect(seen().notes).toBe('')
    expect(seen().spinner).toBe(false)
  })

  // The library reads a changed folder once it has been still for half a minute.
  it('goes on by itself when it comes after the final words', async () => {
    const looks = comesAt(NEW_FILE_LOOKS_MS.length + 5)
    await playing()
    await gone()
    await wait(NEW_FILE_LOOKS_MS.reduce((a, b) => a + b) + 100)
    expect(host.querySelector('.player__error')).not.toBeNull()
    await wait(25_100)
    await opens()
    expect(looks()).toBe(NEW_FILE_LOOKS_MS.length + 5)
    expect(host.querySelector('.player__error')).toBeNull()
    expect(film().src).toContain('/v1/stream/src-new')
    expect(really()).toBe(610)
    expect(seen().button).toBe('Pause')
  })

  it('and is not asked for for ever', async () => {
    const looks = comesAt(99)
    await playing()
    await gone()
    await wait(300_000)
    expect(looks()).toBe(NEW_FILE_LOOKS_MS.length + NEW_FILE_LATER_MS.length)
    expect(host.querySelector('.player__error')?.textContent).toContain('no longer on the server')
  })

  it('stays paused when it was, and in the last seconds where it was', async () => {
    comesAt(1)
    await playing(DURATION - 40)
    await plays(20)
    key(' ')
    await say()
    await gone()
    await opens()
    expect(really()).toBe(DURATION - 10)
    expect(seen()).toMatchObject({ time: DURATION - 10, button: 'Play' })
  })

  it('goes where the viewer goes meanwhile', async () => {
    comesAt(3)
    await playing()
    await gone()
    key('ArrowRight')
    await say()
    await gone()
    await wait(20_000)
    await opens()
    expect(really()).toBe(620)
  })

  it('leaves the next episode alone, chosen meanwhile', async () => {
    const looks = comesAt(4)
    await playing()
    await gone()
    server.status = 200
    await turnTo(episode('b', { at: 100 }))
    await say()
    await comes()
    const then = looks()
    await wait(20_000)
    expect(looks()).toBe(then)
    expect(film().src).toContain('/v1/stream/src-b')
    expect(really()).toBe(100)
    expect(seen().notes).toBe('')
  })

  it('another file under the same name is read anew: the token was for the old one', async () => {
    const looks = comesAt(1, another({ id: 'src-a', size: 3_000 }))
    await playing()
    const token = film().src.split('mt=')[1]
    await gone(403, 'file_replaced')
    expect(looks()).toBe(1)
    await opens()
    expect(film().src).toContain('/v1/stream/src-a')
    expect(film().src).not.toContain(token)
    expect(really()).toBe(610)
    expect(seen().notes).toContain(IN_THE_NEW_FILE)
  })

  it('and played with a new token while the library has not read it yet', async () => {
    comesAt(99)
    await playing()
    await gone(403, 'file_replaced')
    await opens()
    expect(film().src).toContain('/v1/stream/src-a?mt=tok2')
    expect(really()).toBe(610)
    expect(seen().notes).toBe('')
  })
})

// An episode that is over is not one somebody paused: the bar came up over its last picture
// and stood over the first seconds of the next one.
describe('the end of an episode', () => {
  const bar = () => !host.querySelector('.player')!.classList.contains('player--hidden')
  const says = (word: string) => !!host.querySelector(`button[aria-label="${word}"]`)

  it('goes on to the next one with nothing on the screen', async () => {
    page.onNext = () => undefined
    await open(Player, episode('a', { at: DURATION - 20 }))
    await comes(60)
    await plays(5)
    await wait(5000)
    expect(bar()).toBe(false)
    page.onEnded = () => { expect(bar()).toBe(false) }
    await plays(30)
    expect(page.ended).toBe(1)
    expect(bar()).toBe(false)
    expect(says('Pause')).toBe(true)
    await turnTo(episode('b'))
    expect(bar()).toBe(false)
    await comes()
    expect(bar()).toBe(false)
    expect(film().paused).toBe(false)
  })

  it('stops, and says so, when nothing follows or autoplay is off', async () => {
    for (const autoplay of [true, false]) {
      prefs.set({ autoplay })
      page.onNext = autoplay ? undefined : () => undefined
      await open(Player, episode('a', { at: DURATION - 20 }))
      await comes(60)
      await plays(5)
      await wait(5000)
      expect(bar()).toBe(false)
      await plays(30)
      expect(bar()).toBe(true)
      expect(says('Play')).toBe(true)
      await end()
      begin()
    }
  })
})
