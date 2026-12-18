package api

import (
	"context"
	"log/slog"
	"net"
	"net/http"
	"net/netip"
	"strings"
	"time"
)

// Client addresses. A reverse proxy (nginx, Caddy, Traefik) in front of Roxy puts the
// real client in X-Forwarded-For / X-Real-IP; anyone else can write those headers too.
// So they are believed only when the connection itself comes from a proxy the owner
// named (ROXY_TRUSTED_PROXIES), and then read from the end, past the proxies
// (trustedRealIP). This keeps per-address rate limits and the sign-in lockout honest.

var privateNets = func() []*net.IPNet {
	var out []*net.IPNet
	for _, c := range []string{
		"127.0.0.0/8", "::1/128", // this machine
		"10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", // home / office networks
		"fc00::/7", "fe80::/10", "169.254.0.0/16", // IPv6 private, link-local
		"100.64.0.0/10", // CGNAT range used by Tailscale and similar private networks
	} {
		_, n, _ := net.ParseCIDR(c)
		out = append(out, n)
	}
	return out
}()

// isLocalIP reports whether ip is on a private network (or this machine).
func isLocalIP(ip string) bool {
	p := net.ParseIP(strings.Trim(ip, "[] "))
	if p == nil {
		return false
	}
	for _, n := range privateNets {
		if n.Contains(p) {
			return true
		}
	}
	return false
}

func peerIP(r *http.Request) string {
	h, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		return r.RemoteAddr
	}
	return h
}

// forwardedChain is every address the forwarding headers name.
func forwardedChain(r *http.Request) []string {
	var out []string
	for _, part := range strings.Split(r.Header.Get("X-Forwarded-For"), ",") {
		if p := strings.TrimSpace(part); p != "" {
			out = append(out, p)
		}
	}
	if x := strings.TrimSpace(r.Header.Get("X-Real-IP")); x != "" {
		out = append(out, x)
	}
	return out
}

// peerKey carries the connection's own address, before any forwarding header.
type peerKey struct{}

// parseNets reads ROXY_TRUSTED_PROXIES: "10.0.0.5", "2001:db8::7" (one address) or
// "10.0.0.0/8" (a network). An IPv4 address written in its IPv6 form ("::ffff:10.0.0.5", as
// a dual-stack proxy or log shows it) is the IPv4 address: read as written it was the
// network ::/32, which held ::1 and not the proxy. An entry that cannot be read is said in
// the log, once, at start: skipped in silence, a mistyped proxy meant no proxy at all.
func parseNets(list []string) []netip.Prefix {
	var out []netip.Prefix
	for _, v := range list {
		var p netip.Prefix
		var err error
		if strings.Contains(v, "/") {
			p, err = netip.ParsePrefix(v)
		} else {
			var a netip.Addr
			if a, err = netip.ParseAddr(v); err == nil {
				p = netip.PrefixFrom(a, a.BitLen())
			}
		}
		if err != nil {
			slog.Warn("ROXY_TRUSTED_PROXIES: an entry that is not an address or a network is left out", "entry", v)
			continue
		}
		if a := p.Addr(); a.Is4In6() && p.Bits() >= 96 {
			p = netip.PrefixFrom(a.Unmap(), p.Bits()-96)
		}
		out = append(out, p.Masked())
	}
	return out
}

// addrOf reads one address as a peer or a forwarding header writes it ("10.0.0.5",
// "2001:db8::7", "[2001:db8::7]", "::ffff:10.0.0.5"): an IPv4 address in its IPv6 form is
// the IPv4 address, and a zone is left out.
func addrOf(s string) (netip.Addr, bool) {
	a, err := netip.ParseAddr(strings.Trim(s, "[] "))
	if err != nil {
		return netip.Addr{}, false
	}
	return a.WithZone("").Unmap(), true
}

func inNets(a netip.Addr, nets []netip.Prefix) bool {
	for _, n := range nets {
		if n.Contains(a) {
			return true
		}
	}
	return false
}

