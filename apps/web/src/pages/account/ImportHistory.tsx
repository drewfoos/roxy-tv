import { useRef, useState } from 'react'
import { music, type ImportSummary } from '../../api/music'
import { useSession } from '../../app/useSession'
import { LoadError } from '../../components/Connection'
import { ConfirmButton, Notice, PanelHead, SectionHead, ToggleRow, errorText } from '../../components/Form'
import { Spinner } from '../../components/Skeleton'
import { useAsync } from '../../hooks/useAsync'
import { sendInPieces, takeoutEntries } from '../../music/takeout'

const n = (x: number) => x.toLocaleString()

/** What a stopped import adds to its error: how far it came, and how to finish it. */
export const stoppedAfter = (sent: number) => (sent === 0 ? '' : ` ${n(sent)} entries were sent before it stopped: pick the file again to send the rest. Nothing is counted twice.`)

/** A file's text (FileReader: read the same in every browser). */
function readText(f: File): Promise<string> {
  return new Promise((resolve, reject) => {
    const r = new FileReader()
    r.onload = () => resolve(String(r.result ?? ''))
    r.onerror = () => reject(new Error('The file could not be read.'))
    r.readAsText(f)
  })
}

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
  const file = useRef<HTMLInputElement>(null)
  const state = shown ?? data

  const importFile = async (f: File) => {
    setErr(null)
    setSaid(null)
    let sentSoFar = 0
    try {
      setWorking('Reading the file…')
      const entries = takeoutEntries(await readText(f))
      const { read } = await sendInPieces(entries, (piece) => music.importTakeout(piece), (done) => {
        sentSoFar = done
        setWorking(`Sending ${n(done)} of ${n(entries.length)} entries…`)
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
                        <span className="import__miss">
                          {m.title}
                          {m.artist && <span className="import__artist"> · {m.artist}</span>}
                        </span>
                        <span className="import__plays">{m.plays === 1 ? '1 play' : `${n(m.plays)} plays`}</span>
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
