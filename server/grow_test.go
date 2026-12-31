package main

import (
	"sync"
	"testing"
	"time"
)

// The size of the data is asked for while its file grows. Before 0.10.1 this could end the program.
func TestLogSizeWhileGrowing(t *testing.T) {
	for range 3 {
		st, err := openStore(t.TempDir(), 7*24*time.Hour)
		if err != nil {
			t.Fatal(err)
		}
		st.db.NoSync = true
		stop := make(chan struct{})
		var wg sync.WaitGroup
		for range 4 {
			wg.Go(func() {
				for {
					select {
					case <-stop:
						return
					default:
						st.LogSize()
					}
				}
			})
		}
		for i := range 30 {
			st.db.Update(func(tx *Tx) error { return tx.Bucket(bMeta).Put(key64(uint64(i)), randomBytes(1<<20)) })
		}
		if st.LogSize() < 30<<20 {
			t.Error("too small: ", st.LogSize())
		}
		close(stop)
		wg.Wait()
		st.Close()
	}
}
