import { useEffect, useRef, type ReactNode } from 'react'
import { Link } from 'react-router'
import type { MangaChapter, MangaChoices, MangaMode, MangaVolumePage } from '../api/manga'
import { IconArrowLeft, IconArrowRight, IconClose, IconFitPage, IconFitWidth, IconPageDouble, IconPageSingle, IconPageStrip, IconSkipNext, IconSkipPrevious } from '../components/Icons'
import { ToggleRow } from '../components/Form'
import { look, STRIP_MAX, STRIP_MIN, useLook } from './look'
import { chapterAt } from './layout'

/** A sheet over the pages: from the right on a wide window, from the foot of a phone's. */
export function Sheet({ title, sub, going, onClose, children }: { title: string; sub?: string; going: boolean; onClose: () => void; children: ReactNode }) {
  const ref = useRef<HTMLElement>(null)
  useEffect(() => {
    // On its way out: back to the pages, not to the button it was opened with. Space goes
    // on reading then, where it opened the sheet again.
    const to = going ? ref.current?.closest<HTMLElement>('.mrview') : ref.current
    to?.focus({ preventScroll: true })
  }, [going])
  return (
    <>
      <div className={'mrsheet__back' + (going ? ' mrsheet__back--going' : '')} onClick={onClose} />
      <aside ref={ref} tabIndex={-1} className={'mrsheet' + (going ? ' mrsheet--going' : '')} role="dialog" aria-label={title}>
        <header className="mrsheet__head">
          <div>
            <b>{title}</b>
            {sub && <span>{sub}</span>}
          </div>
          <button type="button" className="mrbtn" onClick={onClose} aria-label="Close">
            <IconClose size={22} />
          </button>
        </header>
        <div className="mrsheet__body">{children}</div>
      </aside>
    </>
  )
}

function Choice<T extends string>({ label, value, options, onChange }: { label: string; value: T; options: { id: T; label: string; icon?: ReactNode }[]; onChange: (v: T) => void }) {
  return (
    <div className="mrset" role="group" aria-label={label}>
      <span className="mrset__label">{label}</span>
      <div className="mrset__row">
        {options.map((o) => (
          <button key={o.id} type="button" className={'mrset__one' + (o.id === value ? ' mrset__one--on' : '')} aria-pressed={o.id === value} onClick={() => onChange(o.id)}>
            {o.icon}
            <span>{o.label}</span>
          </button>
        ))}
      </div>
    </div>
  )
}

