/*
 * Runs mpv's Android sound output (audio/out/ao_audiotrack.c, with Roxy's patches) on a
 * desktop against a stand-in for android.media.AudioTrack, so what it does at a pause, a
 * resume and a seek can be checked without a device.
 *
 * The stand-in keeps AudioTrack's documented contract, as far as these checks need it:
 * - write() in blocking mode waits for room while the track plays, and returns a short
 *   count when the track is paused or stopped on entry, or when another thread pauses or
 *   stops it under the write;
 * - pause() keeps what was written and not played; play() goes on with it;
 * - flush() (paused or stopped only) throws it away and sets the playback head to 0;
 * - the playback head counts frames the track has played: PCM frames, and for a track
 *   of AC-3 frames 1536 for each frame (what the patch counts, as seen on the TV);
 * - getLatency() is the output's latency + 1000 * frameCount / sampleRate, frameCount in
 *   the unit getBufferSizeInFrames() answers in (AudioTrack::updateLatency_l()).
 * It plays in real time (one tick a millisecond) and writes down every frame it plays.
 *
 * mpv's buffer.c is played by a few lines below (ao_read_data, and the order in which
 * ao_set_paused, ao_reset and ao_start call the driver for an output that pulls its sound).
 *
 * Built and run by run.sh beside it, against an mpv source tree with the patches applied.
 * Each check prints PASS or FAIL with what it saw; exit status 0 = all passed. One group:
 * an argument (pause, seek, stamp, below, dead, clock, fallback, restart); the output's own messages:
 * CHECK_VERBOSE=1.
 */

#include <jni.h>
#include <math.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#include "audio/out/ao_audiotrack.c"

// ---------------------------------------------------------------------------------------
// What ao_audiotrack.c needs of the rest of mpv.

const m_option_type_t m_option_type_bool;
const m_option_type_t m_option_type_int;
const m_option_type_t m_option_type_choice;

static int64_t clock_ns(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000000000 + ts.tv_nsec;
}
int64_t mp_time_ns(void) { return clock_ns(); }
// mpv's raw clock is CLOCK_MONOTONIC_RAW where the kernel has it (osdep/timer-linux.c), and
// AudioTimestamp.nanoTime is CLOCK_MONOTONIC: the two run apart by what the kernel has
// steered the second since the device started. The `clock` group sets the gap.
static int64_t raw_gap_ns;
uint64_t mp_raw_time_ns(void) { return clock_ns() - raw_gap_ns; }

static int verbose;
void mp_msg(struct mp_log *log, int lev, const char *format, ...)
{
    if (lev > MSGL_V || (!verbose && lev > MSGL_WARN))
        return;
    va_list va;
    va_start(va, format);
    printf("    [ao] ");
    vprintf(format, va);
    va_end(va);
}

void mp_assert_fail(const char *file, int line, const char *func, const char *cond)
{
    fprintf(stderr, "assert failed: %s:%d %s: %s\n", file, line, func, cond);
    abort();
}

bool af_fmt_is_spdif(int format) { return format == AF_FORMAT_S_AC3 || format == AF_FORMAT_S_DTS; }
bool af_fmt_is_float(int format) { return format == AF_FORMAT_FLOAT || format == AF_FORMAT_FLOATP; }
int af_fmt_to_bytes(int format)
{
    switch (format) {
    case AF_FORMAT_U8: return 1;
    case AF_FORMAT_FLOAT: return 4;
    default: return 2; // S16, and the S/PDIF formats (16-bit stereo carriers)
    }
}
void mp_chmap_sel_add_map(struct mp_chmap_sel *s, const struct mp_chmap *map) {}
bool ao_chmap_sel_adjust(struct ao *ao, const struct mp_chmap_sel *s, struct mp_chmap *map)
{
    *map = (struct mp_chmap)MP_CHMAP_INIT_STEREO;
    return true;
}

// The stand-in track (below).
#define PLAY_STOPPED 1
#define PLAY_PAUSED 2
#define PLAY_PLAYING 3

static struct track {
    pthread_mutex_t lock;
    pthread_cond_t cond;
    bool made;
    int encoding, rate, channels, frame_size;
    long cap;           // bytes
    uint8_t *fifo;
    long fifo_start, fifo_len;
    int state;
    bool interrupt;     // pause() or stop(): a write under way returns
    uint32_t head;      // frames played since the last flush
    double owed;        // frames due to be played, not yet taken
    int64_t last_tick;
    bool stop_thread;
    pthread_t thread;
    // What it played, in order: a frame's number (PCM), or an AC-3 frame's.
    uint32_t *played;
    long played_len, played_cap;
    int misframed;      // AC-3: bytes that were not where a frame begins
    int short_writes;
    // getLatency() / getTimestamp()
    int af_latency_ms;
    int stamp_latency_ms;   // the frame presented now is this far behind the head (0 = none)
    int stale_stamps;       // after play() following a pause: give the old stamp so many times
    int stamp_after_ms;     // no timestamp at all for so long after every play() (a device slow to give one)
    bool zero_stamps;       // before its first frame is heard, a timestamp of frame 0 (the television)
    int64_t last_play_ns;
    bool was_paused;
    int64_t old_stamp_pos, old_stamp_time;
    int stamps_given;
    // A dead track: so many writes are answered ERROR_DEAD_OBJECT (and, with pause_on_dead,
    // the track is paused as the write is answered, as by a pause() that came under it).
    int dead_writes;
    bool pause_on_dead;
    int plays;          // play() called on this track
    long first_played;  // played[] up to here was heard from the tracks before this one
    int first_read;     // the output's reads up to here were made for the tracks before
} T;

// Tracks made and released since the output was opened; what the last released one held
// (frames written to it and never played: they go with it).
static int tracks_made, tracks_released;
static long released_holding;

// ---------------------------------------------------------------------------------------
// The sound mpv hands the output (buffer.c's part).
//
// PCM: 16-bit stereo, each frame holds its own number (32 bits), counted from the
// stretch's first. AC-3: IEC 61937 bursts as mpv's spdif "decoder" makes them, each
// around a made-up frame of FRAME_BYTES that names its number; the output takes the
// frames out again. A seek starts another stretch, numbered from STRETCH * n.

#define STRETCH 10000000u
#define FRAME_BYTES 1792 // AC-3 at 448 kbit/s
#define BURST_BYTES 6144

static pthread_mutex_t model_lock = PTHREAD_MUTEX_INITIALIZER;
static struct {
    bool raw;           // the stream is AC-3 bursts
    bool playing;       // buffer.c's p->playing
    bool paused;        // buffer.c's p->paused
    uint32_t stretch;   // stretches begun (seeks)
    uint64_t pos;       // bytes of this stretch handed out
    int reads;
    double delay_seen[4096]; // what the output said lies ahead of what it reads (s)
    double base_seen[4096];  // ... of which written and held, by its playback head (s)
    double smooth_seen[4096];// ... written and held, by the frame playing now (s)
    double queued_seen[4096];// what the track really holds (s; PCM)
    double truth_seen[4096]; // what lies ahead of what it reads, by the frame heard now (s; PCM)
    int64_t at_seen[4096];   // when
    int seen;
    // mpv's queue (the `restart` group): what the decoder has made and the output not read,
    // made at fill_per_ms frames a millisecond up to queue_max; a read that finds less than
    // it asks for is an underrun (buffer.c stops playing until the queue is full again).
    bool queue_on;
    double queue, queue_max, fill_per_ms;
    int64_t fill_at;
    int underruns;
} model;

