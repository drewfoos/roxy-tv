import { useState } from 'react'
import { api } from '../../api/client'
import type { DatabaseExamination, DatabaseInfo, DatabaseStatement } from '../../api/admin'
import { useAsync, usePoll } from '../../hooks/useAsync'
import { ActionButton, Notice, PanelHead, SectionHead, errorText } from '../../components/Form'
import { Spinner } from '../../components/Skeleton'
import { bytesText, countText, msText, sinceText, slowRuns, timesText } from './database'

/** How often the figures are asked for again while the page is in view. */
const REFRESH_MS = 10000

/**
 * Database (admin): what the server's own database is doing. Its size, how often and how
 * long anything had to wait for it, and the statements that cost the most since the
 * server started. A statement is shown as it is written in the server, with "?" where a
 * value went: the server keeps no value, so none can be shown.
 */
export function DatabasePage() {
  const { data, error, loading, reload } = useAsync('database', () => api.database())
  usePoll(reload, REFRESH_MS)
  return (
    <section className="acc-form">
      <PanelHead title="Database" sub="What the server's own database is doing: its size, the waits for it, and the statements that cost the most since the server started." />
      {error && <Notice kind="error">{error}</Notice>}
      {!data && (loading || !error) ? <Spinner /> : data ? <Figures d={data} /> : null}
      {data && <Health />}
    </section>
  )
}

/**
 * A look at the database's health, when the owner asks for one: the server reads the
 * whole database and says what it found. Nothing is changed by it, and the server never
 * runs it by itself.
 */
function Health() {
  const [found, setFound] = useState<DatabaseExamination | null>(null)
  const [error, setError] = useState('')
  const look = async (deep: boolean) => {
    setError('')
    try {
      setFound(await api.databaseCheck(deep))
    } catch (e) {
      setFound(null)
      setError(errorText(e))
      return false
    }
  }
  const wrong = found ? found.checks.filter((c) => !c.ok).length : 0
  // What could not be looked at is said beside "nothing is wrong", not hidden by it.
  const skipped = found ? found.checks.filter((c) => c.ok && c.skipped).length : 0
  return (
    <>
      <SectionHead>Check the database</SectionHead>
      <p className="acc-foot">The server reads the whole database and says whether anything in it is wrong. Nothing is changed by it. Reading every index as well takes about twice as long.</p>
      <div className="acc-actions">
        <ActionButton onClick={() => look(false)}>Check now</ActionButton>
        <ActionButton kind="grey" onClick={() => look(true)}>
          Check every index too
        </ActionButton>
      </div>
      {error && <Notice kind="error">{error}</Notice>}
      {found && (
        <>
          <Notice kind={found.ok ? 'ok' : 'error'}>
            {found.ok
              ? `Nothing is wrong${skipped > 0 ? ' in what was looked at' : ''}. Looked at in ${msText(found.tookMs)}${found.deep ? ', every index included' : ''}${skipped > 0 ? `; ${skipped === 1 ? 'one check' : `${countText(skipped)} checks`} could not be made, marked below` : ''}.`
              : `${wrong === 1 ? 'One thing is' : `${countText(wrong)} things are`} wrong. A copy of the database from before it went wrong is the way back: see the server's backups.`}
          </Notice>
          {found.build === 'newer' && <Notice>A newer build of the server has migrated this database: only what this build knows of was looked at.</Notice>}
          <ul className="dbq dbq--checks">
            {found.checks.map((c) => (
              <li key={c.name} className="dbq__row">
                <span className="dbq__figures">
                  <b>{c.name}</b>
                  <span className={c.ok ? undefined : 'dbq__warn'}>{!c.ok ? 'Wrong' : c.skipped ? 'Not looked at' : 'Fine'}</span>
                  <span>{msText(c.ms)}</span>
                </span>
                <span className="dbq__found">{c.detail}</span>
              </li>
            ))}
          </ul>
        </>
      )}
    </>
  )
}

