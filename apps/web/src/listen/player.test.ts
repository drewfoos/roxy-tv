// @vitest-environment jsdom
// The player of podcasts and audiobooks: where it begins, where it is afterwards, and that
// a place is never lost (docs/api/listen.md, "A player's rules").
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { connection } from '../api/connection'
import { session } from '../api/session'
import { sound } from '../app/sound'
import { FakeAudio } from '../music/fakeAudio'
import { toast } from '../music/toast'
import { book, episode, FakeServer, MIN, SESSION } from './fakeServer'
import { readKept, writeKept } from './kept'
import { backAfter, FADE_MS, listenPlayer as player, resetListenForTests, restoreListen, SAY_EVERY_MS, STALL_MS, usualSpeed } from './player'

let server: FakeServer
const el = () => FakeAudio.made.at(-1)!
const settle = () => vi.advanceTimersByTimeAsync(0)
/** So long ago, as the server writes it. */
const ago = (ms: number) => new Date(Date.now() - ms).toISOString()
/** What the element says once it has read a file's beginning. */
const known = (seconds = 600) => {
  el().duration = seconds
  el().emit('loadedmetadata')
}
/** It plays on for so many seconds, the clock with it. */
async function plays(seconds: number, length = el().duration) {
  el().duration = length
  for (let i = 0; i < seconds; i++) {
    const sounds = !el().paused
    if (sounds) el().currentTime += player.get().speed
    await vi.advanceTimersByTimeAsync(1000)
    if (sounds) el().emit('timeupdate')
  }
}
const play = async (id: string, atMs?: number, seconds = 600) => {
  player.play(id, atMs)
  await settle()
  known(seconds)
  await settle()
}
const note = () => toast.text()

