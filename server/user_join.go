package main

import (
	"context"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"log"
	"net/url"
	"os"
	"slices"
	"strings"
	"time"

	"crypto/ed25519"

	"github.com/coder/websocket"
)

// Linking a device through a server. The new device has an identity but no account yet, and connects only for this.
// The device with the account uses its ordinary connection. devices.go has the exchange itself.

const (
	linkLetters  = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
	linkFree     = 3 // failed attempts before the primary makes the next one wait
	linkPause    = 10 * 60 * 1000
	noticeFor    = dayMS
	histFor      = weekMS // how long after linking old messages are taken
	histPart     = 4 << 20
	histPartsMax = 64
)

// linking is one attempt. Its steps, as the page shows them:
//
//	open     looking for the server and the other device
//	digits   new: shows six digits, and takes the other six unless a code was scanned; has: takes the six digits
//	reply    has: shows the other six digits
//	confirm  new: shows whose account it is
//	saving   both are storing the list
//	done, failed
type linking struct {
	use    string
	new    bool
	code   string
	shown  bool // the code is shown here, not typed
	step   string
	why    string
	wrong  int
	name   string // of the account, for the new device
	label  string // of the other device
	chats  int    // conversations there
	more   int    // devices of the account
	end    *linkEnd
	srv    string
	idP    string
	ready  bool // the digits are right, or were not needed
	keys   []byte
	early  []byte // the first sealed message, when it came before the digits were typed
	send   func(any)
	stop   context.CancelFunc
	proved bool // the exchange got as far as something that counts as an attempt
}

// linkFrame is what the two say to each other in the meeting place.
type linkFrame struct {
	C  []byte `json:"c,omitempty"`
	ID []byte `json:"id,omitempty"`
	R  []byte `json:"r,omitempty"`
	E  []byte `json:"e,omitempty"`
	K  []byte `json:"k,omitempty"`
	B  []byte `json:"b,omitempty"` // sealed
}

// linkSay is what is sealed.
type linkSay struct {
	Name  string            `json:"name,omitempty"`
	Label string            `json:"label,omitempty"`
	More  int               `json:"more,omitempty"`
	Card  *Card             `json:"card,omitempty"`
	Dev   *devEntry         `json:"dev,omitempty"`
	List  *devList          `json:"list,omitempty"`
	Cards []Card            `json:"cards,omitempty"`
	Names map[string]string `json:"names,omitempty"`
	Merge *mergeStmt        `json:"merge,omitempty"`
	Chats int               `json:"chats,omitempty"` // conversations, so that the person can choose which account stays
	OK    bool              `json:"ok,omitempty"`
}

func newLinkCode() string {
	b := randomBytes(8)
	for i := range b {
		for int(b[i]) >= 256/len(linkLetters)*len(linkLetters) {
			b[i] = randomBytes(1)[0]
		}
		b[i] = linkLetters[int(b[i])%len(linkLetters)]
	}
	return string(b)
}

// cleanLinkCode reads what a person typed, or the text of a QR code.
func cleanLinkCode(s string) (code, use, scanned, srv string) {
	if _, q, ok := strings.Cut(strings.TrimSpace(s), "ldc-link:1?"); ok {
		v, _ := url.ParseQuery(q)
		s, use, srv = v.Get("r"), v.Get("u"), v.Get("s")
		if v.Get("w") == "has" {
			scanned = v.Get("a")
		}
	}
	s = strings.Map(func(r rune) rune {
		if strings.ContainsRune(linkLetters, r) {
			return r
		}
		if r == ' ' || r == '-' {
			return -1
		}
		return '?'
	}, strings.ToUpper(s))
	if len(s) != 8 || strings.Contains(s, "?") {
		return "", "", "", ""
	}
	return s, use, scanned, srv
}

func (l *linking) text(srv, acct string) string {
	v := "ldc-link:1?r=" + l.code + "&s=" + srv + "&u=" + l.use
	if l.new {
		return v + "&w=new"
	}
	return v + "&w=has&a=" + acct
}

func deviceLabel() string {
	name, _ := os.Hostname()
	return cutUTF8(plainLine(strings.TrimSpace(userSystem()+" "+name)), 60)
}

