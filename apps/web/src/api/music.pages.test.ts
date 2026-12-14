// Lists read in pages: how many requests, from where, and what happens when the library
// changes between two of them.
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { music, PAGE, wholeList, type MusicTrack } from './music'
import { session } from './session'

const numbers = (n: number, from = 0) => Array.from({ length: n }, (_, i) => from + i)

describe('a whole list, read in pages', () => {
  /** A list of `total` numbers given `size` at a time; `versions` is what each request in turn says the library's version is. */
  const pager = (total: number, size: number, versions: number[] = []) => {
    const asked: number[] = []
    const page = async (offset: number) => {
      asked.push(offset)
      return { rows: numbers(total).slice(offset, offset + size), total, version: versions[asked.length - 1] ?? versions.at(-1) }
    }
    return { asked, page }
  }

  it('asks for page after page until the total is in', async () => {
    const p = pager(5, 2)
    expect(await wholeList(p.page)).toEqual([0, 1, 2, 3, 4])
    expect(p.asked).toEqual([0, 2, 4])
  })

  it('asks once for a list that fits in a page, and once for an empty one', async () => {
    const one = pager(2, 10)
    expect(await wholeList(one.page)).toEqual([0, 1])
    expect(one.asked).toEqual([0])
    const none = pager(0, 10)
    expect(await wholeList(none.page)).toEqual([])
    expect(none.asked).toEqual([0])
  })

  it('stops at a page that comes empty, whatever the total said', async () => {
    const asked: number[] = []
    const got = await wholeList(async (offset) => {
      asked.push(offset)
      return { rows: offset === 0 ? [1, 2] : [], total: 9, version: 1 }
    })
    expect(got).toEqual([1, 2])
    expect(asked).toEqual([0, 2])
  })

  it('starts over when the library changed between two pages', async () => {
    // First read: page one of version 1, page two of version 2. Second read: all of version 2.
    const p = pager(4, 2, [1, 2, 2, 2])
    expect(await wholeList(p.page)).toEqual([0, 1, 2, 3])
    expect(p.asked).toEqual([0, 2, 0, 2])
  })

  it('takes the list as it comes when the library keeps changing', async () => {
    // Every request another version: two fresh starts, then the third read is taken whole.
    const p = pager(4, 2, [1, 2, 3, 4, 5, 6, 7, 8])
    expect(await wholeList(p.page)).toEqual([0, 1, 2, 3])
    expect(p.asked).toEqual([0, 2, 0, 2, 0, 2])
  })

  it('reads on from a server that states no version', async () => {
    const asked: number[] = []
    const got = await wholeList(async (offset) => {
      asked.push(offset)
      return { rows: numbers(3).slice(offset, offset + 2), total: 3 }
    })
    expect(got).toEqual([0, 1, 2])
    expect(asked).toEqual([0, 2])
  })
})

