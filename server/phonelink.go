package main

import (
	"context"
	"crypto/ed25519"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"log"
	"math"
	"sync"
	"sync/atomic"
	"time"
)

// The computer talks to a nearby phone with the phones' own link protocol (BLE-LINK.md),
// so a phone out of Wi-Fi reach still gets its mail and hands over what it carries.
const (
	linkHello = 1
	linkAuth  = 2
	linkHave  = 3
	linkWant  = 4
	linkCards = 5
	linkEnv   = 6
	linkGrant = 7
	linkAcks  = 8

	linkHops     = 7
	linkIDs      = 1000
	linkRoom     = 150     // recent public messages offered on connection
	linkOffer    = 8 << 20 // bytes offered on one connection
	linkCardsMax = 60      // people introduced on one connection, about 2 KB each
	linkIn       = 8 << 20 // bytes a phone may send per minute
)

type tag [8]byte

func tagOf(from, id string) (t tag) {
	h := sha256.Sum256([]byte(from + ":" + id))
	copy(t[:], h[:])
	return
}

func envTag(e *Envelope) tag {
	return tagOf(hex.EncodeToString(e.From[:]), hex.EncodeToString(e.ID[:]))
}

type linkAck struct {
	Key string `json:"key"`
	Sig string `json:"sig"`
}

func linkChallenge(nonce []byte) []byte {
	return []byte("LDC1-peerlink\n" + hex.EncodeToString(nonce))
}

var (
	errLinkRefused = errors.New("refused")
	errLinkOnline  = errors.New("already on the network")
)

// phoneTalk is one conversation with one phone.
type phoneTalk struct {
	b     *Bridge
	nonce []byte
	wake  chan struct{}
	busy  atomic.Int64 // when something useful last moved

	mu      sync.Mutex
	hello   bool
	id      string // set once the phone has proved who it is
	granted int64  // until when the phone lets us deliver its mail
	queue   [][]byte
	offers  map[tag][]byte
	offered int
	cards   map[string]bool // cards sent on this connection, by signature
	inbox   uint64
	room    uint64
	roomSet bool
	needV   uint64
	left    int // cards still allowed

	in    bucket
	rate  bucket
	envIn atomic.Int64
}

// Talk runs until the link ends. send returns when the phone has the frame.
func (b *Bridge) Talk(ctx context.Context, in <-chan []byte, send func([]byte) error, ready func(t *phoneTalk)) error {
	ctx, cancel := context.WithCancelCause(ctx)
	defer cancel(nil)
	t := &phoneTalk{b: b, nonce: randomBytes(32), wake: make(chan struct{}, 1), offers: map[tag][]byte{}, cards: map[string]bool{}, needV: math.MaxUint64,
		left: linkCardsMax, in: newBucket(linkIn, linkIn/60), rate: newBucket(600, 2)}
	t.busy.Store(now())
	t.push(append([]byte{linkHello}, t.nonce...))
	go func() {
		late := time.AfterFunc(30*time.Second, func() { cancel(errors.New("no login")) })
		defer late.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case f, ok := <-in:
				if !ok {
					cancel(errors.New("link closed"))
					return
				}
				was := t.who()
				if err := t.onFrame(f); err != nil {
					cancel(err)
					return
				}
				if was == "" && t.who() != "" {
					late.Stop()
					b.add(t)
					ready(t)
				}
			}
		}
	}()
	defer b.remove(t)
	for {
		f, done := t.next()
		if f == nil {
			select {
			case <-ctx.Done():
				return context.Cause(ctx)
			case <-t.wake:
			}
			continue
		}
		if ctx.Err() != nil {
			return context.Cause(ctx)
		}
		if err := send(f); err != nil {
			return err
		}
		t.busy.Store(now())
		if done != nil {
			done()
		}
	}
}

func (t *phoneTalk) who() string { t.mu.Lock(); defer t.mu.Unlock(); return t.id }

func (t *phoneTalk) push(f ...[]byte) {
	t.mu.Lock()
	t.queue = append(t.queue, f...)
	t.mu.Unlock()
	signal1(t.wake)
}

func jsonFrame(kind byte, v any) []byte {
	raw, _ := json.Marshal(v) // these are plain structs of strings and numbers
	return append([]byte{kind}, raw...)
}