// startLink begins an attempt. typed is empty when this device shows the code.
func (u *User) startLink(ctx context.Context, use string, isNew bool, typed string) error {
	if u.link != nil && u.link.step != "failed" && u.link.step != "done" {
		u.endLink("stopped")
	}
	if u.own.Gone {
		return errors.New("removed")
	}
	p := u.places[u.set.Server]
	if p == nil {
		return errors.New("no_server_now")
	}
	l := &linking{use: use, new: isNew, code: newLinkCode(), shown: typed == "", step: "open", srv: p.ID}
	scanned := ""
	if typed != "" {
		code, other, acct, srv := cleanLinkCode(typed)
		if code == "" || acct != "" && !hexID(acct, 32) {
			return errors.New("bad_link_code")
		}
		if srv != "" && srv != p.ID {
			return errors.New("link_other_server")
		}
		if other != "" && other != use {
			return errors.New("link_other_use")
		}
		l.code, scanned = code, acct
	}
	var err error
	if l.end, err = newLinkEnd(use, p.ID, isNew, u.sign); err != nil {
		return err
	}
	if use == mergeUse {
		switch {
		case u.linked():
			return errors.New("not_primary")
		case u.set.Hidden: // the statement goes to everyone
			return errors.New("merge_hidden")
		case isNew && (u.srv == nil || !u.srv.ready):
			return errors.New("no_server_now")
		case isNew && !u.srv.dev:
			return errors.New("old_server_link")
		case u.own.List == nil:
			return errors.New("wait_list")
		case isNew && len(u.own.List.Devs) > 0:
			return errors.New("merge_devices")
		case len(u.mergesView()) > 0:
			return errors.New("merge_open")
		}
	}
	if isNew {
		c, stop := context.WithTimeout(ctx, 15*time.Minute)
		l.stop = stop
		u.link = l
		go u.runLink(c, l, p.ID, scanned)
		return nil
	}
	s := u.srv
	switch {
	case u.linked():
		return errors.New("not_primary")
	case s == nil || !s.ready:
		return errors.New("no_server_now")
	case !s.dev:
		return errors.New("old_server_link")
	case u.own.List == nil && !u.noList:
		u.fetchOwn()
		return errors.New("wait_list")
	case u.own.List != nil && len(u.own.List.Devs) >= maxDevices:
		return errors.New("too_many")
	case now() < u.set.LinkWait:
		return errors.New("link_wait")
	}
	l.send = s.tell
	u.link = l
	s.tell(obj{"t": "link.open", "r": l.code, "w": "has"})
	return nil
}

// endLink stops an attempt, whatever its step. why is shown to the person.
func (u *User) endLink(why string) {
	l := u.link
	if l == nil || l.step == "done" || l.step == "failed" {
		return
	}
	if l.send != nil {
		word := why
		if why != "digits" && why != "stopped" {
			word = "failed"
		}
		l.send(obj{"t": "link.end", "why": word})
	}
	l.step, l.why = "failed", why
	l.end.fail()
	if !l.new && l.proved {
		u.set.LinkFails++
		if n := u.set.LinkFails - linkFree; n >= 0 {
			u.set.LinkWait = now() + linkPause<<min(n, 10)
		}
		u.saveSet()
	}
	if l.stop != nil {
		time.AfterFunc(time.Second, l.stop) // the last word still has to go out
	}
	u.changed("link")
}

// dialLink opens the connection that is only for linking, on any address of the server.
func (u *User) dialLink(ctx context.Context, id string) (*websocket.Conn, error) {
	u.mu.Lock()
	addrs, fp := u.addrsOf(id)
	u.mu.Unlock()
	err := errors.New("away")
	for _, a := range addrs {
		var ws *websocket.Conn
		if ws, err = u.greetLink(ctx, id, a, fp); err == nil {
			return ws, nil
		}
		if ctx.Err() != nil {
			break
		}
	}
	return nil, err
}

func (u *User) greetLink(ctx context.Context, id, addr, fp string) (_ *websocket.Conn, err error) {
	hctx, cancel := context.WithTimeout(ctx, 20*time.Second)
	defer cancel()
	ws, hello, err := greet(hctx, id, addr, fp)
	if err != nil {
		return nil, err
	}
	defer func() {
		if err != nil {
			ws.CloseNow()
		}
	}()
	if hello.Dev == 0 {
		return nil, errors.New("old_server_link")
	}
	u.mu.Lock()
	auth := obj{"t": "auth", "v": protoVersion, "card": u.card, "link": 1, "fp": fp, "sig": text64(ed25519.Sign(u.sign, authPayloadTLS(id, hello.Nonce, fp)))}
	u.mu.Unlock()
	if err := writeJSON(hctx, ws, auth); err != nil {
		return nil, err
	}
	_, raw, err := ws.Read(hctx)
	if err != nil {
		return nil, err
	}
	var first serverMsg
	if json.Unmarshal(raw, &first) != nil || first.T != "ready" || first.Link != 1 {
		return nil, errors.New(cmpOr(first.Code, "server_error"))
	}
	return ws, nil
}

