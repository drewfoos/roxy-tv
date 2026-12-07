# Comments (from Trakt)

What people wrote about an episode, read from [Trakt](https://trakt.tv). Read only: nobody
signs in to Trakt through Roxy, and nothing is posted.

**Off until the server's owner enters a Trakt API key** (Account → Keys; the "Client ID" of
an app made under *Settings → Your API apps* at Trakt, which needs a Trakt account with a
verified GitHub account). The key is the owner's own: Roxy ships none.

**What Trakt learns.** With a key set, opening an episode's comments makes the *server*
ask Trakt for them: Trakt sees the server's address, the key, and which show and episode
it is. It is told nothing about who asked. Nothing is asked of Trakt for a title whose
comments nobody opens, and nothing at all without a key.

Trakt's terms apply to the key's owner (its API Use Policy and branding guide); among
them, an API app that is not used for 30 days is deleted, and its key stops working. A
server for a household stays on Trakt's "Development" kind of app: nobody signs in, and
only public comments are read. The notice that policy asks for ("Roxy uses Trakt but is
not endorsed or certified by Trakt") is in the Terms the apps show and beside the key.

**Where the section is.** `GET /v1/auth/me` carries `comments: true` on a server with a
key. Clients have a comments section only then: on a server without one there is nothing,
for its owner too, rather than a heading that shows and goes. The web asks for an
episode's comments when the section is on screen or about to be (a tall window shows it
at once; otherwise it is scrolled to); the phone when its Comments row is opened; the TV
has none.

## Routes

All need a signed-in user; the settings routes need an admin.

### `GET /v1/items/{id}/comments?sort=&page=`

A page (20) of the top-level comments of an episode. `sort`: `likes` (default), `newest`,
`oldest`, `replies`.

```json
{
  "enabled": true,
  "source": "trakt",
  "url": "https://trakt.tv/shows/the-show/seasons/1/episodes/3",
  "known": true,
  "sort": "likes",
  "sorts": ["likes", "newest", "oldest", "replies"],
  "page": 1, "pages": 3, "total": 42,
  "comments": [
    {
      "id": 8,
      "parts": [{"text": "The best episode. "}, {"text": "She wins.", "spoiler": true}],
      "spoiler": false,
      "likes": 17, "replies": 1,
      "createdAt": "2019-01-25T08:30:00Z",
      "user": "Sean R",
      "rating": 8
    }
  ]
}
```

- `enabled: false`: the server has no key (it was taken away since the client last read
  `/v1/auth/me`). Nothing else is set; show nothing.
- `known: false` with no `problem`: Trakt has no such episode or show (a fan edit, a
  special numbered otherwise, an item that is not an episode). There is nothing to show.
- `problem`: why there are no comments just now. `key`: Trakt refuses the server's key;
  `busy`: Trakt asked for a pause (it is not asked again until the pause is over);
  `down`: no answer from Trakt. The answer is still `200`: the page it sits on is fine.
- `parts`: the comment's text, cut where Trakt's `[spoiler]…[/spoiler]` tags were. A part
  with `spoiler: true`, and the whole of a comment with `spoiler: true`, is to be kept
  covered until the reader uncovers it. **Text is text**: it is Trakt users' writing and
  may hold markdown or angle brackets; a client shows it as it is and builds no markup
  from it.
- `rating`: what the writer gave the episode, 1 to 10, when they rated it.
- `url`: the episode's page at Trakt, for a "from Trakt" link.

An episode is found at Trakt by its show's TMDB, TheTVDB or IMDb id and the episode's
season and number as Roxy has them (TMDB's numbering, which is Trakt's for nearly every
show). Where the numbering differs, the comments of the episode Trakt has under that
number are shown, or none.

### `GET /v1/comments/{id}/replies?page=`

The replies to one comment (50 a page), oldest first; the same shape, without `url` and
`sort`.

### `GET /v1/settings/trakt`, `PUT /v1/settings/trakt`

`{"clientId": "••••••••", "enabled": true}`. `PUT {"clientId": "…"}` sets the key; an
empty one turns comments off; the dots a `GET` gave leave it as it is. A new key is tried
once: one Trakt refuses is not saved (`400`, `code: "trakt_key"`).

## What the server keeps, and how much it asks

A page read from Trakt is served again for 30 minutes before it is asked for anew ("Trakt
has no such episode" for six hours, a failed ask for one minute), and a show's place at
Trakt for 30 days (that Trakt does not have it: one day). Comments are kept in memory only
and are not written to the database.

The server decides how much goes out to Trakt, whatever its clients ask for:

- **A budget.** At most 200 requests in five minutes in all, and 80 for one account (Trakt
  allows a key 500 in five minutes from one address). Past it nothing is sent and the
  answer is `problem: "busy"`; what is kept is still served.
- **One ask for one page.** Several readers opening the same episode at the same moment
  wait for one request.
- **Left alone after a refusal.** After a 429, for as long as Trakt asked; after no answer
  or a server error, 30 seconds; after Trakt refuses the key, 10 minutes or until the
  owner enters a key again. No page is asked for meanwhile.
- **An ask outlives its reader.** Somebody leaving the page does not end the request to
  Trakt: its answer is kept for the next reader.

Opening an episode's comments is one request to Trakt (two the first time a show is
opened), and each "replies" opened is one more.

## The key

The Client ID is kept in the server's settings (its database), is never sent back by the
API (a `GET` gives dots) and is in no log line or error. It goes out in one header of the
requests to `api.trakt.tv`, over TLS, and nowhere else: a redirect is not followed, and
the apps never hold it. Only something shaped like a client id (letters, digits, `-`,
`_`, `.`) is kept or sent. Only an admin can set it, and it reaches the server the way
the admin's own sign-in does: over plain http that is readable on the network between
the browser and the server, so set it from the home network or over an encrypted address.
