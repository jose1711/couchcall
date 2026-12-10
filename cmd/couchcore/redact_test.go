package main

import (
	"strings"
	"testing"
)

func TestRedact(t *testing.T) {
	in := `{"peer_lid":"123456789012345:6@lid","self_lid":"98765432109876.1:2@lid","call_id":"B4850429856B8091B5A43939C16288B0",` +
		`"from":"421900000000@s.whatsapp.net"} Get "https://pps.whatsapp.net/v/x?oh=secret": +421900000000`
	out := string(redact([]byte(in)))
	for _, secret := range []string{"123456789012345", "98765432109876", "B4850429", "421900000000", "secret"} {
		if strings.Contains(out, secret) {
			t.Errorf("%q left in %s", secret, out)
		}
	}
}