// The frame heard now (frames played, less those still below the track; below 0 before the
// first one is heard). With T.lock held.
static double heard_now(void);
static void queue_fill(void)
{
    int64_t now = clock_ns();
    model.queue = MPMIN(model.queue_max, model.queue + (now - model.fill_at) / 1e6 * model.fill_per_ms);
    model.fill_at = now;
}

static uint8_t stream_byte(uint32_t stretch, uint64_t at)
{
    if (!model.raw) {
        uint32_t frame = stretch * STRETCH + (uint32_t)(at / 4);
        return (frame >> (8 * (at % 4))) & 0xff;
    }
    uint32_t n = stretch * STRETCH + (uint32_t)(at / BURST_BYTES);
    int b = at % BURST_BYTES;
    static const uint8_t head[8] = {0x72, 0xf8, 0x1f, 0x4e, 0x01, 0x00,
                                    (FRAME_BYTES << 3) & 0xff, (FRAME_BYTES << 3) >> 8};
    if (b < 8)
        return head[b];
    int i = b - 8;
    if (i >= FRAME_BYTES)
        return 0;
    i ^= 1; // the muxer swaps each pair of bytes
    switch (i) {
    case 0: return 0x0b;
    case 1: return 0x77;
    case 2: return FRAME_BYTES >> 8;
    case 3: return FRAME_BYTES & 0xff;
    case 4: return n >> 24;
    case 5: return n >> 16;
    case 6: return n >> 8;
    case 7: return n;
    }
    return (n + i) & 0xff;
}

int ao_read_data(struct ao *ao, void **data, int samples, int64_t out_time_ns, bool *eof,
                 bool pad_silence, bool blocking)
{
    struct priv *p = ao->priv;
    pthread_mutex_lock(&model_lock);
    if (model.queue_on) {
        queue_fill();
        // After an underrun the player starts the output again once its queue is full.
        if (!model.playing && !model.paused && model.queue >= model.queue_max)
            model.playing = true;
    }
    if (!model.playing || model.paused) {
        pthread_mutex_unlock(&model_lock);
        return 0;
    }
    bool short_read = false;
    if (model.queue_on && model.queue < samples) {
        samples = (int)model.queue;
        short_read = true;
    }
    // The output reads in its own thread: what it holds is its own to read here.
    if (model.seen < 4096) {
        double rate = ao->samplerate;
        double held = p->raw ? p->raw_in_len / ao->sstride / rate : 0;
        uint32_t head = p->playhead_pos - p->playhead_offset;
        model.base_seen[model.seen] = (int32_t)(p->written_frames - head) / rate + held;
        pthread_mutex_lock(&T.lock);
        model.smooth_seen[model.seen] = ((int32_t)(p->written_frames - T.head) - T.owed) / rate + held;
        model.queued_seen[model.seen] = T.fifo_len / T.frame_size / rate;
        model.truth_seen[model.seen] = (p->written_frames - heard_now()) / rate + held;
        pthread_mutex_unlock(&T.lock);
        model.at_seen[model.seen] = mp_time_ns();
        model.delay_seen[model.seen] = (out_time_ns - mp_time_ns()) / 1e9 - samples / rate;
        model.seen++;
    }
    uint8_t *d = data[0];
    for (int i = 0; i < samples * ao->sstride; i++)
        d[i] = stream_byte(model.stretch, model.pos + i);
    model.pos += samples * ao->sstride;
    model.reads++;
    if (model.queue_on) {
        model.queue -= samples;
        if (short_read) {
            model.underruns++;
            model.playing = false;
        }
    }
    pthread_mutex_unlock(&model_lock);
    return samples;
}

// buffer.c, for an output that pulls its sound (ao_start, ao_reset, ao_set_paused): when
// it calls the driver's start, reset and set_pause.
static bool bc_streaming, bc_hw_paused;

static void bc_start(struct ao *ao)
{
    pthread_mutex_lock(&model_lock);
    model.playing = true;
    bool do_start = !model.paused && !bc_streaming;
    if (do_start)
        bc_streaming = true;
    pthread_mutex_unlock(&model_lock);
    if (do_start)
        ao->driver->start(ao);
}

// A seek: everything queued goes, and the player starts the output again once it has
// sound from the new place (unless it is paused: then when the pause ends).
static void bc_seek(struct ao *ao)
{
    pthread_mutex_lock(&model_lock);
    model.stretch++;
    model.pos = 0;
    // The player fills its queue from the new place before it starts the output again.
    model.queue = model.queue_max;
    model.fill_at = clock_ns();
    bc_streaming = false;
    model.playing = false;
    bc_hw_paused = false;
    pthread_mutex_unlock(&model_lock);
    ao->driver->reset(ao);
    bc_start(ao);
}

static void bc_pause(struct ao *ao, bool paused)
{
    bool change = false, hw = false;
    pthread_mutex_lock(&model_lock);
    if (!model.paused && paused) {
        if (bc_streaming) {
            change = true;
            bc_streaming = false;
            hw = bc_hw_paused = !!ao->driver->set_pause;
        }
    } else if (model.playing && model.paused && !paused) {
        if (!bc_streaming)
            change = true;
        bc_streaming = true;
        hw = bc_hw_paused;
        bc_hw_paused = false;
    }
    model.paused = paused;
    pthread_mutex_unlock(&model_lock);
    if (!change)
        return;
    if (hw) {
        ao->driver->set_pause(ao, paused);
    } else if (paused) {
        ao->driver->reset(ao);
    } else {
        ao->driver->start(ao);
    }
}

// ---------------------------------------------------------------------------------------
// The stand-in AudioTrack and the few other Java objects the output uses.

enum { O_CLASS, O_TRACK, O_STAMP, O_BUFFER, O_ARRAY, O_FMTB, O_ATTB, O_FMT, O_ATT };

struct fobj {
    int kind;
    const char *name;   // a class's
    void *data;         // a buffer's or an array's
    long cap;
    int encoding, rate, mask; // a format's (and its builder's)
    int64_t stamp_pos, stamp_time; // a timestamp's
};

struct fmeth {
    const char *cls, *name, *sig;
};


static void track_played(uint32_t n)
{
    if (T.played_len == T.played_cap) {
        T.played_cap = T.played_cap ? T.played_cap * 2 : 4096;
        T.played = realloc(T.played, T.played_cap * sizeof(uint32_t));
    }
    T.played[T.played_len++] = n;
}

static uint8_t fifo_at(long i) { return T.fifo[(T.fifo_start + i) % T.cap]; }

static void fifo_drop(long n)
{
    T.fifo_start = (T.fifo_start + n) % T.cap;
    T.fifo_len -= n;
}

// One tick of playing: takes what is due, frame by frame.
static void track_tick(void)
{
    int64_t now = clock_ns();
    if (T.state != PLAY_PLAYING) {
        T.last_tick = now;
        return;
    }
    T.owed += (now - T.last_tick) / 1e9 * T.rate;
    T.last_tick = now;
    if (T.encoding == 5) { // AC-3 frames: one is played whole, 1536 at a time
        while (T.owed >= 1536) {
            if (T.fifo_len < 8)
                break; // nothing to play: an underrun
            if (fifo_at(0) != 0x0b || fifo_at(1) != 0x77) {
                T.misframed++;
                fifo_drop(1);
                continue;
            }
            long len = (fifo_at(2) << 8) | fifo_at(3);
            if (T.fifo_len < len)
                break;
            uint32_t n = ((uint32_t)fifo_at(4) << 24) | (fifo_at(5) << 16) | (fifo_at(6) << 8) | fifo_at(7);
            fifo_drop(len);
            track_played(n);
            T.head += 1536;
            T.owed -= 1536;
        }
        if (T.owed > 1536 * 2)
            T.owed = 1536 * 2;
    } else {
        while (T.owed >= 1 && T.fifo_len >= T.frame_size) {
            uint32_t n = 0;
            for (int i = 0; i < 4 && i < T.frame_size; i++)
                n |= (uint32_t)fifo_at(i) << (8 * i);
            fifo_drop(T.frame_size);
            track_played(n);
            T.head++;
            T.owed -= 1;
        }
        if (T.owed > 64)
            T.owed = 64;
    }
    pthread_cond_broadcast(&T.cond);
}

