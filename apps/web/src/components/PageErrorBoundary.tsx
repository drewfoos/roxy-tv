import { Component, type ErrorInfo, type ReactNode } from 'react'
import { retryFailedPages } from '../app/lazyPage'
import { newBuild } from '../app/newBuild'

/**
 * Catches a page that throws while rendering. Without it React unmounts everything and
 * the site goes blank; with it the page shows what went wrong and the way home.
 */
export class PageErrorBoundary extends Component<{ children: ReactNode; resetKey?: string }, { error: Error | null }> {
  state: { error: Error | null } = { error: null }

  // The boundary is kept across some path changes (episode to episode on the watch page):
  // an error shown for one path must not stay for the next.
  componentDidUpdate(prev: { resetKey?: string }) {
    if (this.state.error && prev.resetKey !== this.props.resetKey) this.setState({ error: null })
  }

  static getDerivedStateFromError(error: Error) {
    return { error }
  }

  componentDidCatch(error: Error, info: ErrorInfo) {
    console.error('page crashed', error, info.componentStack)
    // The usual cause of a crash in a page left open: a newer build of the server's.
    void newBuild.look(true).then((newer) => newer && this.forceUpdate())
    // A page whose script did not load is asked for again at its next visit.
    retryFailedPages()
  }

  render() {
    if (!this.state.error) return this.props.children
    return (
      <div className="page-error">
        <h1>This page hit a problem</h1>
        {/* JavaScript's own words ("Cannot read properties of undefined") go to the console only (WG-16). */}
        <p className="notice notice--error">
          {this.state.error.name === 'Said' && this.state.error.message
            ? this.state.error.message
            : `Something on this page broke. Reloading the page usually mends it${newBuild.get() ? ': Roxy was updated since this page was opened' : ''}.`}
        </p>
        <div className="page-error__actions">
          <button type="button" className="btn btn--brand" onClick={() => window.location.reload()}>
            Reload
          </button>
          <a className="btn btn--grey" href="/">
            Go home
          </a>
        </div>
      </div>
    )
  }
}
