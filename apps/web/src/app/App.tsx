import { Navigate, Route, Routes, useLocation } from "react-router";
import { useSession } from "./useSession";
import { useLoginRefresh } from "./whoAmI";
import { Login } from "../pages/Login";
import { Profiles } from "../pages/Profiles";
import { Home } from "../pages/Home";
import { Browse } from "../pages/Browse";
import { Lists } from "../pages/Lists";
import { Series } from "../pages/Series";
import { Movie } from "../pages/Movie";
import { SetupWizard, setupInProgressFor } from "../pages/Setup";
import { Suspense, useEffect, useState } from "react";
import { lazyPage, preloadPages } from "./lazyPage";
import { api } from "../api/client";
import { session } from "../api/session";
import { Spinner } from "../components/Skeleton";
import { useScrollVar } from "../hooks/useScrollVar";
import { PageErrorBoundary } from "../components/PageErrorBoundary";
import { mediaPass } from "./mediaPass";
import { PassNotice } from "./PassNotice";
import { NewBuildNotice } from "./NewBuildNotice";

// Loaded when first opened (and fetched ahead once the first page is idle): the player
// with its subtitle renderer, the account and admin pages, Discover, and the small pages
// few visits need. Home, Browse and the title pages stay in the first script.
const Watch = lazyPage(() => import("../pages/Watch"), (m) => m.Watch);
const AccountSection = lazyPage(() => import("../pages/account/AccountLayout"), (m) => m.AccountSection);
const Discover = lazyPage(() => import("../pages/Discover"), (m) => m.Discover);
const DiscoverTitle = lazyPage(() => import("../pages/DiscoverTitle"), (m) => m.DiscoverTitle);
const Legal = lazyPage(() => import("../pages/Legal"), (m) => m.Legal);
const MusicWrapped = lazyPage(() => import("../pages/MusicWrapped"), (m) => m.MusicWrapped);
const LinkEnter = lazyPage(() => import("../pages/LinkTv"), (m) => m.LinkEnter);
const LinkTv = lazyPage(() => import("../pages/LinkTv"), (m) => m.LinkTv);
const Music = lazyPage(() => import("../pages/Music"), (m) => m.Music);
const MusicArtist = lazyPage(() => import("../pages/Music"), (m) => m.MusicArtistPage);
const MusicAlbum = lazyPage(() => import("../pages/Music"), (m) => m.MusicAlbumPage);
const MusicPlaylist = lazyPage(() => import("../pages/Music"), (m) => m.MusicPlaylistPage);
const MusicMix = lazyPage(() => import("../pages/Music"), (m) => m.MusicMixPage);
const MusicSong = lazyPage(() => import("../pages/Music"), (m) => m.MusicSongPage);
const Manga = lazyPage(() => import("../pages/Manga"), (m) => m.Manga);
const MangaSeries = lazyPage(() => import("../pages/MangaSeries"), (m) => m.MangaSeriesView);
const MangaReader = lazyPage(() => import("../pages/MangaReader"), (m) => m.MangaReader);
const Podcasts = lazyPage(() => import("../pages/Podcasts"), (m) => m.Podcasts);
const PodcastShow = lazyPage(() => import("../pages/PodcastShow"), (m) => m.PodcastShow);
const ListenItem = lazyPage(() => import("../pages/ListenItem"), (m) => m.ListenItem);
const MusicDiscoverArtist = lazyPage(() => import("../pages/MusicDiscover"), (m) => m.MusicDiscoverArtistPage);
const MusicDiscoverAlbum = lazyPage(() => import("../pages/MusicDiscover"), (m) => m.MusicDiscoverAlbumPage);
const MusicDiscoverLike = lazyPage(() => import("../pages/MusicDiscover"), (m) => m.MusicDiscoverLikePage);

