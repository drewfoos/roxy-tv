package music

import (
	"os"
	"testing"
	"time"
)

// A scan asked for while one runs is one more pass, and between the two the scan says it
// is still scanning: it said "finished" with the first pass's time, and someone who waited
// for the scan (a test on CI's runner, an admin's page) read the library before the pass
// that was asked for. The store hears of it too, for as long as the passes run.
func TestAScanSaysScanningBetweenItsPasses(t *testing.T) {
	l := newTestLib(t)
	p := l.put("A/01.mp3", song{tags: tags("title", "One", "artist", "A")})
	if err := os.WriteFile(p+".slow", nil, 0o644); err != nil { // the first pass takes a while
		t.Fatal(err)
	}
	var said []Status
	var storeHeard []bool
	old := betweenPasses
	betweenPasses = func() {
		said = append(said, l.svc.Status())
		storeHeard = append(storeHeard, l.st.MusicBeingScanned())
	}
	t.Cleanup(func() { betweenPasses = old })

	done := make(chan error, 1)
	go func() { done <- l.svc.Scan(l.ctx, false) }()
	for deadline := time.Now().Add(10 * time.Second); !l.svc.Status().Scanning; time.Sleep(5 * time.Millisecond) {
		if time.Now().After(deadline) {
			t.Fatal("the scan did not start")
		}
	}
	if err := l.svc.Scan(l.ctx, true); err != nil { // returns at once: one more pass
		t.Fatal(err)
	}
	if err := <-done; err != nil {
		t.Fatal(err)
	}
	if len(said) != 1 {
		t.Fatalf("%d passes after the first, want 1", len(said))
	}
	if !said[0].Scanning || said[0].FinishedAt != nil {
		t.Errorf("between the passes the scan said scanning=%v, finished at %v", said[0].Scanning, said[0].FinishedAt)
	}
	if !storeHeard[0] {
		t.Error("the store did not hear that a scan runs")
	}
	if l.st.MusicBeingScanned() {
		t.Error("the store still thinks a scan runs after it ended")
	}
	if end := l.svc.Status(); end.Scanning || end.FinishedAt == nil || len(end.Folders) != 1 {
		t.Errorf("after the scan: %+v", end)
	}
}