function Figures({ d }: { d: DatabaseInfo }) {
  const waitedShare = d.statements > 0 ? d.connections.waits / d.statements : 0
  // The connections that only read, when the server was started with some.
  const readers = d.readers && d.readers.count > 0 ? d.readers : null
  return (
    <>
      <div className="np-stats">
        <Tile label="Size" value={bytesText(d.file.bytes)} sub={d.file.freeBytes > 0 ? `${bytesText(d.file.freeBytes)} of it unused` : 'Nothing unused inside it'} />
        <Tile label="Written, not yet moved over" value={bytesText(d.file.logBytes)} sub="The write-ahead log on disk" />
        <Tile label="Statements" value={countText(d.statements)} sub={`counted for ${sinceText(d.since)}${d.errors > 0 ? `, ${countText(d.errors)} failed` : ''}`} />
      </div>
      <dl className="facts">
        <Fact name="Connections">
          {readers
            ? `One that writes, ${countText(readers.count)} that only read`
            : d.connections.max === 1
              ? 'One, shared by everything'
              : `${d.connections.open} open of ${d.connections.max}`}
          {d.connections.busy + (readers?.busy ?? 0) > 0 ? `, ${d.connections.busy + (readers?.busy ?? 0)} in use now` : ''}
        </Fact>
        <Fact name={readers ? 'Waited to write' : 'Waited for a connection'}>
          {d.connections.waits > 0
            ? `${countText(d.connections.waits)} times, ${msText(d.connections.waitedMs)} in all (${msText(d.connections.waitedMs / d.connections.waits)} a wait${waitedShare >= 0.01 ? `, ${Math.round(waitedShare * 100)}% of statements` : ''})`
            : 'Never'}
        </Fact>
        {readers && (
          <Fact name="Waited to read">
            {readers.waits > 0 ? `${countText(readers.waits)} times, ${msText(readers.waitedMs)} in all (${msText(readers.waitedMs / readers.waits)} a wait)` : 'Never'}
          </Fact>
        )}
        {readers && (
          <Fact name="Write-ahead log emptied">
            {readers.logEmptied > 0
              ? `${timesText(readers.logEmptied)}, last ${sinceText(readers.logEmptiedAt)} ago (${bytesText(readers.lastLogBytes)}, reads held ${msText(readers.lastPausedMs)})`
              : 'Not yet (it is emptied past 32 MB, and when the server stops)'}
            {readers.gaveUp > 0 ? `; given up ${timesText(readers.gaveUp)} with a read under way` : ''}
          </Fact>
        )}
        <Fact name="Transactions">
          {d.transactions.count > 0 ? `${countText(d.transactions.count)}, the longest open ${msText(d.transactions.maxMs)}` : 'None yet'}
        </Fact>
        <Fact name="Planner statistics">{d.statistics?.gatheredAt ? `Gathered ${sinceText(d.statistics.gatheredAt)} ago` : 'Not gathered yet'}</Fact>
        {d.prepared && (
          <Fact name="Statements kept prepared">
            {d.prepared.on ? `${countText(d.prepared.kept)}, run ${countText(d.prepared.reused)} times without being read again` : 'Turned off (ROXY_DB_PREPARED=0)'}
          </Fact>
        )}
        <Fact name="Statement texts kept">{countText(d.texts)}</Fact>
      </dl>

      <SectionHead>What cost the most time</SectionHead>
      <Statements rows={d.top} d={d} empty="Nothing has run yet." />
      <SectionHead>The slowest single runs</SectionHead>
      <Statements rows={d.slowest} d={d} empty="Nothing has run yet." />
      <p className="acc-foot">
        Counted since the server started {sinceText(d.since)} ago. A statement slower than {msText(d.slowFromMs)} is also written to the server's log. Values are never kept: a ? stands
        where one was.
      </p>
    </>
  )
}

function Tile({ label, value, sub }: { label: string; value: string; sub: string }) {
  return (
    <div className="np-stat">
      <span className="np-stat__label">{label}</span>
      <span className="np-stat__value">{value}</span>
      <span className="np-stat__sub">{sub}</span>
    </div>
  )
}

function Fact({ name, children }: { name: string; children: React.ReactNode }) {
  return (
    <div>
      <dt>{name}</dt>
      <dd>{children}</dd>
    </div>
  )
}

function Statements({ rows, d, empty }: { rows: DatabaseStatement[]; d: DatabaseInfo; empty: string }) {
  if (rows.length === 0) return <Notice>{empty}</Notice>
  return (
    <ol className="dbq">
      {rows.map((s) => {
        const slow = slowRuns(s, d.bucketsMs, d.slowFromMs)
        return (
          <li key={s.text} className="dbq__row">
            <code className="dbq__text">{s.text}</code>
            <span className="dbq__figures">
              <span>
                <b>{msText(s.totalMs)}</b> in all
              </span>
              <span>{countText(s.count)} runs</span>
              <span>{msText(s.meanMs)} each</span>
              <span>slowest {msText(s.maxMs)}</span>
              {slow > 0 && <span className="dbq__warn">{countText(slow)} slow</span>}
              {s.errors > 0 && <span className="dbq__warn">{countText(s.errors)} failed</span>}
            </span>
          </li>
        )
      })}
    </ol>
  )
}
