package api

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
)

// longRename is a Sonarr Rename notice for n files, each entry as Sonarr 4 sends it
// (the interop audit's recording: about 1.1 kB a file).
func longRename(n int) []byte {
	type lang struct {
		ID   int    `json:"id"`
		Name string `json:"name"`
	}
	files := make([]map[string]any, n)
	for i := range files {
		old := fmt.Sprintf("Season %02d/Long.Running.Show.S%02dE%04d.1080p.WEB-DL.AAC2.0.H.264-GROUP.mkv", i/100+1, i/100+1, i+1)
		now := fmt.Sprintf("Season %02d/Long Running Show (1999) - S%02dE%04d - Episode Title Number %d [WEBDL-1080p][AAC 2.0][x264]-GROUP.mkv", i/100+1, i/100+1, i+1, i+1)
		files[i] = map[string]any{
			"previousRelativePath": old, "previousPath": "/data/media/anime/Long Running Show (1999)/" + old,
			"id": i + 1, "relativePath": now, "path": "/data/media/anime/Long Running Show (1999)/" + now,
			"quality": "WEBDL-1080p", "qualityVersion": 1, "releaseGroup": "GROUP",
			"sceneName": strings.TrimSuffix(old[10:], ".mkv"), "size": 734003200, "dateAdded": "2026-12-20T18:28:51.2077352Z",
			"languages": []lang{{8, "Japanese"}, {1, "English"}},
			"mediaInfo": map[string]any{"audioChannels": 2.0, "audioCodec": "AAC", "audioLanguages": []string{"jpn", "eng"},
				"height": 1080, "width": 1920, "subtitles": []string{"eng", "spa", "por"}, "videoCodec": "x264",
				"videoDynamicRange": "", "videoDynamicRangeType": ""},
		}
	}
	body, _ := json.Marshal(map[string]any{
		"eventType": "Rename",
		"series": map[string]any{"id": 1, "title": "Long Running Show", "path": "/data/media/anime/Long Running Show (1999)",
			"tvdbId": 81797, "type": "anime", "year": 1999},
		"renamedEpisodeFiles": files,
	})
	return body
}

// A notice was read up to 1 MiB: Sonarr's Rename of a long-running show (about 970 files
// and up) was refused with 400 and its paths stayed stale until a scan. Up to 16 MiB is
// read now, a body past 1 MiB one at a time and seen through when the arr stops waiting;
// past 16 MiB it is still refused.
func TestWebhookTakesALongRename(t *testing.T) {
	w := newAuthWorld(t)
	post := func(ctx context.Context, body io.Reader) *httptest.ResponseRecorder {
		r := httptest.NewRequest(http.MethodPost, "/v1/webhooks/sonarr", body).WithContext(ctx)
		r.Header.Set("Content-Type", "application/json")
		r.Header.Set("X-Api-Key", w.apiKey)
		r.RemoteAddr = "192.168.1.70:5000"
		rec := httptest.NewRecorder()
		w.h.ServeHTTP(rec, r)
		return rec
	}
	long := longRename(2000)
	if len(long) <= 1<<20 {
		t.Fatalf("the notice is %d bytes: not a long one", len(long))
	}
	// Two at once: both are taken, one after the other.
	var wg sync.WaitGroup
	for i := 0; i < 2; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			if rec := post(context.Background(), strings.NewReader(string(long))); rec.Code != 200 || !strings.Contains(rec.Body.String(), `"result":"renamed 0 of 2000"`) {
				t.Errorf("a rename of 2000 files (%d bytes): %d %s", len(long), rec.Code, rec.Body)
			}
		}()
	}
	wg.Wait()
	// The arr gives up waiting while it is handled: it is seen through all the same.
	ctx, gone := context.WithCancel(context.Background())
	post(ctx, &leavesAtTheEnd{r: strings.NewReader(string(longRename(1500))), leave: gone})
	events, err := w.st.ListWebhookEvents(context.Background(), 10)
	if err != nil {
		t.Fatal(err)
	}
	if len(events) == 0 || events[0].Result != "renamed 0 of 1500" {
		t.Errorf("a long rename whose sender left: the newest event is %+v, want it handled", events)
	}
	// A short notice is as it was.
	if rec := post(context.Background(), strings.NewReader(`{"eventType":"Test"}`)); rec.Code != 200 || !strings.Contains(rec.Body.String(), `"result":"ok"`) {
		t.Errorf("a test notice: %d %s", rec.Code, rec.Body)
	}
	// Past 16 MiB: still refused.
	if rec := post(context.Background(), strings.NewReader(string(longRename(18000)))); rec.Code != 400 || !strings.Contains(rec.Body.String(), "body too large") {
		t.Errorf("a notice past 16 MiB: %d %s", rec.Code, rec.Body)
	}
}

// leavesAtTheEnd is a body whose sender leaves (its request's context ends) once the
// whole body has been read.
type leavesAtTheEnd struct {
	r     io.Reader
	leave func()
}

func (l *leavesAtTheEnd) Read(p []byte) (int, error) {
	n, err := l.r.Read(p)
	if err == io.EOF {
		l.leave()
	}
	return n, err
}