// trustedRealIP replaces chi's RealIP. Forwarding headers count only when the connection
// comes from a configured reverse proxy (ROXY_TRUSTED_PROXIES); anyone else could write
// them. (Believing every private peer let any LAN, Tailscale, container or IPv6-via-
// Docker client pick its own address: past the sign-in throttle and the rate limit, and
// into "home network".) The real peer is kept for fromHomeNetwork.
//
// Each proxy adds the address it was reached from at the END of X-Forwarded-For, so the
// list is read from its end: past every address that is itself a trusted proxy (a tunnel
// or a CDN in front of nginx), and the first one that is not is the client. Taking the
// last entry alone made the first proxy everybody's address behind two of them: one
// person's wrong passwords then held everybody's sign-in back. Whatever stands left of
// the client was written by the client and is never read. When every entry is a
// trusted proxy the leftmost is the client; an entry that is not an address stops the
// reading, and the nearest proxy it got to stands for the client.
func trustedRealIP(trusted []netip.Prefix) func(http.Handler) http.Handler {
	return func(next http.Handler) http.Handler {
		return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			peer := peerIP(r)
			r = r.WithContext(context.WithValue(r.Context(), peerKey{}, peer))
			if a, ok := addrOf(peer); ok && len(trusted) > 0 && inNets(a, trusted) {
				r = r.WithContext(context.WithValue(r.Context(), viaProxyKey{}, true))
				if client, ok := forwardedClient(r, trusted); ok {
					r.RemoteAddr = net.JoinHostPort(client.String(), "0")
				}
			}
			next.ServeHTTP(w, r)
		})
	}
}

// forwardedClient is the client a trusted proxy names (see trustedRealIP), and false when
// it names none that can be read.
func forwardedClient(r *http.Request, trusted []netip.Prefix) (netip.Addr, bool) {
	var chain []string
	for _, part := range strings.Split(r.Header.Get("X-Forwarded-For"), ",") {
		if p := strings.TrimSpace(part); p != "" {
			chain = append(chain, p)
		}
	}
	if len(chain) == 0 {
		return addrOf(r.Header.Get("X-Real-IP"))
	}
	var nearest netip.Addr
	for i := len(chain) - 1; i >= 0; i-- {
		a, ok := addrOf(chain[i])
		if !ok {
			break
		}
		nearest = a
		if !inNets(a, trusted) {
			return a, true
		}
	}
	return nearest, nearest.IsValid()
}

// viaProxyKey marks a request that came through a configured reverse proxy.
type viaProxyKey struct{}

// encrypted reports whether the request travelled encrypted as far as the server can
// know: over TLS to the server itself, or to a configured reverse proxy that says so.
// (A proxy's word counts only from ROXY_TRUSTED_PROXIES; anyone can write the header.)
// A private network is not this: on the home network, and through a proxy the server
// was not told about, the request is in the clear or unknown.
func encrypted(r *http.Request) bool {
	if r.TLS != nil {
		return true
	}
	via, _ := r.Context().Value(viaProxyKey{}).(bool)
	return via && strings.EqualFold(strings.TrimSpace(r.Header.Get("X-Forwarded-Proto")), "https")
}

// inClearFromOutside: a request that reached the server unencrypted from an address
// outside the private networks. What it carries could be read on the way.
func inClearFromOutside(r *http.Request) bool {
	return !encrypted(r) && !isLocalIP(peerIP(r))
}

// connPeer: the connection's own address (before trustedRealIP), else RemoteAddr's.
func connPeer(r *http.Request) string {
	if p, ok := r.Context().Value(peerKey{}).(string); ok {
		return p
	}
	return peerIP(r)
}

// fromHomeNetwork reports whether a request comes from the local network: the connection
// and every address in the forwarding headers must be private. A request relayed from
// the internet by a proxy names its public address in the chain and fails.
func fromHomeNetwork(r *http.Request) bool {
	if !isLocalIP(connPeer(r)) || !isLocalIP(peerIP(r)) {
		return false
	}
	for _, a := range forwardedChain(r) {
		if !isLocalIP(a) {
			return false
		}
	}
	return true
}

// maxBody caps every request body (a 300 MB sign-in body took the server to 1.9 GB and
// wrote a 268 MB log line). Image uploads are the largest legitimate bodies.
const maxBody = 32 << 20

func limitBodies(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Body != nil {
			body := r.Body
			if r.ContentLength != 0 && body != http.NoBody {
				// Given time as it arrives (bodytime.go).
				body = &bodyArriving{ReadCloser: body, rc: http.NewResponseController(w), start: time.Now()}
			}
			r.Body = http.MaxBytesReader(w, body, maxBody)
		}
		next.ServeHTTP(w, r)
	})
}
