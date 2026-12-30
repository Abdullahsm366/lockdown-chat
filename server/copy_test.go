package main

import (
	"context"
	"testing"
)

func TestCopiedDataFolder(t *testing.T) {
	a := startNode(t, t.TempDir(), "", newCode(16))
	defer a.cancel()
	key := a.st.Settings().NetKey
	if err := a.mesh.dial(context.Background(), a.addr, key); err != errSelf || a.mesh.CopyAt() != "" {
		t.Fatal("this computer took itself for a copy: ", err)
	}
	st, err := openStore(t.TempDir(), a.st.keep)
	if err != nil {
		t.Fatal(err)
	}
	defer st.db.Close()
	st.id, st.key, st.set = a.st.id, a.st.key, a.st.Settings()
	other := newMesh(st, newHub(st), a.certFP)
	if err := other.dial(context.Background(), a.addr, key); err != errSelf || other.CopyAt() != a.addr {
		t.Fatal("the copy was not noticed: ", err, other.CopyAt())
	}
}
