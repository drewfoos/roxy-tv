package api

import (
	"bufio"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func shortStall(t *testing.T, d time.Duration) {
	t.Helper()
	old := sendStall
	sendStall = d
	t.Cleanup(func() { sendStall = old })
}

// ask opens a connection of its own to srv and sends one GET: the test decides what is
// read from it and when.
func ask(t *testing.T, srv *httptest.Server) net.Conn {
	t.Helper()
	conn, err := net.Dial("tcp", srv.Listener.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { conn.Close() })
	fmt.Fprintf(conn, "GET / HTTP/1.1\r\nHost: roxy\r\n\r\n")
	return conn
}

// A client that asks for a large answer and reads none of it does not keep the handler
// for good: the write waits sendStall and is given up. Before, a file sent as it is had
// no limit at all (only a conversion's stream did), and the handler, its open file and
// the connection stayed for as long as the client kept the connection open.
func TestAnAnswerNobodyReadsIsGivenUp(t *testing.T) {
	shortStall(t, 300*time.Millisecond)
	ended := make(chan error, 1)
	piece := make([]byte, 64<<10)
	srv := httptest.NewServer(stallGuard(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "application/octet-stream")
		var err error
		for i := 0; i < 4096 && err == nil; i++ { // 256 MB: more than any socket holds unread
			_, err = w.Write(piece)
		}
		ended <- err
	})))
	defer srv.Close()
	ask(t, srv) // and read nothing
	select {
	case err := <-ended:
		if err == nil {
			t.Fatal("256 MB were written to a client that read nothing")
		}
	case <-time.After(15 * time.Second):
		t.Fatal("the handler is still writing to a client that reads nothing")
	}
}

// The limit is on one write's wait, not on the answer: a client that reads slowly, but
// reads, gets all of it however long that takes.
func TestASlowReaderGetsTheWholeAnswer(t *testing.T) {
	shortStall(t, 300*time.Millisecond)
	const pieces, size = 40, 16 << 10
	srv := httptest.NewServer(stallGuard(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Length", fmt.Sprint(pieces*size))
		piece := []byte(strings.Repeat("r", size))
		for i := 0; i < pieces; i++ {
			if _, err := w.Write(piece); err != nil {
				return
			}
			w.(http.Flusher).Flush()
			time.Sleep(40 * time.Millisecond) // the whole answer takes far longer than the limit
		}
	})))
	defer srv.Close()
	conn := ask(t, srv)
	_ = conn.SetReadDeadline(time.Now().Add(30 * time.Second))
	resp, err := http.ReadResponse(bufio.NewReader(conn), nil)
	if err != nil {
		t.Fatal(err)
	}
	got := 0
	buf := make([]byte, 8<<10)
	for {
		n, err := resp.Body.Read(buf)
		got += n
		time.Sleep(2 * time.Millisecond)
		if err != nil {
			break
		}
	}
	if got != pieces*size {
		t.Fatalf("a slow reader got %d of %d bytes", got, pieces*size)
	}
}

// A handler that waits a long time after its last write (a long poll, a slow lookup)
// still has its answer sent: the limit set for one write is taken off after it, and is
// not left standing for the server's own last flush of the answer.
func TestTheLimitIsNotLeftStandingAfterAWrite(t *testing.T) {
	shortStall(t, 150*time.Millisecond)
	srv := httptest.NewServer(stallGuard(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		_, _ = w.Write([]byte("the answer")) // small: it waits in the server's buffer
		time.Sleep(600 * time.Millisecond)   // well past the limit
	})))
	defer srv.Close()
	conn := ask(t, srv)
	_ = conn.SetReadDeadline(time.Now().Add(10 * time.Second))
	resp, err := http.ReadResponse(bufio.NewReader(conn), nil)
	if err != nil {
		t.Fatalf("no answer: %v", err)
	}
	body, err := io.ReadAll(resp.Body)
	if err != nil || string(body) != "the answer" {
		t.Fatalf("the answer after a long wait: %q %v", body, err)
	}
}

// It is on for every route: the router's first layer. A large file through the whole
// router (the app's update file, made large) to a client that reads nothing for a
// while: the server gives the write up and closes, so the client, reading at last, is
// left with a part of it. Without the limit the server waits for as long as it takes,
// and the client gets every byte.
func TestEveryAnswerIsWrittenUnderTheLimit(t *testing.T) {
	w := newAuthWorld(t)
	shortStall(t, 300*time.Millisecond)
	const size = 256 << 20
	apk := filepath.Join(w.cfg.DataDir, "apps", "tv", "tv.apk")
	if err := os.Truncate(apk, size); err != nil { // sparse: it takes no room on disk
		t.Fatal(err)
	}
	srv := httptest.NewServer(w.h)
	defer srv.Close()
	conn, err := net.Dial("tcp", srv.Listener.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	fmt.Fprintf(conn, "GET /v1/apps/tv/download?package=tv HTTP/1.1\r\nHost: roxy\r\nAuthorization: Bearer %s\r\n\r\n", w.aliceTok)
	time.Sleep(2 * time.Second) // reading nothing, for several times the limit
	_ = conn.SetReadDeadline(time.Now().Add(60 * time.Second))
	resp, err := http.ReadResponse(bufio.NewReader(conn), nil)
	if err != nil || resp.StatusCode != 200 || resp.ContentLength != size {
		t.Fatalf("the file's answer: %v %v", resp, err)
	}
	got, err := io.Copy(io.Discard, resp.Body)
	if got >= size || err == nil {
		t.Fatalf("a client that read nothing for two seconds still got all %d bytes (%v): the write was not given up", got, err)
	}
	// An ordinary answer through the same router is whole.
	if rec := w.do(http.MethodGet, "/healthz", nil); rec.Code != 200 {
		t.Fatalf("an ordinary answer: %d", rec.Code)
	}
	// A conversion sets a limit of its own through this writer: it must be reachable.
	var guarded http.ResponseWriter = &stallWriter{}
	if _, ok := guarded.(interface{ Unwrap() http.ResponseWriter }); !ok {
		t.Fatal("the writer cannot be unwrapped")
	}
}
