package api

import (
	"io"
	"strconv"
	"testing"
	"time"
)

func shortenGiveWay(t *testing.T, own, full time.Duration) {
	t.Helper()
	oldOwn, oldFull := giveWayOwn, giveWayFull
	giveWayOwn, giveWayFull = own, full
	t.Cleanup(func() { giveWayOwn, giveWayFull = oldOwn, oldFull })
}

// Paused or vanished players held the four conversion places for up to ten minutes,
// and every new viewer meanwhile was told the server was busy. With every place taken,
// the conversion that has waited longest for its player gives way to the new one.
func TestAStalledConversionGivesWayToANewViewer(t *testing.T) {
	shortenGiveWay(t, time.Hour, 300*time.Millisecond)
	w := newPipeWorld(t)
	const path = "/v1/sources/src/transcode"
	for i := 0; i < cap(transcodeSlots); i++ {
		w.openAs(t, "device"+strconv.Itoa(i), path) // then never read again, connection kept
		time.Sleep(100 * time.Millisecond)           // device0 stalls first
	}
	waitUntil(t, "every place taken", 5*time.Second, func() bool { return len(w.running()) == cap(transcodeSlots) })
	time.Sleep(500 * time.Millisecond)
	w.openAs(t, "newcomer", path) // 200, not 503
	waitUntil(t, "the longest-stalled to give way", 5*time.Second, func() bool { return w.s.conv.count("transcode", "device|device0") == 0 })
	for i := 1; i < cap(transcodeSlots); i++ {
		if n := w.s.conv.count("transcode", "device|device"+strconv.Itoa(i)); n != 1 {
			t.Errorf("device%d has %d conversions, want its one: only the longest-stalled gives way", i, n)
		}
	}
	waitUntil(t, "one ffmpeg per place", 5*time.Second, func() bool { return len(w.running()) == cap(transcodeSlots) })
}

// A player that only paused a moment ago is not ended for a newcomer: with every place
// taken by conversions that are not stalled long, the newcomer is still told to wait.
func TestAConversionPausedAMomentAgoKeepsItsPlace(t *testing.T) {
	shortenGiveWay(t, time.Hour, time.Hour)
	w := newPipeWorld(t)
	const path = "/v1/sources/src/transcode"
	for i := 0; i < cap(transcodeSlots); i++ {
		w.openAs(t, "device"+strconv.Itoa(i), path)
	}
	waitUntil(t, "every place taken", 5*time.Second, func() bool { return len(w.running()) == cap(transcodeSlots) })
	resp := w.get(t, "newcomer", path)
	resp.Body.Close()
	if resp.StatusCode != 503 {
		t.Fatalf("a newcomer with every place held by players paused a moment ago: %d, want 503", resp.StatusCode)
	}
}

// A client's conversion that has waited long for its player gives way to the same
// client's next at once, though the client is within its share: a phone back on another
// network asks again, and its old stream on the old address is not coming back (without
// a FIN or RST it held a second place for ten minutes).
func TestAStalledConversionGivesWayToItsDevicesNext(t *testing.T) {
	shortenGiveWay(t, 300*time.Millisecond, time.Hour)
	w := newPipeWorld(t)
	const path = "/v1/sources/src/transcode"
	first := w.openAs(t, "phone", path) // then never read again
	waitUntil(t, "ffmpeg to be running", 5*time.Second, func() bool { return len(w.running()) == 1 })
	time.Sleep(500 * time.Millisecond)
	w.openAs(t, "phone", path)
	waitUntil(t, "the stalled stream to give way", 5*time.Second, func() bool {
		return w.s.conv.count("transcode", "device|phone") == 1 && len(w.running()) == 1 && len(transcodeSlots) == 1
	})
	done := make(chan struct{})
	go func() { _, _ = io.Copy(io.Discard, first.Body); close(done) }()
	select {
	case <-done:
	case <-time.After(5 * time.Second):
		t.Fatal("the stalled stream was not ended")
	}
}
