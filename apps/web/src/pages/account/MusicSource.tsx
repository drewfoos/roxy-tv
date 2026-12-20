import { useEffect, useState } from 'react'
import { SAVED_KEY } from '../../api/admin'
import { discover, type MusicSourceAbout } from '../../api/musicDiscover'
import { refreshLogin } from '../../app/whoAmI'
import { useAsync } from '../../hooks/useAsync'
import { ActionButton, Field, Notice, PanelHead, SecretInput, TextInput, errorText } from '../../components/Form'
import { Spinner } from '../../components/Skeleton'

/** What a source says it can do, in words. */
const CAN: Record<string, string> = {
  similar: 'suggests songs like a song',
  resolve: 'knows songs by name',
  search: 'can be searched',
  artist: 'has artists’ pages',
  album: 'has albums’ pages',
  art: 'has pictures',
  fetch: 'fetches songs',
}

const HEAD = (
  <PanelHead
    title="Music source"
    sub="Where music Discover gets its suggestions, and what fetches a song you ask for. A music source is a service you run yourself, on your own network; Roxy knows it by an address and a key, as it knows Sonarr and Radarr."
  />
)

/**
 * Music source (admin): the address and key of the service behind music Discover. The
 * key is never shown back: a saved one comes as eight dots, which stand for it only at
 * the address it was saved for.
 */
export function MusicSourcePage() {
  const { data, error, loading, fresh, reload } = useAsync('music-source', () => discover.source())
  const [url, setUrl] = useState('')
  const [key, setKey] = useState('')
  const [filled, setFilled] = useState(false)
  const [about, setAbout] = useState<MusicSourceAbout | null>(null)
  const [err, setErr] = useState<string | null>(null)
  // Filled from the server's answer, not from what was kept of an earlier visit.
  useEffect(() => {
    if (data && fresh && !filled) {
      setUrl(data.url)
      setFilled(true)
    }
  }, [data, fresh, filled])

  if (!filled) {
    if (!error && (loading || !fresh)) return <Spinner />
    return (
      <section className="acc-form">
        {HEAD}
        <Notice kind="error">{error ?? 'The server sent no settings.'}</Notice>
        <div className="acc-actions">
          <ActionButton kind="grey" onClick={() => reload()}>
            Try again
          </ActionButton>
        </div>
      </section>
    )
  }
  const saved = data?.apiKey === SAVED_KEY
  // The saved key stands only for the saved address: with another one typed, a key is needed.
  const sameAddress = !!data && url.trim().replace(/\/+$/, '').toLowerCase() === data.url.trim().replace(/\/+$/, '').toLowerCase()
  const keyToSend = key.trim() || (saved && sameAddress ? SAVED_KEY : '')
  const test = async () => {
    setErr(null)
    setAbout(null)
    try {
      setAbout(await discover.testSource(url.trim(), keyToSend))
    } catch (e) {
      setErr(errorText(e))
      return false
    }
  }
  const save = async () => {
    setErr(null)
    try {
      const now = await discover.saveSource(url.trim(), url.trim() ? keyToSend : '')
      setUrl(now.url)
      setKey('')
      setAbout(null)
      await reload(true)
      // This browser shows Discover (or stops showing it) from now, not from its next visit.
      void refreshLogin().catch(() => undefined)
    } catch (e) {
      setErr(errorText(e))
      return false
    }
  }
  const removing = !url.trim()
  return (
    <section className="acc-form">
      {HEAD}
      <Notice kind={data?.on ? 'ok' : 'info'}>
        {!data?.configured
          ? 'No music source is set up. Music Discover is not shown.'
          : data.on
            ? 'A music source is set up and answers: music Discover is shown.'
            : 'A music source is set up, and has not answered yet. Music Discover is shown once it does.'}
      </Notice>
      <Field label="Address (http://host:port, with any base path)" hint="Leave it empty and save to take the source away.">
        <TextInput value={url} onChange={setUrl} placeholder="http://192.168.1.10:8686" autoComplete="off" />
      </Field>
      <Field label="Key" hint="The key the source was set up with. A saved key stays unless you type a new one; for another address it must be typed again.">
        <SecretInput label="music source key" value={key} onChange={setKey} placeholder={saved && sameAddress ? 'Saved. Paste a new key to replace it' : undefined} />
      </Field>
      <div className="acc-actions">
        <ActionButton kind="grey" onClick={test} disabled={removing || !keyToSend}>
          Test connection
        </ActionButton>
        {about && (
          <span className="ffield__hint">
            {about.name} {about.version}
          </span>
        )}
      </div>
      {about && (
        <Notice kind="ok">
          It answers as a music source (protocol {about.protocol}):{' '}
          {about.can
            .map((c) => CAN[c])
            .filter(Boolean)
            .join(', ') || 'it says nothing of what it can do'}
          .{!about.can.includes('fetch') && ' It suggests, and does not fetch: Discover will have no Get.'}
        </Notice>
      )}
      {err && <Notice kind="error">{err}</Notice>}
      <div className="acc-actions">
        {/* With no address there is one thing to do, and only when a source is set up: take it away. */}
        <ActionButton onClick={save} done="Saved" disabled={removing ? !data?.configured : !keyToSend}>
          {removing && data?.configured ? 'Take the source away' : 'Save'}
        </ActionButton>
      </div>
      <p className="acc-foot">
        The source is told the songs it is asked about: what the profiles play (to suggest songs like them), the songs of an imported history the library lacks, what is searched for on the Discover pages, and who asks for a song. Changing the address ends the
        gets that are under way.
      </p>
    </section>
  )
}
