# Manga (v1)

The manga part of the native API (`native.md` has the rules that hold everywhere). Every
route here needs a signed-in user; how far one is and how one reads a series belong to the
profile named by `X-Roxy-Profile`.

## How manga is read

- **Folders.** An admin adds manga folders (Library settings, or `ROXY_MANGA_ROOTS`, comma
  separated, on first start). They are looked at every so often, and read only.
- **A volume is a file**: `.cbz`, `.cbr`, `.zip` or `.rar`. What it is, is seen from its
  bytes, not its name (a `.cbz` is as often a RAR). Pages are its pictures in the order
  their names count (`p2` before `p10`).
- **A series is a folder**, called `Series (2018)`. A folder inside it is another
  **edition** of the series, or its **extras** (artbooks, fanbooks). An edition is named by
  its publisher when most of its files say who that is. A volume beside the folders is a
  series by itself.
- **A volume's number** comes from its file name (`v01`, `Vol.01-04`, `c012`, `#3`), its
  chapters from the names of its pages where those say them.
- **A strip** is a volume whose pages are the pieces of one tall drawing (a webtoon); it
  is seen from the pages' shapes.
- **Descriptions, scores and pictures** come from AniList, by the folder's name and year,
  and only when both fit. A folder AniList does not know keeps its own name and cover.
- **Covers.** A series shows its first volume's own cover, or AniList's when that volume
  does not begin with a picture in colour. A volume without a cover shows the one the same
  volume has in another edition, else its first page; a strip shows a piece of itself.
- **A file that is moved or renamed** keeps how far everybody is in it. One that is gone is
  hidden, and kept for 90 days in case it comes back. A folder that cannot be read, or is
  empty where there were volumes, changes nothing (`leftAlone` in the scan's words).

## Routes

| Route | Answer |
|---|---|
| `GET /v1/manga` | `{continue: [{series, volume, next}], series: [series]}`: what to go on with (the last read first; `next`: not begun, the one before it was finished), and every series by title |
| `GET /v1/manga/shelf` | `{series: [{id, title, volumes, backs}]}`: every volume, for a shelf; of a series' editions the one being read, else the first |
| `GET /v1/manga/backs/{name}?x=1\|2` | The backs of up to 40 books on one JPEG, side by side, each 64 x 240 pixels (`x=2`: twice that). `backs` (here and on an edition) names a run's sheets in the order of its volumes; a name goes by the covers, so a sheet may be kept for good |
| `GET /v1/manga/series/{id}` | `{series, editions: [{id, name, kind, volumes}], continue?, choices, anime}`; `kind` is `main`, `other` or `extra`; `anime` are the library's own titles made from it |
| `PATCH /v1/manga/series/{id}/choices` | How the profile reads the series: `{mode?, direction?, shifted?, editionId?, favorite?}`, answered with all of them. `mode` is `single`, `double` or `strip`, `direction` `rtl` or `ltr`; `""` takes a choice back |
| `GET /v1/manga/volumes/{id}` | What a reader needs: `{series, volume, edition, pages: [[width, height]], chapters: [{page, name, title?}], choices, version, previous?, next?}`. A page the server cannot measure is `[0, 0]` |
| `GET /v1/manga/volumes/{id}/pages/{n}` | Page `n`, from 0, as the file holds it. With `?v=<version>` it may be kept for good; with `&w=<px>` (at most 1920) a JPEG of it no wider than that, or the page itself where a copy would be no smaller: for a page slider, and for reading over a slow line. 422 when the page is damaged or cannot be made smaller |
| `PUT /v1/manga/volumes/{id}/progress` | `{page, finished?, readAt?}` -> `{saved}`. The last page finishes the volume. `readAt` is when it was read: an older word than the server's changes nothing (`saved: false`), so a reader may tell a place late |
| `POST /v1/manga/read` | `{volumes: [id], read}` -> 204: marks up to 2,000 volumes read, or not read |
| `GET /v1/manga/art/{hash}?w=<px>` | A cover or a banner, by the hash a series or a volume names |

Admin:

| Route | Answer |
|---|---|
| `GET /v1/manga/folders` | `{folders: [{id, name, root, reachable, volumes}], scan}` |
| `POST /v1/manga/folders` | `{path, name}` -> the folder, and a scan starts. 400 for one inside another folder of the server's |
| `DELETE /v1/manga/folders/{id}` | 204. The files stay; what was read is kept for when the folder is added again |
| `GET`, `POST /v1/manga/scan` | What the scanner does; start one |

A browser's `<img>` opens pages and pictures with its cookie (`docs/SECURITY.md`).

## A reader's rules

- Nobody has chosen: a strip is read as one, else two pages side by side where the window
  is wide enough, else one; right to left.
- Two pages: the cover stands alone, and so does a page wider than tall. `shifted` moves
  the pairs by one page.
- Opening a volume is not reading: a place is told once a page was turned.
- A place the server did not take is kept with its time and told again.