// runLink is the life of the new device's connection.
func (u *User) runLink(ctx context.Context, l *linking, id, scanned string) {
	defer l.stop()
	fail := func(why string) {
		u.mu.Lock()
		if u.link == l {
			u.endLink(why)
		}
		u.mu.Unlock()
	}
	ws, err := u.dialLink(ctx, id)
	if err != nil {
		why := err.Error()
		if !slices.Contains(linkErrors, why) {
			log.Print("linking: ", err)
			why = "away"
		}
		fail(why)
		return
	}
	defer ws.CloseNow()
	out := make(chan any, 50)
	go func() {
		for {
			select {
			case <-ctx.Done():
				return
			case v := <-out:
				if writeJSON(ctx, ws, v) != nil {
					l.stop()
					return
				}
			}
		}
	}()
	u.mu.Lock()
	l.send = func(v any) {
		select {
		case out <- v:
		default:
		}
	}
	l.send(obj{"t": "link.open", "r": l.code, "w": "new"})
	u.changed("link")
	u.mu.Unlock()
	for {
		_, raw, err := ws.Read(ctx)
		if err != nil {
			fail("away")
			return
		}
		var m serverMsg
		if json.Unmarshal(raw, &m) != nil {
			continue
		}
		u.mu.Lock()
		if u.link == l {
			u.takeLink(m, scanned)
		}
		u.mu.Unlock()
	}
}

var linkErrors = []string{"link_busy", "link_full", "not_primary", "slow_down", "bad_request", "blocked", "old_server_link", "away", "time", "left", "closed", "too_much", "digits", "stopped", "link_failed", "rate_limited", "server_full", "old_login", "other_server"}

// takeLink handles one frame of the meeting place. The caller holds mu.
func (u *User) takeLink(m serverMsg, scanned string) {
	l := u.link
	if l == nil || l.step == "failed" || l.step == "done" {
		return
	}
	switch m.T {
	case "link.open":
		if m.R != l.code || !m.Met || !l.new || l.end.step != linkStart {
			return
		}
		c, err := l.end.Commit(scanned)
		if err != nil {
			u.endLink("link_failed")
			return
		}
		l.put(linkFrame{C: c})
	case "link.end", "error":
		why := cmpOr(m.Why, m.Code)
		if !slices.Contains(linkErrors, why) {
			why = "link_failed"
		}
		l.send = nil // it is closed there already
		u.endLink(why)
	case "link":
		raw, err := base64.StdEncoding.DecodeString(m.Data)
		var f linkFrame
		if err == nil {
			err = json.Unmarshal(raw, &f)
		}
		if err == nil {
			err = u.linkStep(l, f)
		}
		if err != nil {
			log.Print("linking: ", err)
			problem("error", "link.step", err)
			u.endLink("link_failed")
		}
	}
	u.changed("link")
}

func (l *linking) put(f linkFrame) {
	raw, _ := json.Marshal(f)
	if l.send != nil {
		l.send(obj{"t": "link", "data": text64(raw)})
	}
}

func (l *linking) say(s linkSay) error {
	raw, _ := json.Marshal(s)
	b, err := l.end.Seal(raw)
	if err == nil {
		l.put(linkFrame{B: b})
	}
	return err
}

