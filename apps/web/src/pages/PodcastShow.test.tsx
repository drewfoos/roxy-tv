// @vitest-environment jsdom
// A podcast's page, and an episode's or a book's.
import { act } from 'react'
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import type { ListenShow } from '../api/listen'
import { CONFIRM_ARM_MS } from '../components/Form'
import { book, episode, FakeServer, MIN } from '../listen/fakeServer'
import { ListenBarHost } from '../listen/ListenBarHost'
import { listenPlayer } from '../listen/player'
import { all, at, named, one, open, press, setUp, settle, tearDown, type, words } from '../listen/testPage'
import { FakeAudio } from '../music/fakeAudio'
import { toast } from '../music/toast'

const SHOW: ListenShow = { id: 's1', title: 'A Show', author: 'Host', episodes: 3, following: false }
let server: FakeServer
beforeEach(() => {
  setUp()
  server = new FakeServer(episode('a'), episode('b'), episode('c'), book('k'))
  server.shows.set('s1', SHOW)
  server.episodes = [episode('a', { part: 'trailer' }), episode('b', { season: 2, number: '4' }), episode('c', { place: { positionMs: 10 * MIN, finished: true, heardAt: '2027-01-01T00:00:00Z' } })]
})
afterEach(tearDown)
const rows = () => all('.lep__title').map(words)
const asked = (part: string) => server.asked.filter((a) => a.url.includes(part))

describe("a podcast's page", () => {
  it('has its episodes, which one each is, and plays the latest (not a trailer)', async () => {
    await open('/podcasts/show/s1')
    expect(words(one('h1'))).toBe('A Show')
    expect(rows()).toEqual(['Episode a', 'Episode b', 'Episode c'])
    expect(all('.lep__facts').map(words)[1]).toContain('S2 E4')
    expect(words(all('.lep__facts')[2])).toContain('Played')
    await press(named('Play latest'))
    expect(listenPlayer.get().item?.id).toBe('b')
  })

  it('goes on with the one that was begun', async () => {
    server.episodes[1] = { ...server.episodes[1], place: { positionMs: MIN, heardAt: '2027-01-01T00:00:00Z' } }
    await open('/podcasts/show/s1')
    expect(named('Continue')).not.toBeNull()
  })

  it('is followed at a press; refused, the button is as it was and it is said', async () => {
    await open('/podcasts/show/s1')
    await press(named('Follow'))
    expect(named('Following')).not.toBeNull()
    expect(toast.text()).toBe('Following A Show')
    server.refuse.set('DELETE /v1/listen/shows/s1/follow', { status: 500, message: 'It broke.' })
    await press(named('Following'))
    expect(named('Following')).not.toBeNull()
    expect(toast.text()).toContain("wasn't unfollowed")
  })

  it('looks for an episode, leaves the played ones out, and turns the order around', async () => {
    await open('/podcasts/show/s1')
    await type(one('.lfind--small input'), 'episode b', 300)
    expect(rows()).toEqual(['Episode b'])
    await type(one('.lfind--small input'), 'nothing of it', 300)
    expect(one('.lshow')!.textContent).toContain('No episode called "nothing of it"')
    await press(named('Clear the search'))
    await press(named('Not played'))
    expect(rows()).toEqual(['Episode a', 'Episode b'])
    await press(named('Newest first'))
    expect(server.choices).toEqual({ oldestFirst: true })
    expect(rows()).toEqual(['Episode b', 'Episode a'])
  })

  it('its speed is chosen here, and what plays of it follows at once', async () => {
    await open('/podcasts/show/s1')
    await press(named('Play latest'))
    await press(named('Settings of this podcast'))
    await type(all('.lset select')[0], '1.5')
    expect(server.choices).toMatchObject({ speed: 1.5 })
    expect(FakeAudio.made.at(-1)!.playbackRate).toBe(1.5)
  })

  it('a speed chosen in the player a moment before something is chosen here stays', async () => {
    await open('/podcasts/show/s1')
    await press(named('Play latest'))
    act(() => listenPlayer.setSpeed(1.5))
    await press(named('Newest first'))
    expect(asked('/choices/').map((a) => a.body)).toEqual([{ speed: 1.5 }, { oldestFirst: true }])
    expect(listenPlayer.get().speed).toBe(1.5)
    expect(FakeAudio.made.at(-1)!.playbackRate).toBe(1.5)
  })

  it('says what is wrong with its feed, and keeps what is here', async () => {
    server.shows.set('s1', { ...SHOW, trouble: 'locked' })
    await open('/podcasts/show/s1')
    expect(words(one('.ltrouble'))).toContain("doesn't let Roxy in")
    expect(rows()).toHaveLength(3)
  })

  it('new ones found while it is looked at join the list', async () => {
    let go!: () => void
    server.hold.set('POST /v1/listen/shows/s1/refresh', new Promise<void>((r) => (go = r)))
    await open('/podcasts/show/s1')
    server.shows.set('s1', { ...SHOW, episodes: 4 })
    server.episodes = [episode('d'), ...server.episodes]
    await act(async () => go())
    await settle()
    expect(rows()[0]).toBe('Episode d')
    expect(words(one('.lshow__facts'))).toContain('4 episodes')
  })

  it('a long list comes fifty at a time, and one that failed is asked for again', async () => {
    server.episodes = Array.from({ length: 120 }, (_, i) => episode('n' + i))
    await open('/podcasts/show/s1')
    expect(rows()).toHaveLength(50)
    await press(named('Show more'))
    expect(rows()).toHaveLength(100)
    server.refuse.set('GET /v1/listen/shows/s1/episodes', { status: 500, message: 'It broke.' })
    await press(named('Show more'))
    expect(rows()).toHaveLength(100)
    server.refuse.clear()
    await press(one('.lshow__more button'))
    expect(rows()).toHaveLength(120)
    expect(one('.lshow__more')).toBeNull()
  })
})