static void *track_thread(void *arg)
{
    pthread_mutex_lock(&T.lock);
    while (!T.stop_thread) {
        track_tick();
        struct timespec ts;
        clock_gettime(CLOCK_REALTIME, &ts);
        ts.tv_nsec += 1000000;
        if (ts.tv_nsec >= 1000000000) {
            ts.tv_nsec -= 1000000000;
            ts.tv_sec++;
        }
        pthread_cond_timedwait(&T.cond, &T.lock, &ts);
    }
    pthread_mutex_unlock(&T.lock);
    return NULL;
}

// AudioTrack::write() and ClientProxy::obtainBuffer(): a track that is not playing is
// written without waiting (what fits); a write waiting for room returns when pause() or
// stop() interrupts it, also when play() came before it woke (CBLK_INTERRUPT stays set
// until a waiting write takes it; one pending when a write begins is ignored).
static int track_write(const uint8_t *src, long len)
{
    pthread_mutex_lock(&T.lock);
    long done = 0;
    T.interrupt = false;
    while (done < len) {
        long room = T.cap - T.fifo_len;
        long n = MPMIN(room, len - done);
        for (long i = 0; i < n; i++)
            T.fifo[(T.fifo_start + T.fifo_len + i) % T.cap] = src[done + i];
        T.fifo_len += n;
        done += n;
        if (done == len)
            break;
        // No room. Paused or stopped on entry, or under the write: a short count.
        if (T.state != PLAY_PLAYING)
            break;
        pthread_cond_wait(&T.cond, &T.lock);
        if (T.interrupt) {
            T.interrupt = false;
            break;
        }
    }
    if (done < len)
        T.short_writes++;
    pthread_mutex_unlock(&T.lock);
    return done;
}

static void track_end(void);

static void track_make(struct fobj *fmt, long size)
{
    // Made while another is open: the output makes its track again (a dead one). The old
    // track's own thread ends, and what was heard is kept: a check hears both tracks' sound.
    uint32_t *played = NULL;
    long played_len = 0, played_cap = 0;
    if (T.made) {
        played = T.played;
        played_len = T.played_len;
        played_cap = T.played_cap;
        T.played = NULL;
        track_end();
    }
    memset(&T, 0, sizeof(T));
    T.played = played;
    T.played_len = T.first_played = played_len;
    T.played_cap = played_cap;
    pthread_mutex_lock(&model_lock);
    T.first_read = model.seen;
    pthread_mutex_unlock(&model_lock);
    tracks_made++;
    pthread_mutex_init(&T.lock, NULL);
    pthread_cond_init(&T.cond, NULL);
    T.made = true;
    T.encoding = fmt->encoding;
    T.rate = fmt->rate;
    T.channels = __builtin_popcount(fmt->mask);
    T.frame_size = fmt->encoding == 2 ? 2 * T.channels : fmt->encoding == 4 ? 4 * T.channels :
                   fmt->encoding == 13 ? 4 : 1;
    T.cap = size;
    T.fifo = calloc(1, size);
    T.state = PLAY_STOPPED;
    T.last_tick = clock_ns();
    T.af_latency_ms = 80;
    pthread_create(&T.thread, NULL, track_thread, NULL);
}

static void track_end(void)
{
    if (!T.made)
        return;
    pthread_mutex_lock(&T.lock);
    T.stop_thread = true;
    pthread_cond_broadcast(&T.cond);
    pthread_mutex_unlock(&T.lock);
    pthread_join(T.thread, NULL);
    free(T.fifo);
    free(T.played);
    T.made = false;
}

static struct fobj *obj(int kind)
{
    struct fobj *o = calloc(1, sizeof(*o));
    o->kind = kind;
    return o;
}

static jobject f_NewObject(JNIEnv *env, jclass clazz, jmethodID m, ...)
{
    struct fobj *c = clazz;
    va_list va;
    va_start(va, m);
    jobject r = NULL;
    if (!strcmp(c->name, "android/media/AudioFormat$Builder")) {
        r = obj(O_FMTB);
    } else if (!strcmp(c->name, "android/media/AudioAttributes$Builder")) {
        r = obj(O_ATTB);
    } else if (!strcmp(c->name, "android/media/AudioTimestamp")) {
        r = obj(O_STAMP);
    } else if (!strcmp(c->name, "android/media/AudioTrack")) {
        va_arg(va, jobject); // attributes
        struct fobj *fmt = va_arg(va, jobject);
        int size = va_arg(va, int);
        track_make(fmt, size);
        r = obj(O_TRACK);
    }
    va_end(va);
    return r;
}

static jobject f_CallObjectMethod(JNIEnv *env, jobject o, jmethodID m, ...)
{
    struct fobj *x = o;
    struct fmeth *f = (struct fmeth *)m;
    va_list va;
    va_start(va, m);
    jobject r = NULL;
    if (!strcmp(f->name, "setEncoding")) {
        x->encoding = va_arg(va, int);
    } else if (!strcmp(f->name, "setSampleRate")) {
        x->rate = va_arg(va, int);
    } else if (!strcmp(f->name, "setChannelMask")) {
        x->mask = va_arg(va, int);
    } else if (!strcmp(f->name, "build")) {
        struct fobj *b = obj(x->kind == O_FMTB ? O_FMT : O_ATT);
        b->encoding = x->encoding;
        b->rate = x->rate;
        b->mask = x->mask;
        r = b;
    } else if (!strcmp(f->name, "clear")) {
        r = NULL;
    }
    va_end(va);
    return r;
}

static jint f_CallIntMethod(JNIEnv *env, jobject o, jmethodID m, ...)
{
    struct fmeth *f = (struct fmeth *)m;
    va_list va;
    va_start(va, m);
    jint r = 0;
    if (!strcmp(f->name, "getState")) {
        r = 1;
    } else if (!strcmp(f->name, "getPlayState")) {
        pthread_mutex_lock(&T.lock);
        r = T.state;
        pthread_mutex_unlock(&T.lock);
    } else if (!strcmp(f->name, "getPlaybackHeadPosition")) {
        pthread_mutex_lock(&T.lock);
        r = (jint)T.head;
        pthread_mutex_unlock(&T.lock);
    } else if (!strcmp(f->name, "getLatency")) {
        r = T.af_latency_ms + (int)(1000LL * T.cap / T.frame_size / T.rate);
    } else if (!strcmp(f->name, "getBufferSizeInFrames")) {
        r = T.cap / T.frame_size;
    } else if (!strcmp(f->name, "write") && T.dead_writes > 0) {
        // The track is not valid any more: nothing of this write is taken (AudioTrack's
        // documentation: the error is not returned when some data was transferred).
        pthread_mutex_lock(&T.lock);
        T.dead_writes--;
        if (T.pause_on_dead && T.state == PLAY_PLAYING) {
            T.state = PLAY_PAUSED;
            T.was_paused = true;
        }
        pthread_mutex_unlock(&T.lock);
        r = -6; // AudioManager.ERROR_DEAD_OBJECT
    } else if (!strcmp(f->name, "write")) {
        struct fobj *buf = va_arg(va, jobject);
        if (!strcmp(f->sig, "(Ljava/nio/ByteBuffer;II)I")) {
            int len = va_arg(va, int);
            r = track_write(buf->data, len);
        } else if (!strcmp(f->sig, "([SIII)I")) {
            va_arg(va, int);
            int len = va_arg(va, int);
            r = track_write(buf->data, len * 2) / 2;
        } else {
            fprintf(stderr, "write %s not in the stand-in\n", f->sig);
            abort();
        }
    }
    va_end(va);
    return r;
}

