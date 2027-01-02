// @vitest-environment jsdom
// The podcasts' first page: what it opens with, what can be done on it, and what it says
// when something of it does not come.
import { act } from 'react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { ListenShow } from '../api/listen'
import { isAddress } from '../listen/Add'
import { book, episode, FakeServer, MIN } from '../listen/fakeServer'
import { listenPlayer } from '../listen/player'
import { all, at, named, one, open, press, setUp, settle, tearDown, type, words } from '../listen/testPage'
import { toast } from '../music/toast'
import { named as holds, opensWith } from './Podcasts'

const show = (id: string, over: Partial<ListenShow> = {}): ListenShow => ({ id, title: 'Show ' + id, author: 'Host ' + id, episodes: 12, following: true, ...over })
const left = (id: string, positionMs: number) => episode(id, { place: { positionMs, heardAt: '2027-01-01T10:00:00Z' } })

let server: FakeServer
beforeEach(() => {
  setUp()
  server = new FakeServer(left('a', 4 * MIN), episode('b'), episode('c'), episode('d'), book('k'))
  server.home = { continue: [left('a', 4 * MIN)], next: [episode('b'), episode('c')], new: [episode('d')], shows: [show('s1', { new: 3 }), show('s2', { trouble: 'away' })], books: [book('k')] }
})
afterEach(tearDown)
const titles = (of: string) => all(of + ' .lep__title').map(words)

describe('the page', () => {
  it('opens with what was heard last, and has what is new, what is next, the shows and the books', async () => {
    await open('/podcasts')
    expect(words(one('.lhero__title'))).toBe('Episode a')
    expect(words(one('.lhero__at'))).toBe('6 min left')
    expect(all('.lsection__title').map(words)).toEqual(['New episodes1', 'Up next2', 'Your podcasts2', 'Your audiobooks1'])
    expect(all('.ltile__new').map(words)).toEqual(['3'])
    expect(all('.ltile__sub').map(words)).toContain("Can't be read right now")
    expect(one('.lwelcome')).toBeNull()
  })

  it('what it opens with is the latest begun, else the next in line, else the newest; of the kind that is chosen', () => {
    const h = server.home
    expect(opensWith(h, '')?.item.id).toBe('a')
    expect(opensWith({ ...h, continue: [] }, '')).toMatchObject({ item: { id: 'b' }, says: 'Up next' })
    expect(opensWith({ ...h, continue: [], next: [] }, '')).toMatchObject({ item: { id: 'd' }, says: 'New' })
    expect(opensWith(h, 'books')).toBeNull()
    expect(opensWith({ ...h, continue: [left('a', 1), book('k')] }, 'books')?.item.id).toBe('k')
  })

  it('shows one kind at a press, and the address says which', async () => {
    await open('/podcasts')
    await press(named('Audiobooks'))
    expect(at()).toBe('/podcasts?c=books')
    expect(all('.lsection__title').map(words)).toEqual(['Your audiobooks1'])
    await press(all('.lkinds button')[1])
    expect(at()).toBe('/podcasts?c=podcasts')
    expect(all('.lsection__title').map(words)).toEqual(['New episodes1', 'Up next2', 'Your podcasts2'])
  })

  it('a server with nothing yet says what can be done', async () => {
    server.home = { continue: [], next: [], new: [], shows: [], books: [] }
    await open('/podcasts')
    expect(words(one('.lwelcome h2'))).toBe('Nothing here yet')
    expect(one('.lhero')).toBeNull()
  })

  it('that could not be loaded says so, and comes at Try again', async () => {
    server.refuse.set('GET /v1/listen', { status: 500, message: 'It broke.' })
    await open('/podcasts')
    expect(one('.lp')!.textContent).toContain("Your podcasts couldn't be loaded")
    server.refuse.clear()
    await press(named('Try again'))
    expect(words(one('.lhero__title'))).toBe('Episode a')
  })
})

