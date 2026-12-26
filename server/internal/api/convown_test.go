package api

import (
	"context"
	"io"
	"testing"
	"time"
)

// With every place on the server taken, a player that holds one of them and asks for
// another quality, or seeks, was told the server was busy: its new stream was counted
// against its old one, whose connection it closes in the same moment, or whose end the
// server had not come to yet. Its own old stream makes room for it now.
func TestAPlayersOwnOldStreamMakesRoomOnAFullServer(t *testing.T) {
	w := newPipeWorld(t)
	const path = "/v1/sources/src/transcode"
	olds := map[string]io.Reader{}
	for _, d := range []string{"tv", "phone", "tablet", "browser"} {
		olds[d] = w.openAs(t, d, path).Body
	}
	waitUntil(t, "every place taken", 5*time.Second, func() bool { return len(w.running()) == cap(transcodeSlots) })
	w.openAs(t, "phone", path+"?height=120&bitrate=300") // 200, not 503
	waitUntil(t, "the phone's old stream to end and the new one to run", 5*time.Second, func() bool {
		return w.s.conv.count("transcode", "device|phone") == 1 && len(w.running()) == cap(transcodeSlots) && len(transcodeSlots) == cap(transcodeSlots)
	})
	for _, d := range []string{"tv", "tablet", "browser"} {
		if n := w.s.conv.count("transcode", "device|"+d); n != 1 {
			t.Errorf("the %s has %d conversions, want its one", d, n)
		}
		if _, err := io.CopyN(io.Discard, olds[d], 4<<20); err != nil {
			t.Errorf("the %s's stream ended for the phone's: %v", d, err)
		}
	}
	// Somebody with nothing running is still told to wait.
	resp := w.get(t, "newcomer", path)
	resp.Body.Close()
	if resp.StatusCode != 503 {
		t.Errorf("a newcomer on a full server: %d, want 503", resp.StatusCode)
	}
}

// The next episode is another file: a stream of that is not another tab's to be ended, but
// the player that moves on closes its old one in the same moment, and is waited for.
func TestAPlayerThatMovesOnIsWaitedForOnAFullServer(t *testing.T) {
	w := newPipeWorld(t)
	const path = "/v1/sources/src/transcode"
	for _, d := range []string{"tv", "tablet", "browser"} {
		w.openAs(t, d, path)
	}
	old := w.openAs(t, "phone", path)
	waitUntil(t, "every place taken", 5*time.Second, func() bool { return len(w.running()) == cap(transcodeSlots) })
	go func() {
		time.Sleep(400 * time.Millisecond)
		old.Body.Close()
	}()
	w.openAs(t, "phone", "/v1/sources/wide/transcode?height=480&bitrate=1500") // 200, not 503

	// Not closed, it is another tab: both play on, and the one that came is told to wait.
	resp := w.get(t, "tv", "/v1/sources/wide/transcode?height=480&bitrate=1500")
	resp.Body.Close()
	if resp.StatusCode != 503 {
		t.Errorf("a second film on a full server: %d, want 503", resp.StatusCode)
	}
	if n := w.s.conv.count("transcode", "device|tv"); n != 1 {
		t.Errorf("the tv has %d conversions, want the one it plays", n)
	}
}

// A browser with two films open is one client: it may hold two conversions, and the third
// ends one of its own. A seek in the second tab is for the stream that tab leaves behind; the
// oldest of the two was the other tab's, whose film stopped and was opened again at every
// seek in this one.
func TestASeekInOneTabLeavesTheOtherTabsFilmAlone(t *testing.T) {
	w := newPipeWorld(t)
	first := w.openAs(t, "browser", "/v1/sources/src/transcode")
	second := w.openAs(t, "browser", "/v1/sources/wide/transcode?height=480&bitrate=1500")
	waitUntil(t, "both films to run", 5*time.Second, func() bool { return w.s.conv.count("transcode", "device|browser") == 2 && len(w.running()) == 2 })
	w.openAs(t, "browser", "/v1/sources/wide/transcode?height=480&bitrate=1500&start=2")
	waitUntil(t, "the second film's old stream to end", 5*time.Second, func() bool { return len(w.running()) == 2 })
	if _, err := io.CopyN(io.Discard, first.Body, 4<<20); err != nil {
		t.Errorf("a seek in the second tab ended the first tab's film: %v", err)
	}
	if n, err := io.CopyN(io.Discard, second.Body, 1<<30); err == nil {
		t.Errorf("the stream the second tab left goes on (%d bytes)", n)
	}
}

// Quality changed three times in a moment on a full server: the second change ended the
// stream that played, and was itself left before that one's place was free. The third found
// no stream of its own to wait for, and was refused.
func TestAThirdChangeWaitsForThePlaceTheSecondAskedFor(t *testing.T) {
	c := newConversions()
	begin := func() (context.Context, func()) {
		ctx, _, end := c.begin(t.Context(), "transcode", "device|phone", "film", 2)
		return ctx, end
	}
	playing, ended := begin()
	second, left := begin()
	if !c.makeRoom(second, "transcode", "device|phone") || playing.Err() == nil {
		t.Fatal("the second change did not end the stream that plays")
	}
	left()
	third, end := begin()
	defer end()
	if !c.makeRoom(third, "transcode", "device|phone") {
		t.Fatal("the third change was refused while the phone's own place was being given back")
	}
	ended()
	if c.makeRoom(third, "transcode", "device|phone") {
		t.Error("the third waits for a place nobody of its own gives back")
	}
	if n := c.count("transcode", "device|phone"); n != 1 {
		t.Errorf("%d conversions of the phone's, want 1", n)
	}
}