static void f_CallVoidMethod(JNIEnv *env, jobject o, jmethodID m, ...)
{
    struct fmeth *f = (struct fmeth *)m;
    pthread_mutex_lock(&T.lock);
    if (!strcmp(f->name, "play")) {
        if (T.was_paused && T.stale_stamps)
            T.stamps_given = 0;
        T.state = PLAY_PLAYING;
        T.last_tick = clock_ns();
        T.last_play_ns = T.last_tick;
        T.plays++;
    } else if (!strcmp(f->name, "release")) {
        // Nothing more of it is played; what it held goes with it.
        T.state = PLAY_STOPPED;
        T.interrupt = true;
        released_holding = T.encoding == 5 ? T.fifo_len / FRAME_BYTES : T.fifo_len / T.frame_size;
        tracks_released++;
    } else if (!strcmp(f->name, "pause")) {
        if (T.state == PLAY_PLAYING) {
            T.state = PLAY_PAUSED;
            T.was_paused = true;
        }
        T.interrupt = true;
    } else if (!strcmp(f->name, "stop")) {
        T.state = PLAY_STOPPED;
        T.interrupt = true;
    } else if (!strcmp(f->name, "flush")) {
        if (T.state != PLAY_PLAYING) {
            T.fifo_len = 0;
            T.head = 0;
            T.owed = 0;
            T.was_paused = false;
        }
    }
    pthread_cond_broadcast(&T.cond);
    pthread_mutex_unlock(&T.lock);
}

static jboolean f_CallBooleanMethod(JNIEnv *env, jobject o, jmethodID m, ...)
{
    struct fmeth *f = (struct fmeth *)m;
    va_list va;
    va_start(va, m);
    jboolean r = JNI_FALSE;
    if (!strcmp(f->name, "getTimestamp")) {
        struct fobj *ts = va_arg(va, jobject);
        pthread_mutex_lock(&T.lock);
        if (T.stamp_latency_ms && T.state == PLAY_PLAYING &&
            !(T.stamp_after_ms && clock_ns() - T.last_play_ns < (int64_t)T.stamp_after_ms * 1000000)) {
            if (T.was_paused && T.stale_stamps && T.stamps_given < T.stale_stamps) {
                ts->stamp_pos = T.old_stamp_pos;
                ts->stamp_time = T.old_stamp_time;
                T.stamps_given++;
            } else {
                // The frame presented now: the one playing, as far into it as it has got.
                int64_t behind = (int64_t)T.stamp_latency_ms * T.rate / 1000;
                int64_t at = (int64_t)T.head + (int64_t)T.owed - behind;
                ts->stamp_pos = at > 0 ? at : 0;
                ts->stamp_time = clock_ns();
                if (!T.was_paused) {
                    T.old_stamp_pos = ts->stamp_pos;
                    T.old_stamp_time = ts->stamp_time;
                }
            }
            r = ts->stamp_pos > 0 || T.zero_stamps;
        }
        pthread_mutex_unlock(&T.lock);
    }
    va_end(va);
    return r;
}

static int min_buffer_bytes = 3840;

static jint f_CallStaticIntMethod(JNIEnv *env, jclass c, jmethodID m, ...)
{
    struct fmeth *f = (struct fmeth *)m;
    if (!strcmp(f->name, "getNativeOutputSampleRate"))
        return 48000;
    if (!strcmp(f->name, "getMinBufferSize"))
        return min_buffer_bytes;
    return 0;
}

static double heard_now(void)
{
    return (double)T.head + T.owed - (double)T.stamp_latency_ms * T.rate / 1000;
}

static jlong f_GetLongField(JNIEnv *env, jobject o, jfieldID fid)
{
    struct fobj *x = o;
    struct fmeth *f = (struct fmeth *)fid;
    if (!strcmp(f->name, "framePosition"))
        return x->stamp_pos;
    if (!strcmp(f->name, "nanoTime"))
        return x->stamp_time;
    return 0;
}

static void f_DeleteRef(JNIEnv *env, jobject o) {}
static jobject f_NewGlobalRef(JNIEnv *env, jobject o) { return o; }
static jobject f_NewDirectByteBuffer(JNIEnv *env, void *addr, jlong cap)
{
    struct fobj *b = obj(O_BUFFER);
    b->data = addr;
    b->cap = cap;
    return b;
}
static jshortArray f_NewShortArray(JNIEnv *env, jsize n)
{
    struct fobj *a = obj(O_ARRAY);
    a->data = calloc(n, 2);
    a->cap = n;
    return a;
}
static void f_SetShortArrayRegion(JNIEnv *env, jshortArray a, jsize start, jsize n, const jshort *src)
{
    memcpy((jshort *)((struct fobj *)a)->data + start, src, n * 2);
}

static struct JNINativeInterface iface;
static const struct JNINativeInterface *iface_ptr = &iface;

JNIEnv *mp_jni_get_env(struct mp_log *log) { return (JNIEnv *)&iface_ptr; }
int mp_jni_exception_check(JNIEnv *env, int logging, struct mp_log *log) { return 0; }

static const struct { const char *cls, *name; int value; } constants[] = {
    {"android/media/AudioTrack", "STATE_INITIALIZED", 1},
    {"android/media/AudioTrack", "PLAYSTATE_STOPPED", PLAY_STOPPED},
    {"android/media/AudioTrack", "PLAYSTATE_PAUSED", PLAY_PAUSED},
    {"android/media/AudioTrack", "PLAYSTATE_PLAYING", PLAY_PLAYING},
    {"android/media/AudioTrack", "MODE_STREAM", 1},
    {"android/media/AudioTrack", "ERROR", -1},
    {"android/media/AudioTrack", "ERROR_BAD_VALUE", -2},
    {"android/media/AudioTrack", "ERROR_INVALID_OPERATION", -3},
    {"android/media/AudioTrack", "WRITE_BLOCKING", 0},
    {"android/media/AudioTrack", "WRITE_NON_BLOCKING", 1},
    {"android/media/AudioFormat", "ENCODING_PCM_16BIT", 2},
    {"android/media/AudioFormat", "ENCODING_PCM_8BIT", 3},
    {"android/media/AudioFormat", "ENCODING_PCM_FLOAT", 4},
    {"android/media/AudioFormat", "ENCODING_AC3", 5},
    {"android/media/AudioFormat", "ENCODING_DTS", 7},
    {"android/media/AudioFormat", "ENCODING_IEC61937", 13},
    {"android/media/AudioFormat", "CHANNEL_OUT_MONO", 4},
    {"android/media/AudioFormat", "CHANNEL_OUT_STEREO", 12},
    {"android/media/AudioFormat", "CHANNEL_OUT_FRONT_CENTER", 16},
    {"android/media/AudioFormat", "CHANNEL_OUT_QUAD", 204},
    {"android/media/AudioFormat", "CHANNEL_OUT_5POINT1", 252},
    {"android/media/AudioFormat", "CHANNEL_OUT_BACK_CENTER", 1024},
    {"android/media/AudioFormat", "CHANNEL_OUT_7POINT1_SURROUND", 6396},
    {"android/media/AudioManager", "STREAM_MUSIC", 3},
    {"android/media/AudioManager", "ERROR_DEAD_OBJECT", -6},
    {"android/media/AudioAttributes", "CONTENT_TYPE_MOVIE", 3},
    {"android/media/AudioAttributes", "CONTENT_TYPE_MUSIC", 2},
    {"android/media/AudioAttributes", "USAGE_MEDIA", 1},
};

