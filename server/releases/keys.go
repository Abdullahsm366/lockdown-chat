package releases

import (
	"crypto/ed25519"
	"encoding/hex"
)

// trusted holds the public keys whose updates this program accepts. To move to a new key, publish a
// version signed with the old one that lists both.
var trusted = []string{
	"8da71ae0c869f39ba70ebf3eeb4e2f889a23eab100c1d2d41da3c26c63d9f85f",
}

func Keys() (out []ed25519.PublicKey) {
	for _, s := range trusted {
		k, err := hex.DecodeString(s)
		if err != nil || len(k) != ed25519.PublicKeySize {
			panic("releases: a trusted key is damaged")
		}
		out = append(out, k)
	}
	return out
}
