package api

import (
	"log/slog"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"strings"
	"testing"
)

func req(peer string, headers map[string]string) *http.Request {
	r := httptest.NewRequest("GET", "/v1/setup", nil)
	r.RemoteAddr = peer
	for k, v := range headers {
		r.Header.Set(k, v)
	}
	return r
}

func TestFromHomeNetwork(t *testing.T) {
	cases := []struct {
		name string
		r    *http.Request
		want bool
	}{
		{"phone on wifi", req("192.168.1.20:5000", nil), true},
		{"same machine", req("127.0.0.1:5000", nil), true},
		{"tailscale", req("100.101.1.2:5000", nil), true},
		{"internet direct", req("203.0.113.9:5000", nil), false},
		{"internet faking a header", req("203.0.113.9:5000", map[string]string{"X-Forwarded-For": "192.168.1.5"}), false},
		{"internet through a local proxy", req("127.0.0.1:5000", map[string]string{"X-Forwarded-For": "203.0.113.9"}), false},
		{"spoof prepended through a proxy", req("127.0.0.1:5000", map[string]string{"X-Forwarded-For": "192.168.1.5, 203.0.113.9"}), false},
		{"lan through a local proxy", req("127.0.0.1:5000", map[string]string{"X-Forwarded-For": "192.168.1.5"}), true},
		{"x-real-ip from the internet", req("127.0.0.1:5000", map[string]string{"X-Real-IP": "8.8.8.8"}), false},
	}
	for _, c := range cases {
		if got := fromHomeNetwork(c.r); got != c.want {
			t.Errorf("%s: got %v, want %v", c.name, got, c.want)
		}
	}
}

func TestTrustedRealIP(t *testing.T) {
	var seen string
	var home bool
	next := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { seen, home = peerIP(r), fromHomeNetwork(r) })
	// No proxy configured: nobody picks their address with a header, a LAN or IPv6-via-
	// Docker client included (it used to rotate addresses past the sign-in throttle).
	h := trustedRealIP(nil)(next)
	h.ServeHTTP(httptest.NewRecorder(), req("203.0.113.9:5000", map[string]string{"X-Forwarded-For": "1.2.3.4"}))
	if seen != "203.0.113.9" {
		t.Errorf("spoofed header believed: %s", seen)
	}
	h.ServeHTTP(httptest.NewRecorder(), req("172.30.0.1:5000", map[string]string{"X-Forwarded-For": "203.0.113.77"}))
	if seen != "172.30.0.1" {
		t.Errorf("LAN peer chose its address: %s", seen)
	}
	// A configured proxy: its (last) entry is the client, and an internet client behind it
	// is not "home".
	h = trustedRealIP(parseNets([]string{"127.0.0.1"}))(next)
	h.ServeHTTP(httptest.NewRecorder(), req("127.0.0.1:5000", map[string]string{"X-Forwarded-For": "1.2.3.4, 198.51.100.7"}))
	if seen != "198.51.100.7" || home {
		t.Errorf("proxy client: got %s home=%v", seen, home)
	}
	h.ServeHTTP(httptest.NewRecorder(), req("127.0.0.1:5000", map[string]string{"X-Forwarded-For": "192.168.1.5"}))
	if seen != "192.168.1.5" || !home {
		t.Errorf("LAN client through proxy: got %s home=%v", seen, home)
	}
}

// Behind two proxies (a tunnel or a CDN, then nginx) the last X-Forwarded-For entry is the
// first proxy, not the client: everybody had that one address, so one person's wrong
// passwords held back everybody's sign-in. The list is read from its end past every
// trusted proxy; what the client wrote to the left of its own address is never read.
func TestTrustedRealIPPastSeveralProxies(t *testing.T) {
	var seen string
	next := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { seen = peerIP(r) })
	// nginx on this machine, a tunnel's end at 10.9.0.0/16.
	h := trustedRealIP(parseNets([]string{"127.0.0.1", "10.9.0.0/16"}))(next)
	cases := []struct{ name, xff, want string }{
		{"one hop", "198.51.100.7", "198.51.100.7"},
		{"two hops", "198.51.100.7, 10.9.3.4", "198.51.100.7"},
		{"two hops, the client's own guess left of it", "192.168.1.5, 198.51.100.7, 10.9.3.4", "198.51.100.7"},
		{"a fake proxy address written by the client", "10.9.0.1, 198.51.100.7, 10.9.3.4", "198.51.100.7"},
		{"every entry a proxy: the leftmost", "10.9.0.8, 10.9.3.4", "10.9.0.8"},
		{"an IPv4 address in its IPv6 form", "::ffff:198.51.100.7, ::ffff:10.9.3.4", "198.51.100.7"},
		{"an entry that is not an address stops the reading", "198.51.100.7, garbage, 10.9.3.4", "10.9.3.4"},
		{"nothing readable: the proxy itself", "garbage", "127.0.0.1"},
	}
	for _, c := range cases {
		h.ServeHTTP(httptest.NewRecorder(), req("127.0.0.1:5000", map[string]string{"X-Forwarded-For": c.xff}))
		if seen != c.want {
			t.Errorf("%s (%s): client %s, want %s", c.name, c.xff, seen, c.want)
		}
	}
}

// The trusted-proxy list: "::ffff:10.0.0.5" is the IPv4 proxy at 10.0.0.5 (read as written
// it was the network ::/32: it held ::1 and not the proxy), an IPv6 address alone is that
// one address, and an entry that cannot be read is said in the log, not dropped in silence.
func TestParseNets(t *testing.T) {
	var logged strings.Builder
	old := slog.Default()
	slog.SetDefault(slog.New(slog.NewTextHandler(&logged, nil)))
	t.Cleanup(func() { slog.SetDefault(old) })
	nets := parseNets([]string{"::ffff:10.0.0.5", "2001:db8::7", "172.20.0.0/16", "::ffff:192.168.7.0/120", "10.0.0.300", "proxy.lan"})
	for addr, want := range map[string]bool{
		"10.0.0.5": true, "::ffff:10.0.0.5": true, "::1": false, "::5": false, "10.0.0.6": false,
		"2001:db8::7": true, "2001:db8::8": false,
		"172.20.9.9": true, "172.21.0.1": false,
		"192.168.7.200": true, "192.168.8.1": false,
	} {
		a := netip.MustParseAddr(addr).Unmap()
		if got := inNets(a, nets); got != want {
			t.Errorf("%s: trusted %v, want %v (list %v)", addr, got, want, nets)
		}
	}
	said := logged.String()
	for _, bad := range []string{"10.0.0.300", "proxy.lan"} {
		if !strings.Contains(said, bad) {
			t.Errorf("the entry %q was left out without a word: %q", bad, said)
		}
	}
	if n := strings.Count(said, "level=WARN"); n != 2 {
		t.Errorf("%d warnings, want 2: %s", n, said)
	}
}
