package main

import (
	"strings"
	"testing"
)

// The filter stands on its own: only what is in the list gets through, however it is written.
func TestTrim(t *testing.T) {
	for _, l := range []string{"up /x", "--up /x", `"up" /x`, `u\p /x`, "tls-export-cert /x", "up-delay", "tmp-dir /x", "echo x", "external-ui x", "plugin /x", "script-security 3", "setenv A b", "management x 1", "dev tun0", "config /x", "UP /x"} {
		if c, _ := trim("client\n" + l + "\nremote vpn.example.com 1194\n"); c != "client\nremote vpn.example.com 1194\n\n" {
			t.Errorf("%q: %q", l, c)
		}
	}
	good := "client\nproto udp\n<ca>\nup dentro il blocco\n</ca>\n<connection>\nremote vpn.example.com 1194\n</connection>\nauth-user-pass\n"
	if c, tap := trim(good); strings.TrimSpace(c) != strings.TrimSpace(good) || tap {
		t.Errorf("%q", c)
	}
	if _, tap := trim("dev tap0\n"); !tap {
		t.Error("tap")
	}
}
