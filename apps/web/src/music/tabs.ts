// A strip of tabs, as a keyboard has it: one stop for the Tab key (the chosen tab), the
// arrows to go along it, Home and End to its ends, and the tab gone to is the tab chosen.
// The strips said they were tabs (role="tab") and had none of it: every tab was a stop of
// its own, and the arrows did nothing.
import type { KeyboardEvent } from 'react'

/** For onKeyDown of the element that holds the tabs: `choose` is told which tab (by place) was gone to. */
export function tabStripKeys(e: KeyboardEvent<HTMLElement>, choose: (index: number) => void) {
  const tabs = Array.from(e.currentTarget.querySelectorAll<HTMLElement>('[role="tab"]'))
  const at = tabs.indexOf(document.activeElement as HTMLElement)
  if (at < 0 || e.altKey || e.ctrlKey || e.metaKey) return
  let to = at
  if (e.key === 'ArrowRight') to = (at + 1) % tabs.length
  else if (e.key === 'ArrowLeft') to = (at - 1 + tabs.length) % tabs.length
  else if (e.key === 'Home') to = 0
  else if (e.key === 'End') to = tabs.length - 1
  else return
  e.preventDefault()
  if (to === at) return
  tabs[to].focus()
  choose(to)
}