/** Signed out -> login; signed in without a profile -> "Who's watching?"; else the app. */
export default function App() {
  const s = useSession();
  const loc = useLocation();
  useScrollVar();
  useEffect(() => {
    window.scrollTo(0, 0);
  }, [loc.pathname]);
  // Browser-loaded art and video authenticate by cookie: get it before the first page
  // asks for a poster, or the first paint would be a row of broken images.
  const [cookieFor, setCookieFor] = useState<string | null>(null);
  useEffect(() => {
    const token = s?.token;
    if (!token) return;
    let live = true;
    // A refusal is asked again and said when it lasts (mediaPass): it was dropped here,
    // and every picture and song failed with nothing saying why (WG-9, WP-14).
    void mediaPass.renew().then(() => live && setCookieFor(token));
    return () => {
      live = false;
    };
  }, [s?.token]);
  // The selected profile may have been deleted on another device since this browser
  // picked it: check once per sign-in and profile (see session.forgetMissingProfile).
  const profileId = s?.profileId ?? null;
  useEffect(() => {
    if (!s?.token || !profileId) return;
    let live = true;
    api
      .profiles()
      .then((r) => {
        // Only for the profile it was asked about: a switch meanwhile is checked on its own.
        if (live && session.get()?.profileId === profileId)
          session.forgetMissingProfile(r.profiles.map((p) => p.id));
      })
      .catch(() => undefined);
    return () => {
      live = false;
    };
  }, [s?.token, profileId]);
  const signedIn = cookieFor != null && cookieFor === s?.token;
  // An admin may have changed this login's level since it signed in.
  useLoginRefresh(signedIn ? s?.token : undefined);
  useEffect(() => {
    if (signedIn) preloadPages();
  }, [signedIn]);
  // Bumped when the setup wizard finishes, so this reads its flag again.
  const [, setSetupDone] = useState(0);

  if (!s) return <Login />;
  // Signed in mid-setup (the wizard made this admin): back to the wizard, even after a reload.
  if (s.isAdmin && setupInProgressFor() === s.userId)
    return <SetupWizard onFinish={() => setSetupDone((n) => n + 1)} />;
  if (cookieFor !== s.token) return <Spinner />;
  // A TV's sign-in link works without a profile picked: the TV picks its own.
  if (
    !s.profileId &&
    loc.pathname !== "/profiles" &&
    !loc.pathname.startsWith("/link")
  )
    return <Navigate to="/profiles" replace />;

  // A page that throws shows an error in its place instead of blanking the whole site;
  // keyed by page, so going to another page starts clean. Every /watch/:id is one page:
  // keying by the full path rebuilt the player for each episode, which dropped
  // fullscreen on Next and Autoplay. resetKey still clears an error on any path change.
  // The account settings are one page too, with its own pages inside: keyed by the full
  // path, every link in its column rebuilt the column, and the keyboard's place in it was
  // lost (Tab started again from the top of the site).
  // So is the manga reader: going on to the next volume keeps fullscreen.
  const pageKey = loc.pathname.startsWith("/watch/") ? "/watch" : loc.pathname.startsWith("/manga/read/") ? "/manga/read" : /^\/account(\/|$)/.test(loc.pathname) ? "/account" : loc.pathname;
  return (
    <>
    <NewBuildNotice />
    <PassNotice />
    <PageErrorBoundary key={pageKey} resetKey={loc.pathname}>
      {/* A page whose script is still coming shows what the pages themselves show while
          their data is: the spinner, in the same place. */}
      <Suspense fallback={<Spinner />}>
      <Routes>
        <Route path="/profiles" element={<Profiles />} />
        <Route path="/" element={<Home />} />
        <Route path="/browse" element={<Browse />} />
        <Route path="/discover" element={<Discover />} />
        <Route path="/discover/:type/:tmdbId" element={<DiscoverTitle />} />
        <Route path="/lists" element={<Lists />} />
        <Route path="/account/*" element={<AccountSection />} />
        <Route path="/series/:id" element={<Series />} />
        <Route path="/movie/:id" element={<Movie />} />
        <Route path="/watch/:id" element={<Watch />} />
        <Route path="/music" element={<Music />} />
        <Route path="/music/artist/:id" element={<MusicArtist />} />
        <Route path="/music/album/:id" element={<MusicAlbum />} />
        <Route path="/music/playlist/:id" element={<MusicPlaylist />} />
        <Route path="/music/mix/:id" element={<MusicMix />} />
        <Route path="/music/song/:id" element={<MusicSong />} />
        <Route path="/music/wrapped" element={<MusicWrapped />} />
        {/* A page at the music source: its ref is a question, never a part of the path (a ref may hold a dot). */}
        <Route path="/music/discover/artist" element={<MusicDiscoverArtist />} />
        <Route path="/music/discover/album" element={<MusicDiscoverAlbum />} />
        <Route path="/music/discover/like" element={<MusicDiscoverLike />} />
        <Route path="/manga" element={<Manga />} />
        <Route path="/manga/series/:id" element={<MangaSeries />} />
        <Route path="/manga/read/:id" element={<MangaReader />} />
        <Route path="/podcasts" element={<Podcasts />} />
        <Route path="/podcasts/show/:id" element={<PodcastShow />} />
        <Route path="/podcasts/item/:id" element={<ListenItem />} />
        <Route path="/legal/:doc" element={<Legal />} />
        <Route path="/link" element={<LinkEnter />} />
        <Route path="/link/:code" element={<LinkTv />} />
        <Route path="*" element={<Navigate to="/" replace />} />
      </Routes>
      </Suspense>
    </PageErrorBoundary>
    </>
  );
}
