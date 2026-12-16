import { useRef, useState } from 'react'
import { music, type ImportSummary, type MusicArtist } from '../../api/music'
import { useSession } from '../../app/useSession'
import { LoadError } from '../../components/Connection'
import { ConfirmButton, Notice, PanelHead, SectionHead, ToggleRow, errorText } from '../../components/Form'
import { Spinner } from '../../components/Skeleton'
import { useAsync } from '../../hooks/useAsync'
import { sendTakeout } from '../../music/takeout'

const n = (x: number) => x.toLocaleString()

/** What a stopped import adds to its error: how far it came, and how to finish it. */
export const stoppedAfter = (sent: number) => (sent === 0 ? '' : ` ${n(sent)} entries were sent before it stopped: pick the file again to send the rest. Nothing is counted twice.`)

/**
 * The profile's listening history brought in from a Google Takeout of YouTube Music: the
 * file is read here and sent to the server, which matches each entry to a song of the
 * library; the songs played there become listens here (counts, Most played, History). A
 * song not in the library keeps its plays until it comes. It can be taken back.
 */
export function ImportHistoryPage() {
  const s = useSession()
  const { data, error, loading, reload } = useAsync('music-import', () => music.importState())
  const [working, setWorking] = useState<string | null>(null)
  const [err, setErr] = useState<string | null>(null)
  const [said, setSaid] = useState<string | null>(null)
  const [shown, setShown] = useState<ImportSummary | null>(null)
  const aliases = useAsync('music-import-aliases', () => music.importAliases())
  const matches = useAsync('music-import-matches', () => music.importMatches())
  // The history's name being said to be an artist of the library, and the artists to say it of.
  const [naming, setNaming] = useState<string | null>(null)
  const [artists, setArtists] = useState<MusicArtist[] | null>(null)
  const file = useRef<HTMLInputElement>(null)
  const state = shown ?? data

  const importFile = async (f: File) => {
    setErr(null)
    setSaid(null)
    let sentSoFar = 0
    try {
      setWorking('Reading the file…')
      const { read } = await sendTakeout(f, (piece) => music.importTakeout(piece), (done, bytes) => {
        sentSoFar = done
        setWorking(`Sent ${n(done)} entries (${Math.floor((bytes / Math.max(f.size, 1)) * 100)}% of the file)…`)
      })
      if (read === 0) throw new Error('Nothing in this file was something played. Pick watch-history from Takeout/YouTube and YouTube Music/history (not search-history).')
      setWorking('Matching them to your library…')
      const r = await music.importMatch()
      setShown(r)
      setSaid(r.added > 0 ? `${n(r.added)} listens added.` : 'No new listens: everything in this file was here already.')
      reload(true)
    } catch (e) {
      setErr(errorText(e) + stoppedAfter(sentSoFar))
      setShown(null)
      reload(true)
    } finally {
      setWorking(null)
      if (file.current) file.current.value = ''
    }
  }

  const finish = async () => {
    setErr(null)
    setSaid(null)
    try {
      setWorking('Matching them to your library…')
      const r = await music.importMatch()
      setShown(r)
      setSaid(`${n(r.added)} listens added.`)
    } catch (e) {
      setErr(errorText(e))
    } finally {
      setWorking(null)
    }
  }

  const setVideo = async (on: boolean) => {
    setErr(null)
    setSaid(null)
    try {
      setWorking(on ? 'Counting songs played on YouTube…' : 'Saving…')
      const r = await music.importMatch(on)
      setShown(r)
      if (r.added > 0) setSaid(`${n(r.added)} listens added.`)
    } catch (e) {
      setErr(errorText(e))
    } finally {
      setWorking(null)
    }
  }

  const openNaming = async (name: string) => {
    setNaming(name)
    if (!artists) {
      try {
        setArtists(await music.allArtists({ sort: 'name' }))
      } catch (e) {
        setErr(errorText(e))
      }
    }
  }

  const saveName = async (name: string, typed: string) => {
    setErr(null)
    setSaid(null)
    const artist = artists?.find((a) => a.name.toLocaleLowerCase() === typed.trim().toLocaleLowerCase())
    if (!artist) {
      setErr(`No artist in your library is called "${typed.trim()}". Pick one from the list.`)
      return
    }
    try {
      setWorking('Matching them to your library…')
      const r = await music.setImportAlias(name, artist.id)
      setShown(r)
      setNaming(null)
      setSaid(`"${name}" is ${artist.name} now: ${n(r.added)} listens added.`)
      aliases.reload(true)
      matches.reload(true)
    } catch (e) {
      setErr(errorText(e))
    } finally {
      setWorking(null)
    }
  }

  const forgetName = async (name: string) => {
    setErr(null)
    setSaid(null)
    try {
      setShown(await music.setImportAlias(name, ''))
      aliases.reload(true)
      matches.reload(true)
    } catch (e) {
      setErr(errorText(e))
    }
  }

  const takeBack = async () => {
    setErr(null)
    setSaid(null)
    try {
      const r = await music.importForget()
      setShown(null)
      setSaid(`The import was taken back: ${n(r.listens)} listens removed.`)
      reload(true)
    } catch (e) {
      setErr(errorText(e))
    }
  }

  return (
    <section className="acc-form import">
      <PanelHead
        title={`Listening history for ${s?.profileName || s?.userName || 'you'}`}
        sub="Bring in what you played on YouTube Music. Songs that are in your library get their plays here, and the ones that are not keep theirs until you add them."
      />
      {err && <Notice kind="error">{err}</Notice>}
      {said && <Notice kind="ok">{said}</Notice>}

      <SectionHead>From Google Takeout</SectionHead>
      <ol className="import__steps">
        <li>At takeout.google.com, choose only "YouTube and YouTube Music".</li>
        <li>Under its data, keep "history". Either format works: HTML (Takeout's own choice) or JSON.</li>
        <li>When the export arrives, open the zip and pick <code>Takeout/YouTube and YouTube Music/history/watch-history.html</code> (or <code>.json</code>) here.</li>
      </ol>
      <label className={'btn btn--brand import__pick' + (working != null ? ' import__pick--off' : '')}>
        Choose watch-history
        <input
          ref={file}
          className="import__input"
          type="file"
          accept=".html,.htm,.json,text/html,application/json"
          aria-label="Takeout history file"
          disabled={working != null}
          onChange={(e) => {
            const f = e.target.files?.[0]
            if (f) void importFile(f)
          }}
        />
      </label>
      {working && (
        <p className="import__working" role="status">
          <span className="spinner spinner--small" /> {working} Keep this page open until it is done.
        </p>
      )}

      {error && !state ? (
        <LoadError error={error} onRetry={() => reload()} />
      ) : loading && !state ? (
        <Spinner />
      ) : !state ? null : (
        <>
          {state.pending && working == null && (
            <Notice kind="info">
              The last import stopped before it was counted. Pick the file again to send the rest (nothing is counted twice), or{' '}
              <button type="button" className="link-brand import__finish" onClick={() => void finish()}>
                count what was sent
              </button>
              .
            </Notice>
          )}
          <ToggleRow
            title="Count songs played on YouTube too"
            hint="Music videos of songs in your library, played on youtube.com rather than in YouTube Music."
            on={state.video}
            disabled={working != null}
            onChange={(v) => void setVideo(v)}
          />
          {state.entries > 0 && (
            <>
              <SectionHead>What it came to</SectionHead>
              <dl className="facts">
                <div>
                  <dt>Listens counted</dt>
                  <dd>{n(state.listens)}</dd>
                </div>
                <div>
                  <dt>Too short to count</dt>
                  <dd>{n(state.short)}</dd>
                </div>
                <div>
                  <dt>Plays of songs you don't have</dt>
                  <dd>{n(state.missing)}</dd>
                </div>
                {!state.video && state.other > 0 && (
                  <div>
                    <dt>Played on YouTube, not counted</dt>
                    <dd>{n(state.other)}</dd>
                  </div>
                )}
              </dl>
              {state.misses.length > 0 && (
                <>
                  <SectionHead>Played most, not in your library</SectionHead>
                  <ol className="import__misses">
                    {state.misses.map((m) => (
                      <li key={m.title + '\u001f' + m.artist}>
                        <div className="import__row">
                          <span className="import__miss">
                            {m.title}
                            {m.artist && <span className="import__artist"> · {m.artist}</span>}
                          </span>
                          <span className="import__plays">{m.plays === 1 ? '1 play' : `${n(m.plays)} plays`}</span>
                        </div>
                        {m.artist && naming !== m.artist && (
                          <button type="button" className="link-brand import__same" disabled={working != null} onClick={() => void openNaming(m.artist)}>
                            {m.artist} is in my library
                          </button>
                        )}
                        {naming === m.artist && <NameAs name={m.artist} artists={artists} busy={working != null} onSave={(typed) => void saveName(m.artist, typed)} onCancel={() => setNaming(null)} />}
                      </li>
                    ))}
                  </ol>
                </>
              )}
              {(aliases.data?.length ?? 0) > 0 && (
                <>
                  <SectionHead>Names you matched</SectionHead>
                  <ul className="import__misses">
                    {aliases.data!.map((a) => (
                      <li key={a.name}>
                        <div className="import__row">
                          <span className="import__miss">
                            {a.name} <span className="import__artist">is {a.artist}</span>
                            {a.gone && <span className="import__gone"> · no artist of that name now: say it again below</span>}
                          </span>
                          <button type="button" className="link-brand import__same" disabled={working != null} onClick={() => void forgetName(a.name)}>
                            Undo
                          </button>
                        </div>
                      </li>
                    ))}
                  </ul>
                  <p className="import__note">Undo stops matching the name and takes back the listens it brought.</p>
                </>
              )}
              {(matches.data?.length ?? 0) > 0 && (
                <>
                  <SectionHead>Matched under another name</SectionHead>
                  <p className="import__note">What your history played under another title or artist, and the song in your library it counts for.</p>
                  <ol className="import__misses">
                    {matches.data!.slice(0, 50).map((m) => (
                      <li key={m.title + '\u001f' + m.artist + '\u001f' + m.track.id}>
                        <div className="import__row">
                          <span className="import__miss">
                            {m.title}
                            {m.artist && <span className="import__artist"> · {m.artist}</span>}
                            <span className="import__artist"> → </span>
                            {m.track.title}
                            <span className="import__artist"> · {m.track.artist}</span>
                          </span>
                          <span className="import__plays">{m.plays === 1 ? '1 play' : `${n(m.plays)} plays`}</span>
                        </div>
                      </li>
                    ))}
                  </ol>
                </>
              )}
              <SectionHead>Take it back</SectionHead>
              <p className="import__note">Removes every listen the import counted and everything it read. Listens from Roxy's own players stay.</p>
              <ConfirmButton label="Take back the import" confirm={`Press again to remove ${n(state.listens)} listens`} working="Removing…" takesBack onConfirm={takeBack} />
            </>
          )}
        </>
      )}
    </section>
  )
}

/** Asks which artist of the library a name of the history is: typed, with the library's artists offered. */
function NameAs({ name, artists, busy, onSave, onCancel }: { name: string; artists: MusicArtist[] | null; busy: boolean; onSave: (typed: string) => void; onCancel: () => void }) {
  const [typed, setTyped] = useState('')
  return (
    <form
      className="import__name"
      onSubmit={(e) => {
        e.preventDefault()
        onSave(typed)
      }}
    >
      <input
        className="finput"
        list="import-artists"
        value={typed}
        autoFocus
        placeholder={artists ? `Which artist is ${name}?` : 'Reading your artists…'}
        aria-label={`The artist in your library that ${name} is`}
        onChange={(e) => setTyped(e.target.value)}
      />
      <datalist id="import-artists">{artists?.map((a) => <option key={a.id} value={a.name} />)}</datalist>
      <button type="submit" className="btn btn--brand" disabled={busy || !artists || !typed.trim()}>
        Save
      </button>
      <button type="button" className="btn btn--grey" onClick={onCancel}>
        Cancel
      </button>
    </form>
  )
}
