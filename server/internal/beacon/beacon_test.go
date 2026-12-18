package beacon

import (
	"context"
	"errors"
	"net"
	"sync"
	"testing"
	"time"
)

// datagrams is a socket that is handed probes from the senders a test names, and keeps
// what is written back.
type datagrams struct {
	in      chan *net.UDPAddr
	drained chan struct{} // closed once every probe was read
	closed  chan struct{}
	once    sync.Once
	shut    sync.Once

	mu      sync.Mutex
	answers []string // to whom
}

func newDatagrams(from ...string) *datagrams {
	d := &datagrams{in: make(chan *net.UDPAddr, len(from)), drained: make(chan struct{}), closed: make(chan struct{})}
	for _, f := range from {
		a, err := net.ResolveUDPAddr("udp", f)
		if err != nil {
			panic(err)
		}
		d.in <- a
	}
	close(d.in)
	return d
}

func (d *datagrams) ReadFrom(b []byte) (int, net.Addr, error) {
	if a, ok := <-d.in; ok {
		return copy(b, Probe), a, nil
	}
	d.once.Do(func() { close(d.drained) })
	<-d.closed
	return 0, nil, errors.New("closed")
}

func (d *datagrams) WriteTo(b []byte, to net.Addr) (int, error) {
	d.mu.Lock()
	defer d.mu.Unlock()
	d.answers = append(d.answers, to.(*net.UDPAddr).IP.String())
	return len(b), nil
}

func (d *datagrams) Close() error {
	d.shut.Do(func() { close(d.closed) })
	return nil
}

func (d *datagrams) LocalAddr() net.Addr              { return &net.UDPAddr{IP: net.IPv4zero, Port: 8096} }
func (d *datagrams) SetDeadline(time.Time) error      { return nil }
func (d *datagrams) SetReadDeadline(time.Time) error  { return nil }
func (d *datagrams) SetWriteDeadline(time.Time) error { return nil }

// The beacon answers the home network, Tailscale and this machine, and nobody else. A
// datagram's sender is whatever it says it is: answered from anywhere, a beacon whose port
// was forwarded from the internet sent an answer 15 times the probe's size to any address
// a forged probe named, and told the internet the server's version and home address.
func TestTheBeaconAnswersOnlyNearbySenders(t *testing.T) {
	near := []string{"192.168.1.20:5000", "10.0.0.7:5000", "172.20.1.2:5000", "127.0.0.1:5000", "169.254.3.4:5000", "100.101.1.2:5000"}
	far := []string{"203.0.113.9:5000", "8.8.8.8:5000", "100.128.0.1:5000", "224.0.0.251:5353", "0.0.0.0:5000", "255.255.255.255:5000"}
	d := newDatagrams(append(append([]string{}, far...), near...)...)
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	go func() {
		defer close(done)
		serve(ctx, d, func(context.Context) Info { return Info{ID: "id", Name: "Roxy", Port: 8096} })
	}()
	select {
	case <-d.drained:
	case <-time.After(10 * time.Second):
		t.Fatal("the probes were not read")
	}
	cancel()
	select {
	case <-done:
	case <-time.After(10 * time.Second):
		t.Fatal("the beacon did not stop with its context")
	}
	answered := map[string]bool{}
	for _, a := range d.answers {
		answered[a] = true
	}
	for _, f := range near {
		h, _, _ := net.SplitHostPort(f)
		if !answered[h] {
			t.Errorf("%s (nearby) got no answer", h)
		}
	}
	for _, f := range far {
		h, _, _ := net.SplitHostPort(f)
		if answered[h] {
			t.Errorf("%s was answered", h)
		}
	}
}