int mp_jni_init_jfields(JNIEnv *env, void *jfields, const struct MPJniField *map, int global,
                        struct mp_log *log)
{
    const char *cls = NULL;
    for (int i = 0; map[i].name; i++) {
        void *at = (char *)jfields + map[i].offset;
        switch (map[i].type) {
        case MP_JNI_CLASS: {
            cls = map[i].name;
            struct fobj *c = obj(O_CLASS);
            c->name = cls;
            *(jclass *)at = c;
            break;
        }
        case MP_JNI_METHOD:
        case MP_JNI_STATIC_METHOD:
        case MP_JNI_FIELD: {
            struct fmeth *f = calloc(1, sizeof(*f));
            f->cls = cls;
            f->name = map[i].name;
            f->sig = map[i].signature;
            if (map[i].type == MP_JNI_FIELD)
                *(jfieldID *)at = (jfieldID)f;
            else
                *(jmethodID *)at = (jmethodID)f;
            break;
        }
        case MP_JNI_STATIC_FIELD_AS_INT: {
            bool found = false;
            for (int k = 0; k < MP_ARRAY_SIZE(constants); k++) {
                if (!strcmp(constants[k].cls, cls) && !strcmp(constants[k].name, map[i].name)) {
                    *(jint *)at = constants[k].value;
                    found = true;
                }
            }
            if (!found && map[i].mandatory) {
                fprintf(stderr, "no stand-in for %s.%s\n", cls, map[i].name);
                abort();
            }
            break;
        }
        default:
            fprintf(stderr, "no stand-in for the kind of %s\n", map[i].name);
            abort();
        }
    }
    return 0;
}

int mp_jni_reset_jfields(JNIEnv *env, void *jfields, const struct MPJniField *map, int global,
                         struct mp_log *log)
{
    return 0;
}

static void iface_init(void)
{
    iface.NewObject = f_NewObject;
    iface.CallObjectMethod = f_CallObjectMethod;
    iface.CallIntMethod = f_CallIntMethod;
    iface.CallVoidMethod = f_CallVoidMethod;
    iface.CallBooleanMethod = f_CallBooleanMethod;
    iface.CallStaticIntMethod = f_CallStaticIntMethod;
    iface.GetLongField = f_GetLongField;
    iface.DeleteLocalRef = f_DeleteRef;
    iface.DeleteGlobalRef = f_DeleteRef;
    iface.NewGlobalRef = f_NewGlobalRef;
    iface.NewDirectByteBuffer = f_NewDirectByteBuffer;
    iface.NewShortArray = f_NewShortArray;
    iface.SetShortArrayRegion = f_SetShortArrayRegion;
}

// ---------------------------------------------------------------------------------------
// The checks.

// Sets one of the output's options by its name; false when this build has no such option.
static bool set_option(struct ao *ao, const char *name, const char *value)
{
    for (const struct m_option *o = ao->driver->options; o->name; o++) {
        if (strcmp(o->name, name))
            continue;
        char *at = (char *)ao->priv + o->offset;
        if (o->type == &m_option_type_bool) {
            *(bool *)at = !strcmp(value, "yes");
            return true;
        }
        if (o->type == &m_option_type_choice) {
            for (const struct m_opt_choice_alternatives *c = o->priv; c->name; c++) {
                if (!strcmp(c->name, value)) {
                    *(int *)at = c->value;
                    return true;
                }
            }
        }
        return false;
    }
    return false;
}

static struct ao *open_ao(bool raw, const char *pause, const char *delay)
{
#ifdef START_BLEND_NS
    // What an earlier check's output learned of its track's start is not this one's.
    atomic_store(&learned_start_ns[0], 0);
    atomic_store(&learned_start_ns[1], 0);
#endif
    memset(&model, 0, sizeof(model));
    model.raw = raw;
    tracks_made = tracks_released = 0;
    released_holding = 0;
    struct ao *ao = talloc_zero(NULL, struct ao);
    ao->driver = &audio_out_audiotrack;
    ao->log = NULL;
    ao->samplerate = 48000;
    ao->format = raw ? AF_FORMAT_S_AC3 : AF_FORMAT_S16;
    ao->channels = (struct mp_chmap)MP_CHMAP_INIT_STEREO;
    ao->priv = talloc_zero_size(ao, ao->driver->priv_size);
    memcpy(ao->priv, ao->driver->priv_defaults, ao->driver->priv_size);
    if (raw && !set_option(ao, "raw-passthrough", "yes"))
        return NULL;
    if (!raw && !set_option(ao, "pcm-float", "no"))
        return NULL;
    if (pause && !set_option(ao, "pause", pause))
        printf("    (this build has no --audiotrack-pause=%s: it pauses as it does)\n", pause);
    if (delay && !set_option(ao, "passthrough-delay", delay)) {
        printf("    (this build has no --audiotrack-passthrough-delay=%s)\n", delay);
        return NULL;
    }
    if (ao->driver->init(ao) < 0)
        return NULL;
    ao->sstride = af_fmt_to_bytes(ao->format) * ao->channels.num;
    ao->num_planes = 1;
    bc_streaming = bc_hw_paused = false;
    bc_start(ao);
    return ao;
}

static void close_ao(struct ao *ao)
{
    ao->driver->uninit(ao);
    track_end();
    talloc_free(ao);
}

static void wait_ms(int ms) { usleep(ms * 1000); }

static int failures;

static void result(const char *name, bool ok, const char *fmt, ...)
{
    printf("%s %s: ", ok ? "PASS" : "FAIL", name);
    va_list va;
    va_start(va, fmt);
    vprintf(fmt, va);
    va_end(va);
    printf("\n");
    if (!ok)
        failures++;
}

// What the track played, stretch by stretch: each must run on from its first frame (or
// from where it began after a seek) with nothing missing, nothing twice, and nothing of
// an earlier stretch after a later one began.
static bool played_in_order(uint32_t step, char *say, size_t say_len)
{
    long gaps = 0, again = 0, back = 0, missing = 0;
    uint32_t last_stretch = 0;
    bool any = false;
    uint32_t prev = 0;
    for (long i = 0; i < T.played_len; i++) {
        uint32_t n = T.played[i];
        uint32_t s = n / STRETCH;
        if (any && s < last_stretch) {
            back++;
            continue;
        }
        if (!any || s != last_stretch) {
            if (n % STRETCH != 0)
                missing++; // a stretch that does not begin at its own beginning
        } else if (n == prev) {
            again++;
        } else if (n != prev + step) {
            gaps++;
            if (gaps <= 3)
                printf("    jumped from %u to %u\n", prev, n);
        }
        any = true;
        last_stretch = s;
        prev = n;
    }
    snprintf(say, say_len, "%ld played; %ld jumps, %ld twice, %ld of an older stretch, %ld stretches "
             "begun after their start, %d bytes not where a frame begins, %d short writes",
             T.played_len, gaps, again, back, missing, T.misframed, T.short_writes);
    return any && !gaps && !again && !back && !missing && !T.misframed;
}

