// A line that says what a press just did ("Added to Morning"), for a moment. Drawn
// straight into the page, so that it shows whatever part of the music interface made it.
let el: HTMLDivElement | null = null
let timer: ReturnType<typeof setTimeout> | undefined
let said: string | null = null

/** What a note offers to do about what it says ("Play", "Undo"). */
export interface ToastAction {
  label: string
  onSelect: () => void
}

/** How long a note with something to press stays: long enough to read it and reach for it. */
export const TOAST_ACTION_MS = 6000

export const toast = {
  /** `action`: a button in the note; a note with one stays TOAST_ACTION_MS unless told otherwise. */
  show(message: string, ms?: number, action?: ToastAction) {
    if (typeof document === 'undefined') return
    const stays = ms ?? (action ? TOAST_ACTION_MS : 2600)
    if (!el) {
      el = document.createElement('div')
      el.setAttribute('role', 'status')
    }
    const note = el
    said = message
    // Its words as text, and its button built here: never markup made of what it says.
    note.textContent = message
    note.className = 'mtoast' + (action ? ' mtoast--act' : '')
    if (action) {
      const button = document.createElement('button')
      button.type = 'button'
      button.className = 'mtoast__act'
      button.textContent = action.label
      button.addEventListener('click', () => {
        clearTimeout(timer)
        note.remove()
        action.onSelect()
      })
      note.appendChild(button)
    }
    // (Its showing is an animation as long as it stays.)
    note.style.animationDuration = stays === 2600 ? '' : stays + 'ms'
    if (!note.isConnected) document.body.appendChild(note)
    // Started again for a second message while the first still shows.
    note.classList.remove('mtoast--in')
    void note.offsetWidth
    note.classList.add('mtoast--in')
    clearTimeout(timer)
    timer = setTimeout(() => note.remove(), stays)
  },
  /** What is showing now (for tests): its words, without its button's. */
  text: () => (el?.isConnected ? said : null),
  /** The button of the note that is showing now, if it has one (for tests). */
  button: (): HTMLButtonElement | null => (el?.isConnected ? el.querySelector('button') : null),
}
