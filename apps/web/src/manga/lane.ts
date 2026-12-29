/** How many pages are fetched ahead at a time: an opening's two. */
const AT_ONCE = 2

/** Stops a picture that is still coming, if nothing else shows it. */
export function stopLoading(img: HTMLImageElement | null) {
  if (img && !img.complete) img.removeAttribute('src')
}

/**
 * The order pages are fetched in. What is on screen has the line to itself; when it is
 * there, what comes next follows, two at a time; and what is no longer wanted is stopped.
 * All asked for together, the two pages looked at shared the line with the eight after
 * them: a volume took 4 s to open at 10 Mbit/s, and 17 at 2.
 */
export class PageLane {
  private held = new Map<string, { img: HTMLImageElement; done: boolean }>()
  private seen: string[] = []
  private ahead: string[] = []

  /** `begun`: told when a page ahead begins to be fetched. */
  constructor(private readonly begun: () => void) {}

  /** Whether it is here, or on its way. */
  has(url: string): boolean {
    return this.held.has(url)
  }

  want(seen: string[], ahead: string[]) {
    this.seen = seen
    this.ahead = ahead
    for (const url of [...this.held.keys()]) if (!seen.includes(url) && !ahead.includes(url)) this.drop(url)
    for (const url of seen) this.begin(url)
    this.next()
  }

  close() {
    this.seen = this.ahead = []
    for (const url of [...this.held.keys()]) this.drop(url)
  }

  private next() {
    if (this.seen.some((url) => !this.held.get(url)?.done)) return
    let coming = [...this.held.values()].filter((h) => !h.done).length
    let some = false
    for (const url of this.ahead) {
      if (coming >= AT_ONCE) break
      if (this.held.has(url)) continue
      this.begin(url)
      coming++
      some = true
    }
    if (some) this.begun()
  }

  private begin(url: string) {
    if (this.held.has(url)) return
    const img = new Image()
    const one = { img, done: false }
    this.held.set(url, one)
    // (One that does not come says so where it is shown; the others need not wait for it.)
    img.onload = img.onerror = () => {
      one.done = true
      this.next()
    }
    img.src = url
  }

  private drop(url: string) {
    const one = this.held.get(url)
    this.held.delete(url)
    if (!one) return
    one.img.onload = one.img.onerror = null
    stopLoading(one.img)
  }
}