// K6: a pause keeps what was queued, PCM.
static void check_pause_pcm(const char *pause, bool expect_whole)
{
    struct ao *ao = open_ao(false, pause, NULL);
    if (!ao) {
        result("pause keeps the sound (PCM)", !expect_whole, "no such output");
        return;
    }
    for (int i = 0; i < 5; i++) {
        wait_ms(170 + 37 * i);
        bc_pause(ao, true);
        wait_ms(120);
        bc_pause(ao, false);
    }
    wait_ms(200);
    char say[300];
    bool whole = played_in_order(1, say, sizeof(say));
    close_ao(ao);
    char name[100];
    snprintf(name, sizeof(name), "five pauses, PCM, --audiotrack-pause=%s: %s", pause,
             expect_whole ? "nothing lost" : "(sound lost, as before)");
    result(name, whole == expect_whole, "%s", say);
}

// K6: a pause keeps what was queued, AC-3 frames as they are (raw passthrough).
static void check_pause_raw(const char *pause, bool expect_whole)
{
    struct ao *ao = open_ao(true, pause, NULL);
    if (!ao) {
        result("pause keeps the sound (AC-3 frames)", !expect_whole, "no such output");
        return;
    }
    wait_ms(300);
    for (int i = 0; i < 5; i++) {
        wait_ms(250 + 41 * i);
        bc_pause(ao, true);
        wait_ms(150);
        bc_pause(ao, false);
    }
    wait_ms(500);
    char say[300];
    bool whole = played_in_order(1, say, sizeof(say));
    close_ao(ao);
    char name[100];
    snprintf(name, sizeof(name), "five pauses, AC-3 frames, --audiotrack-pause=%s: %s", pause,
             expect_whole ? "every frame, whole" : "(frames lost, as before)");
    result(name, whole == expect_whole, "%s", say);
}

// A seek still throws away what was queued, also what a pause left held, and the new
// place begins at its beginning.
static void check_seek(bool raw)
{
    struct ao *ao = open_ao(raw, "keep", NULL);
    if (!ao) {
        result(raw ? "seeks (AC-3 frames)" : "seeks (PCM)", false, "no such output");
        return;
    }
    wait_ms(400);
    pthread_mutex_lock(&model_lock);
    int from1 = model.seen;
    pthread_mutex_unlock(&model_lock);
    bc_seek(ao);               // a seek while playing
    wait_ms(400);
    pthread_mutex_lock(&model_lock);
    int to1 = model.seen;
    pthread_mutex_unlock(&model_lock);
    bc_pause(ao, true);        // a seek while paused
    wait_ms(100);
    bc_seek(ao);
    wait_ms(100);
    pthread_mutex_lock(&model_lock);
    int from = model.seen;
    pthread_mutex_unlock(&model_lock);
    bc_pause(ao, false);
    wait_ms(400);
    char say[300];
    bool whole = played_in_order(1, say, sizeof(say));
    uint32_t stretches = T.played_len ? T.played[T.played_len - 1] / STRETCH + 1 : 0;
    // PCM: what the output counts as written and not played is what the track holds (a
    // write a seek cut short must not count after the flush).
    double off = 0;
    pthread_mutex_lock(&model_lock);
    for (int i = from1; !raw && i < model.seen; i++) {
        if (i < to1 || i >= from)
            off = MPMAX(off, fabs(model.base_seen[i] - model.queued_seen[i]));
    }
    pthread_mutex_unlock(&model_lock);
    close_ao(ao);
    result(raw ? "two seeks, AC-3 frames: each place from its start, nothing of the last"
               : "two seeks, PCM: each place from its start, nothing of the last, counted right",
           whole && stretches == 3 && off < 0.005, "%s; %u stretches heard; queue miscounted by %.1f ms at most",
           say, stretches, off * 1000);
}

// The output's own view, right after a resume, of what is ahead of what it reads: a
// timestamp from before the pause must not stand for the time after it.
static void check_stale_stamp(void)
{
    struct ao *ao = open_ao(false, "keep", NULL);
    if (!ao) {
        result("a stale timestamp after a pause", false, "no such output");
        return;
    }
    pthread_mutex_lock(&T.lock);
    T.stamp_latency_ms = 40;
    T.stale_stamps = 6;
    pthread_mutex_unlock(&T.lock);
    wait_ms(500);
    bc_pause(ao, true);
    wait_ms(400);
    pthread_mutex_lock(&model_lock);
    int from = model.seen;
    pthread_mutex_unlock(&model_lock);
    bc_pause(ao, false);
    wait_ms(300);
    pthread_mutex_lock(&model_lock);
    int to = model.seen;
    int zero = 0;
    double least = 10;
    for (int i = from; i < to; i++) {
        if (model.delay_seen[i] < model.queued_seen[i] * 0.5)
            zero++;
        least = MPMIN(least, model.delay_seen[i]);
    }
    pthread_mutex_unlock(&model_lock);
    close_ao(ao);
    result("after a pause, PCM: a timestamp from before it is not taken",
           to > from && zero == 0, "%d reads after the resume, %d of them counting less than half "
           "of what was queued (least %.1f ms)", to - from, zero, least * 1000);
}

// K7: what the output counts below a passthrough track, by each way.
static void check_below(const char *way, int af_latency_ms, int stamp_ms, double want_ms)
{
    // By timestamps the head's steps (a frame at a time) are taken out, so what is
    // counted is measured against the frame playing now.
    bool smooth = stamp_ms > 0;
    struct ao *ao = open_ao(true, "keep", way);
    char name[160];
    snprintf(name, sizeof(name), "AC-3 frames, --audiotrack-passthrough-delay=%s, output latency %d ms%s",
             way, af_latency_ms, stamp_ms ? ", timestamps" : "");
    if (!ao) {
        result(name, false, "no such option");
        return;
    }
    pthread_mutex_lock(&T.lock);
    T.af_latency_ms = af_latency_ms;
    T.stamp_latency_ms = stamp_ms;
    pthread_mutex_unlock(&T.lock);
    pthread_mutex_lock(&model_lock);
    int from = model.seen;
    pthread_mutex_unlock(&model_lock);
    wait_ms(1500);
    pthread_mutex_lock(&model_lock);
    int to = model.seen;
    // After the first second, by when every way has settled.
    double sum = 0, lo = 1e9, hi = -1e9;
    int n = 0;
    for (int i = from + (to - from) / 2; i < to; i++) {
        double below = (model.delay_seen[i] - (smooth ? model.smooth_seen[i] : model.base_seen[i])) * 1000;
        if (verbose)
            printf("    read %d: %.1f ms\n", i, below);
        sum += below;
        lo = MPMIN(lo, below);
        hi = MPMAX(hi, below);
        n++;
    }
    pthread_mutex_unlock(&model_lock);
    close_ao(ao);
    double mean = n ? sum / n : -1;
    result(name, n > 0 && lo > want_ms - 2 && hi < want_ms + 2,
           "counted below the track %.1f ms (%.1f to %.1f over %d reads), want %.0f", mean, lo, hi, n, want_ms);
}

