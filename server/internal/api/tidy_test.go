package api

import (
	"context"
	"net/http"
	"net/url"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/auth"
)

// A poll's player name is kept to a length: it is shown to the login's other devices,
// and a 120 KB name came back whole in another device's "Play on" list.
func TestPollNamesAreCapped(t *testing.T) {
	w := newAuthWorld(t)
	_, phoneTok, err := w.authSvc.IssueToken(context.Background(), w.alice, auth.ClientInfo{Client: "test", DeviceID: "alice-tv"})
	if err != nil {
		t.Fatal(err)
	}
	long := strings.Repeat("n", 100<<10)
	if rec := w.do(http.MethodGet, "/v1/sessions/commands?wait=0&name="+long+"&client="+url.QueryEscape(long), bearer(phoneTok)); rec.Code != http.StatusNoContent {
		t.Fatalf("the poll: %d %s", rec.Code, rec.Body)
	}
	rec := w.do(http.MethodGet, "/v1/sessions/players", bearer(w.aliceTok))
	if rec.Code != 200 || !strings.Contains(rec.Body.String(), `"name":"nnn`) {
		t.Fatalf("players: %d %s", rec.Code, rec.Body.String()[:min(rec.Body.Len(), 300)])
	}
	if n := rec.Body.Len(); n > 1000 {
		t.Errorf("the other device's list of one player is %d bytes: the name was kept whole", n)
	}
}

// Devices nobody has used for half a year are signed out on a timer: they were only when
// their token was used again, so one never used again stayed in Device Management.
func TestIdleDevicesAreSignedOutOnATimer(t *testing.T) {
	oldFirst, oldEvery := deviceSweepFirst, deviceSweepEvery
	deviceSweepFirst, deviceSweepEvery = 50*time.Millisecond, 100*time.Millisecond
	t.Cleanup(func() { deviceSweepFirst, deviceSweepEvery = oldFirst, oldEvery })
	w := newAuthWorld(t)
	ctx := context.Background()
	long := time.Now().Add(-200 * 24 * time.Hour).UTC().Format("2006-01-02T15:04:05.000Z07:00")
	if _, err := w.st.DB().ExecContext(ctx, `UPDATE devices SET last_seen = ? WHERE id = ?`, long, w.aliceDev.ID); err != nil {
		t.Fatal(err)
	}
	for i := 0; ; i++ {
		d, err := w.st.GetDevice(ctx, w.aliceDev.ID)
		if err != nil {
			t.Fatal(err)
		}
		if d == nil {
			break
		}
		if i > 100 {
			t.Fatal("a device unused for 200 days is still signed in two seconds later")
		}
		time.Sleep(20 * time.Millisecond)
	}
	if rec := w.do(http.MethodGet, "/v1/auth/me", bearer(w.adminTok)); rec.Code != http.StatusOK {
		t.Errorf("a device in use was signed out too: %d", rec.Code)
	}
}
