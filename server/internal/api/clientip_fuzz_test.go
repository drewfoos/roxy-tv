package api

import (
	"net/http/httptest"
	"strings"
	"testing"
)

// X-Forwarded-For and X-Real-IP come from outside (a trusted proxy passes on what the
// client wrote left of its own entry). Whatever they hold, the client found is one of
// the addresses named, and every entry to its right is a trusted proxy: nothing the
// client wrote left of its own address is ever taken for it.
func FuzzForwardedClient(f *testing.F) {
	trusted := parseNets([]string{"127.0.0.1", "10.9.0.0/16", "::ffff:10.8.0.1", "2001:db8::/64"})
	f.Add("198.51.100.7, 10.9.3.4", "")
	f.Add("10.9.0.1, ::ffff:198.51.100.7, [2001:db8::5]", "")
	f.Add("garbage, 10.8.0.1,, ", "192.168.1.5")
	f.Add("", "fe80::1%eth0")
	f.Fuzz(func(t *testing.T, xff, realIP string) {
		r := httptest.NewRequest("GET", "/", nil)
		r.Header.Set("X-Forwarded-For", xff)
		r.Header.Set("X-Real-IP", realIP)
		client, ok := forwardedClient(r, trusted)
		var chain []string
		for _, part := range strings.Split(r.Header.Get("X-Forwarded-For"), ",") {
			if p := strings.TrimSpace(part); p != "" {
				chain = append(chain, p)
			}
		}
		if !ok {
			return
		}
		if len(chain) == 0 {
			if a, _ := addrOf(r.Header.Get("X-Real-IP")); a != client {
				t.Fatalf("X-Real-IP %q gave %v", realIP, client)
			}
			return
		}
		at := -1
		for i := len(chain) - 1; i >= 0; i-- {
			if a, ok := addrOf(chain[i]); ok && a == client {
				at = i
				break
			}
		}
		if at < 0 {
			t.Fatalf("%q: the client %v is none of the addresses named", xff, client)
		}
		for _, right := range chain[at+1:] {
			if a, ok := addrOf(right); !ok || !inNets(a, trusted) {
				t.Fatalf("%q: the client %v was taken from left of %q, which is no trusted proxy", xff, client, right)
			}
		}
	})
}
