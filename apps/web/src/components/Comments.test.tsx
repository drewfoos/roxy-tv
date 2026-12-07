// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Comment, CommentsPage } from '../api/comments'
import type { Item } from '../api/types'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

const comment = (id: number, text: string, over: Partial<Comment> = {}): Comment => ({
  id, parts: [{ text }], spoiler: false, likes: 0, replies: 0, createdAt: '2019-01-25T08:30:00Z', user: `user${id}`, ...over,
})
const pageOf = (comments: Comment[], over: Partial<CommentsPage> = {}): CommentsPage => ({
  enabled: true, source: 'trakt', url: 'https://trakt.tv/shows/the-show/seasons/1/episodes/3', known: true, sort: 'likes',
  sorts: ['likes', 'newest', 'oldest', 'replies'], page: 1, pages: 1, total: comments.length, comments, ...over,
})

const api = vi.hoisted(() => ({
  comments: vi.fn(async (..._a: unknown[]): Promise<unknown> => ({})),
  commentReplies: vi.fn(async (..._a: unknown[]): Promise<unknown> => ({})),
}))
const who = vi.hoisted(() => ({ admin: false, comments: true }))
vi.mock('../api/client', () => ({ api }))
vi.mock('../app/useSession', () => ({ useSession: () => ({ isAdmin: who.admin, comments: who.comments }) }))

import { Comments } from './Comments'

let host: HTMLDivElement
let root: Root
beforeEach(() => {
  vi.clearAllMocks()
  who.admin = false
  who.comments = true
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
  delete (globalThis as { IntersectionObserver?: unknown }).IntersectionObserver
})
const episode = (id: string, type = 'episode') => ({ id, type, title: 'An episode' }) as Item
const open = async (id = 'e3', type = 'episode') => {
  await act(async () => root.render(<Comments item={episode(id, type)} />))
  await act(async () => {})
}
const press = async (el: Element | null | undefined) => {
  expect(el).toBeTruthy()
  await act(async () => (el as HTMLElement).click())
  await act(async () => {})
}
const text = () => host.textContent ?? ''
const button = (label: RegExp) => Array.from(host.querySelectorAll('button')).find((b) => label.test(b.textContent ?? ''))