func (u *User) linkStep(l *linking, f linkFrame) error {
	switch {
	case f.B != nil && l.new && l.step == "digits" && !l.ready:
		if l.keys == nil || l.early != nil {
			return errLink
		}
		l.early = f.B
		return nil
	case f.B != nil:
		raw, err := l.end.Open(f.B)
		var s linkSay
		if err == nil {
			err = json.Unmarshal(raw, &s)
		}
		if err != nil {
			return err
		}
		if l.new {
			return u.newSays(l, &s)
		}
		return u.hasSays(l, &s)
	case l.new && f.K != nil:
		if l.keys != nil {
			return errLink
		}
		l.keys = f.K
		if !l.end.NeedsDigits() {
			l.ready = true
		}
		return u.openKeys(l)
	case l.new:
		v, err := l.end.Reveal(f.ID, f.R)
		if err != nil {
			return err
		}
		l.idP, l.step = hex.EncodeToString(f.ID), "digits"
		l.put(linkFrame{E: v.E, ID: v.ID, R: v.R})
		return nil
	case f.C != nil:
		id, r, err := l.end.Choose(f.C)
		if err != nil {
			return err
		}
		l.put(linkFrame{ID: id, R: r})
		return nil
	}
	if u.isMe(hex.EncodeToString(f.ID)) && l.use == linkUse && !u.own.List.has(hex.EncodeToString(f.ID)) {
		return errLink
	}
	if err := l.end.Check(linkReveal{E: f.E, ID: f.ID, R: f.R}); err != nil {
		return err
	}
	l.step, l.proved = "digits", true
	return nil
}

// openKeys goes on once the keys are here and the digits are right, in whichever order.
func (u *User) openKeys(l *linking) error {
	if l.keys == nil || !l.ready {
		return nil
	}
	if err := l.end.TakeKeys(l.keys); err != nil || l.early == nil {
		return err
	}
	return u.linkStep(l, linkFrame{B: l.early})
}

// typeLink takes the digits that the person typed here.
func (u *User) typeLink(digits string) error {
	l := u.link
	if l == nil || l.step != "digits" || l.ready {
		return errIn
	}
	ok, err := l.end.Typed(digits)
	if err != nil {
		u.endLink("digits")
		return nil
	}
	if !ok {
		l.wrong++
		return errors.New("wrong_digits")
	}
	l.ready = true
	if l.new {
		if err := u.openKeys(l); err != nil {
			u.endLink("link_failed")
		}
		return nil
	}
	k, err := l.end.Keys()
	if err != nil {
		u.endLink("link_failed")
		return nil
	}
	l.put(linkFrame{K: k})
	n := 0
	if u.own.List != nil {
		n = len(u.own.List.Devs)
	}
	if err := l.say(linkSay{Name: u.set.Name, Label: deviceLabel(), More: n, Chats: u.chats()}); err != nil {
		return err
	}
	l.step = "reply"
	return nil
}

// newSays is what the new device hears from the primary.
func (u *User) newSays(l *linking, s *linkSay) error {
	switch {
	case s.Name != "" && l.step == "digits" && l.ready:
		if l.name = cleanName(s.Name); l.name == "" {
			return errLink
		}
		l.label, l.more, l.step = cutUTF8(plainLine(s.Label), 60), s.More, "confirm"
		l.chats = s.Chats
		return nil
	case s.List != nil && s.Merge != nil && l.use == mergeUse && l.step == "saving":
		if s.List.Acct != l.idP || !s.List.has(u.id) || !s.Merge.check() || s.Merge.From != u.id || s.Merge.To != l.idP {
			return errLink
		}
		for i := range s.Cards {
			if s.Cards[i].SignKey == b64Key(l.idP) {
				u.learn(&s.Cards[i], l.idP)
			}
		}
		u.takeMerge(&mergeItem{Merge: s.Merge}) // the server may have been faster
		u.learnDevices(s.List, s.Cards)
		if u.merges[u.id] == nil || !u.theirs(l.idP).has(u.id) {
			return errLink
		}
		u.own.Names = cmpMap(u.own.Names)
		u.own.Names[l.idP] = l.label
		if err := errors.Join(u.saveOwn(), l.say(linkSay{OK: true})); err != nil {
			return err
		}
		l.step = "done"
		if l.stop != nil {
			time.AfterFunc(2*time.Second, l.stop)
		}
		u.changed("state")
		return nil
	case s.List != nil && l.use == linkUse && l.step == "saving":
		if s.List.Acct != l.idP {
			return errLink
		}
		if err := u.joinAccount(s.List, s.Cards); err != nil {
			return err
		}
		u.set.Linking, u.set.Back = false, false
		u.own.Names = map[string]string{l.idP: l.label}
		u.takeNames(s.Names)
		u.own.HistTill = now() + histFor
		if err := errors.Join(u.saveSet(), u.saveOwn()); err != nil {
			return err
		}
		if err := l.say(linkSay{OK: true}); err != nil {
			return err
		}
		l.step = "done"
		if l.stop != nil {
			time.AfterFunc(2*time.Second, l.stop)
		}
		u.reconnect()
		u.changed("state")
		return nil
	}
	return errLink
}