describe("an episode's page", () => {
  it('has its chapters and its notes: a time in them goes there, and only a web address is a link', async () => {
    server.items.set('a', episode('a', { notes: [{ kind: 'p', spans: [{ text: 'See ' }, { text: '4:30', atMs: 270_000 }, { text: 'site', href: 'https://x.test/' }, { text: 'bad', href: 'javascript:alert(1)' }] }] }))
    await open('/podcasts/item/a')
    expect(all('.lnotes a').map((a) => a.getAttribute('href'))).toEqual(['https://x.test/'])
    await press(named('4:30'))
    expect(listenPlayer.progress().positionMs).toBe(270_000)
    expect(one('.lnow')).not.toBeNull()
    await press(all('.lchap button')[2])
    expect(listenPlayer.progress().positionMs).toBe(6 * MIN)
  })

  it('a book that was taken in can be taken out again, at a second press', async () => {
    server.items.set('k', book('k', { free: true }))
    await open('/podcasts/item/k')
    await press(named('Remove'))
    expect(asked('/v1/listen/books/')).toEqual([])
    await act(async () => void (await new Promise((r) => setTimeout(r, CONFIRM_ARM_MS + 20)))) // (not by the same press twice)
    await press(named('Press again to remove it'))
    expect(asked('/v1/listen/books/').map((a) => a.method)).toEqual(['DELETE'])
    expect(at()).toBe('/podcasts')
  })

  it("one's own book has no such button; one that is not there says so", async () => {
    await open('/podcasts/item/k')
    expect(named('Remove')).toBeNull()
  })

  it('that is not there says so', async () => {
    await open('/podcasts/item/zz')
    expect(one('.lp')!.textContent).toContain("This couldn't be loaded")
  })
})

describe('the bar', () => {
  it('is there while something is in the player, and its cross puts it away, which can be undone', async () => {
    await open('/podcasts/item/a', <ListenBarHost />)
    expect(one('.lbar')).toBeNull()
    await press(named('Play'))
    for (let i = 0; i < 100 && !one('.lbar'); i++) await settle()
    expect(words(one('.lbar .mbar__title'))).toBe('Episode a')
    expect(document.body.classList.contains('has-mbar')).toBe(true)
    await press(named('Stop and close the player'))
    expect(one('.lbar')).toBeNull()
    expect(document.body.classList.contains('has-mbar')).toBe(false)
    await press(toast.button())
    for (let i = 0; i < 100 && !one('.lbar'); i++) await settle()
    expect(words(one('.lbar .mbar__title'))).toBe('Episode a')
    expect(listenPlayer.get().playing).toBe(false)
  })

  it('says why it stopped, with Try again', async () => {
    await open('/podcasts/item/a', <ListenBarHost />)
    await press(named('Play'))
    for (let i = 0; i < 100 && !one('.lbar'); i++) await settle()
    server.refuse.set('HEAD /v1/listen/files/f-a', { status: 502, message: '' })
    await act(async () => FakeAudio.made.at(-1)!.fail())
    await settle()
    expect(words(one('.lbar [role=alert]'))).toContain('Try again')
    server.refuse.clear()
    await press(one('.lbar__again'))
    expect(listenPlayer.get()).toMatchObject({ playing: true, error: null })
    expect(one('.lbar [role=alert]')).toBeNull()
  })
})
