package main

import (
	"bytes"
	"context"
	"testing"
)

func fakeVoice(packets, size int) []byte {
	var b []byte
	for i := range packets {
		p := bytes.Repeat([]byte{byte(i)}, size)
		p[0] = 0x78 // CELT, 20 ms, one frame
		b = append(append(b, byte(size>>8), byte(size)), p...)
	}
	return b
}

func TestUserVoice(t *testing.T) {
	n := startNode(t, t.TempDir(), "", "")
	defer n.cancel()
	a, b := startUser(t, t.TempDir(), "Anna"), startUser(t, t.TempDir(), "Ben")
	for _, u := range []*tuser{a, b} {
		u.joins(n, "")
		u.is("connected with a list", func() bool { return u.srv != nil && u.own.List != nil })
		u.do(func() error { u.set.Who = "everyone"; return u.saveSet() })
	}
	a.is("knows Ben", func() bool { return a.cardOf(b.id) != nil })
	b.is("knows Anna", func() bool { return b.cardOf(a.id) != nil })
	d := linkingUser(t, n)
	linkUp(t, b, d, true)
	a.is("the list", func() bool { return a.lists[b.id] != nil && a.lists[b.id].List.has(d.id) })
	d.is("connected", func() bool { return d.srv != nil && d.srv.ready })
	short, long := fakeVoice(50, 40), fakeVoice(1500, 40)
	for _, v := range [][]byte{short, long} {
		if err := a.sendVoice(context.Background(), b.id, v); err != nil {
			t.Fatal(err)
		}
		for _, u := range []*tuser{b, d} {
			var m *message
			u.is("the sound", func() bool {
				for _, x := range u.msgs {
					if x.Voice == int64(len(v)) {
						m = x
					}
				}
				return m != nil
			})
			got := u.clip(m.Seq)
			if u == d && len(v) > voiceEach {
				if got != nil {
					t.Fatal("the whole sound went to a further device")
				}
				var err error
				if got, err = u.getFile(context.Background(), m.File); err != nil {
					t.Fatal(err)
				}
			}
			if !bytes.Equal(got, v) || m.MS != voiceTime(v) || m.MS == 0 {
				t.Fatal("another sound", len(got), m.MS)
			}
		}
	}
	for _, bad := range [][]byte{nil, {0}, {0, 5, 1}, {0, 0, 1}, fakeVoice(1600, 3)} {
		if voiceTime(bad) != 0 {
			t.Error("accepted ", len(bad))
		}
	}
}
