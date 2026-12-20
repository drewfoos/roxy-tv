// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { discover, discoverLink, underWay } from './musicDiscover'
import { session } from './session'

const S = { token: 't', userId: 'u', userName: 'drew', isAdmin: false, profileId: 'p', profileName: 'Drew', profileHasAvatar: false, profileAvatarKey: '' }

describe('a suggestion\'s picture', () => {
  it('is the server\'s own copy, at the server\'s width at or above the one it is drawn at', () => {
    expect(discover.artUrl('p-pear')).toBe('/v1/music/discover/art/p-pear')
    expect(discover.artUrl('p-pear', 240)).toBe('/v1/music/discover/art/p-pear?w=320')
    expect(discover.artUrl('p-pear', 320)).toBe('/v1/music/discover/art/p-pear?w=320')
    expect(discover.artUrl('p-pear', 321.4)).toBe('/v1/music/discover/art/p-pear?w=480')
    // A key may hold the few marks a source's names may: they go into the address as one piece of its path.
    expect(discover.artUrl('a:b=c@d+e,f~g_h-i.j')).toBe('/v1/music/discover/art/a%3Ab%3Dc%40d%2Be%2Cf~g_h-i.j')
  })

  it('is no picture when its key is not a key: never an address of its own, a path or a question', () => {
    for (const key of [undefined, '', 'https://elsewhere.example/x.jpg', '//elsewhere.example/x', '../roxy.db', 'a/b', 'a?b=c', 'a b', 'a"b', '.hidden', 'x'.repeat(201)]) expect(discover.artUrl(key, 240), String(key)).toBeNull()
  })
})

describe('the address of a page at the source', () => {
  it('carries the ref as a question, never as a part of the path (a ref may hold a dot, and such a path is not the app\'s)', () => {
    expect(discoverLink('artist', 'a-zed')).toBe('/music/discover/artist?ref=a-zed')
    expect(discoverLink('album', 'b-orchard.v2')).toBe('/music/discover/album?ref=b-orchard.v2')
    expect(discoverLink('like', 's:1+2')).toBe('/music/discover/like?ref=s%3A1%2B2')
    for (const kind of ['artist', 'album', 'like'] as const) expect(discoverLink(kind, 'x.y').split('?')[0]).not.toContain('.')
  })
})

describe('what is sent', () => {
  let calls: { method: string; url: string; body?: unknown }[]
  beforeEach(() => {
    calls = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: { method?: string; body?: string }) => {
        calls.push({ method: init?.method ?? 'GET', url, body: init?.body ? JSON.parse(init.body) : undefined })
        return { ok: true, status: 200, headers: { get: () => 'application/json' }, json: async () => ({}), text: async () => '{}' }
      }),
    )
    localStorage.clear()
    session.set(S)
  })
  afterEach(() => vi.unstubAllGlobals())

  it('names a song by its ref, with what its card shows (the server uses it when it no longer remembers the card)', async () => {
    await discover.get({ kind: 'song', ref: 's-1', key: 'k', title: 'Pear', artists: [{ name: 'Zed', ref: 'a-zed' }, { name: 'A Guest' }], album: { title: 'Fruit', ref: 'b-1' }, seconds: 180, art: 'p-1', why: 'like Apple' })
    expect(calls).toEqual([{ method: 'POST', url: '/v1/music/discover/gets', body: { ref: 's-1', title: 'Pear', artists: ['Zed', 'A Guest'], album: 'Fruit', seconds: 180, art: 'p-1' } }])
  })

  it('escapes a ref where it is a part of a path, and hides by what the card says', async () => {
    await discover.artist('a:1/2')
    await discover.album('b 1')
    await discover.similar('s?x')
    await discover.giveUp('g#1')
    await discover.search('bye & bye')
    await discover.hide({ kind: 'artist', title: 'Zed' })
    await discover.hide({ kind: 'song', title: 'Pear', artists: [{ name: 'Zed' }] }, true)
    expect(calls.map((c) => `${c.method} ${c.url}`)).toEqual([
      'GET /v1/music/discover/artists/a%3A1%2F2',
      'GET /v1/music/discover/albums/b%201',
      'GET /v1/music/discover/songs/s%3Fx/similar',
      'DELETE /v1/music/discover/gets/g%231',
      'GET /v1/music/discover/search?q=bye%20%26%20bye',
      'POST /v1/music/discover/hide',
      'POST /v1/music/discover/hide',
    ])
    expect(calls[5].body).toEqual({ kind: 'artist', title: 'Zed', artists: [] })
    expect(calls[6].body).toEqual({ kind: 'song', title: 'Pear', artists: ['Zed'], undo: true })
  })
})

describe('a get under way', () => {
  it('is one that waits, is fetched or is held back; not one that ended', () => {
    expect((['queued', 'fetching', 'later'] as const).map(underWay)).toEqual([true, true, true])
    expect((['done', 'failed', 'found'] as const).map(underWay)).toEqual([false, false, false])
    expect(underWay(undefined)).toBe(false)
  })
})
