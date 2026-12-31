package main

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"math/rand/v2"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"
)

// TestSoak runs five linked programs for a while, with chat, help requests, a flood of false ones, and a
// program that is killed every two minutes: LDC_NOW=path LDC_SOAK=minutes go test -run TestSoak -v .
func TestSoak(t *testing.T) {
	exe := os.Getenv("LDC_NOW")
	minutes, _ := strconv.Atoi(os.Getenv("LDC_SOAK"))
	if exe == "" || minutes == 0 {
		t.Skip("LDC_NOW and LDC_SOAK are not set")
	}
	const count = 5
	type prog struct {
		n   *tnode
		cmd *exec.Cmd
		dir string
	}
	ps := make([]*prog, count)
	port := func(i int) int { return 18500 + 10*i }
	start := func(p *prog, i int) {
		p.cmd = exec.Command(exe, "-data", p.dir, "-port", strconv.Itoa(port(i)), "-tls-port", strconv.Itoa(port(i)+1), "-port80=false", "-discovery=false", "-no-browser")
		if err := p.cmd.Start(); err != nil {
			t.Fatal(err)
		}
		c := p.cmd
		t.Cleanup(func() { c.Process.Kill(); c.Wait() })
		eventually(t, "a server starts", func() bool {
			r, err := http.Get("http://" + p.n.http + "/v1/info")
			if err == nil {
				r.Body.Close()
			}
			return err == nil
		})
	}
	admin := func(i int, action string, body any) {
		raw, _ := json.Marshal(body)
		r, _ := http.NewRequest("POST", fmt.Sprintf("http://127.0.0.1:%d/admin/api/%s", port(i), action), bytes.NewReader(raw))
		r.Header.Set("X-LDC-Admin", "1")
		a, err := http.DefaultClient.Do(r)
		if err != nil || a.StatusCode != 200 {
			t.Fatal(action, err, a)
		}
		a.Body.Close()
	}
	for i := range ps {
		ps[i] = &prog{n: &tnode{http: fmt.Sprintf("127.0.0.1:%d", port(i))}, dir: t.TempDir()}
		start(ps[i], i)
		admin(i, "netkey", map[string]any{"key": testKey})
	}
	for i := 1; i < count; i++ { // a chain, and one more link
		admin(i, "peer.add", map[string]any{"addr": fmt.Sprintf("127.0.0.1:%d", port(i-1)+1)})
	}
	admin(4, "peer.add", map[string]any{"addr": fmt.Sprintf("127.0.0.1:%d", port(1)+1)})

	usage := func(p *prog) (mb, files int, cpu float64) {
		raw, _ := os.ReadFile(fmt.Sprintf("/proc/%d/status", p.cmd.Process.Pid))
		for l := range strings.Lines(string(raw)) {
			if v, ok := strings.CutPrefix(l, "VmRSS:"); ok {
				kb, _ := strconv.Atoi(strings.Fields(v)[0])
				mb = kb >> 10
			}
		}
		l, _ := os.ReadDir(fmt.Sprintf("/proc/%d/fd", p.cmd.Process.Pid))
		raw, _ = os.ReadFile(fmt.Sprintf("/proc/%d/stat", p.cmd.Process.Pid))
		if f := strings.Fields(string(raw)); len(f) > 15 {
			u, _ := strconv.Atoi(f[13])
			s, _ := strconv.Atoi(f[14])
			cpu = float64(u+s) / 100
		}
		return mb, len(l), cpu
	}
	disk := func(p *prog) (n int64) {
		filepath.Walk(p.dir, func(_ string, fi os.FileInfo, err error) error {
			if err == nil {
				n += fi.Size()
			}
			return nil
		})
		return n >> 20
	}

	say := func(i int, p *phone, body string) (ok bool) { // one short visit, as phones make them
		r := p.login(ps[i].n, knowsReq)
		if r["t"] != "ready" {
			t.Log("not let in: ", r)
			return false
		}
		_, raw := p.make(envRoom, nil, body)
		code := p.stored(raw)
		p.ws.CloseNow()
		return code == ""
	}
	people := make([]*phone, 40)
	for i := range people {
		people[i] = newPhone(t, fmt.Sprint("P", i))
	}
	var sent []string
	refused, kills, down, calls := 0, 0, -1, 0
	begin := time.Now()
	for minute, last := 0, begin; time.Since(begin) < time.Duration(minutes)*time.Minute; {
		i := rand.IntN(count)
		if i == down {
			continue
		}
		p := people[rand.IntN(len(people))]
		text := fmt.Sprintf("soak-%d.", len(sent))
		if len(sent)%15 == 7 {
			calls++
			sent = append(sent, "")
			text = needBody("rescue", "open", fmt.Sprintf("%016x", calls), 1)
			if say(i, p, text) && rand.IntN(2) == 0 {
				say(i, p, needBody("rescue", "done", fmt.Sprintf("%016x", calls), 2))
			}
		} else if say(i, p, text) {
			sent = append(sent, text)
		} else {
			refused++
		}
		if now := time.Now(); now.Sub(last) > time.Minute {
			last = now
			minute++
			for k, p := range ps {
				if k != down {
					mb, files, cpu := usage(p)
					t.Logf("minute %d server %d: %d MB, %d open files, %.0f s of processor, %d MB on disk", minute, k, mb, files, cpu, disk(p))
				}
			}
			if minute == minutes/3 {
				for range 300 { // false calls by people nobody knows, all through one server
					x := newPhone(t, "F")
					say(0, x, needBody("rescue", "open", r1, 1))
				}
				t.Log("300 false calls sent")
			}
			switch {
			case down >= 0:
				start(ps[down], down)
				down = -1
			case minute%2 == 0 && minute < minutes-2:
				down = rand.IntN(count)
				ps[down].cmd.Process.Kill() // as when the power fails
				ps[down].cmd.Wait()
				kills++
			}
		}
		time.Sleep(50 * time.Millisecond)
	}
	if down >= 0 {
		start(ps[down], down)
	}
	var want []string
	for _, x := range sent {
		if x != "" {
			want = append(want, x)
		}
	}
	want = want[max(0, len(want)-1000):] // the room keeps 2000
	missing := func(i int) (lost []string) {
		p := newPhone(t, "Reader")
		if r := p.login(ps[i].n, nil); r["t"] != "ready" {
			return []string{fmt.Sprint(r)}
		}
		defer p.ws.CloseNow()
		got := map[string]bool{}
		for quiet := false; !quiet; {
			select {
			case m := <-p.got:
				if m["t"] == "room" {
					raw, _ := base64.StdEncoding.DecodeString(m["env"].(string))
					if env, err := parseEnvelope(raw); err == nil {
						got[string(env.Body)] = true
					}
				}
			case <-time.After(3 * time.Second):
				quiet = true
			}
		}
		for _, x := range want {
			if !got[x] {
				lost = append(lost, x)
			}
		}
		return
	}
	for i := range ps {
		var lost []string
		for range 10 {
			if lost = missing(i); len(lost) == 0 {
				break
			}
			time.Sleep(5 * time.Second)
		}
		if len(lost) > 0 {
			t.Errorf("server %d misses %d of %d: %.200s", i, len(lost), len(want), fmt.Sprint(lost))
		}
	}
	t.Logf("%d messages, %d refused, %d calls for rescue, %d kills; checked the last %d on all servers", len(sent), refused, calls, kills, len(want))
}