export function SettingsSheet({ mode, choices, direction, onChoose, going, onClose }: { mode: MangaMode; choices: MangaChoices; direction: 'rtl' | 'ltr'; onChoose: (c: Partial<MangaChoices>) => void; going: boolean; onClose: () => void }) {
  const l = useLook()
  // Two pages chosen on a window that shows one: what was chosen is what is lit.
  const chosen = choices.mode || mode
  return (
    <Sheet title="Reading" sub="Layout and direction are kept for this series" going={going} onClose={onClose}>
      <Choice
        label="Layout"
        value={chosen}
        onChange={(m) => onChoose({ mode: m })}
        options={[
          { id: 'single', label: 'One page', icon: <IconPageSingle size={26} /> },
          { id: 'double', label: 'Two pages', icon: <IconPageDouble size={26} /> },
          { id: 'strip', label: 'Long strip', icon: <IconPageStrip size={26} /> },
        ]}
      />
      {chosen === 'double' && mode === 'single' && <p className="mrset__hint">Two pages show when the window is wider than it is tall.</p>}
      {mode !== 'strip' && (
        <Choice
          label="Direction"
          value={direction}
          onChange={(d) => onChoose({ direction: d })}
          options={[
            { id: 'rtl', label: 'Right to left', icon: <IconArrowLeft size={24} /> },
            { id: 'ltr', label: 'Left to right', icon: <IconArrowRight size={24} /> },
          ]}
        />
      )}
      {mode === 'double' && <ToggleRow title="Shift pages by one" hint="When the two halves of a drawing end up on different screens." on={choices.shifted} onChange={(on) => onChoose({ shifted: on })} />}
      {mode !== 'strip' && (
        <Choice
          label="Size"
          value={l.fit}
          onChange={(fit) => look.set({ fit })}
          options={[
            { id: 'page', label: 'Whole page', icon: <IconFitPage size={24} /> },
            { id: 'width', label: 'Fill the width', icon: <IconFitWidth size={24} /> },
          ]}
        />
      )}
      {mode === 'strip' && (
        <label className="mrset">
          <span className="mrset__label">
            Width <i>{l.strip} px</i>
          </span>
          <input className="mrrange" type="range" min={STRIP_MIN} max={STRIP_MAX} step={20} value={l.strip} style={{ '--at': `${((l.strip - STRIP_MIN) / (STRIP_MAX - STRIP_MIN)) * 100}%` } as React.CSSProperties} onChange={(e) => look.set({ strip: Number(e.target.value) })} />
        </label>
      )}
      <Choice
        label="Background"
        value={l.back}
        onChange={(back) => look.set({ back })}
        options={[
          { id: 'glow', label: 'Glow', icon: <i className="mrswatch mrswatch--glow" /> },
          { id: 'black', label: 'Black', icon: <i className="mrswatch mrswatch--black" /> },
          { id: 'grey', label: 'Grey', icon: <i className="mrswatch mrswatch--grey" /> },
          { id: 'white', label: 'White', icon: <i className="mrswatch mrswatch--white" /> },
        ]}
      />
      {mode !== 'strip' && (
        <Choice
          label="Page turn"
          value={l.turn}
          onChange={(turn) => look.set({ turn })}
          options={[
            { id: 'paper', label: 'Paper' },
            { id: 'slide', label: 'Slide' },
            { id: 'none', label: 'At once' },
          ]}
        />
      )}
      {mode !== 'strip' && l.turn === 'paper' && l.fit === 'width' && <p className="mrset__hint">Pages turn like paper when the whole page is shown; now they slide.</p>}
      <dl className="mrkeys desk-only">
        <dt>
          <kbd>←</kbd> <kbd>→</kbd>
        </dt>
        <dd>{mode === 'strip' ? 'Scroll back, scroll on' : 'Turn the page, the way it lies'}</dd>
        <dt>
          <kbd>Space</kbd>
        </dt>
        <dd>Onwards, with Shift back</dd>
        <dt>
          <kbd>[</kbd> <kbd>]</kbd>
        </dt>
        <dd>Chapter before, chapter after</dd>
        <dt>
          <kbd>+</kbd> <kbd>−</kbd> <kbd>0</kbd>
        </dt>
        <dd>{mode === 'strip' ? 'Wider, narrower' : 'Zoom in, out, whole page'}</dd>
        <dt>
          <kbd>F</kbd> <kbd>M</kbd> <kbd>Esc</kbd>
        </dt>
        <dd>Fullscreen, controls, leave</dd>
      </dl>
    </Sheet>
  )
}

export function ChaptersSheet({ data, page, onGo, going, onClose }: { data: MangaVolumePage; page: number; onGo: (page: number) => void; going: boolean; onClose: () => void }) {
  const { chapters, previous, next, volume, pages } = data
  const here = chapterAt(chapters, page)
  const on = useRef<HTMLButtonElement>(null)
  useEffect(() => {
    const row = on.current
    const list = row?.closest<HTMLElement>('.mrsheet__body')
    if (row && list) list.scrollTop = row.offsetTop - list.clientHeight / 2
  }, [])
  return (
    <Sheet title={volume.name} sub={data.series.title} going={going} onClose={onClose}>
      {(previous || next) && (
        <div className="mrvols">
          {previous ? (
            <Link to={`/manga/read/${previous.id}`} replace className="mrvols__one">
              <IconSkipPrevious size={20} /> <span>{previous.name}</span>
            </Link>
          ) : (
            <span />
          )}
          {next && (
            <Link to={`/manga/read/${next.id}`} replace className="mrvols__one mrvols__one--next">
              <span>{next.name}</span> <IconSkipNext size={20} />
            </Link>
          )}
        </div>
      )}
      {chapters.length > 0 ? (
        <div className="mrchs">
          {chapters.map((c: MangaChapter, i) => (
            <button key={i} ref={c === here ? on : undefined} type="button" className={'mrch' + (c === here ? ' mrch--on' : '')} aria-current={c === here || undefined} onClick={() => onGo(c.page)}>
              <span className="mrch__name">
                <b>{c.name}</b>
                {c.title && <span>{c.title}</span>}
              </span>
              <span className="mrch__page">{c.page + 1}</span>
            </button>
          ))}
        </div>
      ) : (
        <p className="mrset__hint">This {volume.unit === 'chapter' ? 'chapter' : 'volume'} doesn't say where its chapters begin. It has {pages.length} pages.</p>
      )}
    </Sheet>
  )
}
