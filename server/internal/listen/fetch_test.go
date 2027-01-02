package listen

import (
	"net"
	"testing"
)

// An address anybody types in is fetched by the server, which stands inside the house. By
// IPv6 the house's other machines have addresses as public as any host's.
func TestAnAddressInTheHouseIsNotReached(t *testing.T) {
	was := ownAddresses
	t.Cleanup(func() { ownAddresses = was })
	network := func(s string) net.Addr {
		ip, n, err := net.ParseCIDR(s)
		if err != nil {
			t.Fatal(err)
		}
		return &net.IPNet{IP: ip, Mask: n.Mask}
	}
	ownAddresses = func() ([]net.Addr, error) {
		return []net.Addr{network("127.0.0.1/8"), network("2001:db8:5:6::10/64"), network("203.0.113.9/24")}, nil
	}
	for address, want := range map[string]bool{
		"151.101.1.1":         true,
		"2a04:4e42::1":        true,
		"2001:db8:5:7::20":    true, // (another network)
		"203.0.113.10":        true, // (a neighbour at a host's, by IPv4)
		"203.0.113.9":         false,
		"2001:db8:5:6::10":    false,
		"2001:db8:5:6::20":    false,
		"::ffff:192.168.1.50": false,
		"192.168.1.50":        false,
		"100.64.1.1":          false,
		"127.0.0.1":           false,
		"fe80::1":             false,
	} {
		if got := publicOnly(net.ParseIP(address)); got != want {
			t.Errorf("%s: reached %v, want %v", address, got, want)
		}
	}
	ownAddresses = func() ([]net.Addr, error) { return nil, net.ErrClosed }
	if publicOnly(net.ParseIP("2001:db8:5:6::20")) || !publicOnly(net.ParseIP("151.101.1.1")) {
		t.Error("where this machine's networks are not known, IPv6 is not told from the house")
	}
}
