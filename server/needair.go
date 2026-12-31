package main

import (
	"encoding/hex"
	"time"
)

// needAir decides which urgent requests a slow radio sends, and when. One of them takes about 6.5 seconds
// of air on LoRa, so identities that cost nothing must not be able to fill the time of everybody else.
type needAir struct {
	sent  map[string]airState // by request
	turn  map[string]int      // how many went out for each server that stored them
	by    map[string]*bucket  // new states, per sender
	half  bucket              // of the air time for private messages
	young bucket              // of that half, for newcomers
}

type airState struct {
	id    string // the envelope
	tries int
	next  int64 // not again before this; 0 while it is on its way or was heard
	exp   int64
}

const (
	airTries = 4 // once, and three repeats
	airPause = 10 * 60_000
)

func newNeedAir() *needAir {
	return &needAir{sent: map[string]airState{}, turn: map[string]int{}, by: map[string]*bucket{}, half: newBucket(90_000, 40), young: newBucket(45_000, 20)}
}

// heard tells that nobody confirmed an envelope, or that somebody did.
func (a *needAir) heard(q *request, ok bool) {
	if s := a.sent[q.id()]; s.id == q.ID {
		s.next = 0
		if !ok && s.tries < airTries {
			s.next = now() + airPause
		}
		a.sent[q.id()] = s
	}
}

// pick takes the air time for what goes out now. list is sorted, the most urgent first.
func (a *needAir) pick(list []*request, own *bucket, cost func(*request) float64, had, newcomer func(*request) bool) (out []*request) {
	n := now()
	for k, s := range a.sent {
		if s.exp < n {
			delete(a.sent, k)
		}
	}
	if len(a.by) > 10000 {
		clear(a.by)
	}
	if len(a.turn) > 2000 {
		clear(a.turn)
	}
	var news, again, last []*request
	for _, q := range list {
		s, begun := a.sent[q.id()]
		known := begun && s.id == q.ID
		switch {
		case !q.urgent() || q.stale() || q.ended() && q.at() < n-(24*time.Hour).Milliseconds():
		case !known && had(q):
			a.sent[q.id()] = airState{id: q.ID, tries: airTries, exp: q.Exp}
		case q.ended() && !known && !begun: // nobody heard here that it began, so nobody waits for its end
			last = append(last, q)
		case !known:
			news = append(news, q)
		case s.next > 0 && s.next <= n:
			again = append(again, q)
		}
	}
	waits := false
	send := func(l []*request, first, limited bool) {
		for len(l) > 0 {
			best := 0
			rank := func(q *request) (r int) { // a state that ends a request first, then people who are known
				if !q.ended() {
					r += 2
				}
				if newcomer(q) {
					r++
				}
				return
			}
			for i, q := range l {
				if x, y := rank(q), rank(l[best]); x < y || x == y && a.turn[q.O] < a.turn[l[best].O] {
					best = i
				}
			}
			q := l[best]
			l = append(l[:best:best], l[best+1:]...)
			c, fresh := cost(q), newcomer(q)
			own.takeN(0)
			a.half.takeN(0)
			a.young.takeN(0)
			if own.tokens < c || a.half.tokens < c || fresh && a.young.tokens < c {
				waits = true
				continue
			}
			if first && (limited || !q.ended()) {
				b := a.by[q.From]
				if b == nil {
					two := newBucket(2, 2.0/3600)
					b = &two
					a.by[q.From] = b
				}
				if !b.take() {
					continue // the newest state goes out later
				}
			}
			own.tokens -= c
			a.half.tokens -= c
			if fresh {
				a.young.tokens -= c
			}
			a.turn[q.O]++
			s := airState{id: q.ID, exp: q.Exp}
			if !first {
				s.tries = a.sent[q.id()].tries
			}
			s.tries++
			a.sent[q.id()] = s
			out = append(out, q)
		}
	}
	send(news, true, false)
	if !waits {
		send(again, false, false)
	}
	if !waits {
		send(last, true, true)
	}
	return
}

func envKeyRoom(q *request) string {
	return hex.EncodeToString(make([]byte, 32)) + "|" + q.From + "|" + q.ID
}