// What was heard across a track made again: in order from the stretch's first frame, and
// where the new track began, a jump forward of what the old track held when it was
// released (*lost frames; that goes with it, and nothing else may: what the output had read
// and not written belongs to the new track).
static bool heard_across_a_recreate(char *say, size_t say_len, long *lost)
{
    long jumps = 0, again = 0, back = 0;
    *lost = -1;
    if (T.first_played > 0 && T.first_played < T.played_len)
        *lost = (long)T.played[T.first_played] - (long)T.played[T.first_played - 1] - 1;
    for (long i = 1; i < T.played_len; i++) {
        uint32_t prev = T.played[i - 1], n = T.played[i];
        if (n == prev) {
            again++;
        } else if (n < prev) {
            back++;
        } else if (n != prev + 1 && i != T.first_played) {
            jumps++;
            if (jumps <= 3)
                printf("    jumped from %u to %u\n", prev, n);
        }
    }
    bool from_start = T.played_len > 0 && T.played[0] == 0;
    snprintf(say, say_len, "%ld played (%ld by the new track); %ld frames lost where it began, %ld other jumps, "
             "%ld twice, %ld backwards, %d bytes not where a frame begins%s",
             T.played_len, T.played_len - T.first_played, *lost, jumps, again, back, T.misframed,
             from_start ? "" : ", not from the start");
    return from_start && !jumps && !again && !back && !T.misframed;
}

// A dead track (write() answers ERROR_DEAD_OBJECT: the audio server restarted, or the
// output the track was on went away, as when the soundbar is switched off and on while a
// film plays). The output makes the track again; a new track does not play until play()
// is called, and nothing else calls it (the core believes the output plays on, and the
// output's thread writes only to a track that plays), so the sound stayed off until a
// pause or a seek. It must go on by itself, from where the old track left off, and what
// the output counts as queued must be what the new track holds (the old one's count
// carried on: the picture was timed by sound that was gone).
static void check_dead(bool raw)
{
    char name[200];
    snprintf(name, sizeof(name), "a dead track, %s: made again and started, the sound goes on with no pause "
             "and no seek, counted right", raw ? "AC-3 frames" : "PCM");
    struct ao *ao = open_ao(raw, "keep", NULL);
    if (!ao) {
        result(name, false, "no such output");
        return;
    }
    wait_ms(400);
    pthread_mutex_lock(&T.lock);
    T.dead_writes = 1;
    pthread_mutex_unlock(&T.lock);
    wait_ms(700);
    pthread_mutex_lock(&T.lock);
    long heard_new = T.played_len - T.first_played;
    int plays = T.plays, state = T.state, first_read = T.first_read;
    pthread_mutex_unlock(&T.lock);
    char say[300];
    long lost;
    bool in_order = heard_across_a_recreate(say, sizeof(say), &lost);
    double off = 0;
    int reads = 0;
    pthread_mutex_lock(&model_lock);
    for (int i = first_read; !raw && i < model.seen; i++, reads++)
        off = MPMAX(off, fabs(model.base_seen[i] - model.queued_seen[i]));
    pthread_mutex_unlock(&model_lock);
    int made = tracks_made, released = tracks_released;
    long holding = released_holding;
    close_ao(ao);
    // In the 700 ms after it died: 0.3 s of PCM, or ten AC-3 frames (320 ms).
    long want = raw ? 10 : 48000 * 3 / 10;
    result(name, made == 2 && released == 1 && plays >= 1 && state == PLAY_PLAYING && heard_new >= want &&
                 in_order && lost == holding && off < 0.005,
           "tracks made %d, released %d; the new one: play() %d times, state %d (3 = playing); %s; "
           "the old one held %ld when released; queue miscounted by %.1f ms at most over %d reads",
           made, released, plays, state, say, holding, off * 1000, reads);
}

// A track that dies as the player pauses (the pause() came under the write that found it
// dead) is made again and not started: the player is paused. It plays at the resume.
static void check_dead_paused(bool raw)
{
    char name[200];
    snprintf(name, sizeof(name), "a dead track, %s, found as the player pauses: made again, silent while "
             "paused, plays at the resume", raw ? "AC-3 frames" : "PCM");
    struct ao *ao = open_ao(raw, "keep", NULL);
    if (!ao) {
        result(name, false, "no such output");
        return;
    }
    wait_ms(400);
    pthread_mutex_lock(&T.lock);
    T.dead_writes = 1;
    T.pause_on_dead = true;
    pthread_mutex_unlock(&T.lock);
    for (int i = 0; i < 200 && tracks_made < 2; i++)
        wait_ms(5);
    // buffer.c's side of that pause (it paused the output with set_pause).
    pthread_mutex_lock(&model_lock);
    model.paused = true;
    bc_streaming = false;
    bc_hw_paused = true;
    pthread_mutex_unlock(&model_lock);
    wait_ms(300);
    pthread_mutex_lock(&T.lock);
    long heard_paused = T.played_len - T.first_played;
    int plays_paused = T.plays;
    pthread_mutex_unlock(&T.lock);
    bc_pause(ao, false);
    wait_ms(600);
    pthread_mutex_lock(&T.lock);
    long heard_resumed = T.played_len - T.first_played;
    pthread_mutex_unlock(&T.lock);
    int made = tracks_made;
    close_ao(ao);
    long want = raw ? 10 : 48000 * 3 / 10;
    result(name, made == 2 && plays_paused == 0 && heard_paused == 0 && heard_resumed >= want,
           "tracks made %d; while paused: play() %d times, %ld frames heard; after the resume %ld heard",
           made, plays_paused, heard_paused, heard_resumed);
}

// What the output says lies ahead of what it reads, against what does: the track's queue
// and the frames below it (the timestamps' latency, which the stand-in makes the same as
// getLatency's own term). The largest difference over reads [from, to), in ms.
static double said_off(int from, int to, double below_ms, double *mean)
{
    double worst = 0, sum = 0;
    pthread_mutex_lock(&model_lock);
    for (int i = from; i < to; i++) {
        double e = (model.delay_seen[i] - model.queued_seen[i]) * 1000 - below_ms;
        sum += e;
        if (fabs(e) > fabs(worst))
            worst = e;
    }
    pthread_mutex_unlock(&model_lock);
    if (mean)
        *mean = to > from ? sum / (to - from) : 0;
    return worst;
}

static int reads_now(void)
{
    pthread_mutex_lock(&model_lock);
    int n = model.seen;
    pthread_mutex_unlock(&model_lock);
    return n;
}

// T1 (mpv/0012): the timestamps are compared on their own clock. With mpv's raw clock
// [gap_ms] apart from CLOCK_MONOTONIC the delay was off by the gap (and by everything, the
// output saying no delay at all, once the gap passed 2 s).
static void check_clock(int gap_ms)
{
    raw_gap_ns = (int64_t)gap_ms * 1000000;
    struct ao *ao = open_ao(false, "keep", NULL);
    char name[120];
    snprintf(name, sizeof(name), "PCM with timestamps, mpv's raw clock %d ms from theirs: the delay as it is", gap_ms);
    if (!ao) {
        raw_gap_ns = 0;
        result(name, false, "no such output");
        return;
    }
    pthread_mutex_lock(&T.lock);
    T.stamp_latency_ms = T.af_latency_ms;
    T.stale_stamps = 0;
    T.stamp_after_ms = 0;
    pthread_mutex_unlock(&T.lock);
    wait_ms(1000);
    int s0 = reads_now();
    wait_ms(1000);
    int s1 = reads_now();
    bc_pause(ao, true);
    wait_ms(300);
    int r0 = reads_now();
    bc_pause(ao, false);
    wait_ms(600);
    int r1 = reads_now();
    double mean_steady, mean_resume;
    double steady = said_off(s0, s1, T.af_latency_ms, &mean_steady);
    double resumed = said_off(r0, r1, T.af_latency_ms, &mean_resume);
    close_ao(ao);
    raw_gap_ns = 0;
    result(name, s1 > s0 && r1 > r0 && fabs(steady) <= 2 && fabs(resumed) <= 2,
           "said - true: steady %.1f ms at most (mean %.1f), after a resume %.1f (mean %.1f)",
           steady, mean_steady, resumed, mean_resume);
}