// agreeLink is the press of the person on the new device, after it showed whose account it is.
func (u *User) agreeLink() error {
	l := u.link
	if l == nil || !l.new || l.step != "confirm" {
		return errIn
	}
	d := consent(l.idP, u.sign, now())
	l.step = "saving"
	out := linkSay{Card: &u.card, Dev: &d, Label: deviceLabel()}
	if l.use == mergeUse {
		out.Merge = signMergeFrom(u.sign, l.idP, d.TS)
	}
	return l.say(out)
}

// hasSays is what the primary hears from the new device.
func (u *User) hasSays(l *linking, s *linkSay) error {
	switch {
	case s.Card != nil && s.Dev != nil && l.step == "reply":
		if s.Dev.ID != hex.EncodeToString(l.end.reveal.ID) {
			return errLink
		}
		if (l.use == mergeUse) != (s.Merge != nil) {
			return errLink
		}
		if s.Merge != nil {
			if pub := s.Card.check(); pub == nil || hex.EncodeToString(pub) != s.Dev.ID {
				return errLink
			}
			if err := u.mergeNow(s.Merge, *s.Dev, *s.Card); err != nil {
				return err
			}
		} else if u.own.List == nil || !u.own.List.has(s.Dev.ID) { // it may come back after its last word was lost
			if err := u.addDevice(*s.Dev, *s.Card); err != nil {
				return err
			}
		}
		if l.label = cutUTF8(plainLine(s.Label), 60); l.label != "" {
			u.own.Names = cmpMap(u.own.Names)
			u.own.Names[s.Dev.ID] = l.label
		}
		u.set.LinkFails, u.set.LinkWait, u.set.Back = 0, 0, false
		if err := errors.Join(u.saveOwn(), u.saveSet()); err != nil {
			return err
		}
		l.step, l.proved = "saving", false
		names := u.namesOfMine()
		u.tellMine(obj{"op": "dev", "names": names})
		return l.say(linkSay{List: u.own.List, Cards: append(u.myCards(), u.waitingCards()...), Names: names, Merge: s.Merge})
	case s.OK && l.step == "saving":
		l.step = "done"
		if l.send != nil {
			l.send(obj{"t": "link.end", "why": "done"})
		}
		return nil
	}
	return errLink
}

// waitingCards are those of accounts that are in my list but do not count yet.
func (u *User) waitingCards() (out []Card) {
	for _, id := range ids(u.own.List) {
		if c := u.cardOf(id); c != nil && !u.isMe(id) {
			out = append(out, *c)
		}
	}
	return
}

// chats counts my conversations.
func (u *User) chats() int {
	list := map[string]bool{}
	for _, m := range u.msgs {
		if m.Chat != "room" {
			list[m.Chat] = true
		}
	}
	return len(list)
}

func (u *User) namesOfMine() map[string]string {
	out := map[string]string{u.id: deviceLabel()}
	for id, n := range u.own.Names {
		if id != u.id && u.isMe(id) {
			out[id] = n
		}
	}
	return out
}

func (u *User) takeNames(names map[string]string) {
	u.own.Names = cmpMap(u.own.Names)
	for id, n := range names {
		if n = cutUTF8(plainLine(n), 60); id != u.id && u.isMe(id) && n != "" {
			u.own.Names[id] = n
		}
	}
	for id := range u.own.Names {
		if !u.own.List.has(id) {
			delete(u.own.Names, id)
		}
	}
}

// fetchOwn asks for the list of this account before a first one is made here: after a recovery there may be one.
func (u *User) fetchOwn() {
	if s := u.srv; s != nil && s.ready && s.dev && u.own.List == nil && !u.set.Linking {
		s.tell(obj{"t": "devs.get", "id": u.id})
	}
}

// linkView is what the page shows of an attempt.
func (u *User) linkView() obj {
	l := u.link
	if l == nil {
		return nil
	}
	o := obj{"use": l.use, "new": l.new, "step": l.step, "why": l.why, "shown": l.shown, "wrong": l.wrong, "digits": l.end.Digits(), "ready": l.ready}
	if l.shown && l.step == "open" {
		o["code"], o["waiting"] = l.code[:4]+"-"+l.code[4:], l.send != nil
	}
	if l.new && l.step == "digits" {
		o["type"] = l.end.NeedsDigits() && !l.ready
	}
	if l.step == "confirm" || l.step == "done" {
		o["name"], o["label"], o["more"], o["chats"], o["mine"] = l.name, l.label, l.more, l.chats, u.chats()
	}
	return o
}

