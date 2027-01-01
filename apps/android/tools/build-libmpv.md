# Building libmpv-roxy (custom libmpv-android AAR)

Output: `app/libs/libmpv-roxy-1.0.0-pl7.387-p26.aar` (23,411,240 bytes,
sha256 `9A59D2E1CECD6885E5617E2629D7946DEBEB5E01E1F5B29E2236AD071CC2391B`, built 2026-12-31 in the
container, see "Environment"), with Roxy's patches (see "Patches"). Earlier ones are listed under
"History" at the end.

It stands in for `dev.jdtech.mpv:libmpv:1.0.0`: same package `dev.jdtech.mpv`, and the MPVLib API is
that one's plus `attachOsdSurface` / `detachOsdSurface` (wrapper.patch). Two pins changed, and two
of FFmpeg's options:

| dep        | 1.0.0    | roxy        | why |
|------------|----------|-------------|-----|
| libplacebo | 7.360.1  | **7.387.0** | GL sync-object leak fix c93aa134 (vo=gpu-next purple/frozen after 15-20 min), AV1 film-grain GLES fix a701ba4 |
| libass     | 0.17.4   | **0.17.5** + patches | the 0.17.5 tag, then upstream master to 580dbad, its fixes to 09cf8a21 and the threads of the web's libass (libass/0001, 0012, 0002 below): built with its threads (`--enable-pthreads`, required: `scripts/libass.sh`, recipe.patch; `-O3` was tried for the 32-bit build's C kernels and was no faster on the TV) |
| mpv        | 0.41.0   | **0.42.0**  | an OSS-Fuzz stack over-read in external-file autoloading (OSV-2026-728; the phone's downloads load their sidecars that way) and the ytdl_hook advisory (CVE-2026-123095; the app turns scripts off). Every option and property name the app uses was looked for in 0.42's source before it shipped |
| HarfBuzz, dav1d, fribidi, fontconfig | 14.1.0, 1.5.3, 1.0.16, 2.17.1 | **15.2.0, 1.5.5, 1.0.18, 2.18.4** | the newest of each, so the nightly CVE check (`~/ops/cve-check`) has nothing to accept for them (HarfBuzz's WebAssembly shaper advisories end at 14.6.0) |
| FFmpeg     | 8.1      | **8.1.4**   | the app plays files as they are, so FFmpeg's decoders read whatever a download carries: 8.1.0 has PixelSmash (CVE-2026-8461, a heap overflow in the MagicYUV decoder, CVSS 8.8, fixed in 8.1.2) and the decoder and demuxer fixes of 8.1.3 and 8.1.4 |
| mbedtls    | 3.6.6    | **3.6.8**   | FFmpeg's TLS (an https address): the fixes of 3.6.7 and 3.6.8 |
| libxml2    | 2.15.2   | **2.15.4**  | fontconfig's: the heap and stack overflows fixed in 2.15.4 (CVE-2026-86140, CVE-2026-86142; fontconfig reads only its own configuration with it) |
| FreeType   | 2.14.3   | **2.15.0**  | fonts come inside the files (Matroska attachments) and FreeType reads them in the app: 2.14.3 has an out-of-bounds read in variable fonts (CVE-2026-50811), a heap overflow from a crafted colour font (CVE-2026-49919) and a CID loader denial of service fixed in 2.15.0 (CVE-2026-95512) |
| FFmpeg, option | every muxer off | **`--enable-muxer=spdif`** | mpv wraps AC3 and DTS for a soundbar ("passthrough", `audio-spdif`) with FFmpeg's S/PDIF muxer. Without the muxer mpv's passthrough decoder fails on its first packet and says nothing: no sound output is opened, and the file's start never ends (a spinner for good). So it was in every library up to p4, and in `dev.jdtech.mpv:libmpv:1.0.0` itself. |
| FFmpeg, option | every encoder off | **`--enable-encoder=ac3`** | For surround in a format a soundbar on HDMI ARC does not take (E-AC3, AAC, Opus, FLAC, TrueHD): decoded, it arrives there as stereo, because ARC carries PCM with two channels. mpv's `lavcac3enc` filter encodes it once to Dolby Digital (640 kbit/s) with this encoder and wraps it as a passthrough stream, which goes out like a track's own AC-3 (mpv/0002). The app puts the filter into the chain only for such a track (`SoundWay`): what the soundbar takes goes untouched, stereo is decoded and never encoded, and an output that takes PCM surround gets the decoded sound. |
| FFmpeg, option | every filter off | **`--enable-filter=alimiter,aresample`** | A track of more than six channels folded to 5.1 (for the Dolby Digital encoder, or an output that takes six channels unmixed) went over full scale: mpv sums the back and side channels, +3.6 dBFS from a -1 dBFS tone in phase on both, which the encoder and the output clip (Kodi audit, audio 9). The app holds the fold under -1 dBFS with FFmpeg's limiter, the server's downmix numbers (`Sound.foldFilter`: `format=channels=5.1,lavfi=[alimiter=limit=0.891251:level=false:latency=true]`); libavfilter puts its resampler before the limiter by itself (the limiter takes doubles only), and mpv's own buffer source and sink are always built. Without the two filters the chain does not open and the track has no sound, so the app uses it only under `Libmpv.HAS_LIMITER`, which `LibmpvFeaturesTest` holds to what the AAR's `libavfilter.so` has. |

## Patches
`tools/libmpv-patches/<dep>/*.patch` are applied to the dependency's sources by the build's own
`patch.sh` (copied to `buildscripts/patches/` first). Two more are applied to libmpv-android itself:
`recipe.patch`, the change to its build scripts (the pins and the FFmpeg option above and the ABI
list, the same text as in "Steps" below), and `wrapper.patch`, an addition to its JNI wrapper. `LibmpvPatchTest` checks the
shipped AAR for each patch. To change one: edit the sources under
`~/build/libmpv/libmpv-android/buildscripts/deps/<dep>`, write `git diff` over the patch file, and
build (the build resets the sources and applies the files).

| patch | what it fixes |
|-------|---------------|
| `ffmpeg/0001-mediacodec-end-of-stream.patch` | FFmpeg's MediaCodec decoder answered "send more" (EAGAIN) after the last packet when a dequeue brought something other than a frame. mpv hands the end of its input over once, so it then waited for ever: the video never ended. Seen on the TCL Google TV (MediaTek `c2.mtk.hevc.decoder`), which reports an output format change with the last frame of an HDR stream: the film froze on its last picture, never closed, and a seek into its last seconds spun for good. Same code in FFmpeg master on 2026-11-23 (not fixed upstream). |
| `ffmpeg/0002-mediacodec-feed-loop-deadline.patch` | FFmpeg's MediaCodec decoder asked both of the codec's ports again, with no limit, while the codec took no input and gave no output. A codec that stopped for good (a hung decoder, a consumer holding every output buffer) kept mpv's core in that loop for ever: the call into mpv never came back, so the player was never destroyed and the next file opened its decoder beside the dead one; one stopped before its first frame also pinned a core. Past 5 s of that (`STALL_GIVE_UP_US`, the figure of 0001's drain) the decoder says so ("The codec took no input and gave no output for 5 s: given up on") and every call is an error until a flush, so mpv's three strikes come at once and its next way of decoding takes over. Before the codec's first frame, with its input full, the wait is made on the input side (2 ms at a time) instead of asking both ports again at once (~1,000 calls and 60 ms of a core for a 60 ms first frame; with it 38-49 calls and 2.7 ms). A desktop harness of the decoder over a stand-in codec (decoding audit 2026-12-20): stuck before, errors in 5.0-5.5 s with it; normal play, seeks, starts and a 3 s stall unchanged. The cost: a codec that stands still 5-8 s and then goes on (none known) is given up on instead of freezing that long. |
| `ffmpeg/0003-tls-mbedtls-the-systems-certificates.patch` | An HTTPS stream was not checked at all (network audit N7, 2026-12-20): mpv turns `tls-verify` on only with libcurl or FFmpeg 63, and FFmpeg's mbedtls has no store of trusted certificates of its own (verifying with no CA file given refused every server). So whoever answered on the way could read the media token in the stream's header, or serve another stream. Where no CA file is given and the peer is to be verified, FFmpeg now reads the system's trusted certificates, as the app's other connections trust them (the system's, not the user's): Conscrypt's updatable copy (`/apex/com.android.conscrypt/cacerts`, Android 14 on), else `/system/etc/security/cacerts`, one certificate a file, PEM after its printed form; read once for the process and shared by every connection (a seek opens a new one), and refused with a word when neither folder has any. mpv/0016 turns verifying on. Checked by `tools/libmpv-check/run.sh tls`. |
| `mpv/0001-mediacodec-embed-subtitle-surface.patch` | `vo=mediacodec_embed` (the decoder fills the surface itself: what native HDR uses) could show no subtitles. With `--android-osd-wid=<Surface>` it draws mpv's own subtitles, of every kind mpv can show (text, styled with the file's fonts, pictures), on a second surface laid over the video's: the way `vo_dmabuf_wayland` does it (`osd_render` + `mp_draw_sub_overlay`), written to the surface's buffers with `ANativeWindow_lock`. A buffer is drawn only when the subtitles changed, and then whole (cleared, then the rectangles with something in them): nothing is assumed of what the surface's buffers hold. A surface that is not RGBA is refused before it is locked (a locked buffer can only be given back by showing it). The option is told to the VO at once and waited for, so the surface given before can be released when the set returns. Two small changes outside the VO: a redraw reaches a VO that keeps no frame but has such a layer (`VO_CAP_OSD_LAYER`; subtitles switched while paused), and a track switched on while paused is drawn when its packets arrive, not only when playback goes on. |
| `mpv/0002-audiotrack-raw-passthrough.patch` | mpv's Android sound output (`ao_audiotrack`) could pass compressed sound through in one form only: an IEC 61937 stream. A television's audio system often has no output for that, only outputs for the formats' own frames (they are what its own apps use), and refuses the stream when it is opened (AudioFlinger -38); mpv's way back to decoding then stalls (also on a desktop, 0.41 and 0.42). With `--audiotrack-raw-passthrough=yes`, AC-3 and DTS go to a track of `ENCODING_AC3` / `ENCODING_DTS` as their own frames: each is taken out of the burst mpv's spdif "decoder" made (its length is in the burst's header; the muxer swapped each pair of its bytes) and written whole. The track is asked for with a 5.1 mask, then a stereo one. Such a track plays once it is full, so the frames are written as fast as it takes them until the playback head moves; from then on what is written ahead is bound by time (0.4 s), because a frame's size goes with its bitrate and the track's size is in bytes. Position is the playback head's, as for IEC 61937. mpv is still told the format is `spdif-ac3` / `spdif-dts`, so nothing outside the output changes. The rule is checked against FFmpeg's own muxer by `tools/check-raw-passthrough.py`. Other formats (E-AC3, TrueHD, DTS-HD) are not sent this way. |
| `mpv/0003-lavcac3enc-fresh-encoder.patch` | After a seek, an intro skip or a chapter jump, surround that goes to the soundbar encoded to Dolby Digital (`lavcac3enc`, the `AsDolbyDigital` way) began with sound from the old place: FFmpeg's AC-3 encoder keeps each channel's last 256 samples for the overlap of its next transform, and the filter's reset kept the encoder (the same in mpv upstream; Kodi opens a new encoder at every flush since 33e6815920, for the pop it made). Heard by a new decoder (a soundbar that starts afresh at the break), the first frame after a seek from a -6 dBFS tone to silence held the tone at -6 dBFS for 5.3 ms and -18 dBFS on the LFE for the whole frame (32 ms). The reset now forgets the format, so the next frame opens a new encoder with the same settings; with it that frame is under -100 dBFS. Playback without a seek is the same bytes as before. Checked by `tools/libmpv-check/run.sh encoder`. |
| `mpv/0004-audiotrack-pause-keeps-the-queue.patch` | `ao_audiotrack` had no pause, so mpv paused it with its reset: `AudioTrack.pause()` then `flush()`, which threw away what was queued (up to 0.4 s of Dolby or DTS, 75 to 150 ms of PCM: the sound after a resume began that much later than where it stopped) and stopped the stream to the soundbar at every pause. It now has `set_pause`: `pause()` keeps what the track holds and `play()` goes on with it (AudioTrack's documented contract; mpv's own AAudio output pauses so, and Kodi's RAW path and ExoPlayer do the same). A pause under a blocking write ends it short (also AudioTrack's contract), so the rest of what was read (PCM, IEC 61937) or of the frame (raw) is held and written first when the track plays; a seek (`stop()`) still flushes, and throws that away too. A timestamp taken before the pause is not used after it (it would carry the head on by the time the sound stood still). A write a flush cut short no longer counts after the flush (it left mpv counting ~25 ms of sound that was gone, for the rest of that stretch). `--audiotrack-pause=flush` pauses as before (bench switch `debug.roxy.aopause flush`). Checked by `tools/libmpv-check/run.sh audiotrack`; not yet heard on the TV. |
| `mpv/0005-audiotrack-passthrough-delay.patch` | A passed through stream's delay was what was written ahead of the playback head, which moves when the audio system takes a frame, not when it is heard: the latency below the track (the HAL, HDMI, ARC) was never counted, and the sound came late by it (PCM counts it from `getTimestamp()` or `getLatency()`). `--audiotrack-passthrough-delay=latency` adds `getLatency()` less the track's own buffer term (`1000 * getBufferSizeInFrames() / rate`, the term Android added: no bytes are turned into time; Kodi 9d16291f15), held to 0..1 s and logged; `=timestamp` takes the frame `getTimestamp()` says is heard now against the head, from a timestamp made since the track last started and within 2 s, and the `latency` figure until there is one. The default `head` counts nothing, as before, until it is measured on the TV (bench switch `debug.roxy.ptdelay`). Checked by `tools/libmpv-check/run.sh audiotrack`. |
| `mpv/0006-audiotrack-dead-track-plays-on.patch` | A track whose write answered `ERROR_DEAD_OBJECT` (the audio server restarted, or the output it was on went away: a soundbar switched off and on under a film) was made again but never started: a new AudioTrack does not play until `play()`, the core believes the output plays on, and the output's thread writes only to a track that plays, so the sound (and the picture timed by it) stayed off until a pause or a seek (the same in mpv upstream; Kodi #31292 found it). The new track is now started when the old one was playing, not when a pause came under the write; the counts begin again as the new track's head does (the written count carried on: the delay was the old track's); what the write that found it dead held, which AudioTrack took none of, goes to the new track (PCM and raw frames alike), so only what the dead track held is lost. Checked by `tools/libmpv-check/run.sh audiotrack dead`; not yet tried on the TV. |
| `mpv/0007-sub-atlas-shrinks-and-says-what-it-drops.patch` | mpv puts all of a frame's subtitle images in one atlas, one texture; a frame whose atlas passes the GPU's texture limit shows no subtitles at all (Kodi #31201). Two faults around that limit: the packer only grew, so after one frame too large every later frame was laid out in rows as wide as it (8192 px for a few lines of dialogue) and was not drawn either, for the rest of the track; and a frame whose atlas would pass what an image may be (16384 x 16384, also on the CPU drawing the native-HDR subtitle surface uses) was dropped with no word. Each frame is now laid out from its own size; a frame not drawn is said once for a run of them, again after one that was drawn, with the size it needs and the GPU's limit (`Subtitles of a frame not drawn: ...`); the GL limit is logged at verbose level (`Textures may be up to NxN (GL_MAX_TEXTURE_SIZE)`); the native-HDR surface says when it cannot make a frame's overlay and empties itself instead of leaving the last lines on show. Checked by `tools/libmpv-check/run.sh subtitles` (vo=gpu on Mesa's GLES with the limit held to 4096, and vo=image). |
| `libass/0001-upstream-master-since-0.17.5.patch` | libass from the 0.17.5 tag to upstream master `580dbad` (36 commits, its CI files left out): a drawing coordinate that rounded to INT32_MIN and slipped past the range check, overflowing the int32 math of `ass_outline_construct` (`89cc0f4`); two double frees, when HarfBuzz cannot make a blob (`be773a5`) and when an embedded font cannot be added (`587bec5`); vector clips that scale below 1, symbol fonts whose first character is 0x0000, out-of-bounds writes and size overflows in reading a track; the cache's bucket count a power of two (`fb2eed6`: no 64-bit division for every lookup on the TV's 32-bit processor, which libass/0002 of p14 did another way). The libass audit (2026-12-20, S7): the nightly CVE check cannot see these (no CVE ids); over 70 of the library's tracks whole (1.7 million frames) not a pixel differs from 0.17.5. |
| `libass/0002-threads-as-the-webs-libass.patch` | libass renders a frame's events one after another on one core; the TV has four. This is the libass Roxy's web already runs (jassub 2.5.38's, `0.17.5-65-ge84a91fa7f`: libass PR #793 "Threading" by rcombs, a lock-free cache, fonts and shaper made thread-safe, plus jassub's own speed-ups: shaped runs cached, FriBidi skipped for left-to-right paragraphs, tags' whole numbers read without `strtoll()`, kernels written for vector code), merged with upstream's commits since (`b0a52b0` in the audit's merge: the cache's buckets kept a power of two, the shaper's double-free fix kept), its CI files left out. `ass_set_threads()` renders a frame's events on that many threads; mpv/0015 asks for them. On this machine (no assembly, as the TV's 32-bit build): a karaoke opening's heavy frames 2 to 3.3 times as fast on four threads, the same images (digests of every image of every frame: 10 heavy and 60 random tracks whole, on one and on four threads, against 0.17.5); see the TV's figures in History (p16). |
| `libass/0003-frame-static-range-per-event.patch` | libass lays every event of a frame out again each time it is asked (text parsed, shaped, every cache asked), also when nothing of the frame can have changed: for a sign of 5,234 still pieces that took the TCL television's processor (32-bit code, 1.39 GHz) 125 ms a frame. `ass_frame_static_range()` says for which times the frame rendered last comes out the same: every event's start and end narrows the range, and so does every value libass reads off the time, at the six places it does (`\move`, `\fad`/`\fade`, `\t`, karaoke, the Banner and Scroll effects): a value that has not begun to move or is done moving bounds the range at that edge, one that moves makes it the single millisecond. `ass_frame_event_times()` says when a line next begins or ends, and when the first line on show ends (mpv/0009 goes by them). Nothing libass renders changes. Checked against the truth with a second renderer asked for every frame (`statcheck.c` in the report's folder): ten of the library's heaviest tracks whole (270,000 frames at 23.976) and 51,000 times a millisecond apart, none differed; libass was asked for 2 to 18% of an episode's frames and 91 to 94% of a karaoke opening's. Since p16 (on libass/0002's threads) the range is kept per event, in the event's own render context (`ass_event_holds`, `ass_event_moves`, `ass_event_ramp`), and the frame's is narrowed by every event's once they are all rendered: written into the renderer from `ass_parse_tags()`, it would be written by several threads at once. Checked by `tools/libmpv-check/run.sh subhash` (a renderer on four threads asked only outside the range against one asked for every frame: the same images; without the per-event merge 190 frames of 337 differ) and against the same ten heavy tracks whole on four threads (`statcheck`). |
| `libass/0004-font-lock-taken-again.patch` | The font's lock (libass/0002 made FreeType faces safe to share between threads with it) taken again by the thread that held it: a glyph the style's font lacks adds a fallback face while the font is locked (`ass_font_get_index` → `add_face`), its HarfBuzz font is made there, and the HarfBuzz the AAR has (15.2) reads the face's tables as it makes a font (`hb_font_set_variations`: `fvar`, then `maxp`) through `get_reference_table()`, which locks the font. With a plain mutex the subtitles' thread waited for itself for good: the first p16 test build froze on the TV at the first seek, the core waiting for the subtitles' lock (My Dress-Up Darling S01E02 at 5:05, U+203B from a fallback font; the backtrace taken on the TV with the NDK's `lldb-server` from the `frames` harness, which froze the same way). The lock is now recursive. Not met on this machine's checks before: Debian's HarfBuzz (10.2) makes its fonts without reading tables, and the web's libass has no font provider to add a face from. Checked by `tools/libmpv-check/run.sh subhash` (now built against the AAR's HarfBuzz: a style in DejaVu Serif with three glyphs only DejaVu Sans has; without the patch no frame in 60 s). |
| `libass/0005-blur-with-neon-on-32-bit-arm.patch` | libass's blurs (`\blur`: the filters of `blur_template.h`; `\be` is another and stays C) have assembly for x86 and for 64-bit ARM; the television's app is 32-bit, so there they ran in C, which clang makes poor vector code of. In the heavy signs of My Dress-Up Darling they are 60 to 94% of the time a frame takes. `libass/arm/blur_neon.c` has them in NEON intrinsics (unpack, pack, shrink, expand, the five kernels each way, and the sum of two bitmaps), the same picture bit for bit; built only for 32-bit ARM with NEON, and said in the verbose log ("Blurring with NEON on 32-bit ARM"; since p19, in p18 at a level the app's log does not have). The parametric blurs add the pixels left and right of the middle before they multiply, so half the multiplications, and do without a table of offsets. By LLVM's model of a Cortex-A57 they take 2.3 to 3.6 times fewer cycles than the C (the model has no A73, which the television has; **not measured on the television yet**). Checked by `tools/libmpv-check/run.sh subhash`: libass's own checks of its filters (checkasm: random pictures against the C ones, nothing written outside) built by the NDK and run as 32-bit ARM code; and by hand over 897 pictures of six episodes' heavy signs with their own fonts, the shipped libass against this one, both as 32-bit ARM: not one differs. |
| `libass/0006-font-lock-destroyed-once.patch` | A font no face of which could be opened destroyed its lock (libass/0002) where it was made and again where it is let go; Android's C library ends the program for that ("pthread_mutex_destroy called on a destroyed mutex"). Met while running the television's libass here with an episode whose fonts were not all there; on a device the app's own fonts stand in, so it was not seen there. The lock now goes with the font only. Checked by `tools/libmpv-check/run.sh subhash` (a script with no font to be had: 3 locks destroyed that were none before). |
| `libass/0007-more-room-for-finished-lines.patch` | libass keeps what it drew within a limit, which the app sets on a device short of memory (the television), and shared it out one third for finished lines (put together, bordered, blurred) and two for the glyphs they are made of. A line that moves is made in eight versions, one for each eighth of a pixel it can stand at, and comes back to each for as long as it moves; the page of text that scrolls in My Dress-Up Darling S01E07 (12:38, three layers, one blurred wide) is 37 MB of them, and with room for 21 of 64 every one was let go just before it was wanted again, so each frame was drawn and blurred anew: at the television's speed 171 of the scene's 243 took longer than a picture is on show and the text moved in jerks. Finished lines have three fifths now, and the app's limit is 80 MB (48 and 32; `SubtitleCacheOptions.kt`): 9 of them take longer, in the first moments, and on the recorded screen the text is where it should be on every one of its 207 pictures (153 before), at half that speed on 192 (33). The same pictures over eleven episodes; the most memory a whole episode took here went from 215 to 250 MB, and this scene's from 58 to 69. Said in the verbose log ("Keeping up to 48 MB of finished lines and 32 MB of glyphs"). Where no limit is set (a phone) nothing changed. Checked by `tools/libmpv-check/run.sh subhash` (a made-up page that scrolls: hardly a blur in its last two seconds; without the patch 2,056 blurs instead of 288, 510 of them in those seconds). |
| `libass/0008-letters-drawn-with-neon-on-32-bit-arm.patch` | 0008 to 0011 came of reading mpvNova-libass (github.com/Laskco/mpvNova-libass, ISC, as libass is), a fork of libass for the weak chips of televisions: the ideas are its, the code is Roxy's own, and each was kept only if the list of images libass hands out stayed the same byte for byte, which the fork's does not (2,585 of 407,732 pictures of twelve episodes have another list with it, 1,019 of those look different, by at most 64 of 255). Counted in the instructions the television's 32-bit processor carries out for 24 heavy moments of those twelve episodes, the plain libass is 1, with 0001-0007 2.45 times less, with 0011 6.3 times, the fork 6.2. **This one:** the rasterizer's four tile functions in NEON (`arm/rasterizer_neon.c`), `lrint()` in one instruction where the C library's is a call, and a line's pieces that lie on one side of a split sorted without working out where they go. Said in the verbose log's NEON line (", and filling shapes"). Checked by `tools/libmpv-check/run.sh subhash` (6, 9). |
| `libass/0009-blurs-in-fewer-passes-on-32-bit-arm.patch` | A slight blur (one done at the picture's own size, as `\blur1` on most screens) went over the picture four times (unpacked, across, down, packed), each time writing all of it in 16 bits and reading it again; it goes from bytes to bytes in stripes now, a wider one joins its first and last passes with those beside them, and `\be` and the products of two bitmaps are in NEON. On any processor the images between the passes are only as large as the passes need: a slight blur of 1000x300 asks for 9.6 KB besides its result of 310. Checked by `tools/libmpv-check/run.sh subhash` (6, and 10: whole blurs of random bitmaps, NEON against C). |
| `libass/0010-events-that-stand-still-are-kept.patch` | A frame is asked for because something in it changes, and libass then read, laid out and put together every line of it again: with thousands of small still pieces on screen that is nearly all of a frame's time. What an event was rendered to is kept for the next frame and used again while its text, times and numbers, its styles and the player's settings are the same by content (a hash of them: mpv changes events in place), and while the time is in the range libass/0003 found for it. Also: a frame's images in one piece of memory, and thousands of events looked through and sorted cheaply. In My Dress-Up Darling S01E02 at 5:42 (10,000 lines) a frame takes a fifth of what it took. Said at the player's end ("Of N events in all frames, M stood still and were not rendered again"). Checked by `tools/libmpv-check/run.sh subhash` (9, and 11: beside a line that moves, forty that stand are laid out once). |
| `libass/0011-nothing-made-that-nobody-sees.patch` | What is fully transparent, off the screen or outside of its clip is neither put together nor blurred; of a line much larger than the screen only the blocks of 64 pixels that can show are; a finished line that is one letter's bitmap unchanged shows that one's memory instead of a copy. A line cut so is whole again once another part of it is asked for, so one that moves over the edge of the screen is not made for each step. What is only beginning to appear (a fade, or an alpha or a clip that changes) is made at its first moment, although nothing of it shows yet: mpv renders that moment ahead of time, and without it the first picture of a line that fades in had the whole blur to do and came a picture late. With it libass's own later commit cd8fce7 (2026-10-31), taken over by hand. With all four patches the memory asked of the system in six heavy seconds of Oshi no Ko's opening went from 8.8 GB to 1.4, and the most a whole episode takes is what it was or less in 16 of 21, 1 to 6 MB more in the others. Said at the player's end ("N times only what the screen shows of a large line was made"). Checked by `tools/libmpv-check/run.sh subhash` (9, 12, 13). |
| `libass/0012-upstreams-fixes-up-to-09cf8a21.patch` | libass's own twenty commits after 0001's (580dbad to 09cf8a21, 2026-12-27; one about its testing alone is left out), put on top of 0001-0011 by hand where those had changed the same lines. **What shows:** an underline or a line through a word goes on in one piece under a letter that another font had to stand in for (its place and thickness come from the style's own font; it jumped or got thicker under each such letter); and a drawing is drawn although no font at all can be had. **What does not:** memory (the list of brackets grew by another list's size, a name let go twice, a font read short taken as whole) and numbers past what a whole number holds, which wrap or stop as written and not as the compiler likes. Three sums of that kind libass's master still has (a karaoke word's start, a drawing's baseline, a picture's far edges) are written so here too; what they give is what they gave. 21 whole episodes are the same picture for picture with it and without. Said in the verbose log when a renderer is made ("With libass's own fixes up to 09cf8a21"). Checked by `tools/libmpv-check/run.sh subhash` (14, 15, 16). |
| `mpv/0008-sub-ass-frames-that-stand-are-not-rendered-again.patch` | mpv asked libass for every picture, on the thread that shows the picture (with frames blended to the display's rate: at every refresh, 60 times a second, for 24 different times). Inside the range libass gave for the frame it rendered last (libass/0003), `sd_ass` hands that frame's packed images out again and does not ask; events that come in end the range where the first of them begins, and a seek, a change of options, size or video parameters ends it. On the television, the same build with the switch off and on, 40 s of My Dress-Up Darling S01E02 from 5:22: 46 holds of 7 or 8 refreshes (125 ms) became none. `--sub-ass-hold-frames=no` asks for every frame as before (bench switch `debug.roxy.subhold no`). Checked by `tools/libmpv-check/run.sh subtime`. |
| `mpv/0009-sub-frames-rendered-apart-from-the-picture.patch` | What 0008 leaves: a frame that does change can take longer than a picture is on show (the television: half a second for the first frame of that sign and for each frame it moves in; karaoke), and it was rendered by the thread that shows the picture, under the lock the player's core takes for every picture, so the picture stood and the sound ran dry. With `--sub-render-ahead` (the default) a thread of the subtitle decoder's own renders the frames and keeps four of them with the times each is right for: the frame the VO waits for, the next picture's (the core tells its time), and the frame at the next change of the lines, up to five seconds before it is due. A picture that is playing takes the frame that is right for its time; when there is none it waits 6 ms, then shows the newest frame from before its time while none of that frame's lines has ended, or none (late subtitles miss what has begun since, and never show what is over). A picture that stands (paused, a redraw, a screenshot, a file being written) waits as before, and a paused player draws again when a late frame is there. The core no longer waits for a frame either (it reads its packets when the lock is free; what it tells with every picture goes on only when it changed). Two small things with it: the packer gives a frame its own image while the last one is still kept (it copied 8 MB to write over), and the CPU drawing (`draw_bmp.c`: screenshots, vo=image, the native-HDR subtitle surface) clears the whole of its overlay once: beyond the picture's width it read what the memory held before, for the picture's last columns. `--sub-render-ahead=no` renders on the picture's thread as before (bench switch `debug.roxy.subahead no`). Checked by `tools/libmpv-check/run.sh subtime`, where every picture also has to be the same as the old way. Not changed: the native-HDR subtitle surface waits for its frames as before (no HDR file here has styled subtitles). (A sign whose images need an atlas of 8192 x 8192 still cost the picture's thread its upload to the GPU: 0010.) |
| `mpv/0010-sub-ass-large-frames-drawn-into-one-picture.patch` | A VO draws libass's images one by one, each blended over what is there, at every refresh. A sign traced as 1,515 drawings (You and I Are Polar Opposites S01E02, 9:47) is 40 million pixels of them at 1080p, 19.6 times the picture, in an 8192 x 8192 atlas that the thread that shows the picture filled and sent to the GPU: the television showed ten pictures a second while it was up, and the app grew by 130 MB. `sd_ass` now has a frame whose images are together more than `--sub-ass-flatten` times the picture's size (2.5; four times that for a frame that moves, which is drawn anew for every picture and costs the processor what it saves the GPU) drawn into one picture per stretch of the frame it covers (the packer's BGRA path) by the subtitles' own thread (0009), ahead of its time like any frame, and the VO draws that: one 2048 x 1024 texture for that sign. The sums are made with 16 bits a channel, a band of 32 rows at a time, and brought to 8 at the end. mpv's own for that path (8 bits, rounded down at every image, as its CPU drawing does) lose a stack of faint layers: under twelve layers of 1/255 the GPU dims the video by a twentieth, they by a 255th. The colours go by the video's matrix as the images' own do (`mangle_colors` before they are drawn), and the picture is drawn anew when the video's parameters or an option change. What differs from the images drawn one by one: against the exact sum of the images over the same picture (six real signs, a probe in a development build) the one picture is at most 1.9 of 255 off, mpv's own CPU drawing of the images 4.1 to 24.7; against the GPU blending the images itself in a 16-bit float target, at most 2 of 255, but for a sign of eighty faint layers (4, in 129 pixels; the float target's own rounding). With it, a sign over the GPU's texture limit is drawn after all (0007 could only say it was not). `--sub-ass-flatten=0` hands every frame over as images, as before (bench switch `debug.roxy.subflat 0`). Checked by `tools/libmpv-check/run.sh subflat`. |
| `mpv/0011-osd-texture-freed-at-a-reset.patch` | The GPU's texture for subtitles only grew, so after one large frame it stayed that large for as long as the VO lived, which in the app is every episode of a sitting: 64 MB after that sign (Kodi audit 2026-12-19, stability 3). A texture over 1 MiB is let go at the VO's reset (a seek, a new file); what comes next is sized anew. On the television, with the sign handed over as images: `Reallocating OSD texture to 8192x8192` at the sign, `Subtitle texture of 8192x8192 (64 MB) freed at a reset` at the step to the next episode, then 512 x 256. Checked by `tools/libmpv-check/run.sh subflat`. |
| `mpv/0012-audiotrack-timestamps-on-their-own-clock-and-no-buffer-twice.patch` | Two errors in where the Android sound output said its sound was (timing audit, 2026-12-20). An `AudioTimestamp` is in `CLOCK_MONOTONIC` and mpv's raw clock is `CLOCK_MONOTONIC_RAW`: compared, the gap between the two went straight into the delay (a gap of 2 s made the output say no delay at all); now every time compared with or kept against a timestamp is read from the timestamps' clock (Kodi f80823afe1). And until a PCM track gives a timestamp (after every open, seek and resume) the delay added `getLatency()`, which already holds the track's whole buffer that the playback head counts: the buffer was counted twice (75-150 ms) until the first timestamp; now `getLatency()` less the buffer (Kodi 38ec6de34b, Media3's `AudioTrackPositionTracker`). Checked by `tools/libmpv-check/run.sh audiotrack` (groups `clock` and `fallback`: +40.2, -155.0 and +75.0 ms before, 0.0 with it). |
| `mpv/0013-sub-change-rendered-ahead-after-a-moving-frame.patch` | What 0009's late rule left (libass audit S1, 2026-12-20): after a frame that moves (karaoke, `\move`, `\t`, a fade; its range is the one millisecond) the frame at the next change of the lines was asked for one picture ahead at most; when it was late, every frame kept from before held the line that ended at the change, so the late rule (no line that is over) showed nothing at all: the lines that went on across the change, the translation under a karaoke line, the dialogue under a sign, went off the screen until the change's frame was rendered (on the TV ~100 ms; 116 times in the Oshi no Ko S2 opening, 166 in High School DxD S3's, by the audit's count at the TV's speed). Now a moving frame is followed to its next change and the frame is rendered for the change's own time: the picture at or after it takes that frame by the late rule until a line of it ends; where the frames come slower than the pictures (the VO asks for a frame it then does not wait for, over and over), the change due next is rendered before the frame the VO asked for, which it would show late anyway. Its summary line counts them ("... of them at a change of lines after a frame that moves"). The other way the audit offered (a frame up to two pictures old standing in, a line that is over up to ~80 ms longer) was not needed. Checked by `tools/libmpv-check/run.sh subtime` (check 7: 0 of 75 recorded pictures without the dialogue; 15 of 75 without the patch). |
| `mpv/0014-audiotrack-the-sounds-start-after-a-seek.patch` | The seek hitch on the television (2026-12-20; with Smooth Motion off, after every seek: "Audio device underrun detected", then one frame held 6 refreshes about 0.4 s on). Two causes, both found in the output's own log on the TV. (1) After a flush the output read its whole track (150 ms there) of mpv's queue of 200 ms at once and wrote it to the empty track without waiting, so its next read found 40-70 ms where it asked for 150: an underrun for mpv's core at every seek (and a delay said 86 ms too long until the next read). It now reads a quarter of the track at a time. (2) The TV's track gives a timestamp of frame 0 until its sound is heard, 140-165 ms after `play()` (getLatency() says 98 ms below the track); until the first timestamp that moved (only at the next write, which waits for the mixer's 96 ms period: ~285 ms after the start) the output took the sound as begun, so the pictures ran 50-60 ms ahead of their sound and one stood 6 refreshes when the timestamps came. The output now learns how long its sound takes from `play()` to the first frame heard (from that first timestamp: frame 0's time; one figure for a new track's first play, 225-245 ms there, one for a track played again after a flush, process-wide) and until the timestamps move says where the sound is by it, also before it is heard (the frame heard now below 0: the pictures wait for it); what that start was off by is put right over a second (`START_BLEND_NS`, Media3's mode-switch smoothing) instead of at once. `--audiotrack-start-estimate=no` reads and counts as before (bench switch `debug.roxy.aostart no`). Passthrough is not changed. Checked by `tools/libmpv-check/run.sh audiotrack restart` (a stand-in track whose sound comes 150 ms after its head, with getLatency() saying 98 and a timestamp of frame 0 till then, and a queue that refills ten times as fast as it plays: before, 4 underruns in three seeks and the delay off by 150 ms, jumping 98 ms from one read to the next; with it none, the second and third seeks within 1 ms, the first put right in steps of 3 ms at most). On the TV (test builds 301-303 and 330, My Dress-Up Darling S01E02 from 5:00, Smooth Motion off, three seeks a run, the video layer's presents read from SurfaceFlinger): before, after every seek an underrun and a frame held 6 refreshes at +414 to +426 ms (6 of 6); with it no underrun (0 in 12 seeks) and no such hold: the first seek of a process (no start learned yet) put right over a second in one-refresh steps, the later ones a clean 3/2 cadence from the first new picture (which now comes with its sound, +194 to +222 ms after "restart complete", where it came 50-60 ms ahead of it). The TV's starts as learned: 140-165 ms after `play()` at a seek, 224-243 ms for a new track. Passthrough (Rick and Morty S09E03, AC-3 5.1 to the soundbar) plays and seeks as before (its own hold of 4-6 refreshes after a seek is another matter: FIX-aar.md). |
| `mpv/0015-sub-ass-threads.patch` | `--sub-ass-threads=<n>` (0: one a core, at most four, the default; 1: one, as before): libass renders a frame's events on that many threads of its own (libass/0002, `ass_set_threads`); the OSD's renderer on one. The verbose log says how many ("libass renders a frame's events on 4 threads."). Bench switch `debug.roxy.subthreads`. Checked by `tools/libmpv-check/run.sh subtime` (check 8: every picture of the file of check 6 the same on four threads as on one). |
| `mpv/0016-tls-verify-on-android.patch` | `--tls-verify` is on by default on Android too (mpv sets it only with libcurl or FFmpeg 63): with ffmpeg/0003 an HTTPS stream is verified against the system's certificates. Bench switch `debug.roxy.tlsverify no` (any certificate, as before). |
| `mpv/0017-sub-a-frame-stands-in-for-a-late-one-while-lines-follow.patch` | What 0009's late rule and 0013 left (Drew, 2026-12-21: "I had subtitles flicker on my dress up darling"). A typesetter makes a sign that moves as a new set of lines for every picture, each one picture long (that season: 335 s of it, up to 120 lines and 100 KB of text a picture), so every line of a frame is over at the next picture. A frame that took longer than a picture was therefore never one the late rule could show: nothing at all was drawn for as long as the sign was up, the dialogue under it included, and where the frames took about a picture's time the subtitles went on and off. Now the newest frame stands in for a late one also when lines of it are over, while other lines go on or follow without a gap (`sd_frame_range.lines_until`, looked at 2 s ahead at most); when the last line is over nothing is shown, as before. A frame that stands in is two renderings old at most, because the one that replaces it is being rendered: a heavy sign moves in steps, a line of dialogue that begins or ends under it does so that much late. Its summary line counts them ("For %lld of the late ones a frame whose lines were over stood in"). At the television's speed over 43 stretches of that season (its own tracks over a black picture, libass made 7 times as slow): 449 of 8,248 pictures with nothing where lines were due, in 45 gaps, before; 20 with it (the first picture after each start, and one the script itself has nothing on). Checked by `tools/libmpv-check/run.sh subtime` (check 9: a line of dialogue under such a sign, 80 and 300 ms a frame: missing from 0 of 80 recorded pictures; from all 80 without the patch). |
| `mpv/0018-sub-frames-the-picture-has-passed-make-room.patch` | What 0009 left (2026-12-22, every sign of My Dress-Up Darling's first season gone through at the television's speed). Rendering ahead stops while the frames kept hold more than 24 MB, and those the picture had passed were counted too: after a sign as large as the picture that moved, three or four of them held 33 to 50 MB by themselves, nothing was rendered ahead for as long as they were kept, and the next sign was begun when it was due (the title cards of an opening 125 to 210 ms late, in every episode). A frame from before the picture's time is now let go when the next one ahead is looked for, but for the one on show and the newest behind it (the one that stands in for a late one). The summary line counts them ("%lld the picture had passed made room for one ahead"). Measured on a desktop build at the television's speed (libass 7 times as slow), the screen recorded over every stretch of episodes 2 to 12 with a subtitle out of its normal spot (64,874 pictures, each compared with what it should be): without 0017, something missing in 70 places for 28.2 s and 21 late starts, 13.0 s; with 0017, 3 places for 0.17 s and 19 late starts, 3.0 s; with 0018, 3 places for 0.13 s and 1 late start, one picture. What is left (273 pictures) is nearly all signs that take 55 to 240 ms to draw there and move in steps. Checked by `tools/libmpv-check/run.sh subtime` (check 10: a large sign that stands after a large one that moved, 500 ms a frame: missing from none of the recorded pictures; from 17 without the patch). |
| `mpv/0019-mkv-every-line-on-screen-after-a-seek.patch` | A player that starts in the middle of a file (a skip, a resume) reads back for the lines that began before and are still on screen, and took 500 of them at most. A drawing typeset out of more pieces (a magazine cover in My Dress-Up Darling S01E02, 5:41 to 5:51) lost the rest of them, and every line after them in the file, for as long as it was up; played through from before it, all was there. The bound is 20,000 now, and when it is met the log says that lines are left out. How far back mpv reads is as it was (10 s where the file's index has the lines' lengths, 1 s where not), so one line that began longer ago is still missing after a skip into it. Checked by `tools/libmpv-check/run.sh subtime` (check 11: 1,201 lines, started among them: the same picture as played to). |
| `mpv/0020-sub-the-first-picture-after-a-seek-waits-for-its-subtitles.patch` | What 0009 left after a skip (2026-12-22). A seek throws the frames kept away, so the frame of subtitles for the first picture of the new place is always still to be rendered, and that picture waited 6 ms for it like one in the middle of playing: it came by itself, with none of its lines, the dialogue included, and they popped up when the frame was done. The first picture after a seek, or of a file, now waits 250 ms at most. Nothing stutters for it: nothing moves yet, and the core starts the sound when that picture is visible (`vo_wait_frame()`). The core says so with the picture itself (`write_video()`, before `vo_queue_frame()`), not at the seek: the VO may draw one more picture from before it, which then used the wait up (seen in a first version of this patch). A track turned on in the middle of playing holds nothing up. The summary line counts them ("%lld first pictures of a place waited for theirs, %.0f ms at most, %lld of them in vain"). Measured on a desktop build at the television's speed (libass 7 times as slow), 382 skips into the signs of My Dress-Up Darling, the screen recorded: the right subtitles on the first picture in 367 (163 before), none of them for more than 100 ms in 9 (72), from the press to the right subtitles 100 ms in the middle and 208 ms for nine in ten (131 and 259). With the episode opened there instead (a resume: its fonts are read for the first time too), 358 of 383 were right on the first picture, and none was without its lines for more than 315 ms. What is left is a frame that takes longer than the wait. Checked by `tools/libmpv-check/run.sh subtime` (check 12). |
| `mpv/0021-sub-lines-on-screen-outlive-an-option-that-makes-them-anew.patch` | The app opens a file over a slow line before all of its fonts are here, and gives the player the folder with every one of them while it plays (`sub-fonts-dir`, 2026-12-22). mpv then makes the subtitles anew, without a seek, from the packets it has kept (`sub_redecode_cached_packets()`); but it let a packet go as soon as the next one began, so every line on screen that another had followed was gone until its end (a second or two of a scene's signs, the dialogue with them). A packet is kept while its line is on screen. What is left is one picture without subtitles at the change, or as many as pass while the new fonts are read and the scene is rendered (0.4 s at the television's speed in the heaviest scene tried). It says in the log how many lines it kept. Checked by `tools/libmpv-check/run.sh subtime` (check 13). |
| `mpv/0022-a-stream-opened-ahead-on-command.patch` | A film that goes on at another quality without a break (2026-12-26). mpv opens a playlist's next file ahead (`--prefetch-playlist`), but only once the one that plays is read to its end, and says nothing of how much of it is here. Now `open-ahead <url> [<start>]` opens a stream beside the file that plays and reads it from `start` on (from its own beginning without one); a `loadfile` of the same address goes on with what is here, from any place in it, also one inside the last block read; another `open-ahead` or another file lets it go, as an empty address does. Meanwhile the file that plays reads 3 s ahead and leaves the rest of the line to the other, which is read 20 s past the place at most. `open-ahead` says how many seconds from its start are here (0: it is being opened, -1: it could not be; not available: there is none), `open-ahead-last` and `open-ahead-next` its keyframes before and after the place that plays. The player asks for the new quality a few seconds ahead of the place and goes over at its keyframe (`player/ChangeOver.kt`). Checked by `tools/libmpv-check/run.sh ahead`. |
| `mpv/0023-sub-a-paused-player-asks-again-for-its-lines.patch` | Paused, a skip and another subtitle right after it: no lines until the film went on (2026-12-31, found by 0025's random viewers; so in 0.42 too). A paused player asks for the lines of its picture until it is told that they were read, and was told so in three cases where they were not: the reading thread had marked the track that was just turned on as at its end, because nobody had asked for it yet (`passed_over`: that is no end for one who asks); the thread that shows the picture held the subtitle decoder at that moment; a seek was still queued, and the place read so far was that of the place left. The first is the one that was seen (without its rule `run.sh tracks` check 6 fails); the other two were found by reading the code, and no check fails without them. |
| `mpv/0024-demux-every-line-on-screen-after-a-skip-in-the-cache.patch` | A skip inside what is loaded reads nothing from the file, and starts the subtitle's decoder at the line that began last. The decoder keeps the lines it was given before, which as a rule is everything that was loaded; of those it was not given yet (it is busy with a frame, the track was turned on a moment ago) all but that last one would be missing until their ends. The reader now begins with the first of those that is still on screen; that is a guard, no check fails without it. Also: a range of the cache from which subtitles were dropped for want of memory no longer says that it holds them from the file's beginning on, and the packets of another place, read before this track was turned on, are let go instead of joined (going back there showed no lines at all until the end of what was loaded). Checked by `tools/libmpv-check/run.sh tracks` (2, 3, 6). |
| `mpv/0025-demux-tracks-that-are-off-are-kept.patch` | A change of the subtitle or the sound threw away everything read ahead, of every track, and read the file again from before the picture (mpv's "refresh seek"): the picture stood for about a second on a fast line and 5 to 8 s on one of twice the file's rate, and the player's meter saw a line that had run dry. The packets of the other tracks pass through the demuxer anyway. With `--demuxer-keep-tracks` (off by default; the app turns it on) those of a Matroska file's subtitles and sounds are kept, apart from the queues, and a track that is turned on goes on with them. **Only where they are known to be all it needs:** every track carries a time up to which a packet that is not here may still be on screen or be heard (`gap`): none from the file's beginning on, after a skip what the file's index says (the lines' lengths where it has them, else for 45 s, longer than reading again goes back), ended early by a Blu-ray set that starts afresh. **The index is believed only when it has every line:** the file says how many a track has (`NUMBER_OF_FRAMES`, which mkvmerge writes) and the index has as many; without a count, or with another one, it is taken to lack some (p25 looked the first twenty lines up and took that for enough: an index that leaves out later ones passed, and a line on screen was missing after a skip and a change). (The first lines are still looked up, as a count may be left from another file: no check shows a file that needs this.) Where the picture is before that time, the file is read again as before; so also in a file of any other kind. Kept are lines until 30 s after their end and sound for 12 s behind the picture; at most a quarter of `demuxer-max-bytes`, counted as part of it, and a track that alone would take more is not kept until the next seek. The log says which it was ("goes on with the N packets kept of it", "is read again: ..."). Checked by `tools/libmpv-check/run.sh tracks`, on builds with the address, undefined-behaviour and thread sanitizers, and on 95 of the library's own files (their subtitles after a change, picture for picture against p24: the same, or a line p24 left out) and 35 for the sound. Bench switch `debug.roxy.keeptracks no`. |
| `wrapper.patch` | `MPVLib.attachOsdSurface(Surface)` / `detachOsdSurface()`: hand that surface to mpv and take it back (they set `android-osd-wid`). The reference to the surface given before is dropped only once mpv has taken the new value; when the set fails, the old one is kept and the new one dropped. And (stability X4, 2026-12-19) the event thread looks for an exception after every call into the app and every string made for one (`clearJavaException`: described in the log, cleared, that event lost, the next one sent): it called the app seven times and never looked, so one exception thrown by a callback stayed pending, after which every JNI call of the thread is forbidden (CheckJNI aborts the app; without it the player heard nothing more, and the thread detached with it). It crashed the TV once. Checked by `tools/libmpv-check/run.sh wrapper` (a stand-in JNIEnv that keeps JNI's rule: before, 17 calls with an exception pending and none of 6 later events reached the app; with it none and all 6). |

Everything else stays at the 1.0.0 pins: mpv 0.41.0, FFmpeg 8.1, dav1d 1.5.3, fontconfig 2.17.1, harfbuzz 14.1.0,
freetype 2.14.3, fribidi 1.0.16, libxml2 2.15.2, mbedtls 3.6.6, lua 5.2.4, libunibreak 6.1, NDK 29.0.14206865.
ABIs: arm64-v8a and armeabi-v7a only, matching the app's abiFilters.

## Checks without a device
`tools/libmpv-check/run.sh [encoder|audiotrack|subtitles|subtime|ahead|subflat|subhash|wrapper|tls]` checks what the mpv, libass, FFmpeg and wrapper patches do, in a
container, from the sources the build fetched (nothing installed, nothing left behind; two to ten minutes). The
desktop mpv is built against the build's own libass with Roxy's patches, not Debian's:
- `encoder`: a desktop build of the same mpv 0.42 with the patches (and libplacebo 7.387 from the
  build's sources; Debian's FFmpeg) plays a 5.1 file through the app's own `lavcac3enc` filter to
  `ao=pcm` across a seek from a tone to silence, and a new decoder reads the first frame after it.
- `audiotrack`: `audiotrack-check.c` compiles `ao_audiotrack.c` against a stand-in for
  `android.media.AudioTrack` that keeps the documented contract (a blocking write returns short when
  the track is paused or stopped under it; `pause()` keeps, `flush()` throws away and puts the head
  at 0; `getLatency()` is the output's latency plus the track's buffer term) and plays in real time,
  with mpv's `buffer.c` acted by a few lines (when it calls start, reset and set_pause). It checks
  that five pauses lose nothing and cut no frame (PCM and raw AC-3), that two seeks begin each place
  at its start with nothing of the last and the queue counted right, that a timestamp from before a
  pause is not used, and what `--audiotrack-passthrough-delay` counts each way; and that a track that
  died (`ERROR_DEAD_OBJECT`) is made again and plays on by itself, losing only what the dead track
  held and counting the queue from the new one, but stays silent when the player was pausing
  (`run.sh audiotrack dead`: that group only).
- `subtitles`: the same desktop mpv draws made-up subtitles (a red line over grey drawings) with
  `vo=gpu` on OpenGL ES, as the app does (Mesa's software GL in a virtual X server, its texture
  limit held to 4096 by a line run.sh adds to the checked copy only), and with `vo=image` (the CPU
  drawing of the native-HDR surface): a light frame after frames over the limit is drawn as when it
  comes first, and frames not drawn are said once a run, with their size and the limit
  (`subs-check.py`).
- `subtime`: subtitles that take long to render, inside a file as a library's are, with a line run.sh
  adds to the checked copy only that makes every frame libass renders take as long as the check says
  (`ROXY_CHECK_SUB_RENDER_MS`), so nothing goes by this machine's speed (`subs-time-check.py`): a sign
  of 150 pieces that stands for 8 s is rendered once and no picture is dropped (70 ms a frame: 119 of
  288 dropped before); a line that moves does not hold the picture (60 dropped with 0008 alone);
  a sign whose first frame takes half a second is rendered ahead and there on time (the picture stood
  0.48 s with 0008 alone, 0.08 s now); a paused player opened inside that sign, and one that seeks
  into it, show it, and one paused while its subtitles are late draws them where they belong once
  they are there; late subtitles show a line while it lasts and not after its end (for these the
  screen itself is looked at, not mpv's screenshot, which waits for its subtitles); and every
  picture of a file with lines that fade, move, change, fill as karaoke, push each other up, last
  one frame and are cut by a clip is the same the new way as with both switches off, also with the
  file read half a second ahead so that lines come in while it plays, and for plain text lines.
- `subflat`: frames of subtitles many times the picture's size (`subs-flat-check.py`): a sign of 14
  drawings of 1500 x 800 over each other, solid and half clear by turns, under a line with a border,
  a shadow and a blur, in a script that says its colours are BT.601's, is drawn into one picture
  (the GPU's texture 2048 x 2048, against 8192 x 4096 with the switch at 0); it looks as the GPU
  blending the images itself does (a 16-bit float target, so that its sums are not rounded at every
  image: no pixel more than 2 of 255 apart; 1 measured); sixty layers that each let 252 of 255
  through dim a bright picture as the exact sum says (1.0 of 255 off; mpv's CPU drawing of the
  images one by one is 23.9 off); the GPU's texture for that sign handed over as images is let go
  at a new file and the next file's line drawn from a small one (0011); with the GPU's texture limit
  held to 4096, the sign is drawn as one picture and not as images; and when what the colours go by
  is switched under the sign, the one picture is drawn anew and looks as the images do then. The
  checks of 0007 (`subtitles`) hand every frame over as images, since such frames no longer need
  the atlas they are about.
- `subhash`: libass/0001-0012 against the 0.17.5 release (`libass-check.py`, `libass-check.c`, built
  against libass's own sources with the patches and without): the cache's and the tag reader's files
  compiled for 32-bit ARM by the NDK's compiler ask for no 64-bit division and no `strtoll` (0.17.5:
  `__aeabi_uldivmod` and `strtoll`); the reader of numbers against `strtoll()` held to 32 bits over a
  table of cases and two million made-up texts, none differs; every image of every frame of a script
  of tags with numbers of every kind, the same as 0.17.5's on one thread and on four; and the frame's
  static range on four threads against the truth, for that script and one of lines that stand,
  move, fade, fill and change (a renderer asked only outside the range it gave, against one asked
  for every frame: the same images; with the merge of the events' ranges taken out, 190 of 337
  frames differ); and a glyph from a fallback font is rendered (libass/0004: before it, no frame in 60
  s). libass's own checks of its filters are built by the NDK and run as 32-bit ARM code (qemu-arm,
  libass/0005), and a script no font can be had for is let go with every lock destroyed once
  (libass/0006). A page of text that scrolls, with the limit the app sets on the television, is
  hardly blurred any more in its last two seconds (libass/0007). libass/0008-0011 may not change a
  picture: made-up scripts of every tag, with everything a player may do between the pictures (sizes,
  fonts, styles, events changed, added and taken away, jumps in time: `libass-random.c`), are rendered
  as with the patches up to 0007, image for image, on one thread and on four and as 32-bit ARM code;
  whole blurs there, NEON against C (`libass-blur-check.c`); beside a line that moves, forty that
  stand are laid out once; what nobody sees is not blurred, but what is beginning to appear is; and of a
  line fifteen screens wide less than two screens are put together. libass/0012: an underline under
  letters of two fonts is one piece of one thickness, a drawing is there with no font to be had, and
  made-up scripts and ones of huge numbers run clean with the compiler's checks of memory and sums
  built in (address and undefined-behaviour sanitizers). HarfBuzz is built from the build's own sources (15.2, as the AAR
  has it) for every group that builds libass.
- `wrapper`: wrapper.patch's event thread (`wrapper-check.cpp`: the wrapper's `event.cpp` compiled
  on this machine against a stand-in JNIEnv that keeps JNI's rule for exceptions, and an app whose
  three callbacks each throw once): no call made with an exception pending, every later event
  delivered, nothing pending when the thread detaches (`WRAPPER_UNPATCHED=1`: the wrapper as
  libmpv-android has it, which fails).
- `tls`: ffmpeg/0003 (`tls-check.py`, `tls-check.c`): a desktop build of the AAR's FFmpeg with the
  AAR's mbedtls, only TLS over TCP and HTTP, its list of the system's certificate folders set to the
  check's own by a check-only line, against HTTPS servers of this machine with certificates made for
  the check: one a trusted authority signed is read; refused when that authority is not in the store,
  for a self-signed certificate, for one that names another host, and when Conscrypt's copy (read
  first) lacks the authority /system has; read with `tls_verify 0`, as before; refused, with a word,
  when no folder holds a certificate (`FFMPEG_UPTO=2`: without the patch even the first is refused).
- `ahead` (mpv/0022, `open-ahead-check.py`): a server of the check's own that can fall silent, refuse
  and count what it was asked: the other stream is gone on with 0.02 to 0.05 s after the change with
  the server silent and asked for once, from its beginning, from a keyframe, from between two and from
  inside the last block read, with the subtitle that is up there; the file that plays reads 3 s ahead
  meanwhile and as before afterwards; refused, let go of, replaced by another file; and 200 random
  steps (the third argument; 2,100 of them were run on a build with the address and undefined-behaviour
  sanitizers: nothing found).
- `tracks` (mpv/0023-0025, `tracks-check.py`): made-up files of which it is known what is on screen
  when, over a server of any speed. A change of either track on a line of twice the file's rate: the
  picture stands 0.05 s and the server is asked for nothing again; the lines are right after a skip
  far ahead and back, after skips inside what is loaded, in a conversion, paused, and with little
  memory; every piece of sound decoded after a change is the track's own, from the place that plays,
  without a hole; Blu-ray's subtitles look as in a player started there; and a minute of viewers who
  do all of it in any order, also in copies of the files whose index says less of the lines (not how long
  they stay; nothing; none after the first minute; none in a stretch of the middle; the last two also
  without a count of the lines); and right after a skip every line is there that reading the file again finds,
  in all of them, after the first lines were read and found in the index (10; p25's mpv, which believed an index
  by those, went on with what was kept at 48 of 125 places where a line may be missing, and fails): with the rule that decides between the two taken out,
  125 of 125 changes went on with what was kept and lines were missing (the third argument: for how long, the fourth: the seed; about 15,000
  looks were run before it shipped, none wrong). On p24's mpv (`UPTO=22`) 1 to 7 and 9 fail.
- `audiotrack restart` (mpv/0014) and `subtime` checks 7 to 13 (mpv/0013, 0015, 0017-0021): see their rows.
`UPTO=2 tools/libmpv-check/run.sh` applies only the mpv patches up to 0002: the checks of 0003-0011
then fail (and with `UPTO=12` those of 0013, `UPTO=13` those of 0014, `UPTO=16` that of 0017, `UPTO=17` that of 0018, `UPTO=18` that of 0019, `UPTO=19` that of 0020, `UPTO=20` that of 0021, `UPTO=21` that of 0022, `UPTO=22` those of 0023-0025), and `LIBASS_UPTO=0` leaves
all of libass's patches out, `LIBASS_UPTO=7` (8, 9, 10, 11) those from 0008 (0009, 0010, 0011, 0012) on (each was seen failing so; those of 0003-0007
also against single guards taken out, and
those of libass/0001, 0008 and 0009 against ten of theirs: every event's end, a value that moves,
lines that come in while it plays (three places), the frame at the next change, the core that does
not wait, the picture that does not wait, late subtitles that show nothing that is over. The
request to draw again when a late frame is there is caught by none: mpv draws a paused picture
again by itself in every case tried. Those of 0010 and libass/0002 against six of theirs: the
bucket by another rule, numbers past 32 bits not held, `0x` not passed over, the alpha summed in 8
bits, the colours not changed for the video's matrix, half clear images left out. That the one
picture is drawn anew when the video's parameters change is caught by none: they reach the
subtitles before the first frame is drawn and do not change after it in anything tried, and an
option's change makes libass say its frame changed anyway). What only the TV can
say (the soundbar's lock after a pause, the HAL's own latency and timestamps) stays to be tried
there.

## Environment
In a container (how the home server builds it since 2026-11-23; it needs only docker and git):
`tools/libmpv-build/build.sh` builds the image (`Dockerfile` beside it: Ubuntu 24.04 with the
packages below), clones libmpv-android v1.0.0 into `~/build/libmpv`, applies `recipe.patch`, copies
the patches and runs the steps below as the calling user. About 6 minutes on 16 cores, downloads
included. The rest of this section is the laptop's setup, which the container copies.

WSL2 Ubuntu-24.04 on the laptop. Build in the Linux filesystem (`~/build`), not `/mnt/c`.

```sh
# as root: wsl -d Ubuntu-24.04 -u root
apt-get update
apt-get install -y openjdk-21-jdk-headless autoconf automake pkg-config libtool ninja-build nasm \
  python3-pip python3-setuptools python3-jinja2 gperf unzip wget git
pip3 install --break-system-packages meson==1.12.1     # libplacebo 7.387 needs >= 1.3.0; not 1.13.1 (History, p21)
```
libplacebo's other build deps (glad, jinja, markupsafe, Vulkan-Headers, fast_float) come in as git
submodules, so nothing else is needed. Vulkan is disabled in the libmpv-android build anyway.

### WSL clock gotcha (important)
The Windows clock on this laptop runs ~2h ahead of NTP (the W32Time service is stopped). WSL's
systemd-timesyncd and the Hyper-V host time sync then fight each other, so the VM clock jumps back
and forth by ~2h. meson then aborts with `ERROR: Clock skew detected ... coredata.dat has a time
stamp 7259s in the future` (the first two attempts died at fribidi and then harfbuzz). Fix: stop
timesyncd for the duration of the build, then start it again:
```sh
sudo systemctl stop systemd-timesyncd     # before building
sudo systemctl start systemd-timesyncd    # after
```
(Fixing the Windows clock itself, by starting W32Time and resyncing, would also fix it.)

## Steps (as user drewfoos)
```sh
mkdir -p ~/build && cd ~/build
git clone --depth 1 --branch v1.0.0 https://github.com/jarnedemeulemeester/libmpv-android
cd libmpv-android            # tag v1.0.0 = fcf6745703dc1265bca88f12fee8fc355ddf251e
git apply <<'PATCH'
--- a/buildscripts/include/depinfo.sh
+++ b/buildscripts/include/depinfo.sh
@@ -10,14 +10,14 @@ v_cmake=4.1.2
 
 v_lua=5.2.4
 v_libunibreak=6_1
-v_libass=0.17.4
+v_libass=0.17.5
 v_harfbuzz=14.1.0
 v_fribidi=1.0.16
 v_freetype=2-14-3
 v_libxml2=2.15.2
 v_fontconfig=2.17.1
 v_mbedtls=3.6.6
-v_libplacebo=7.360.1
+v_libplacebo=7.387.0
 v_dav1d=1.5.3
 v_ffmpeg=8.1
 v_mpv=0.41.0
--- a/buildscripts/scripts/ffmpeg.sh
+++ b/buildscripts/scripts/ffmpeg.sh
@@ -31,6 +31,9 @@ cpuflags=
 	--disable-static --enable-shared --enable-{gpl,version3} \
 	--disable-{stripping,doc,programs} \
 	--disable-{muxers,encoders,devices,filters} \
+	--enable-muxer=spdif \
+	--enable-encoder=ac3 \
+	--enable-filter=alimiter,aresample \
 	--disable-v4l2-m2m
 
 make -j$cores
--- a/libmpv/build.gradle.kts
+++ b/libmpv/build.gradle.kts
@@ -15,6 +15,9 @@ android {
 
     defaultConfig {
         minSdk = 26
+        ndk {
+            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
+        }
         consumerProguardFiles("proguard-rules.pro")
         externalNativeBuild {
             cmake {
PATCH

cd buildscripts
IN_CI=1 ./download.sh        # Android cmdline-tools/SDK/NDK r29/cmake into buildscripts/sdk, then dep sources (~5 min)
./patch.sh                   # there is no patches/ dir at v1.0.0, so this does nothing
./build.sh --clean --arch arm64  mpv
./build.sh --clean --arch armv7l mpv
./build.sh -n                # gradle assembleRelease
# -> ~/build/libmpv-android/libmpv/build/outputs/aar/libmpv-release.aar
```
The abiFilters patch is needed: without it Gradle also builds the JNI wrapper for x86/x86_64,
and there is no libmpv.so for those ABIs.

Build time on the laptop (12 threads): ~17 min for both ABIs plus the AAR (1037 s; the Gradle step was 3m47s),
plus ~5 min of downloads.

## Copy to the app and verify
```powershell
Copy-Item \wsl.localhost\<distro>\home\<you>\build\libmpv-android\libmpv\build\outputs\aar\libmpv-release.aar `
  <repo>\apps\android\app\libs\libmpv-roxy-1.0.0-pl7.387-p26.aar
```
```sh
unzip -q libmpv-release.aar -d x
strings x/jni/arm64-v8a/libmpv.so | grep -E '^mpv v|^v7\.|^n8\.'
#   mpv v0.41.0 / v7.387.0 (v7.387.0) / n8.1
grep LIBASS_VERSION buildscripts/prefix/arm64-v8a/include/ass/ass.h   # 0x01705000 = 0.17.5
```
libass doesn't embed a version string. You can check it at runtime with `ass_library_version()`, or in
the build prefix `lib/pkgconfig/libass.pc` (Version: 0.17.5).

API check (Windows): `javap -p -constants -cp classes.jar dev.jdtech.mpv.MPVLib 'dev.jdtech.mpv.MPVLib$*'`
on the old (Gradle cache 1.0.0) and new classes.jar gave 132 lines each with no diff for the first
build; since p2 the new one has `attachOsdSurface`, `detachOsdSurface` and their two native functions
more.

## History
- 2026-11-01, `libmpv-roxy-1.0.0-pl7.387.aar` (22,726,494 bytes, sha256
  `382AF08EF09F5ACFD6C2EA366E60546D4A44B340A7F7F5D4F2AD9CBC3D63A23B`): built on the laptop, no
  patches. App 0.5.2 to 0.6.55.
- 2026-11-23, `...-p1.aar` (22,726,737 bytes, sha256
  `E3D289F5D2813F6085677535AA9ECDE3E8299CAE9DF4C5DD70D5EA6F1EEC1DFA`): that AAR with
  `libavcodec.so` of both ABIs taken from the first container build (ffmpeg/0001). App 0.6.56.
- 2026-11-23, `...-p2.aar` (22,728,545 bytes, sha256
  `B5C81686B9BF29632083AD31E03EE820427D378E78C97A0C9BA8F747344B889D`): the container build's AAR
  whole, with ffmpeg/0001, mpv/0001 and wrapper.patch. App 0.6.57. Its subtitle layer kept a record
  per surface buffer (told apart by address) and drew only what had changed since that buffer's
  turn; its wrapper dropped the old surface reference also when the set had failed.
- 2026-11-23, `...-p3.aar` (22,726,855 bytes, sha256
  `B77478E896B2153AA5FBCC0627B575E88921BA66C68076658D56CEAB68AD28B1`): the same, with both of those
  changed (see the table). App 0.6.58. A surface of another format than RGBA was found out only on a
  locked buffer, which then went on screen unwritten.
- 2026-11-23, `...-p4.aar`: the format is looked at before the lock. App 0.6.59. Compared with the first one before shipping (`readelf --dyn-syms`, both
  ABIs, every library): the same exported and imported symbols and the same needed libraries, but
  for what the patches add (`av_gettime_relative` in libavcodec, `ANativeWindow_lock` /
  `ANativeWindow_unlockAndPost` in libmpv, the two JNI functions in libplayer).
- 2026-12-07, `...-p5.aar` (22,733,107 bytes, sha256
  `48D131E019E4EDE396340AD6090DF8144FAFFD3B8649A99EE5EEC97ACAAD52D6`): FFmpeg built with its S/PDIF
  muxer (see the table at the top); only FFmpeg was rebuilt (`./build.sh --arch <abi> -n ffmpeg` for
  both, then `./build.sh -n`), `libmpv.so`, `libplayer.so` and `classes.jar` are p4's byte for byte.
  App 0.6.67. Found when an episode with a Dolby Digital track would not start on a television
  with a soundbar: every library before this one could pass nothing through.
- 2026-12-07, `...-p6.aar` (22,735,463 bytes, sha256
  `1631CE9805DC127026C536E2A1DED3DD7BB7606A084874F48AB19DBC81F595B3`): mpv/0002, raw passthrough
  (`./build.sh --arch <abi> -n mpv` for both, then `./build.sh -n`). App 0.6.68. On the television:
  a track of AC-3 with a 5.1 mask on its "offload output", to the soundbar on HDMI ARC; pause, resume
  and seeks restart it. Its first cut bound what was written ahead from the start and the track never
  began to play (it was never full).
- 2026-12-07, `...-p7.aar` (22,777,358 bytes, sha256
  `6AAE76F56BE9E5C324DB18B18F80937F1AC4E62EEF016CF645CE7FAA09216DB9`): FFmpeg with its AC-3 encoder
  (see the table at the top). App 0.6.69. On the television: an E-AC3 5.1 episode goes out as a
  track of AC-3 with six channels, the filter set before the file is loaded; the busiest thread of
  the app at 13 % of one core.
- 2026-12-17, `...-p8.aar` (22,804,648 bytes, sha256
  `96DA51F395A8B6F460FE6DF6B5F1E83ACA7C2D875DD1A640120944132DBE8C5F`): FreeType 2.15.0 (see the
  table); its source folder was removed first (the download keeps a folder that is there), then the
  whole recipe ran (about six minutes, the other sources cached). Against p7 only `libmpv.so`
  (FreeType is linked into it) and `libavcodec.so` (rebuilt by the clean build from the same source
  and patches) changed, in both ABIs; the other 21 files are p7's byte for byte.
- 2026-12-17, `...-p9.aar` (22,871,717 bytes, sha256
  `504F99AC5D3ECE147922EF91C743367D96D8A926FD6984657FAF0B9CF1A0D5B1`): FFmpeg 8.1.4 (PixelSmash,
  CVE-2026-8461, was in every library before this one), mbedtls 3.6.8, libxml2 2.15.4; the three
  source folders were removed first and the whole recipe ran. Our FFmpeg and mpv patches applied
  unchanged. Against p8 the FFmpeg libraries and `libmpv.so` changed, `libplayer.so` and
  `classes.jar` are p8's byte for byte. `strings` says `n8.1.4` and `Mbed TLS 3.6.8`.
- 2026-12-17, `...-p10.aar` (23,312,198 bytes, sha256
  `81437AC8DF7FC1A43766C2BD0CE96D5F4E198B6BABC580CF589665A942E2D0BF`): mpv 0.42.0, HarfBuzz 15.2.0,
  dav1d 1.5.5, fribidi 1.0.18, fontconfig 2.18.4 (Drew: "upgrade so no cves"). The recipe's hunk got the
  blank line after `v_mpv` as trailing context: with its last line a change, git applies a hunk only at
  a file's end. Our mpv patches applied unchanged. Against p9 `libmpv.so`, `libplayer.so` (rebuilt
  against 0.42) and `libavcodec.so` changed; `classes.jar` is p9's byte for byte.
- 2026-12-18, `...-p11.aar` (23,325,834 bytes, sha256
  `A9B4C2560A053E96F89E26472275024A838D6A6129AA6FC0C94ADEE4EDC67499`): mpv/0003, 0004 and 0005 (the Kodi
  audit's findings audio 2, 3 and 4) and FFmpeg's `alimiter` and `aresample` filters (audio 9). Built from
  the p10 tree: `./patch.sh`, then `./build.sh --clean --arch <abi> -n ffmpeg` and `-n mpv` for both, then
  `./build.sh -n`. Against p10 the FFmpeg libraries (their configuration changed) and `libmpv.so`
  changed; `libplayer.so` and `classes.jar` are p10's byte for byte. Exported symbols and needed
  libraries are p10's in every library; `libavfilter.so` imports the two filters' functions of
  `libavutil` and `libswresample` (it needed both libraries already). The fold chain the app uses was
  run on a desktop mpv linked to FFmpeg 8.1.4 configured as the recipe has it (no filter but these
  two): a 7.1 tone at -1 dBFS in phase on the back and side channels comes out at -1.00 dBFS folded to
  5.1, and -0.94 dBFS through the Dolby Digital encoder after it (without the limiter: at full
  scale). `tools/libmpv-check/run.sh`: all passed. Not yet played on the TV or the phone.
- 2026-12-19, `...-p12.aar` (23,327,006 bytes, sha256
  `E549785B0EAA547DE4B74CE2D6D39236B5956846CA87A6A48AA634BD699C31A8`): mpv/0006 (a track that died
  plays on: Kodi #31292) and mpv/0007 (subtitles too large for the GPU: Kodi #31201). Built from the
  p11 tree: `./patch.sh`, then `./build.sh --clean --arch <abi> -n mpv` for both, then `./build.sh -n`.
  Against p11 only `libmpv.so` changed, in both ABIs; its exported and imported symbols and needed
  libraries are p11's, and the other 21 files are p11's byte for byte. `tools/libmpv-check/run.sh`:
  all passed. Not yet played on the TV or the phone.
- 2026-12-19, `...-p13.aar` (23,345,156 bytes, sha256
  `057E7030EE027173180106DAD5AF2AF8CD4E904DDB394BDB33A2E76458DE1BDE`): libass/0001, mpv/0008 and mpv/0009
  (styled subtitles that held the picture on the television). The whole recipe from clean, then
  `./patch.sh`, `./build.sh --arch <abi> -n mpv` for both and `./build.sh -n` for the last changes
  to 0009. Against p12 only `libmpv.so` changed, in both ABIs; it exports two more symbols
  (`ass_frame_static_range`, `ass_frame_event_times`), imports and needs what p12's did, and the other
  23 files are p12's byte for byte. `tools/libmpv-check/run.sh`: all passed; a desktop build with the
  thread and the address sanitizer through a viewer's session (pauses, seeks, the track off and on,
  the delay moved, hidden and shown, a screenshot, frame steps, twice the speed): nothing of the
  subtitle code reported. On the television (app at versionCode 263, 40 s of My Dress-Up Darling
  S01E02 from 5:22 with Smooth Motion on, the same build with the switches off and on): 54 holds of
  five refreshes or more (7.7 s held, 41 of them of 7 refreshes) as before; 9 (2.5 s) with 0008
  alone; 0 and 3 (0.35 s, the longest 150 ms) in two runs with 0009. The app on the emulator (the
  arm64 library): the sign and the lines are drawn, and gone at their ends.
- 2026-12-19, `...-p14.aar` (23,347,279 bytes, sha256
  `51CE34C3D2C17B75E9EC07754EA008673855E46DD1035F69592885AAD6684B03`): mpv/0010, mpv/0011 and
  libass/0002 (the giant sign's upload off the picture's thread, the GPU's texture let go at a new
  file, no 64-bit division for every event). The whole recipe from clean. Against p13 only
  `libmpv.so` changed, in both ABIs, and the other 26 files are p13's byte for byte; in the 32-bit
  library `ass_cache_get` no longer calls `__aeabi_uldivmod` and the tags' reader calls nothing.
  `tools/libmpv-check/run.sh`: all passed (41 checks). On the television (app at versionCode 266,
  Smooth Motion on, the same build with the switches off and on). You and I Are Polar Opposites
  S01E02 from 9:38, the sign at 9:47: handed over as images 23 holds of five to eight refreshes
  and one of 13 while it is up, and two "Audio/Video desynchronisation" lines; as one picture no
  hold of five refreshes while it is up in three runs (two of four refreshes in two of them), no
  such line. The app's memory there (PSS):
  156 MB before, 288 while the sign is up and 249 after it as images with libass's own cache
  limits; 221 and 208 as one picture with the limits the app sets on a device short of memory. My
  Dress-Up Darling S01E02 from 5:22: no hold of five refreshes after the start in two runs; with
  every switch off (so only libass/0002 differs from before) the sign's frames take 5 or 6
  refreshes each where they took 7 or 8.
- 2026-12-20, `...-p15.aar` (23,348,537 bytes, sha256
  `C3C364AA2E5BFF8B76F626C66CCA986AAB4BF36033ED167E63A8E5D6803C1445`): ffmpeg/0002 and mpv/0012 (a
  codec that stops is given up on after 5 s; the sound's delay on the timestamps' clock and the
  buffer counted once). The recipe from the sources already fetched (`./patch.sh`, both ABIs with
  `--clean`, `./build.sh -n`), in the container bounded to 8 GB (`LIBMPV_MEMORY`). Against p14
  only `libmpv.so` and `libavcodec.so` changed, in both ABIs; the other 24 files are p14's byte for
  byte. `tools/libmpv-check/run.sh audiotrack`: all 19 passed; with `UPTO=11` the three new ones fail
  (+40.2 ms, -155.0 ms, +75.0 ms). The decoding audit's harness of FFmpeg's decoder over a stand-in
  codec, re-run: the three stuck cases become errors in 5.00-5.46 s, play, seeks, starts, a 1.5 s
  first frame and a 3 s stall unchanged (the same frames and timings), 2.7 ms of CPU before a 60 ms
  first frame where it was 60. On the television (app at versionCode 286, My Dress-Up Darling S01E02
  from 5:00, Smooth Motion off): starts and seeks as with p14 (the app's CPU 3.62 s of a core in the
  6 s after OK against 3.57; 10.3 s in 21 s of three seeks against 10.4); 40 seeks, no "took no
  input" and no fallback. The TV's own figures in the verbose log: the track's buffer 150 ms,
  getLatency 248 ms, so 98 ms below the track until a timestamp (248 before); the two clocks 0.1 ms
  apart; the first timestamp 140 ms after each restart. What 0012 does not change there: after every
  seek the first picture still comes 140-170 ms after mpv's "playback restart complete" and one
  frame is still held six refreshes about 0.4 s later, as with p14 (`ao=opensles` has neither: the
  AudioTrack output's own clock after a restart, its underrun at every restart included, is what is
  left to look at).
- 2026-12-20, `...-p16.aar` (23,361,669 bytes, sha256
  `443A679B51C014489C9F8BAAB98535523D854875B888B268EDCE0AE95D7F979D`): the six-area audit's fixes
  (FIX-aar.md in that audit's folder): libass from upstream master with the threads of the web's
  libass and the static range per event, the font lock recursive (libass/0001-0004), mpv/0013-0016,
  ffmpeg/0003, the JNI wrapper's exception checks. A new file beside p15's, then p15's removed. Built
  from the sources already fetched (`./patch.sh`, both ABIs with `--clean`, then libass and mpv
  again with `--clean` for 0004 and the recipe's final libass line, `./build.sh -n`), in the container
  bounded to 8 GB. `tools/libmpv-build/build.sh` now cleans what a patch added before `patch.sh`
  resets the dependencies (libass/0002 adds files). Against p15 only `libmpv.so`, `libavformat.so`
  and `libplayer.so` changed, in both ABIs; the other 22 files are p15's byte for byte.
  `tools/libmpv-check/run.sh`: all 59 passed (every group, HarfBuzz now built from the build's
  sources). libass's own `checkasm` for arm64, built static with the NDK and run under
  `qemu-aarch64`: all 28 assembly kernels match C. On the television (A73 x4, 32-bit): the `frames`
  harness (`ass_render_frame` over real tracks as mpv asks, linked statically against the AAR's
  32-bit libass) gives the same images from p15's libass and p16's, on one thread and on four; p16's
  on four threads renders the Oshi no Ko S2 opening in 14.6 s where p15's took 33.1 (p95 34 ms a
  frame where it was 76; 65 frames over a picture's 41.7 ms where 252 were), High School DxD S3's in
  8.2 s where it took 22.5 (0 frames over 41.7 ms where 230 were), My Dress-Up Darling's sign
  (5:35-5:50) in 4.3 s where it took 14.6 (p99 86 ms where 284); built at -O3 no faster than at -O2.
  The first test build (versionCode 330) froze at the first seek with styled subtitles on: the
  subtitles' thread waited for its own font lock (libass/0004's row); p16 is the build with 0004.
  Seeks (My Dress-Up Darling S01E02 from 5:00, Smooth Motion off; that build with subtitles off, the
  sound path being p16's): see mpv/0014's row and FIX-aar.md.
- 2026-12-21, `...-p17.aar` (23,362,072 bytes, sha256
  `5AC1DDDAC54F84ACEC2110A89D071F5507BAC5C3D5A5FA013A0DD6A6C26940DF`): mpv/0017, a frame that stands in for a
  late one while lines follow. Built by `tools/libmpv-build/build.sh` (the whole recipe, 5 minutes with the sources
  there); against p16 only `libmpv.so` changed, in both ABIs. `tools/libmpv-check/run.sh subtime`: all 14 passed.
  Seen on the emulator (software decoding, the real app): My Dress-Up Darling S01E08 from 14:13, where three lines
  of dialogue in a row had not been shown. Not tried on the television yet.
- 2026-12-22, `...-p18.aar` (23,370,756 bytes, sha256
  `91716BAD5E685B4C8004CE9C80AED807699265739B2ADFEA92C0357D60E8BC5D`): mpv/0018 (frames the picture has passed
  make room for the next sign), mpv/0019 (every line on screen after a skip into it), libass/0005 (the blurs with
  NEON on 32-bit ARM) and libass/0006 (a font's lock destroyed once). Against p17 only `libmpv.so` changed, in both
  ABIs. `tools/libmpv-check/run.sh`: every group passed; each new check was seen failing without its patch. Seen on
  the emulator (software decoding, the real app, 64-bit ARM code, so without 0005): My Dress-Up Darling S01E02
  started at 5:44, the magazine's cover whole and the dialogue there; S01E08 from 14:13, every line there under the
  pink text. Not tried on the television yet, nor how much 0005 saves there measured.
- 2026-12-22, `...-p19.aar` (23,370,757 bytes, sha256
  `F47C7E76584F1E3C74B280CC8A13F728FA9BE47960040EDB5B9902211C53ED0E`): libass/0007 (more of what may be kept for
  finished lines: a page of text that scrolls is no longer drawn anew for every frame), and the line about
  NEON at a level the app's log has. Against p18 only `libmpv.so` changed, in both ABIs. The new check of
  `tools/libmpv-check/run.sh subhash` was seen failing without the patch; every group passed with it. Seen on
  the emulator (software decoding, the real app held to the television's limit): My Dress-Up Darling S01E07 from
  12:35 and S01E08 from 14:10, every line there. Not tried on the television yet.
- 2026-12-22, `...-p20.aar` (23,371,229 bytes, sha256
  `E23658758210461A30ACFD656C659D415437CFB8E981F5D06747FB7F7B901E58`): mpv/0020 (the first picture after a skip,
  or of a file, waits up to 250 ms for its subtitles, so they no longer pop up after it). Against p19 only
  `libmpv.so` changed, in both ABIs. The new check of `tools/libmpv-check/run.sh subtime` was seen failing without
  the patch. Not tried on the television yet.
- 2026-12-22, `...-p21.aar` (23,371,453 bytes, sha256
  `0AD1B18B9E69C91A68FBA4FFA54C56A5145F7CF23EE4418F9F94F2EEB3B37340`): mpv/0021 (lines on screen stay when the
  player is given a file's fonts while it plays). Against p20 only `libmpv.so` changed, in both ABIs, by 176
  and 160 bytes. **A first build of it was not used:** the build's image had been made anew and took the newest
  meson, 1.13.1, which writes `-Wl,-rpath,` with nothing after it on libmpv's link line; the linker took the
  next word, `-Bsymbolic`, for the path. libmpv's calls to its own functions went through the table by which
  another library may replace them (its procedure table three times as long, the file 55 KB larger: that is how it was
  seen). meson is pinned in `libmpv-build/Dockerfile` since, and `LibmpvPatchTest` looks for it. Compare the size
  of a new `libmpv.so` with the last one's before it is used. Not tried on the television yet.
- 2026-12-23, `...-p22.aar` (23,396,307 bytes, sha256
  `F51AC5D7C9A1D30F75D344E569C597F642F2979D03EA0C4D9996107B7D636FE8`): libass/0008-0011 (letters and drawings
  filled with NEON on 32-bit ARM, blurs in fewer passes, events that stand still kept from frame to frame, nothing made
  that nobody sees; the ideas are mostly mpvNova-libass's). Against p21 only `libmpv.so` changed, in both ABIs: 9,296
  bytes larger on 64-bit ARM, 37,408 on 32-bit. The list of images libass hands out is upstream's (`cd8fce7`) byte for
  byte: 21 whole episodes, 714,022 pictures, on one thread and on four; the heaviest 24 windows of twelve episodes as
  32-bit and as 64-bit ARM code; 428,662 pictures of made-up scripts. Each new check of `tools/libmpv-check/run.sh
  subhash` was seen failing without its patch (`LIBASS_UPTO=7` to `10`). Counted in instructions of the television's
  processor those windows cost 2.6 times less than with p21. Played on this machine with every frame of subtitles made to
  take 7 times as long (the television's speed), both libraries at once: 594 of 71,377 pictures of 20 episodes not right
  (595 with p21), 438 of 455 skips right with their first picture (435 of 456), fonts that come late as before. A first
  build left out what a fade is about to show, and three lines came a picture late: see 0011's row. Not tried on the
  television yet.
- 2026-12-26, `...-p23.aar` (23,399,376 bytes, sha256
  `C8E01419756C3F4A328C91A59591C1EA37A1E853434F163602FF34C8001D67D9`): mpv/0022 (another stream opened beside the
  one that plays). Against p22 only `libmpv.so` changed, in both ABIs: 5,072 bytes larger on 64-bit ARM,
  4,008 on 32-bit. Not tried on the television yet.
- 2026-12-28, `...-p24.aar` (23,399,894 bytes, sha256
  `7C437C85150BCDE37B7D2EEA0F89B0DF7080B3AB6D29BDAC361778EE210E821E`): libass/0012 (libass's own fixes up to
  09cf8a21). Against p23 only `libmpv.so` changed, in both ABIs: 304 bytes larger on 64-bit ARM, 560 on 32-bit.
- 2026-12-31, `...-p25.aar` (23,410,459 bytes, sha256
  `0D2DEA0D0E30608B7D7DBEF32C4D4BA69D7FBD64D05B319322201C36DEA90E5A`): mpv/0023-0025 (another subtitle or sound
  without a wait). Against p24 only `libmpv.so` changed, in both ABIs: 8,920 bytes larger on 64-bit ARM, 9,648 on
  32-bit. Not tried on the television yet.
- 2026-12-31, `...-p26.aar` (23,411,240 bytes, sha256
  `9A59D2E1CECD6885E5617E2629D7946DEBEB5E01E1F5B29E2236AD071CC2391B`): mpv/0025 believes a file's index about
  the lines it does not have only when the file's count of them says that it has them all. Against p25 only
  `libmpv.so` changed, in both ABIs: 96 bytes larger on 64-bit ARM, 160 on 32-bit. 24 of the library's own files,
  14 of them without a count: 384 pictures after a change, all the same as in a player started there. Not tried on
  the television yet.