// next picks what to send: replies, then the phone's own mail, the public room, and people's cards.
func (t *phoneTalk) next() (frame []byte, done func()) {
	t.mu.Lock()
	defer t.mu.Unlock()
	if len(t.queue) > 0 {
		frame = t.queue[0]
		t.queue = t.queue[1:]
		return frame, nil
	}
	if t.id == "" {
		return nil, nil
	}
	st := t.b.hub.st
	if list, version := st.Urgent(); version != t.needV {
		t.needV = version
		var items []Delivery
		for _, q := range list {
			if !q.Hidden && len(items) < reqFirst {
				items = append(items, Delivery{Env: q.D})
			}
		}
		if f := t.offerItems(items); f != nil {
			return f, nil
		}
	}
	if t.granted > now() {
		if f := t.offer(st.Pending(t.id, t.inbox, 100)); f != nil {
			return f, nil
		}
	}
	if !t.roomSet {
		t.roomSet = true
		t.room = st.RoomTail(linkRoom)
	}
	items, last := st.Pending("", t.room, 100)
	if last > t.room {
		t.room = last
		if f := t.offerItems(items); f != nil {
			return f, nil
		}
	}
	if t.left > 0 {
		from := t.b.cursor(t.id)
		list, seq := []Card{}, from
		for _, m := range st.Members(from) {
			if len(list) == 10 || len(list) == t.left {
				break
			}
			seq = m.Seq
			if hex.EncodeToString(decodeKey(m.SignKey, 32)) != t.id && !t.cards[m.Sig] {
				t.cards[m.Sig] = true
				list = append(list, m.Card)
			}
		}
		if len(list) > 0 {
			t.left -= len(list)
			id := t.id
			return jsonFrame(linkCards, list), func() { t.b.setCursor(id, seq) }
		}
	}
	return nil, nil
}

func (t *phoneTalk) offer(items []Delivery, last uint64) []byte {
	t.inbox = last
	return t.offerItems(items)
}

// offerItems announces envelopes by fingerprint, so that a phone that already has them loses no air time.
func (t *phoneTalk) offerItems(items []Delivery) []byte {
	have := []byte{linkHave}
	for _, it := range items {
		raw, err := base64.StdEncoding.DecodeString(it.Env)
		if err != nil || t.offered+len(raw) > linkOffer {
			continue
		}
		env, err := parseEnvelope(raw)
		if err != nil {
			continue
		}
		k := envTag(env)
		if t.offers[k] != nil {
			continue
		}
		t.offers[k] = raw
		t.offered += len(raw)
		have = append(have, k[:]...)
	}
	if len(have) == 1 {
		return nil
	}
	return have
}

func tagsIn(p []byte) (out []tag) {
	for ; len(p) >= 8 && len(out) < linkIDs; p = p[8:] {
		out = append(out, tag(p[:8]))
	}
	return
}

func (t *phoneTalk) onFrame(f []byte) error {
	if len(f) == 0 {
		return nil
	}
	if !t.in.takeN(float64(len(f))) {
		return errors.New("too much data")
	}
	h, p := t.b.hub, f[1:]
	if t.who() == "" {
		switch f[0] {
		case linkHello:
			if len(p) != 32 || t.hello {
				return errLinkRefused
			}
			t.hello = true
			sig := base64.StdEncoding.EncodeToString(ed25519.Sign(h.st.key, linkChallenge(p)))
			t.push(jsonFrame(linkAuth, obj{"card": t.b.card(), "sig": sig, "server": true}))
		case linkAuth:
			return t.login(p)
		}
		return nil
	}
	t.busy.Store(now())
	switch f[0] {
	case linkHello, linkAuth:
		return errLinkRefused
	case linkHave:
		seen, want := h.st.SeenTags(), []byte{linkWant}
		for _, k := range tagsIn(p) {
			if !seen[k] {
				want = append(want, k[:]...)
			}
		}
		if len(want) > 1 {
			t.push(want)
		}
	case linkWant:
		for _, k := range tagsIn(p) {
			t.deliver(k)
		}
	case linkCards:
		var list []Card
		if json.Unmarshal(p, &list) == nil {
			for _, c := range list[:min(len(list), 50)] {
				t.b.learn(c, t.id)
			}
		}
	case linkGrant:
		var g struct {
			Until int64  `json:"until"`
			Sig   string `json:"sig"`
		}
		pub, _ := hex.DecodeString(t.id)
		if json.Unmarshal(p, &g) == nil && g.Until > now() && g.Until <= now()+maxProxyTime && ed25519.Verify(pub, proxyPayload(h.st.id, g.Until), decodeKey(g.Sig, 64)) {
			t.mu.Lock()
			t.granted = g.Until
			t.mu.Unlock()
			signal1(t.wake)
		}
	case linkAcks:
		var list []linkAck
		if json.Unmarshal(p, &list) == nil {
			for _, a := range list[:min(len(list), 50)] {
				h.signedAck(a.Key, a.Sig)
			}
		}
	case linkEnv:
		if len(p) < 2 {
			return nil
		}
		env, err := parseEnvelope(p[1:])
		if err != nil {
			return nil
		}
		fx, code := h.accept(p[1:], env, "bluetooth", t.rate.take)
		if code == "" {
			t.envIn.Add(1)
			h.Notify(fx)
		}
	}
	return nil
}