// devicesView is the list of my devices for the page.
func (u *User) devicesView() obj {
	o := obj{"primary": !u.linked(), "removed": u.own.Gone, "most": maxDevices, "back": u.set.Back && u.own.List == nil, "untold": u.untold()}
	list := []obj{}
	if u.own.List != nil {
		for _, id := range append([]string{u.own.List.Acct}, u.devsOf(u.own.List)...) {
			d := obj{"id": id, "name": u.own.Names[id], "main": id == u.own.List.Acct, "this": id == u.id, "since": u.own.Since[id]}
			if id == u.id {
				d["name"] = deviceLabel()
			}
			if at := u.own.Since[id]; !u.linked() && at > 0 {
				d["hist"] = now()-at < histFor
			}
			list = append(list, d)
		}
	}
	o["list"], o["merges"] = list, u.mergesView()
	news := []obj{}
	for id, at := range u.own.New {
		if u.isMe(id) {
			news = append(news, obj{"id": id, "name": cmpOr(u.own.Names[id], ""), "at": at, "can": now()-at > noticeFor})
		}
	}
	slices.SortFunc(news, func(a, b obj) int { return int(a["at"].(int64) - b["at"].(int64)) })
	o["new"] = news
	if u.histOut != nil {
		o["sending"] = *u.histOut
	}
	return o
}

// ---- old messages for a new device ----

type histItem struct {
	Op   string `json:"op"` // in | sent
	Who  string `json:"who"`
	M    string `json:"m"`
	TS   int64  `json:"ts"`
	St   string `json:"st,omitempty"`
	Body obj    `json:"body"`
}

type histFile struct {
	Blob string `json:"blob"`
	Key  string `json:"key"`
	Size int64  `json:"size"`
	From string `json:"from"`
	Try  int    `json:"try,omitempty"`
}

type histOut struct {
	ID   string `json:"id"`
	Part int    `json:"part"`
	All  int    `json:"all"`
	Err  string `json:"err,omitempty"`
	Done bool   `json:"done"`
}

// sendHist gives a new device the messages from before it was linked, newest first. days 0 means all.
func (u *User) sendHist(ctx context.Context, id string, days int) error {
	at, ok := u.own.Since[id]
	if r := u.merges[u.id]; r != nil && r.Done == id && u.linked() {
		at, ok = now(), true
	} else if u.linked() {
		return errIn
	}
	switch {
	case !ok || id == u.id || !u.own.List.has(id) || now()-at > histFor:
		return errIn
	case u.histOut != nil && !u.histOut.Done && u.histOut.Err == "":
		return errors.New("hist_busy")
	case u.srv == nil || !u.srv.ready:
		return errors.New("no_server_now")
	}
	since := int64(0)
	if days > 0 {
		since = now() - int64(days)*dayMS
	}
	parts, part, size := [][]histItem{}, []histItem{}, 0
	for i := len(u.msgs) - 1; i >= 0; i-- {
		m := u.msgs[i]
		if m.Chat == "room" || m.At < since || m.Kind != "" {
			continue
		}
		body := u.bodyOf(m)
		if body == nil {
			continue
		}
		x := histItem{"in", m.Chat, m.ID, m.At, "", body}
		if m.Mine {
			x.Op, x.St = "sent", m.St
		}
		n := 300 + len(m.Text) + int(m.Voice)*4/3
		if m.File != nil {
			n += len(m.File.Thumb)
		}
		if size += n; size > histPart && len(part) > 0 {
			parts, part, size = append(parts, part), nil, n
		}
		part = append(part, x)
	}
	if len(part) > 0 {
		parts = append(parts, part)
	}
	if len(parts) > histPartsMax {
		parts = parts[:histPartsMax]
	}
	out := &histOut{ID: id, All: len(parts)}
	u.histOut = out
	go func() {
		for i, p := range parts {
			raw, _ := json.Marshal(p)
			blob, key, err := u.upload(ctx, raw)
			u.mu.Lock()
			if err == nil && !u.closed.Load() {
				err = u.toMine([]string{id}, obj{"op": "hist", "blob": blob, "key": key, "size": len(raw)})
			}
			if out.Part = i + 1; err != nil {
				out.Err = err.Error()
			}
			u.changed("devices")
			u.mu.Unlock()
			if err != nil {
				return
			}
		}
		u.mu.Lock()
		out.Done = true
		u.changed("devices")
		u.mu.Unlock()
	}()
	return nil
}

