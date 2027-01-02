package listen

import (
	"net"
	"net/http"
	"path/filepath"
	"sync"
	"time"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/store"
)

// Service keeps the shows, fetches what is played, and finds more.
type Service struct {
	store   *store.Store
	hc      *http.Client
	turns   turns
	cuts    cuts
	pics    pictures
	finds   finds
	folders folders

	// Now and Allow (which addresses may be reached) are the clock and the public internet;
	// tests put their own in, before anything is asked.
	Now   func() time.Time
	Allow func(net.IP) bool
	// Places are the services asked for what there is to hear.
	Places Places
}

// New makes the service. cache is the server's cache folder.
func New(st *store.Store, ff *ffmpeg.FFmpeg, cache string) *Service {
	s := &Service{store: st, Now: time.Now, Allow: publicOnly, Places: ThePlaces}
	s.hc = newClient(func(ip net.IP) bool { return s.Allow(ip) })
	s.turns.waiting = map[string]*turn{}
	dir := filepath.Join(cache, "listen")
	s.cuts.init(s, ff, filepath.Join(dir, "cuts"))
	s.pics.init(s, filepath.Join(dir, "pictures"))
	s.finds.init()
	return s
}

// turns has those who want the same thing wait for each other.
type turns struct {
	mu      sync.Mutex
	waiting map[string]*turn
}

type turn struct {
	sync.Mutex
	n int
}

// take waits for the turn of key, and answers what ends it.
func (t *turns) take(key string) (done func()) {
	t.mu.Lock()
	one := t.waiting[key]
	if one == nil {
		one = &turn{}
		t.waiting[key] = one
	}
	one.n++
	t.mu.Unlock()
	one.Lock()
	return func() {
		one.Unlock()
		t.mu.Lock()
		if one.n--; one.n == 0 {
			delete(t.waiting, key)
		}
		t.mu.Unlock()
	}
}
