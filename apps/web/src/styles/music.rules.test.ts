import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { describe, expect, it } from 'vitest'

// Rules of the music's stylesheet that no test with a made-up page can see (it draws
// nothing), each found wrong by an audit (2026-12-13) and held here as written.
const css = readFileSync(join(__dirname, 'music.css'), 'utf8')
const block = (from: string) => {
  const at = css.indexOf(from)
  if (at < 0) return ''
  let depth = 0
  for (let i = css.indexOf('{', at); i < css.length; i++) {
    if (css[i] === '{') depth++
    if (css[i] === '}' && --depth === 0) return css.slice(at, i + 1)
  }
  return ''
}

describe('the music stylesheet', () => {
  it('shows a note where less motion is asked for (it is shown by its animation, which is cut there)', () => {
    // The note is the whole app's since it says what was not saved on the shows' pages too
    // (app/saving.ts): its rules are in app.css, which every page loads.
    const app = readFileSync(join(__dirname, 'app.css'), 'utf8')
    const less = app.slice(app.indexOf('@media (prefers-reduced-motion: reduce) { .mtoast--in'))
    expect(less).toMatch(/^@media \(prefers-reduced-motion: reduce\) \{ \.mtoast--in\s*\{[^}]*animation:\s*none[^}]*opacity:\s*1/)
    // And the music's own list of what is cut to nothing does not hold it.
    expect(block('@media (prefers-reduced-motion: reduce)')).not.toMatch(/\.mtoast/)
  })

  it("shows a row's heart where there is no pointer to hover with (unseen, it was still pressed)", () => {
    const touch = block('@media (hover: none)')
    expect(touch).toMatch(/[\s,]\.trow__heart\s*[,{][^}]*opacity:\s*1/)
  })

  it('keeps the look of the tile that plays under the pointer', () => {
    expect(css).toMatch(/\.mtile--current \.mtile__name,\s*\.mtile--current a\.mtile__name:hover\s*\{\s*color:\s*var\(--accent\)/)
  })

  // "Now playing" takes the bar's place (Drew 2026-12-20): it reaches the foot of the
  // window over the bar (it stopped at the bar's top, the bar and its second seek line
  // under it), and its own settings button is there on every screen.
  it('lays "now playing" over the bar, to the foot of the window, with its settings everywhere', () => {
    const z = (sel: string) => Number(new RegExp(sel.replace(/\./g, '\\.') + '\\s*\\{[^}]*z-index:\\s*(\\d+)').exec(css)?.[1])
    expect(css).toMatch(/\.mnow\s*\{\s*position:\s*fixed;\s*inset:\s*0;/)
    expect(z('.mnow')).toBeGreaterThan(z('.mbar'))
    expect(css).not.toMatch(/\.mnow__tools[^{]*\{[^}]*display:\s*none/)
    expect(css).not.toContain('.mnow__settings')
    // (Where the bottom tabs are, it stops at them.)
    const phone = css.slice(css.lastIndexOf('@media (max-width: 600px)'))
    expect(phone).toMatch(/body:has\(\.bnav\) \.mnow\s*\{\s*bottom:\s*calc\(var\(--bnav-h, 56px\)/)
  })

  // Drew 2026-12-30: the tabs, a bar right under the app's bar, looked like a second menu.
  it("keeps the library's tabs clear of the app's bar, at rest and scrolled", () => {
    const pages = readFileSync(join(__dirname, 'musicpages.css'), 'utf8')
    const wide = pages.slice(pages.indexOf('@media (min-width: 601px)'))
    expect(wide).toMatch(/\.mtop \{ top: calc\(var\(--topbar-h\) \+ \d+px\);[^}]*margin-top: \d+px/)
    expect(wide).toMatch(/\.mtop::before \{ display: none/)
  })
})