func (t *phoneTalk) deliver(k tag) {
	t.mu.Lock()
	raw := t.offers[k]
	if len(raw) == 0 {
		t.mu.Unlock()
		return
	}
	t.offers[k] = []byte{} // sent; the empty entry stops a second offer
	t.mu.Unlock()
	env, err := parseEnvelope(raw)
	if err != nil {
		return
	}
	if c, hidden, ok := t.b.hub.st.CardOf(hex.EncodeToString(env.From[:])); ok && !hidden {
		t.mu.Lock()
		first := !t.cards[c.Sig]
		t.cards[c.Sig] = true
		t.mu.Unlock()
		if first {
			t.push(jsonFrame(linkCards, []Card{c}))
		}
	}
	t.push(append([]byte{linkEnv, linkHops}, raw...))
}

func (t *phoneTalk) login(p []byte) error {
	var a struct {
		Card Card   `json:"card"`
		Sig  string `json:"sig"`
	}
	if json.Unmarshal(p, &a) != nil {
		return errLinkRefused
	}
	pub := a.Card.check()
	if pub == nil || !ed25519.Verify(pub, linkChallenge(t.nonce), decodeKey(a.Sig, 64)) {
		return errLinkRefused
	}
	id, h := hex.EncodeToString(pub), t.b.hub
	if h.st.Blocked(id) || id == h.st.id {
		return errLinkRefused
	}
	if h.Online()[id] {
		return errLinkOnline
	}
	m, _ := h.st.Person(id)
	if !m.Admitted && (h.st.Settings().Join != "open" || !h.take(h.news, "bluetooth", newPerHour, newPerHour/3600)) {
		return errLinkRefused // a join code can be typed only over Wi-Fi
	}
	fx, err := h.st.Login(id, a.Card)
	if err == nil {
		err = h.st.Admit(id)
	}
	if err != nil {
		return err
	}
	if !m.Admitted {
		h.record.Add(Line{Kind: "joined", ID: id, Name: a.Card.Name, Note: "bluetooth"})
	}
	t.mu.Lock()
	t.id = id
	t.cards[a.Card.Sig] = true
	t.mu.Unlock()
	h.Notify(fx)
	signal1(t.wake)
	return nil
}

// learn records a person whose card a phone brought, so that people here can answer them.
func (b *Bridge) learn(c Card, courier string) {
	pub := c.check()
	if pub == nil {
		return
	}
	id := hex.EncodeToString(pub)
	m, _, known := b.hub.st.CardOf(id)
	if id == b.hub.st.id || known && c.TS <= m.TS || b.hub.st.Blocked(id) {
		return
	}
	if !known && (b.hub.st.Settings().Join != "open" || !b.hub.take(b.hub.news, "bt:"+courier, 100, 100.0/3600)) {
		return
	}
	fx, err := b.hub.st.Login(id, c)
	if err != nil {
		log.Print("card: ", err)
		return
	}
	b.hub.Notify(fx)
}

// card presents this computer to phones. Its encryption key is never used, because nobody writes to a server.
func (b *Bridge) card() Card {
	b.mu.Lock()
	defer b.mu.Unlock()
	name := cleanName(b.hub.st.Settings().PublicName())
	if name == "" {
		name = "Lockdown Chat"
	}
	if b.me.Name != name {
		c := Card{SignKey: base64.StdEncoding.EncodeToString(b.hub.st.key.Public().(ed25519.PublicKey)), BoxKey: b.box, Name: name, TS: now()}
		c.Sig = base64.StdEncoding.EncodeToString(ed25519.Sign(b.hub.st.key, cardPayload(c)))
		b.me = c
	}
	return b.me
}
