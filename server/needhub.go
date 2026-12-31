package main

import (
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
	"maps"
	"time"
)

// The part of help requests that concerns connections: who gets them first, and how many a sender may publish.

const (
	needStates = 12.0 // an hour from one sender
	needSpare  = 3    // of which only a state that ends a request may use
	needNew    = 3.0
	needAddr   = 60.0 // from newcomers behind one address
)

// needAllowed counts a state of a request, whichever way it came. Beyond the allowance it is an ordinary message.
func (h *Hub) needAllowed(q *request, src string) bool {
	starts := !q.ended() && !h.st.HasNeed(q.From, q.R)
	young, acct := h.st.Newcomer(q.From), h.st.Account(q.From)
	h.mu.Lock()
	defer h.mu.Unlock()
	if len(h.needs) > 30000 {
		clear(h.needs)
	}
	var take []*bucket
	fits := func(key string, max, left float64) bool {
		b := h.needs[key]
		if b == nil {
			fresh := newBucket(max, max/3600)
			b = &fresh
			h.needs[key] = b
		}
		b.takeN(0)
		take = append(take, b)
		return b.tokens >= 1+left
	}
	left := 0.0
	if !q.ended() {
		left = needSpare
	}
	if !fits("all "+q.From, needStates, left) || starts && !fits("new "+q.From, needNew, 0) || acct != q.From && (!fits("all "+acct, needStates, left) || starts && !fits("new "+acct, needNew, 0)) || young && !fits("at "+src, needAddr, 0) {
		return false
	}
	for _, b := range take {
		b.tokens--
	}
	return true
}

var nearKey = randomBytes(16)

// nearBy groups what comes from one address here, so that a flood from it gives way first. It cannot be turned
// back into the address, and it is another one after every start.
func nearBy(src string) string {
	h := hmac.New(sha256.New, nearKey)
	h.Write([]byte(src))
	return "here " + hex.EncodeToString(h.Sum(nil)[:8])
}

// sendUrgent hands over the urgent requests that this phone has not had, ahead of everything that waits.
func (h *Hub) sendUrgent(ctx context.Context, c *conn) bool {
	list, version := h.st.Urgent()
	if !c.req || c.needV == version {
		return true
	}
	c.needV = version
	var send []*request
	cards, told := []Card{}, map[string]bool{}
	for _, q := range list {
		if q.Hidden || c.urgent[q.ID] || q.Seq > 0 && q.Seq <= c.roomAfter {
			continue
		}
		if send = append(send, q); len(send) == reqFirst {
			break
		}
	}
	for _, q := range send {
		if m, ok := h.st.Member(q.From); ok && !m.Hidden && m.Seq > c.membersAfter && !told[q.From] {
			told[q.From] = true
			cards = append(cards, m.Card)
		}
	}
	for ; len(cards) > 0; cards = cards[min(len(cards), 50):] {
		if writeJSON(ctx, c.ws, obj{"t": "members", "list": cards[:min(len(cards), 50)]}) != nil {
			return false
		}
	}
	if len(c.urgent) > 5000 {
		clear(c.urgent)
	}
	for _, q := range send {
		c.urgent[q.ID] = true
		if writeJSON(ctx, c.ws, obj{"t": "urgent", "env": q.D}) != nil {
			return false
		}
	}
	return true
}

// sendReach tells people how many computers have their request.
func (h *Hub) sendReach() {
	h.mu.Lock()
	conns := maps.Clone(h.conns)
	h.mu.Unlock()
	var list []*request
	for _, q := range h.st.Requests() {
		if c := conns[q.From]; c != nil && c.req && !q.ended() && q.O == h.st.id {
			list = append(list, q)
		}
	}
	if len(list) == 0 {
		return
	}
	h.mesh.mu.Lock()
	n := map[string]int{}
	for _, q := range list {
		if !q.Hidden {
			n[q.ID]++
		}
		for _, p := range h.mesh.peers {
			if p.have[h.st.id] >= q.Entry {
				n[q.ID]++
			}
		}
	}
	h.mesh.mu.Unlock()
	h.mu.Lock()
	defer h.mu.Unlock()
	for _, q := range list {
		c := conns[q.From]
		if was, ok := c.reach[q.ID]; ok && was == n[q.ID] {
			continue
		}
		c.reach[q.ID] = n[q.ID]
		c.push(obj{"t": "reach", "id": q.ID, "servers": n[q.ID]})
	}
}

func (h *Hub) reachLoop(done <-chan struct{}) {
	for {
		select {
		case <-done:
			return
		case <-h.reach:
		}
		time.Sleep(time.Second) // let the neighbours answer first
		h.sendReach()
		select {
		case <-done:
			return
		case <-time.After(9 * time.Second):
		}
	}
}

// ---- between servers ----

func entriesOf(list []*request) (out []Entry) {
	for _, q := range list {
		if len(out) == reqFirst {
			break
		}
		out = append(out, q.entry())
	}
	return
}

// passUrgent sends urgent requests to every neighbour but the one that brought them.
func (m *Mesh) passUrgent(fx Effects) {
	msg := peerMsg{T: "urgent", List: entriesOf(fx.Urgent)}
	m.mu.Lock()
	defer m.mu.Unlock()
	for id, p := range m.peers {
		if id != fx.via {
			p.push(msg)
		}
	}
}