beforeEach(() => {
  vi.useFakeTimers({ now: new Date('2027-01-02T12:00:00Z') })
  FakeAudio.made = []
  FakeAudio.broken = false
  FakeAudio.late = false
  vi.stubGlobal('Audio', FakeAudio)
  localStorage.clear()
  sound.reset()
  connection.reset()
  server = new FakeServer(episode('a'), episode('b'), book('k'))
  resetListenForTests()
  document.querySelector('.mtoast')?.remove()
})
afterEach(() => {
  resetListenForTests()
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

describe('where it begins', () => {
  it('at its beginning, when it was never heard', async () => {
    await play('a')
    expect(el().src).toBe('/v1/listen/files/f-a')
    expect(el().currentTime).toBe(0)
    expect(player.get()).toMatchObject({ playing: true, waiting: false, opening: null, error: null })
    expect(player.progress()).toEqual({ positionMs: 0, lengthMs: 10 * MIN })
  })

  it('after the jingle, when the show is always begun there', async () => {
    server.items.set('a', episode('a', { choices: { skipStartMs: 45_000 } }))
    await play('a')
    expect(el().currentTime).toBe(45)
  })

  it('a little before where it was left: the longer ago, the more', async () => {
    for (const [since, back] of [
      [1000, 0],
      [5000, 800],
      [5 * MIN, 3000],
      [2 * 60 * MIN, 15_000],
      [48 * 60 * MIN, 30_000],
    ]) {
      expect(backAfter(since)).toBe(back)
      server.items.set('a', episode('a', { place: { positionMs: 4 * MIN, heardAt: ago(since) } }))
      await play('a')
      expect(el().currentTime, `${since} ms ago`).toBe((4 * MIN - back) / 1000)
      player.close()
      localStorage.clear()
      await settle()
    }
  })

  it('at its beginning again, when it was heard to its end', async () => {
    server.items.set('a', episode('a', { place: { positionMs: 10 * MIN, finished: true, heardAt: ago(MIN) } }))
    await play('a')
    expect(el().currentTime).toBe(0)
    expect(player.get().item?.place).toBeUndefined() // and it is not "heard" while it plays
  })

  it('at the moment asked for, wherever it was left', async () => {
    server.items.set('a', episode('a', { place: { positionMs: 4 * MIN, heardAt: ago(0) } }))
    await play('a', 90_000)
    expect(el().currentTime).toBe(90)
  })

  it('a book: in the file the place is in', async () => {
    server.items.set('k', book('k', { place: { positionMs: 7 * MIN, heardAt: ago(0) } }))
    await play('k', undefined, 300)
    expect(el().src).toBe('/v1/listen/files/f-k-1')
    expect(el().currentTime).toBe(120)
    expect(player.progress()).toEqual({ positionMs: 7 * MIN, lengthMs: 15 * MIN })
  })
})

describe('the place', () => {
  it('is told every ten seconds, at a pause, and as it was then', async () => {
    await play('a')
    await plays(25)
    expect(server.places().map((p) => [p.positionMs, p.state])).toEqual([
      [10_000, 'playing'],
      [20_000, 'playing'],
    ])
    player.pause()
    await settle()
    expect(server.places().at(-1)).toMatchObject({ positionMs: 25_000, state: 'paused', ofMs: 10 * MIN })
    expect(SAY_EVERY_MS).toBe(10_000)
  })

  it('goes with what stops it from outside: the headphones pulled out', async () => {
    await play('a')
    await plays(5)
    el().pause()
    await settle()
    expect(player.get().playing).toBe(false)
    expect(server.places().at(-1)).toMatchObject({ positionMs: 5000, state: 'paused' })
  })

  it('of the one before is told when another is played', async () => {
    await play('a')
    await plays(5)
    await play('b')
    const told = server.asked.filter((x) => x.method === 'PUT')
    expect(told[0]).toMatchObject({ url: '/v1/listen/items/a/place', body: { positionMs: 5000, state: 'stopped' } })
    expect(el().src).toBe('/v1/listen/files/f-b')
    expect(player.progress().positionMs).toBe(0)
  })

  it('is kept here while the server is away, and told when it is back', async () => {
    await play('a')
    await plays(3)
    server.away = true
    await plays(12)
    player.pause()
    await settle()
    expect(readKept('p')).toMatchObject({ id: 'a', positionMs: 15_000, told: false })
    server.away = false
    server.asked = []
    connection.failed()
    connection.answered()
    await settle()
    expect(server.places()).toEqual([{ positionMs: 15_000, ofMs: 10 * MIN, state: 'paused' }])
    expect(readKept('p')).toMatchObject({ told: true })
  })

  it('kept here is the one it goes on from after a reload, and the server hears how long ago it was', async () => {
    server.items.set('a', episode('a', { place: { positionMs: 1 * MIN, heardAt: ago(60 * MIN) } }))
    writeKept('p', { id: 'a', positionMs: 5 * MIN, at: Date.now() - 10 * MIN, told: false })
    await restoreListen()
    await settle()
    expect(player.get()).toMatchObject({ playing: false })
    expect(player.progress().positionMs).toBe(5 * MIN)
    expect(server.places()).toEqual([{ positionMs: 5 * MIN, ofMs: 10 * MIN, agoMs: 10 * MIN }])
    expect(FakeAudio.made.every((a) => !a.src)).toBe(true) // nothing is fetched before Play
  })

  it('from another device is the later one: a place kept here and told long ago gives way', async () => {
    server.items.set('a', episode('a', { place: { positionMs: 8 * MIN, heardAt: ago(1 * MIN) } }))
    writeKept('p', { id: 'a', positionMs: 5 * MIN, at: Date.now() - 10 * MIN, told: false })
    await restoreListen()
    expect(player.progress().positionMs).toBe(8 * MIN)
  })

  it('a refusal to save it is said once, not every ten seconds', async () => {
    await play('a')
    server.refuse.set('PUT /v1/listen/items/a/place', { status: 403, message: 'This profile may not.' })
    const show = vi.spyOn(toast, 'show')
    await plays(35)
    expect(show).toHaveBeenCalledTimes(1)
    expect(show.mock.calls[0][0]).toContain('isn\'t being saved')
    show.mockRestore()
  })

  it('what is left out at its end counts as its end', async () => {
    server.items.set('a', episode('a', { choices: { skipEndMs: 60_000 } }))
    await play('a', 535_000)
    await plays(6)
    expect(player.get().playing).toBe(false)
    expect(server.places().at(-1)).toMatchObject({ finished: true })
  })

  it('of what was marked as heard in a list is not said otherwise by the player', async () => {
    await play('a')
    await plays(5)
    server.asked = []
    player.marked('a')
    await settle()
    expect(player.get().item).toBeNull()
    expect(server.places()).toEqual([])
    expect(readKept('p')).toBeNull()
  })
})

describe('after a pause', () => {
  it('a long one begins a few seconds before, but never before where one went by hand', async () => {
    await play('a')
    await plays(120)
    player.pause()
    await vi.advanceTimersByTimeAsync(2 * MIN)
    player.toggle()
    await settle()
    expect(el().currentTime).toBe(117)
    player.pause()
    player.seek(5 * MIN)
    await vi.advanceTimersByTimeAsync(2 * MIN)
    player.toggle()
    await settle()
    expect(el().currentTime).toBe(300)
  })

  it('goes to where another device left it, says so, and can be put back', async () => {
    await play('a')
    await plays(60)
    player.pause()
    await settle()
    await vi.advanceTimersByTimeAsync(20 * MIN)
    server.items.set('a', episode('a', { place: { positionMs: 7 * MIN, heardAt: ago(MIN) } }))
    server.asked = []
    player.toggle()
    expect(el().paused).toBe(false) // it sounds at once; the question is asked beside it
    await settle()
    expect(el().currentTime).toBe(420)
    expect(note()).toContain('another device')
    expect(server.places().every((p) => p.positionMs >= 7 * MIN)).toBe(true) // the older place was never told meanwhile
    toast.button()!.click()
    expect(el().currentTime).toBe(57)
  })

  it('stays where it is when nobody else heard it', async () => {
    await play('a')
    await plays(60)
    player.pause()
    await settle()
    await vi.advanceTimersByTimeAsync(5 * MIN)
    player.toggle()
    await settle()
    expect(el().currentTime).toBe(57)
    expect(note()).toBeNull()
  })

  it('tells no place while the server is being asked, and the one it has then afterwards', async () => {
    await play('a')
    await plays(60)
    player.pause()
    await settle()
    await vi.advanceTimersByTimeAsync(5 * MIN)
    let go!: () => void
    server.hold.set('GET /v1/listen/items/a', new Promise<void>((r) => (go = r)))
    server.asked = []
    player.toggle()
    await plays(15)
    expect(server.places()).toEqual([])
    go()
    await settle()
    expect(server.places().map((p) => p.positionMs)).toEqual([72_000])
  })

  it('moved by hand while the server is being asked stays there', async () => {
    await play('a')
    await plays(60)
    player.pause()
    await settle()
    await vi.advanceTimersByTimeAsync(5 * MIN)
    server.items.set('a', episode('a', { place: { positionMs: 7 * MIN, heardAt: ago(0) } }))
    let go!: () => void
    server.hold.set('GET /v1/listen/items/a', new Promise<void>((r) => (go = r)))
    player.toggle()
    player.seek(3 * MIN)
    go()
    await settle()
    expect(el().currentTime).toBe(180)
  })
})

describe('moving in it', () => {
  it('ten back, thirty on, and never past either end', async () => {
    await play('a', 60_000)
    player.skip(30_000)
    expect(el().currentTime).toBe(90)
    player.skip(-10_000)
    expect(el().currentTime).toBe(80)
    player.skip(-10 * MIN)
    expect(el().currentTime).toBe(0)
    player.skip(60 * MIN)
    expect(el().currentTime).toBeLessThan(600)
  })

  it('a chapter back is this one\'s beginning, and before its first seconds are over the one before', async () => {
    await play('a', 4 * MIN)
    player.chapter(-1)
    expect(el().currentTime).toBe(180)
    player.chapter(-1)
    expect(el().currentTime).toBe(0)
    player.chapter(1)
    player.chapter(1)
    expect(el().currentTime).toBe(360)
    player.chapter(1)
    expect(el().currentTime).toBe(360) // there is no other after it
  })

  it('a book goes from file to file, by hand and by itself', async () => {
    await play('k', undefined, 300)
    player.seek(11 * MIN)
    known(300)
    expect(el().src).toBe('/v1/listen/files/f-k-2')
    expect(el().currentTime).toBe(60)
    expect(el().paused).toBe(false)
    player.seek(4 * MIN)
    known(300)
    expect(el().src).toBe('/v1/listen/files/f-k-0')
    el().finish()
    await settle()
    expect(el().src).toBe('/v1/listen/files/f-k-1')
    expect(el().paused).toBe(false)
    expect(player.progress().positionMs).toBe(5 * MIN)
    expect(server.places().some((p) => p.finished)).toBe(false)
  })

  it('while paused it stays paused', async () => {
    await play('a')
    player.pause()
    player.seek(2 * MIN)
    expect(el().paused).toBe(true)
    expect(player.progress().positionMs).toBe(2 * MIN)
  })
})

describe('at its end', () => {
  it('is heard, and the next in line plays', async () => {
    server.home.next = [episode('b')]
    await play('a', 590_000)
    el().finish()
    await settle()
    known()
    expect(server.asked.find((x) => x.url === '/v1/listen/items/a/place')?.body).toMatchObject({ finished: true, positionMs: 10 * MIN })
    expect(player.get()).toMatchObject({ playing: true, item: { id: 'b' } })
    expect(el().src).toBe('/v1/listen/files/f-b')
  })

  it('stops when nothing is in line, and begins anew at the next press', async () => {
    await play('a', 590_000)
    el().finish()
    await settle()
    expect(player.get().playing).toBe(false)
    expect(player.progress().positionMs).toBe(10 * MIN)
    // The page closed here says nothing more of it: "paused at its end" is not "heard".
    const told = server.places().length
    window.dispatchEvent(new Event('pagehide'))
    await settle()
    expect(server.places()).toHaveLength(told)
    expect(player.progress().positionMs).toBe(10 * MIN)
    player.toggle()
    await settle()
    known()
    expect(el().currentTime).toBe(0)
    expect(player.get().playing).toBe(true)
  })

  it('says it when the next one could not be asked for', async () => {
    await play('a', 590_000)
    server.refuse.set('GET /v1/listen', { status: 500, message: 'no' })
    el().finish()
    await settle()
    expect(player.get().error).toContain("couldn't be started")
  })
})

describe('the sleep timer', () => {
  it('gets quieter in its last seconds, stops it, and the next press is as loud as before', async () => {
    await play('a')
    player.setSleep({ kind: 'time', until: Date.now() + MIN })
    await plays(45)
    expect(el().volume).toBe(1)
    await plays(10)
    expect(el().volume).toBeLessThan(0.6)
    expect(FADE_MS).toBe(10_000)
    await plays(6)
    expect(player.get()).toMatchObject({ playing: false, sleep: null })
    expect(el().volume).toBe(1)
    expect(note()).toContain('sleep timer')
  })

  it('at the end of the chapter', async () => {
    await play('a', 175_000)
    player.setSleep({ kind: 'chapter' })
    await plays(7)
    expect(player.get()).toMatchObject({ playing: false, sleep: null })
    expect(el().currentTime).toBe(180)
  })

  it('at the end of the chapter: going on to another by hand is not its end', async () => {
    await play('a', 60_000)
    player.setSleep({ kind: 'chapter' })
    player.chapter(1)
    await plays(3)
    player.seek(8 * MIN)
    await plays(3)
    expect(player.get()).toMatchObject({ playing: true, sleep: { kind: 'chapter' } })
  })

  it('at its end: the next in line does not play', async () => {
    server.home.next = [episode('b')]
    await play('a', 590_000)
    player.setSleep({ kind: 'end' })
    el().finish()
    await settle()
    expect(player.get()).toMatchObject({ playing: false, item: { id: 'a' }, sleep: null })
  })
})

describe('the speed', () => {
  it('is the show\'s own: kept for it, and the usual one stays', async () => {
    await play('a')
    player.setSpeed(1.5)
    expect(el().playbackRate).toBe(1.5)
    player.setSpeed(1.6)
    await vi.advanceTimersByTimeAsync(700)
    expect(server.asked.filter((x) => x.method === 'PATCH')).toEqual([{ method: 'PATCH', url: '/v1/listen/choices/s1', body: { speed: 1.6 } }]) // once, at the last of it
    expect(usualSpeed()).toBe(1)
    await play('k')
    expect(el().playbackRate).toBe(1)
  })

  it('waits for the last press, not for the first', async () => {
    await play('a')
    for (const v of [1.3, 1.4, 1.5]) {
      player.setSpeed(v)
      await vi.advanceTimersByTimeAsync(400)
    }
    expect(server.count('PATCH', '/choices/')).toBe(0)
    await vi.advanceTimersByTimeAsync(300)
    expect(server.told('PATCH').map((x) => x.body)).toEqual([{ speed: 1.5 }])
  })

  it('chosen just before the profile is switched is saved for the one who chose it', async () => {
    await play('a')
    player.setSpeed(1.5)
    session.set({ ...SESSION, profileId: 'q', profileName: 'Bo' })
    await vi.advanceTimersByTimeAsync(700)
    expect(server.told('PATCH')).toEqual([{ url: '/v1/listen/choices/s1', body: { speed: 1.5 }, profile: 'p' }])
  })

  it('chosen just before signing out is nobody\'s any more, and no failure is said', async () => {
    await play('a')
    player.setSpeed(1.5)
    session.set(null)
    await vi.advanceTimersByTimeAsync(700)
    expect(server.count('PATCH', '/choices/')).toBe(0)
    expect(note()).toBeNull()
  })

  it('of one show is not lost when another one\'s is chosen right after it', async () => {
    await play('a')
    player.setSpeed(1.5)
    await play('k')
    player.setSpeed(2)
    await vi.advanceTimersByTimeAsync(700)
    expect(server.told('PATCH')).toEqual([
      { url: '/v1/listen/choices/s1', body: { speed: 1.5 }, profile: 'p' },
      { url: '/v1/listen/choices/k', body: { speed: 2 }, profile: 'p' },
    ])
  })

  it('chosen just before another episode of the show is played is that one\'s too', async () => {
    await play('a')
    player.setSpeed(1.5)
    player.play('b')
    await settle()
    known()
    await settle()
    expect(player.get()).toMatchObject({ item: { id: 'b' }, speed: 1.5 })
    expect(el().playbackRate).toBe(1.5)
  })

  it('still on its way, it is the next episode\'s too, which does not wait for it', async () => {
    let go!: () => void
    server.hold.set('PATCH /v1/listen/choices/s1', new Promise<void>((r) => (go = r)))
    await play('a')
    player.setSpeed(1.5)
    await vi.advanceTimersByTimeAsync(5000) // (sent, and not answered for)
    expect(server.count('PATCH', '/choices/')).toBe(1)
    await play('b')
    expect(player.get()).toMatchObject({ item: { id: 'b', choices: { speed: 1.5 } }, playing: true, speed: 1.5 })
    expect(el().playbackRate).toBe(1.5)
    go()
    await settle()
    expect(player.get().speed).toBe(1.5)
    // Another show is heard as it was chosen for that one.
    await play('k')
    expect(player.get().speed).toBe(1)
  })

  it('an answer made before the speed was saved, and come after it, does not bring the old one back', async () => {
    let saved!: () => void
    let come!: () => void
    server.hold.set('PATCH /v1/listen/choices/s1', new Promise<void>((r) => (saved = r)))
    server.hold.set('GET /v1/listen/items/b', new Promise<void>((r) => (come = r)))
    await play('a')
    player.setSpeed(1.5)
    await vi.advanceTimersByTimeAsync(700)
    player.play('b')
    saved()
    await settle()
    server.chosen.clear() // (what the server had when it made the answer)
    come()
    await settle()
    known()
    await settle()
    expect(player.get()).toMatchObject({ item: { id: 'b' }, speed: 1.5 })
  })

  it('chosen while the server is asked for the place after a pause, it stays', async () => {
    await play('a')
    await plays(5)
    player.pause()
    await vi.advanceTimersByTimeAsync(60_000)
    let come!: () => void
    server.hold.set('GET /v1/listen/items/a', new Promise<void>((r) => (come = r)))
    player.toggle()
    player.setSpeed(1.5)
    come()
    await settle()
    expect(player.get()).toMatchObject({ speed: 1.5, item: { choices: { speed: 1.5 } } })
  })

  it('not saved, it is said, and the next episode is as the server has it', async () => {
    server.refuse.set('PATCH /v1/listen/choices/s1', { status: 500, message: 'It broke.' })
    await play('a')
    player.setSpeed(1.5)
    await vi.advanceTimersByTimeAsync(700)
    expect(note()).toContain("The speed wasn't saved.")
    await play('b')
    expect(player.get().speed).toBe(1)
  })

  it('once saved, what another device chooses after it counts', async () => {
    await play('a')
    player.setSpeed(1.5)
    await vi.advanceTimersByTimeAsync(700)
    expect(server.chosen.get('s1')).toMatchObject({ speed: 1.5 })
    server.chosen.set('s1', { ...server.chosen.get('s1')!, speed: 2 })
    await play('b')
    expect(player.get().speed).toBe(2)
  })

  it('the answer to an earlier choice does not let go of a later one that waits', async () => {
    let go!: () => void
    server.hold.set('PATCH /v1/listen/choices/s1', new Promise<void>((r) => (go = r)))
    await play('a')
    player.setSpeed(1.5)
    await vi.advanceTimersByTimeAsync(700)
    player.setSpeed(1.6)
    go()
    await settle()
    expect(server.told('PATCH').map((x) => x.body)).toEqual([{ speed: 1.5 }])
    await play('b')
    expect(player.get()).toMatchObject({ item: { id: 'b' }, speed: 1.6 })
  })

  it('chosen just before the page is closed is saved', async () => {
    await play('a')
    player.setSpeed(1.5)
    window.dispatchEvent(new Event('pagehide'))
    expect(server.told('PATCH')).toEqual([{ url: '/v1/listen/choices/s1', body: { speed: 1.5 }, profile: 'p' }])
    await vi.advanceTimersByTimeAsync(700)
    expect(server.count('PATCH', '/choices/')).toBe(1)
  })

  it('goes out in the order it was chosen, one after the other', async () => {
    let go!: () => void
    server.hold.set('PATCH /v1/listen/choices/s1', new Promise<void>((r) => (go = r)))
    await play('a')
    player.setSpeed(1.5)
    await vi.advanceTimersByTimeAsync(700)
    player.setSpeed(1.6)
    await vi.advanceTimersByTimeAsync(700)
    expect(server.told('PATCH').map((x) => x.body)).toEqual([{ speed: 1.5 }])
    go()
    await settle()
    expect(server.told('PATCH').map((x) => x.body)).toEqual([{ speed: 1.5 }, { speed: 1.6 }])
  })

  it('a show without one is heard at the usual one', async () => {
    player.setUsualSpeed(1.2)
    await play('a')
    expect(el().playbackRate).toBe(1.2)
  })
})

describe('when it will not play', () => {
  const head = (status: number, message = '') => server.refuse.set('HEAD /v1/listen/files/f-a', { status, message })

  it('is tried again by itself where nothing is wrong with the file', async () => {
    await play('a')
    await plays(30)
    const loads = el().loads
    el().fail()
    await settle()
    expect(el().loads).toBe(loads + 1)
    known()
    expect(el().currentTime).toBe(30)
    expect(player.get()).toMatchObject({ playing: true, error: null })
  })

  it('at the same spot again and again is given up, with the place kept', async () => {
    await play('a')
    await plays(30)
    for (let i = 0; i < 3; i++) {
      el().fail()
      await settle()
      known()
      if (i < 2) await plays(1) // (it sounds for a moment each time)
    }
    expect(player.get().playing).toBe(false)
    expect(player.get().error).toBeTruthy()
    expect(player.progress().positionMs).toBe(32_000)
    // (The element has lost its place by now: that is not where it is.)
    el().currentTime = 0
    window.dispatchEvent(new Event('pagehide'))
    await settle()
    expect(server.places().at(-1)).toMatchObject({ positionMs: 32_000 })
    // And Try again goes on from there.
    player.toggle()
    await settle()
    known()
    expect(player.get()).toMatchObject({ playing: true, error: null })
    expect(el().currentTime).toBeGreaterThan(25)
  })

  it('says what the server says of it', async () => {
    await play('a')
    head(502)
    el().fail()
    await settle()
    expect(player.get()).toMatchObject({ playing: false, waiting: false })
    expect(player.get().error).toBeTruthy()
  })

  it('the server away: says so, and goes on by itself when it is back', async () => {
    await play('a')
    await plays(30)
    server.away = true
    el().fail()
    await settle()
    expect(player.get().playing).toBe(false)
    expect(player.get().error).toContain('goes on when the server is back')
    server.away = false
    connection.answered()
    await settle()
    known()
    expect(player.get()).toMatchObject({ playing: true, error: null })
  })

  it('no sound for half a minute is looked into, and not waited for without end', async () => {
    await play('a')
    FakeAudio.broken = true
    el().emit('waiting')
    for (let i = 0; i < 4; i++) await vi.advanceTimersByTimeAsync(STALL_MS + 100)
    expect(player.get()).toMatchObject({ playing: false, waiting: false })
    expect(player.get().error).toContain("isn't coming through")
  })

  it('a browser that wants a press first says that', async () => {
    server.items.set('a', episode('a'))
    player.play('a')
    el().refuse = 'NotAllowedError'
    await settle()
    expect(player.get()).toMatchObject({ playing: false })
    expect(player.get().error).toContain('press Play')
  })

  it('an item that is gone is said, and nothing hangs', async () => {
    player.play('zz')
    expect(player.get().opening).toBe('zz')
    await settle()
    expect(player.get()).toMatchObject({ opening: null, item: null })
    expect(note()).toBeTruthy()
  })

  it('kept here and gone from the server: forgotten without a word', async () => {
    writeKept('p', { id: 'zz', positionMs: 5, at: 1, told: true })
    await restoreListen()
    expect(readKept('p')).toBeNull()
    expect(note()).toBeNull()
  })
})

describe('closing the page', () => {
  it('tells where it is with a last word that outlives it', async () => {
    await play('a')
    await plays(4)
    window.dispatchEvent(new Event('pagehide'))
    await settle()
    expect(server.places().at(-1)).toMatchObject({ positionMs: 4000, state: 'paused' })
  })
})

describe('putting it away', () => {
  it('keeps the place, and can be taken back', async () => {
    await play('a')
    await plays(20)
    const back = player.close()
    await settle()
    expect(player.get().item).toBeNull()
    expect(el().src).toBe('')
    expect(server.places().at(-1)).toMatchObject({ positionMs: 20_000, state: 'stopped' })
    expect(readKept('p')).toBeNull()
    back()
    await settle()
    expect(player.get()).toMatchObject({ playing: false, item: { id: 'a' } })
    expect(player.progress().positionMs).toBe(20_000)
  })

  it('a place that waits for its turn is told for the one who heard it, whoever is there by then', async () => {
    let go!: () => void
    await play('a')
    server.hold.set('PUT /v1/listen/items/a/place', new Promise<void>((r) => (go = r)))
    await plays(12) // (told, and not answered yet)
    player.pause() // (so this one waits)
    session.set({ ...SESSION, profileId: 'q', profileName: 'Bo' })
    go()
    await settle()
    expect(server.told('PUT').map((x) => [x.body?.state, x.profile])).toEqual([
      ['playing', 'p'],
      ['paused', 'p'],
    ])
  })

  it('another profile does not go on with it', async () => {
    await play('a')
    session.set({ ...SESSION, profileId: 'q', profileName: 'Bo' })
    expect(player.get().item).toBeNull()
    expect(el().paused).toBe(true)
    // ... and what was asked for by the one before does not come to it.
    session.set(SESSION)
    player.play('a')
    session.set({ ...SESSION, profileId: 'q' })
    await settle()
    expect(player.get()).toMatchObject({ item: null, playing: false })
  })
})

describe('two presses', () => {
  it('the last one is what plays, whichever answer comes first', async () => {
    let go!: () => void
    server.hold.set('GET /v1/listen/items/a', new Promise<void>((r) => (go = r)))
    player.play('a')
    player.play('b')
    await settle()
    known()
    go()
    await settle()
    expect(player.get().item?.id).toBe('b')
    expect(el().src).toBe('/v1/listen/files/f-b')
  })

  it('the one that plays, pressed again while another is on its way, plays on', async () => {
    for (const answers of [true, false]) {
      await play('a')
      let go!: () => void
      server.hold.set('GET /v1/listen/items/b', new Promise<void>((r) => (go = r)))
      if (!answers) server.refuse.set('GET /v1/listen/items/b', { status: 404, message: "It isn't here any more." })
      player.play('b')
      await settle()
      expect(player.get().opening).toBe('b')
      player.play('a', 3 * MIN)
      expect(player.get().opening).toBeNull()
      go()
      await settle()
      expect(player.get()).toMatchObject({ playing: true, item: { id: 'a' }, opening: null })
      expect(el().src).toBe('/v1/listen/files/f-a')
      expect(el().currentTime).toBe(180)
      expect(note()).toBeNull() // (and nobody is told of what became of the other)
    }
  })

  it('there and back and there again: the last one plays', async () => {
    await play('a')
    let go!: () => void
    server.hold.set('GET /v1/listen/items/b', new Promise<void>((r) => (go = r)))
    player.play('b')
    player.play('a')
    player.play('b')
    go()
    await settle()
    known()
    await settle()
    expect(player.get()).toMatchObject({ playing: true, item: { id: 'b' }, opening: null })
  })

  it('pressed twice for two moments of it, it begins at the second', async () => {
    let go!: () => void
    server.hold.set('GET /v1/listen/items/a', new Promise<void>((r) => (go = r)))
    player.play('a')
    player.play('a', 3 * MIN)
    go()
    await settle()
    known()
    await settle()
    expect(el().currentTime).toBe(180)
  })

  it('what was asked for plays, also when the one before ends meanwhile', async () => {
    server.items.set('c', episode('c'))
    server.home.next = [episode('c')]
    await play('a')
    let go!: () => void
    server.hold.set('GET /v1/listen/items/b', new Promise<void>((r) => (go = r)))
    player.play('b')
    await settle()
    el().finish()
    await settle()
    expect(server.places().at(-1)).toMatchObject({ finished: true })
    expect(player.get()).toMatchObject({ playing: false, opening: 'b' })
    go()
    await settle()
    known()
    await settle()
    expect(player.get()).toMatchObject({ playing: true, item: { id: 'b' }, opening: null })
  })
})

describe('before the server has measured it', () => {
  it('a speed chosen meanwhile stays when it has', async () => {
    server.hold.set('PATCH /v1/listen/choices/s1', new Promise<void>(() => undefined))
    server.items.set('a', episode('a', { measured: false, chapters: [] }))
    await play('a')
    player.setSpeed(1.5)
    server.items.set('a', episode('a'))
    await vi.advanceTimersByTimeAsync(5000)
    expect(player.get()).toMatchObject({ speed: 1.5, item: { measured: true, choices: { speed: 1.5 } } })
  })

  it('takes the chapters and the length when they are known, without a stop', async () => {
    server.items.set('a', episode('a', { measured: false, chapters: [], lengthMs: 9 * MIN }))
    await play('a')
    expect(player.get().item?.chapters).toEqual([])
    const loads = el().loads
    server.items.set('a', episode('a'))
    await vi.advanceTimersByTimeAsync(2000)
    expect(player.get().item).toMatchObject({ measured: true, lengthMs: 10 * MIN })
    expect(player.get().item?.chapters).toHaveLength(3)
    expect(player.get().playing).toBe(true)
    expect(el().loads).toBe(loads)
  })
})