describe('the lists of the library, whole', () => {
  let asked: string[]
  const song = (i: number) => ({ id: 's' + i, title: 'Song ' + i }) as unknown as MusicTrack
  /** How many songs, albums and artists the stand-in server holds, and how many songs come with an artist's or an album's page. */
  let held: { songs: number; albums: number; artists: number; onPage: number }
  /** What the stand-in says of the library with each answer (nothing: version 7, and no shape). */
  let counters: () => { version: number; shape?: number }

  beforeEach(() => {
    asked = []
    held = { songs: 0, albums: 0, artists: 0, onPage: 3 }
    counters = () => ({ version: 7 })
    session.set({ token: 't', userId: 'u', userName: 'n', isAdmin: false, profileId: 'p', profileName: 'P', profileHasAvatar: false, profileAvatarKey: '' })
    vi.stubGlobal(
      'fetch',
      vi.fn((url: string) => {
        asked.push(url)
        const [path, query] = url.split('?')
        const p = new URLSearchParams(query ?? '')
        const limit = Number(p.get('limit') ?? 1000)
        const offset = Number(p.get('offset') ?? 0)
        const slice = (n: number) => numbers(n).slice(offset, offset + limit)
        let body: unknown = {}
        if (path === '/v1/music/tracks') body = { tracks: slice(held.songs).map(song), total: held.songs, ...counters() }
        else if (path === '/v1/music/albums') body = { albums: slice(held.albums).map((i) => ({ id: 'al' + i })), total: held.albums, ...counters() }
        else if (path === '/v1/music/artists') body = { artists: slice(held.artists).map((i) => ({ id: 'ar' + i })), total: held.artists, ...counters() }
        else if (path === '/v1/music/artists/x') body = { artist: { id: 'x', trackCount: held.songs }, tracks: numbers(held.onPage).map(song), albums: [] }
        else if (path === '/v1/music/albums/y') body = { album: { id: 'y', trackCount: held.songs }, tracks: numbers(held.onPage).map(song) }
        return Promise.resolve(new Response(JSON.stringify(body), { status: 200, headers: { 'Content-Type': 'application/json' } }))
      }),
    )
  })
  afterEach(() => vi.unstubAllGlobals())

  const queries = (path: string) => asked.filter((u) => u.split('?')[0] === path).map((u) => Object.fromEntries(new URLSearchParams(u.split('?')[1] ?? '')))

  it('songs, albums and artists are each read a page at a time, with what was asked for kept on every page', async () => {
    held = { songs: 2300, albums: 1001, artists: 1000, onPage: 0 }
    expect((await music.allTracks({ sort: 'year', dir: 'asc', genre: 'Rock' })).length).toBe(2300)
    expect(queries('/v1/music/tracks')).toEqual([0, 1000, 2000].map((offset) => ({ sort: 'year', dir: 'asc', genre: 'Rock', limit: String(PAGE), offset: String(offset) })))
    expect((await music.allAlbums({ sort: 'plays' })).length).toBe(1001)
    expect(queries('/v1/music/albums').map((q) => q.offset)).toEqual(['0', '1000'])
    expect(queries('/v1/music/albums').every((q) => q.sort === 'plays' && q.limit === '1000')).toBe(true)
    expect((await music.allArtists()).length).toBe(1000)
    expect(queries('/v1/music/artists')).toEqual([{ limit: '1000', offset: '0' }])
  })

  it('a library that is being measured (its version moving with every answer, its shape still) is read once', async () => {
    held = { songs: 2300, albums: 2300, artists: 2300, onPage: 0 }
    let version = 100
    counters = () => ({ version: ++version, shape: 40 })
    expect((await music.allTracks()).length).toBe(2300)
    expect((await music.allAlbums()).length).toBe(2300)
    expect((await music.allArtists()).length).toBe(2300)
    for (const path of ['/v1/music/tracks', '/v1/music/albums', '/v1/music/artists']) expect(queries(path).map((q) => q.offset)).toEqual(['0', '1000', '2000'])
    // Its shape moving is what starts a read over.
    asked = []
    let shape = 40
    counters = () => ({ version: 100, shape: ++shape })
    expect((await music.allTracks()).length).toBe(2300)
    expect(queries('/v1/music/tracks').length).toBeGreaterThan(3)
  })

  it("an artist's page that came with fewer songs than a page holds is all of them", async () => {
    held = { songs: 3, albums: 0, artists: 0, onPage: 3 }
    expect((await music.artist('x')).tracks.length).toBe(3)
    expect((await music.album('y')).tracks.length).toBe(3)
    expect(queries('/v1/music/tracks')).toEqual([])
  })

  it("an artist's or an album's page that came with a full page of songs reads the rest", async () => {
    held = { songs: 1200, albums: 0, artists: 0, onPage: PAGE }
    expect((await music.artist('x')).tracks.length).toBe(1200)
    expect(queries('/v1/music/tracks')).toEqual([0, 1000].map((offset) => ({ artist: 'x', sort: 'plays', limit: '1000', offset: String(offset) })))
    asked = []
    expect((await music.album('y')).tracks.length).toBe(1200)
    expect(queries('/v1/music/tracks')).toEqual([0, 1000].map((offset) => ({ album: 'y', sort: 'album', limit: '1000', offset: String(offset) })))
  })
})

// Found by an audit (2026-12-13).
describe('a whole list read in pages, at its last try', () => {
  it('has a row once, also when the library moved and a row slid onto the next page', async () => {
    // Every read finds the library moved (it is being read from disk): after two fresh
    // starts the list is taken as it comes, with "b" on two pages.
    let version = 0
    const pages: Record<number, string[]> = { 0: ['a', 'b'], 2: ['b', 'c'] }
    const got = await wholeList(
      async (offset) => ({ rows: (pages[offset] ?? []).map((id) => ({ id })), total: 4, version: ++version }),
      (r) => r.id,
    )
    expect(got.map((r) => r.id)).toEqual(['a', 'b', 'c'])
  })

  it('asks for every page of a random list in the order the first page was drawn in', async () => {
    const asked: (number | undefined)[] = []
    await wholeList(async (offset, seed) => {
      asked.push(seed)
      return { rows: offset < 4 ? [{ id: 'r' + offset }, { id: 'r' + (offset + 1) }] : [], total: 4, version: 1, seed: 777 }
    }, (r) => r.id)
    expect(asked).toEqual([undefined, 777])
  })
})