// T3 (mpv/0012): until a PCM track gives a timestamp (after an open, a resume, a seek), what
// lies below its head is the output's own latency: getLatency() less the track's buffer,
// which the head already counts. Added whole, the buffer was counted twice (+75 ms here).
static void check_fallback(void)
{
    struct ao *ao = open_ao(false, "keep", NULL);
    const char *name = "PCM, no timestamp for 300 ms after every play(): the delay until one comes";
    if (!ao) {
        result(name, false, "no such output");
        return;
    }
    pthread_mutex_lock(&T.lock);
    T.stamp_latency_ms = T.af_latency_ms;
    T.stale_stamps = 0;
    T.stamp_after_ms = 300;
    pthread_mutex_unlock(&T.lock);
    int o0 = reads_now();
    wait_ms(280);
    int o1 = reads_now();
    wait_ms(1200);
    bc_pause(ao, true);
    wait_ms(300);
    int r0 = reads_now();
    bc_pause(ao, false);
    wait_ms(280);
    int r1 = reads_now();
    wait_ms(1200);
    int k0 = reads_now();
    bc_seek(ao);
    wait_ms(280);
    int k1 = reads_now();
    double opened = said_off(o0, o1, T.af_latency_ms, NULL);
    double resumed = said_off(r0, r1, T.af_latency_ms, NULL);
    double sought = said_off(k0, k1, T.af_latency_ms, NULL);
    T.stamp_after_ms = 0;
    close_ao(ao);
    result(name, o1 > o0 && r1 > r0 && k1 > k0 && fabs(opened) <= 5 && fabs(resumed) <= 5 && fabs(sought) <= 5,
           "said - true at most: after the open %.1f ms, after a resume %.1f, after a seek %.1f",
           opened, resumed, sought);
}

// The seek hitch on the television (mpv/0014): (1) the output read its whole track (150 ms
// there) of mpv's queue of 200 ms at once, so the next read, made at once since the track took
// the first without waiting, found too little: an underrun at every seek; (2) until the
// track's first timestamp that moves (a frame of the stand-in heard 150 ms after its head,
// getLatency() saying 98: the television's figures, and a timestamp of frame 0 till then),
// the output's delay said the sound had begun when it had not, and the picture stood 6
// refreshes when it was put right. With the fix: no underrun, the delay right from the start
// of the second seek on (the start learned from the first), and what the first was off by put
// right a little at a time. With --audiotrack-start-estimate=no the output does as before.
static void check_restart(bool estimate)
{
    min_buffer_bytes = 14400; // a track of 150 ms, as the television's
    struct ao *ao = open_ao(false, "keep", NULL);
    min_buffer_bytes = 3840;
    char name[200];
    snprintf(name, sizeof(name), "three seeks, PCM, a track 150 ms long whose sound comes out 150 ms after its head%s",
             estimate ? ": no underrun, the delay right from the second seek, nothing put right at once"
                      : ", --audiotrack-start-estimate=no: (underruns and a jump, as before)");
    if (!ao || (!estimate && !set_option(ao, "start-estimate", "no"))) {
        if (ao)
            close_ao(ao);
        result(name, estimate ? false : true, "no such output or option");
        return;
    }
    pthread_mutex_lock(&T.lock);
    T.af_latency_ms = 98;
    T.stamp_latency_ms = 150;
    T.zero_stamps = true;
    T.stale_stamps = 0;
    T.stamp_after_ms = 0;
    pthread_mutex_unlock(&T.lock);
    pthread_mutex_lock(&model_lock);
    model.queue_on = true;
    model.queue_max = 9600; // ao->buffer: 200 ms (more than the track's 150)
    model.queue = model.queue_max;
    model.fill_per_ms = 480; // the decoder: ten times as fast as the sound plays
    model.fill_at = clock_ns();
    pthread_mutex_unlock(&model_lock);
    wait_ms(1200);
    int seeks[3];
    for (int i = 0; i < 3; i++) {
        seeks[i] = reads_now();
        bc_seek(ao);
        wait_ms(1100);
    }
    int end = reads_now();
    // For each seek: the most the delay was off by in its first 600 ms, and the largest
    // change of that from one read to the next in its first second (a jump of mpv's clock).
    double off[3] = {0}, step[3] = {0};
    pthread_mutex_lock(&model_lock);
    for (int i = 0; i < 3; i++) {
        int to = i < 2 ? seeks[i + 1] : end;
        int64_t t0 = seeks[i] < model.seen ? model.at_seen[seeks[i]] : 0;
        double prev = 0;
        bool have = false;
        for (int k = seeks[i]; k < to && k < model.seen; k++) {
            double e = (model.delay_seen[k] - model.truth_seen[k]) * 1000;
            if (model.at_seen[k] - t0 < MP_TIME_MS_TO_NS(600))
                off[i] = MPMAX(off[i], fabs(e));
            if (have && model.at_seen[k] - t0 < MP_TIME_S_TO_NS(1))
                step[i] = MPMAX(step[i], fabs(e - prev));
            prev = e;
            have = true;
        }
    }
    int underruns = model.underruns;
    pthread_mutex_unlock(&model_lock);
    close_ao(ao);
    bool good = underruns == 0 && off[1] <= 8 && off[2] <= 8 && step[0] <= 10 && step[1] <= 10 && step[2] <= 10;
    bool old = underruns > 0 && (step[1] > 30 || step[2] > 30);
    result(name, estimate ? good : old,
           "%d underruns; said - true at most %.1f / %.1f / %.1f ms in the first 600 ms after each seek; "
           "the largest change of that from one read to the next %.1f / %.1f / %.1f ms",
           underruns, off[0], off[1], off[2], step[0], step[1], step[2]);
}

int main(int argc, char **argv)
{
    verbose = getenv("CHECK_VERBOSE") != NULL;
    iface_init();
    const char *only = argc > 1 ? argv[1] : "";

    if (!*only || !strcmp(only, "pause")) {
        check_pause_pcm("flush", false);
        check_pause_pcm("keep", true);
        check_pause_raw("flush", false);
        check_pause_raw("keep", true);
    }
    if (!*only || !strcmp(only, "seek")) {
        check_seek(false);
        check_seek(true);
    }
    if (!*only || !strcmp(only, "stamp"))
        check_stale_stamp();
    if (!*only || !strcmp(only, "below")) {
        check_below("head", 80, 0, 0);
        check_below("latency", 80, 0, 80);
        check_below("latency", 1500, 0, 0);     // out of range: not counted
        check_below("timestamp", 80, 120, 120);  // timestamps say more than getLatency
        check_below("timestamp", 80, 0, 80);     // no timestamps: getLatency's
    }
    if (!*only || !strcmp(only, "dead")) {
        check_dead(false);
        check_dead(true);
        check_dead_paused(false);
        check_dead_paused(true);
    }
    if (!*only || !strcmp(only, "clock")) {
        check_clock(40);
        check_clock(10000);
    }
    if (!*only || !strcmp(only, "fallback"))
        check_fallback();
    if (!*only || !strcmp(only, "restart")) {
        check_restart(true);
        check_restart(false);
    }
    printf("%s\n", failures ? "FAILED" : "all passed");
    return failures ? 1 : 0;
}
