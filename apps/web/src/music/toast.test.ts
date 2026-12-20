// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { TOAST_ACTION_MS, toast } from './toast'

beforeEach(() => vi.useFakeTimers())
afterEach(() => {
  document.querySelector('.mtoast')?.remove()
  vi.useRealTimers()
})

describe('a note', () => {
  it('says its words for a moment, and is gone', () => {
    toast.show('Added to Morning')
    expect(toast.text()).toBe('Added to Morning')
    expect(toast.button()).toBeNull()
    expect(document.querySelector('.mtoast')!.className).not.toContain('mtoast--act')
    vi.advanceTimersByTime(2700)
    expect(toast.text()).toBeNull()
  })

  it('with something to press stays long enough to reach for it, and does it once', () => {
    const play = vi.fn()
    toast.show('Pear is in your library', undefined, { label: 'Play', onSelect: play })
    const note = document.querySelector<HTMLElement>('.mtoast')!
    // Its words are its words: the button's are not part of what it says.
    expect(toast.text()).toBe('Pear is in your library')
    expect(note.className).toContain('mtoast--act')
    expect(toast.button()!.textContent).toBe('Play')
    vi.advanceTimersByTime(TOAST_ACTION_MS - 200)
    expect(toast.text()).toBe('Pear is in your library')
    toast.button()!.click()
    expect(play).toHaveBeenCalledTimes(1)
    // Pressed: it goes at once, and its going later takes nothing else with it.
    expect(toast.text()).toBeNull()
    toast.show('Something else')
    vi.advanceTimersByTime(400)
    expect(toast.text()).toBe('Something else')
  })

  it('that follows one with a button has none of its own', () => {
    toast.show('Hidden', undefined, { label: 'Undo', onSelect: () => undefined })
    toast.show('Playing next')
    expect(toast.button()).toBeNull()
    expect(document.querySelector('.mtoast')!.className).not.toContain('mtoast--act')
    expect(document.querySelectorAll('.mtoast').length).toBe(1)
  })

  it('is made of text: markup in what it says is shown as it is written', () => {
    toast.show('<img src=x onerror=alert(1)> is in your library', undefined, { label: '<b>Play</b>', onSelect: () => undefined })
    const note = document.querySelector('.mtoast')!
    expect(note.querySelector('img, b')).toBeNull()
    expect(note.textContent).toContain('<img src=x onerror=alert(1)>')
  })
})
