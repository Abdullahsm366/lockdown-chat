package main

import "testing"

// A stranger who joined through an open neighbour must not pass a server that asks for a code.
func TestCodeHoldsAcrossServers(t *testing.T) {
	key := newCode(16)
	open := startNode(t, t.TempDir(), "", key)
	defer open.cancel()
	guarded := startNode(t, t.TempDir(), "", key, open.addr)
	defer guarded.cancel()
	x, friend := newPhone(t, "X"), newPhone(t, "Friend")
	friend.login(guarded, nil) // let in while it was open
	guarded.st.UpdateSettings(func(s *Settings) { s.Join = "code" })
	x.login(open, nil)
	eventually(t, "the neighbour's member is known here", func() bool { _, ok := guarded.st.Member(x.id()); return ok })

	for _, mode := range []struct{ join, code string }{{"code", "bad_code"}, {"closed", "join_closed"}} {
		guarded.st.UpdateSettings(func(s *Settings) { s.Join = mode.join })
		if got := x.login(guarded, nil); got["code"] != mode.code {
			t.Fatalf("%s: the stranger got %v", mode.join, got)
		}
		if got := friend.login(guarded, nil); got["t"] != "ready" {
			t.Fatalf("%s: the friend got %v", mode.join, got)
		}
	}
	guarded.st.UpdateSettings(func(s *Settings) { s.Join = "code" })
	got := x.login(guarded, func(h, m map[string]any) {
		m["joinProof"] = joinProof(h["nonce"].(string), guarded.st.Settings().JoinCode, x.card.SignKey)
	})
	if got["t"] != "ready" {
		t.Fatal("with the code: ", got)
	}
	if got := x.login(guarded, nil); got["t"] != "ready" {
		t.Fatal("the code is asked only once: ", got)
	}
}