// takeHist notes a part of the old messages; RunHist fetches it.
func (u *User) takeHist(s selfMsg) bool {
	if now() > u.own.HistTill || len(u.own.Hist) >= histPartsMax || !hexID(s.Blob, 16) || decodeKey(s.Key, 32) == nil || s.Size <= 0 || s.Size > fileMax {
		return true
	}
	u.own.Hist = append(u.own.Hist, histFile{Blob: s.Blob, Key: s.Key, Size: s.Size, From: s.From})
	if u.saveOwn() != nil {
		return false
	}
	u.changed("devices")
	signal1(u.histIn)
	return true
}

func (u *User) RunHist(ctx context.Context) {
	for {
		u.mu.Lock()
		var h *histFile
		if len(u.own.Hist) > 0 && u.srv != nil && u.srv.ready {
			x := u.own.Hist[0]
			h = &x
		}
		u.mu.Unlock()
		if h != nil {
			raw, err := u.getFile(ctx, &fileRef{Blob: h.Blob, Key: h.Key, Size: h.Size})
			u.mu.Lock()
			if i := slices.IndexFunc(u.own.Hist, func(x histFile) bool { return x.Blob == h.Blob }); i >= 0 {
				if err == nil {
					err = u.addHist(raw)
				}
				if err != nil {
					log.Print("old messages: ", err)
					problem("error", "link.history", err)
				}
				if u.own.Hist[i].Try++; err == nil || u.own.Hist[i].Try >= 5 {
					u.own.Hist = slices.Delete(u.own.Hist, i, i+1)
				}
				u.saveOwn()
			}
			u.changed("devices")
			u.changed("chat")
			u.mu.Unlock()
			if err == nil {
				continue
			}
		}
		select {
		case <-ctx.Done():
			return
		case <-u.histIn:
		case <-time.After(20 * time.Second):
		}
	}
}

// addHist files old messages and puts the conversations in the order of time.
func (u *User) addHist(raw []byte) error {
	var list []struct {
		histItem
		Body json.RawMessage `json:"body"`
	}
	if err := json.Unmarshal(raw, &list); err != nil {
		return err
	}
	return u.batch(func() {
		have := map[string]bool{}
		for _, m := range u.msgs {
			have[m.From+m.ID] = true
		}
		for _, x := range list {
			mine := x.Op == "sent"
			from := x.Who
			if mine {
				from = u.acct()
			}
			var p payload
			if !hexID(x.Who, 32) || !hexID(x.M, 16) || x.TS <= 0 || u.isMe(x.Who) || have[from+x.M] || json.Unmarshal(x.Body, &p) != nil {
				continue
			}
			m := &message{ID: x.M, Chat: x.Who, From: from, At: min(x.TS, now()), Mine: mine, Old: true}
			if mine {
				if m.St = "stored"; x.St == "got" {
					m.St = "got"
				}
			}
			clip := fillMsg(m, &p)
			if m.Kind != "" || u.add(m, clip) != nil {
				continue
			}
			have[from+x.M] = true
		}
		if err := u.resort(); err != nil {
			log.Print("old messages: ", err)
			problem("error", "link.history", err)
		}
	})
}

// resort gives the messages new numbers in the order of their time.
func (u *User) resort() error {
	next := slices.Clone(u.msgs)
	slices.SortStableFunc(next, func(a, b *message) int { return int(max(-1, min(1, a.At-b.At))) })
	if slices.Equal(next, u.msgs) {
		return nil
	}
	return u.write(func(tx *Tx) error {
		b, c := tx.Bucket(bMsgs), tx.Bucket(bClips)
		for _, m := range next {
			old := m.Seq
			n, err := b.NextSequence()
			if err != nil {
				return err
			}
			if m.Voice > 0 {
				if clip := c.Get(key64(old)); clip != nil {
					if err := errors.Join(c.Put(key64(n), clip), c.Delete(key64(old))); err != nil {
						return err
					}
				}
			}
			m.Seq = n
			if err := errors.Join(b.Delete(key64(old)), put(b, key64(n), m)); err != nil {
				return err
			}
		}
		u.msgs = next
		return nil
	})
}