describe('the line', () => {
  it('takes one in at a press, and lets it out again', async () => {
    await open('/podcasts')
    await press(named('Add Episode d to Up next'))
    expect(titles('.lrows--one')).toEqual(['Episode b', 'Episode c', 'Episode d'])
    expect(toast.text()).toBe('Added to Up next')
    await press(named('Take Episode d out of Up next'))
    expect(titles('.lrows--one')).toEqual(['Episode b', 'Episode c'])
  })

  it('one that could not be saved goes back to how it was, and is said', async () => {
    await open('/podcasts')
    server.refuse.set('DELETE /v1/listen/next/b', { status: 500, message: 'It broke.' })
    await press(all('.lrows--one .lep__more')[0])
    await press(named('Take out of Up next'))
    expect(titles('.lrows--one')).toEqual(['Episode b', 'Episode c'])
    expect(toast.text()).toContain('"Episode b" wasn\'t taken out of Up next')
  })

  it('is put in order with the keyboard too', async () => {
    await open('/podcasts')
    const handle = named('Move Episode b')!
    await act(async () => void handle.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowDown', bubbles: true, cancelable: true })))
    await settle()
    expect(titles('.lrows--one')).toEqual(['Episode c', 'Episode b'])
    expect(server.asked.find((a) => a.method === 'PUT' && a.url === '/v1/listen/next')?.body).toEqual({ ids: ['c', 'b'] })
  })
})

describe('marking', () => {
  it('as played can be taken back with the place it had', async () => {
    await open('/podcasts')
    await press(all('.lrows--one .lep__more')[0])
    await press(named('Mark as played'))
    expect(server.places().at(-1)).toMatchObject({ positionMs: 10 * MIN, finished: true })
    await press(toast.button())
    expect(server.count('DELETE', '/items/b/place')).toBe(1) // it had none
  })
})

describe('looking for one', () => {
  it('has what is here first, then what there is out there', async () => {
    server.found = { shows: [{ title: 'Show s1', feed: 'https://x.test/1', showId: 's1' }, { title: 'Another show', feed: 'https://x.test/2' }], books: [{ title: 'A free one', ref: 'r1' }] }
    await open('/podcasts')
    await type(one('.lfind input'), 'SHOW s', 400)
    expect(at()).toBe('/podcasts?q=SHOW+s')
    expect(all('.lsection__title').map(words)).toEqual(['Yours', 'Podcasts', 'Free audiobooks'])
    expect(all('.lsection')[1].textContent).not.toContain('Show s1') // (it is above already)
    await press(named('Follow Another show'))
    expect(server.asked.find((a) => a.method === 'POST' && a.url === '/v1/listen/shows')?.body).toEqual({ url: 'https://x.test/2', follow: true })
    expect(named('Following Another show')).not.toBeNull()
    await press(named('Clear the search'))
    expect(at()).toBe('/podcasts')
  })

  it('a place that did not answer says so, and the other is shown', async () => {
    server.found = { shows: [{ title: 'Another show', feed: 'https://x.test/2' }], books: [], booksError: "The free audiobooks' place isn't answering." }
    await open('/podcasts?q=another')
    expect(one('.lp')!.textContent).toContain("The free audiobooks' place isn't answering.")
    expect(named('Follow Another show')).not.toBeNull()
  })

  it('finds by any word, whatever its accents', () => {
    expect(holds('cafe noir', 'Café', 'Le Noir')).toBe(true)
    expect(holds('cafe blanc', 'Café', 'Le Noir')).toBe(false)
  })

  it('an address is added, not looked for', async () => {
    for (const a of ['https://x.test/feed', 'feed://x.test/a', 'x.test/feed.xml', 'feeds.x.test']) expect(isAddress(a), a).toBe(true)
    for (const a of ['the daily', 'S.T.O.P', '99% invisible', 'a/b testing']) expect(isAddress(a), a).toBe(false)
    await open('/podcasts?q=' + encodeURIComponent('https://x.test/feed'))
    expect(server.count('GET', '/v1/listen/find?')).toBe(0)
    await press(named('Add this podcast'))
    expect((one('[role=dialog] input') as HTMLInputElement).value).toBe('https://x.test/feed')
  })
})

describe('bringing them in', () => {
  const choose = async (label: string) => {
    await press(named('Add podcasts'))
    await press(named(label))
  }

  it('one by its address: what was typed stays when it fails, and it opens when it works', async () => {
    await open('/podcasts')
    await choose('Add by address')
    await type(one('[role=dialog] input'), ' https://x.test/feed ')
    server.refuse.set('POST /v1/listen/shows', { status: 422, message: "That isn't a podcast." })
    await act(async () => void one('[role=dialog] form')!.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true })))
    await settle()
    expect(words(one('[role=dialog] [role=alert]'))).not.toBe('')
    expect((one('[role=dialog] input') as HTMLInputElement).value).toBe(' https://x.test/feed ')
    server.refuse.clear()
    await act(async () => void one('[role=dialog] form')!.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true })))
    await settle()
    expect(server.asked.filter((a) => a.method === 'POST').at(-1)?.body).toEqual({ url: 'https://x.test/feed', follow: true })
    expect(one('[role=dialog]')).toBeNull()
    expect(at()).toBe('/podcasts/show/new')
  })

  it("those of another app: says how many came, which did not, and tries those again", async () => {
    await open('/podcasts')
    await choose('Bring from another app')
    server.list = [
      { title: 'One', url: 'https://x.test/1' },
      { title: 'Two', url: 'https://x.test/2' },
    ]
    server.refuse.set('POST /v1/listen/shows', { status: 502, message: "Its server isn't answering." })
    const input = one('[role=dialog] input[type=file]') as HTMLInputElement
    Object.defineProperty(input, 'files', { value: [new File(['<opml/>'], 'a.opml')] })
    await act(async () => void input.dispatchEvent(new Event('change', { bubbles: true })))
    await settle()
    expect(words(one('[role=status].ldialog__run'))).toBe('0 of 2 added.')
    expect(all('.ldialog__failed li').map(words).map((w) => w.slice(0, 3))).toEqual(['One', 'Two'])
    server.refuse.clear()
    await press(named('Try those again'))
    expect(words(one('[role=status].ldialog__run'))).toBe('2 of 2 added.')
    expect(named('Try those again')).toBeNull()
  })

  it('a file with none in it is said', async () => {
    await open('/podcasts')
    await choose('Bring from another app')
    const input = one('[role=dialog] input[type=file]') as HTMLInputElement
    Object.defineProperty(input, 'files', { value: [new File(['x'], 'a.opml')] })
    await act(async () => void input.dispatchEvent(new Event('change', { bubbles: true })))
    await settle()
    expect(words(one('[role=alert]'))).toBe('There are no podcasts in that file.')
  })
})

describe('playing from it', () => {
  it('a press plays, the next pauses, and its row says where it is', async () => {
    await open('/podcasts')
    const play = vi.spyOn(listenPlayer, 'play')
    await press(one('.lhero .lring'))
    expect(play).toHaveBeenCalledWith('a')
    expect(listenPlayer.get()).toMatchObject({ playing: true, item: { id: 'a' } })
    expect(one('.lhero .lring')!.getAttribute('aria-label')).toBe('Pause Episode a')
    await press(one('.lhero .lring'))
    expect(listenPlayer.get().playing).toBe(false)
  })
})
