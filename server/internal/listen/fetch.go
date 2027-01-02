package listen

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"syscall"
	"time"

	"github.com/roxy-media/roxy/server/internal/netguard"
)

// Asking other people's servers. A feed's address may be a key somebody paid for, and the
// addresses a podcast's sound is sent on through (six of them, measured) may hold the
// listener's own address: none is ever logged, stored or said in an error, and none is told
// to the next host (Go's client does, as the Referer). Where netguard.CheckRedirect allows
// https alone and five hops, a third of the shows measured need more; so here every address
// is looked at when it is dialled, which no name that changes its mind gets past.

// agent is how the server names itself: one plain name, always the same. Hosts that put
// adverts in choose them by it, and some refuse a program that gives none.
const agent = "Roxy/1.0"

const (
	hopsMost   = 12
	headerWait = 30 * time.Second
)

// Trouble is why something was not had. Its words name a host and nothing else.
type Trouble struct {
	Kind       string // gone, missing, locked, no_feed, too_large, away
	Host       string
	Status     int           // what the host answered; 0: it did not
	RetryAfter time.Duration // what it asked for
	why        string
}

func (t *Trouble) Error() string {
	what := t.why
	if t.Status != 0 {
		what = "answered " + strconv.Itoa(t.Status)
	}
	return fmt.Sprintf("listen: %s: %s (%s)", t.Host, what, t.Kind)
}

// troubleOf is an error as a Trouble ("away" for one that is none).
func troubleOf(err error, host string) *Trouble {
	var t *Trouble
	if errors.As(err, &t) {
		return t
	}
	kind, why := "away", "could not be read"
	switch {
	case errors.Is(err, ErrNotAFeed):
		kind, why = "no_feed", "sent no feed"
	case errors.Is(err, ErrTooLarge):
		kind, why = "too_large", "sent more than a feed"
	case errors.Is(err, ErrCutOff):
		why = "stopped in the middle"
	}
	return &Trouble{Kind: kind, Host: host, why: why}
}

var errInside = errors.New("listen: not a public address")

// newClient is an http client that reaches public addresses only. allow is asked at every
// dial (tests let their own in).
func newClient(allow func(net.IP) bool) *http.Client {
	dialer := &net.Dialer{Timeout: 15 * time.Second, KeepAlive: 30 * time.Second, Control: func(_, address string, _ syscall.RawConn) error {
		host, _, err := net.SplitHostPort(address)
		if err != nil {
			return errInside
		}
		if ip := net.ParseIP(host); ip == nil || !allow(ip) {
			return errInside
		}
		return nil
	}}
	return &http.Client{
		Transport: &http.Transport{DialContext: dialer.DialContext, ForceAttemptHTTP2: true, TLSHandshakeTimeout: 15 * time.Second, ResponseHeaderTimeout: headerWait,
			MaxIdleConnsPerHost: 2, MaxIdleConns: 20, IdleConnTimeout: time.Minute},
		CheckRedirect: func(req *http.Request, via []*http.Request) error {
			req.Header.Del("Referer")
			if len(via) > hopsMost {
				return errors.New("listen: sent on too often")
			}
			if req.URL.Scheme != "https" && req.URL.Scheme != "http" {
				return errInside
			}
			return nil
		},
	}
}

// ownAddresses are this machine's, with the networks they are on.
var ownAddresses = net.InterfaceAddrs

// publicOnly lets the internet through, and nothing of the house. By IPv6 every machine in it
// has an address that looks as public as any: those of this server's own networks are not.
func publicOnly(ip net.IP) bool {
	if !netguard.PublicIP(ip) {
		return false
	}
	own, err := ownAddresses()
	if err != nil {
		return ip.To4() != nil
	}
	for _, a := range own {
		n, ok := a.(*net.IPNet)
		if ok && (n.IP.Equal(ip) || ip.To4() == nil && n.Contains(ip)) {
			return false
		}
	}
	return true
}

// get asks for an address. The answer is one of 200, 206 and 304; everything else is a
// Trouble. Its body is to be closed.
func (s *Service) get(ctx context.Context, address string, header http.Header) (*http.Response, error) {
	u, err := url.Parse(address)
	if err != nil {
		return nil, &Trouble{Kind: "away", Host: "?", why: "is no address"}
	}
	host := u.Hostname()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, address, nil)
	if err != nil {
		return nil, &Trouble{Kind: "away", Host: host, why: "is no address"}
	}
	for k, v := range header {
		req.Header[k] = v
	}
	req.Header.Set("User-Agent", agent)
	res, err := s.hc.Do(req)
	if err != nil {
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		why := "could not be reached"
		var timeout net.Error
		switch {
		case errors.Is(err, errInside):
			why = "leads to an address that is not public"
		case errors.As(err, &timeout) && timeout.Timeout():
			why = "did not answer in time"
		}
		return nil, &Trouble{Kind: "away", Host: host, why: why}
	}
	switch res.StatusCode {
	case http.StatusOK, http.StatusPartialContent, http.StatusNotModified:
		return res, nil
	}
	_, _ = io.CopyN(io.Discard, res.Body, 4096)
	_ = res.Body.Close()
	t := &Trouble{Kind: "away", Host: host, Status: res.StatusCode}
	switch res.StatusCode {
	case http.StatusGone:
		t.Kind = "gone"
	case http.StatusNotFound:
		t.Kind = "missing"
	case http.StatusUnauthorized, http.StatusPaymentRequired, http.StatusForbidden:
		t.Kind = "locked"
	}
	if n, err := strconv.Atoi(res.Header.Get("Retry-After")); err == nil && n > 0 {
		t.RetryAfter = min(time.Duration(n)*time.Second, 24*time.Hour)
	}
	return nil, t
}

// read is a small document at an address, whole.
func (s *Service) read(ctx context.Context, address string, most int64) ([]byte, error) {
	ctx, cancel := context.WithTimeout(ctx, time.Minute)
	defer cancel()
	res, err := s.get(ctx, address, nil)
	if err != nil {
		return nil, err
	}
	defer res.Body.Close()
	data, err := io.ReadAll(io.LimitReader(res.Body, most+1))
	if err != nil {
		return nil, troubleOf(ErrCutOff, res.Request.URL.Hostname())
	}
	if int64(len(data)) > most {
		return nil, troubleOf(ErrTooLarge, res.Request.URL.Hostname())
	}
	return data, nil
}
