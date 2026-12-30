package main

import (
	"sync"
	"time"
)

// flow limits how much video and file data is on the way over one link. TCP alone would fill
// buffers with seconds of video, and chat and voice would wait behind it. The receiver confirms
// what arrived; when confirmations slow down, the window shrinks.
type flow struct {
	mu          sync.Mutex
	sent, acked int64
	window      int64
	best        time.Duration // confirmation time of the empty link
	cut         time.Time
	marks       []mark
	wake        chan struct{}
}

type mark struct {
	upto int64
	at   time.Time
}

const (
	minWindow  = 12 << 10
	maxWindow  = 2 << 20
	extraDelay = 60 * time.Millisecond
)

func newFlow() *flow { return &flow{window: 32 << 10, wake: make(chan struct{}, 1)} }

func (f *flow) open() bool {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.sent-f.acked < f.window
}

func (f *flow) add(n int) {
	f.mu.Lock()
	f.sent += int64(n)
	f.marks = append(f.marks, mark{f.sent, time.Now()})
	f.mu.Unlock()
}

func (f *flow) got(total int64) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if total <= f.acked || total > f.sent {
		return
	}
	full := f.sent-f.acked >= f.window/2
	f.acked = total
	var took time.Duration
	for len(f.marks) > 0 && f.marks[0].upto <= total {
		took = time.Since(f.marks[0].at)
		f.marks = f.marks[1:]
	}
	if took > 0 {
		if f.best == 0 || took < f.best {
			f.best = took
		} else {
			f.best += (took - f.best) / 500 // follow a link that really became slower
		}
		if took > f.best+extraDelay {
			if time.Since(f.cut) > took {
				f.window, f.cut = max(minWindow, f.window*3/4), time.Now()
			}
		} else if full {
			f.window = min(maxWindow, f.window+f.window/16+1024)
		}
	}
	signal1(f.wake)
}
