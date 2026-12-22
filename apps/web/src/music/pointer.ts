// A pointer held by the thing it was pressed on, so a drag goes on when it leaves it.
//
// A browser refuses (with an exception) for a pointer that is no longer there: a finger
// already lifted, a pen gone out of reach, when the page answers its press or its release a
// moment late. The drag itself does not need the holding, so it is asked for and never
// waited on: thrown out of a press the drag never began, and out of a release the carried
// row was never put down.

/** Keeps the pointer's moves and its release coming to `el`. */
export function holdPointer(el: Element, pointerId: number): void {
  try {
    el.setPointerCapture?.(pointerId)
  } catch {
    // The pointer is gone: the drag goes by what still arrives.
  }
}

/** Lets the pointer go again. */
export function letPointerGo(el: Element, pointerId: number): void {
  try {
    el.releasePointerCapture?.(pointerId)
  } catch {
    // It was gone already.
  }
}