describe('comments under an episode', () => {
  it('lists what people wrote, with who and when, and says where it is from', async () => {
    api.comments.mockResolvedValueOnce(pageOf([comment(8, 'The best episode.', { user: 'Sean R', likes: 17, rating: 9 }), comment(9, 'Good one.', { likes: 1 })]))
    await open()
    expect(api.comments).toHaveBeenCalledWith('e3', 'likes', 1)
    const rows = Array.from(host.querySelectorAll('.comment'))
    expect(rows).toHaveLength(2)
    expect(rows[0].textContent).toContain('Sean R')
    expect(rows[0].textContent).toContain('The best episode.')
    expect(rows[0].textContent).toContain('rated it 9/10')
    // A circle with the writer's first letter stands for them; "when" is said as people say
    // it, with the day itself behind it; likes are a number beside a thumb.
    expect(rows[0].querySelector('.comment__avatar')?.textContent).toBe('S')
    const when = rows[0].querySelector('time') as HTMLTimeElement
    expect(when.textContent).toMatch(/^\d+ years ago$/)
    expect(when.title).toBe(new Date('2019-01-25T08:30:00Z').toLocaleDateString(undefined, { year: 'numeric', month: 'short', day: 'numeric' }))
    expect(rows[0].querySelector('.comment__likes')?.textContent).toBe('17')
    expect((rows[0].querySelector('.comment__likes') as HTMLElement).title).toBe('17 likes')
    expect(rows[1].querySelector('.comment__likes')?.textContent).toBe('1')
    expect(host.querySelector('.comments__title')?.textContent).toBe('2 Comments')
    const from = host.querySelector('a.comments__from') as HTMLAnchorElement
    expect(from.href).toBe('https://trakt.tv/shows/the-show/seasons/1/episodes/3')
    expect(from.rel).toContain('noopener')
  })

  // A spoiler that is in the page can be read by scrolling past it: it is not put there
  // until the reader asks.
  it('keeps spoilers out of the page until they are uncovered', async () => {
    api.comments.mockResolvedValueOnce(pageOf([
      comment(8, '', { parts: [{ text: 'She is great. ' }, { text: 'She wins in the end.', spoiler: true }] }),
      comment(9, 'The twist is that they are twins.', { spoiler: true }),
    ]))
    await open()
    expect(text()).toContain('She is great.')
    expect(text()).not.toContain('She wins in the end.')
    expect(text()).not.toContain('twins')
    await press(host.querySelector('.comment__spoiler'))
    expect(text()).toContain('She wins in the end.')
    expect(text()).not.toContain('twins')
    await press(button(/This comment has spoilers/))
    expect(text()).toContain('The twist is that they are twins.')
  })

  // Comments are strangers' writing: whatever it holds is shown as the characters it is.
  it('shows text as text', async () => {
    api.comments.mockResolvedValueOnce(pageOf([comment(8, '<img src=x onerror="window.pwned=1"><b>bold</b> [link](javascript:alert(1))')]))
    await open()
    expect(host.querySelector('.comment img')).toBeNull()
    expect(host.querySelector('.comment b:not(.comment__who b)')).toBeNull()
    expect(host.querySelector('.comment a')).toBeNull()
    expect(host.querySelector('.comment__text')?.textContent).toBe('<img src=x onerror="window.pwned=1"><b>bold</b> [link](javascript:alert(1))')
    expect((window as { pwned?: number }).pwned).toBeUndefined()
  })

  it('loads replies when they are asked for', async () => {
    api.comments.mockResolvedValueOnce(pageOf([comment(8, 'First.', { replies: 2 }), comment(9, 'Second.')]))
    api.commentReplies.mockResolvedValue(pageOf([comment(11, 'Agreed.', { user: 'Lee' })]))
    await open()
    expect(api.commentReplies).not.toHaveBeenCalled()
    const toggle = () => button(/^2 replies$/) as HTMLButtonElement
    expect(toggle().getAttribute('aria-expanded')).toBe('false')
    await press(toggle())
    expect(api.commentReplies).toHaveBeenCalledWith(8)
    expect(host.querySelector('.comments__list--replies')?.textContent).toContain('Agreed.')
    expect(host.querySelector('.comments__list--replies .comment--reply .comment__avatar')?.textContent).toBe('L')
    expect(toggle().getAttribute('aria-expanded')).toBe('true')

    // The same toggle folds them away again, and unfolds them without asking twice.
    await press(toggle())
    expect(host.querySelector('.comments__list--replies')).toBeNull()
    expect(toggle().getAttribute('aria-expanded')).toBe('false')
    await press(toggle())
    expect(host.querySelector('.comments__list--replies')?.textContent).toContain('Agreed.')
    expect(api.commentReplies).toHaveBeenCalledTimes(1)
  })

  // A long comment shows four lines and "Read more"; "Show less" folds it again. Whether a
  // text is long is measured: here a text of more than 300 characters stands for one that
  // overflows its four lines.
  it('folds a long comment to four lines, and unfolds and folds it when asked', async () => {
    const tall = Object.getOwnPropertyDescriptor(HTMLElement.prototype, 'scrollHeight')
    const box = Object.getOwnPropertyDescriptor(HTMLElement.prototype, 'clientHeight')
    Object.defineProperty(HTMLElement.prototype, 'scrollHeight', { configurable: true, get() { return (this.textContent ?? '').length > 300 ? 400 : 80 } })
    Object.defineProperty(HTMLElement.prototype, 'clientHeight', { configurable: true, get() { return 80 } })
    try {
      api.comments.mockResolvedValueOnce(pageOf([comment(1, 'A long review. '.repeat(40)), comment(2, 'Short.')]))
      await open()
      const rows = Array.from(host.querySelectorAll('.comment'))
      const more = () => Array.from(rows[0].querySelectorAll('button')).find((b) => /Read more|Show less/.test(b.textContent ?? '')) as HTMLButtonElement
      expect(rows[0].querySelector('.comment__text')?.className).toContain('comment__text--clamped')
      expect(more().textContent).toBe('Read more')
      expect(more().getAttribute('aria-expanded')).toBe('false')
      expect(Array.from(rows[1].querySelectorAll('button')).some((b) => /Read more/.test(b.textContent ?? ''))).toBe(false)

      await press(more())
      expect(rows[0].querySelector('.comment__text')?.className).not.toContain('comment__text--clamped')
      expect(more().textContent).toBe('Show less')
      expect(more().getAttribute('aria-expanded')).toBe('true')

      await press(more())
      expect(rows[0].querySelector('.comment__text')?.className).toContain('comment__text--clamped')
      expect(more().textContent).toBe('Read more')
    } finally {
      if (tall) Object.defineProperty(HTMLElement.prototype, 'scrollHeight', tall)
      if (box) Object.defineProperty(HTMLElement.prototype, 'clientHeight', box)
    }
  })

  it('asks again in another order, and adds a page when more are asked for', async () => {
    api.comments.mockResolvedValueOnce(pageOf([comment(1, 'a'), comment(2, 'b')], { pages: 2, total: 3 }))
    await open()
    // (Trakt's pages move as people write: "b" slid onto page two meanwhile, and is listed once)
    api.comments.mockResolvedValueOnce(pageOf([comment(2, 'b'), comment(3, 'c')], { page: 2, pages: 2, total: 3 }))
    await press(button(/Show more comments/))
    expect(api.comments).toHaveBeenLastCalledWith('e3', 'likes', 2)
    expect(Array.from(host.querySelectorAll('.comment__text')).map((p) => p.textContent)).toEqual(['a', 'b', 'c'])
    expect(button(/Show more comments/)).toBeUndefined()
    api.comments.mockResolvedValueOnce(pageOf([comment(3, 'c'), comment(2, 'b')], { sort: 'newest', total: 3 }))
    const select = host.querySelector('select.comments__sort') as HTMLSelectElement
    await act(async () => {
      select.value = 'newest'
      select.dispatchEvent(new Event('change', { bubbles: true }))
    })
    await act(async () => {})
    expect(api.comments).toHaveBeenLastCalledWith('e3', 'newest', 1)
    expect(Array.from(host.querySelectorAll('.comment__text')).map((p) => p.textContent)).toEqual(['c', 'b'])
  })

  it('says why there is nothing to show', async () => {
    const cases: [Partial<CommentsPage>, RegExp][] = [
      [{ known: false }, /Trakt has no page for this episode/],
      [{}, /Nobody has written about this episode/],
      [{ known: false, problem: 'busy' }, /Trakt asked for a pause/],
      [{ known: false, problem: 'down' }, /Trakt did not answer/],
      [{ known: false, problem: 'key' }, /Comments are not available right now/],
    ]
    for (const [over, want] of cases) {
      api.comments.mockResolvedValueOnce(pageOf([], over))
      await open()
      expect(host.querySelector('.comments__line')?.textContent).toMatch(want)
      act(() => root.unmount())
      root = createRoot(host)
    }
  })

  // A server without a key has no section at all, for its owner too (the key's page says
  // what it would bring): not a heading that shows and goes, and nothing is asked.
  it('is not there on a server that shows no comments, and asks nothing', async () => {
    who.comments = false
    who.admin = true
    await open()
    expect(host.innerHTML).toBe('')
    expect(api.comments).not.toHaveBeenCalled()
  })

  it('is not there under a film', async () => {
    await open('m1', 'movie')
    expect(host.innerHTML).toBe('')
    expect(api.comments).not.toHaveBeenCalled()
  })

  // The key was taken away after this login last asked the server what it offers.
  it('goes away when the server says comments are off after all', async () => {
    api.comments.mockResolvedValueOnce({ enabled: false, page: 0, pages: 0, total: 0, comments: [] })
    await open()
    expect(host.querySelector('.comments')).toBeNull()
  })

  // Trakt refusing the key is the owner's to mend: they are told what to do, a viewer is not.
  it('tells the owner when Trakt refuses the key', async () => {
    who.admin = true
    api.comments.mockResolvedValueOnce(pageOf([], { known: false, problem: 'key' }))
    await open()
    expect(host.querySelector('.comments__line')?.textContent).toMatch(/enter it again under Account, Keys/)
  })

  it('offers to try again when the server could not be asked', async () => {
    api.comments.mockRejectedValueOnce(new Error('offline'))
    await open()
    expect(text()).toContain('The comments could not be loaded.')
    api.comments.mockResolvedValueOnce(pageOf([comment(1, 'Back.')]))
    await press(button(/Try again/))
    expect(text()).toContain('Back.')
    expect(text()).not.toContain('could not be loaded')
  })

  // Asking tells Trakt which episode is open: nothing is asked for a section nobody scrolled to.
  it('asks for nothing until the section comes into view', async () => {
    let seen: ((entries: { isIntersecting: boolean }[]) => void) | null = null
    ;(globalThis as { IntersectionObserver?: unknown }).IntersectionObserver = class {
      constructor(cb: (entries: { isIntersecting: boolean }[]) => void) { seen = cb }
      observe() {}
      disconnect() {}
    }
    api.comments.mockResolvedValueOnce(pageOf([comment(1, 'Here.')]))
    await open()
    expect(api.comments).not.toHaveBeenCalled()
    await act(async () => seen?.([{ isIntersecting: false }]))
    expect(api.comments).not.toHaveBeenCalled()
    await act(async () => seen?.([{ isIntersecting: true }]))
    await act(async () => {})
    expect(api.comments).toHaveBeenCalledTimes(1)
    expect(text()).toContain('Here.')
  })

  // The answer to an older ask must not land on a newer one's list.
  it('drops an answer that a newer ask overtook', async () => {
    let first: (p: CommentsPage) => void = () => {}
    api.comments.mockImplementationOnce(() => new Promise<CommentsPage>((r) => { first = r }))
    api.comments.mockResolvedValueOnce(pageOf([comment(2, 'Of episode four.')]))
    await act(async () => root.render(<Comments item={episode('e3')} />))
    await act(async () => root.render(<Comments item={episode('e4')} />))
    await act(async () => {})
    expect(text()).toContain('Of episode four.')
    await act(async () => first(pageOf([comment(1, 'Of episode three.')])))
    await act(async () => {})
    expect(text()).not.toContain('Of episode three.')
  })
})
