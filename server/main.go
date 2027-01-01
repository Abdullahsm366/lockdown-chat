// Lockdown Chat local server: relays encrypted messages between phones on one network, without internet.
package main

import (
	"context"
	"crypto/tls"
	"flag"
	"fmt"
	"io"
	"log"
	"maps"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"

	qrcode "github.com/skip2/go-qrcode"
	berr "go.etcd.io/bbolt/errors"

	"lockdownchat/server/releases"
)

const (
	version = "0.13.0"
	author  = "Abdullah sm" // shown at the foot of the pages
)

// product is which of the two programs this is: the server of a house, or the messages of the person at this computer.
// build.sh sets it. Both are made from the same code, because the messages use most of what the server does.
var product = releases.Server

// about is what a program answers to -version. An update is installed only if the new program gives the expected answer.
func about(product, version string) string {
	if product == releases.Messages {
		return version + " " + edition + " " + product
	}
	return version + " " + edition
}

// next is the program that takes over after everything here is closed: a new one that the owner chose, or an earlier one.
var next interface{ Do() error }

func main() {
	err := run()
	if err != nil {
		problem("error", "program.start", err)
	}
	flushProblems()
	if err == nil && next != nil {
		err = next.Do()
	}
	if err == nil && userNext != nil {
		err = userNext()
	}
	if err != nil {
		log.Print(err)
		if !helperMode() {
			what := "The server"
			if product == releases.Messages {
				what = "Lockdown Chat"
			}
			showError(what + " could not start:\n" + err.Error())
		}
		os.Exit(1)
	}
}

func helperMode() bool { return len(os.Args) > 1 && os.Args[1] == "-helper" }

func run() error {
	base, err := os.UserConfigDir()
	if err != nil {
		base = "."
	}
	data := flag.String("data", filepath.Join(base, "LockdownChatServer"), "data folder")
	port := flag.Int("port", 7480, "port for browsers (HTTP)")
	tlsPort := flag.Int("tls-port", 7443, "port for the mobile app (HTTPS)")
	port80 := flag.Bool("port80", true, "also try port 80, for a shorter address")
	mdns := flag.Bool("discovery", true, "announce and find servers on the local network")
	keep := flag.Int("keep-days", 7, "days to keep undelivered messages")
	noBrowser := flag.Bool("no-browser", false, "do not open the control page")
	mode := flag.String("mode", "", "internal: user keeps the messages of version 0.11 going until Lockdown Chat takes them over")
	userAt := flag.Int("user-port", userPort, "port of the page for messages, on this computer only")
	helper := flag.String("helper", "", "internal: used by the program itself")
	ver := flag.Bool("version", false, "print the version and stop")
	flag.Parse()
	if *ver {
		fmt.Println(about(product, version))
		return nil
	}
	if *helper != "" {
		return runHelper(*helper)
	}
	if *keep < 1 {
		return fmt.Errorf("keep-days must be 1 or more")
	}
	own := false // started with an option of the server
	flag.Visit(func(f *flag.Flag) { own = own || f.Name != "mode" && f.Name != "user-port" && f.Name != "no-browser" })
	if product == releases.Messages {
		return runUser(userDir(base), *userAt, *noBrowser)
	}
	if user, also := chooseMode(*mode, userDir(base), own, *noBrowser); user {
		return runUser(userDir(base), *userAt, *noBrowser)
	} else if also {
		if err := spawnSelf("-mode", "user", "-no-browser"); err != nil {
			log.Print("messages: ", err)
			problem("error", "program.messages", err)
		}
	}
	if !own {
		oldMessages = func() bool { return readRole(userDir(base)) == "both" && isUser(userDir(base)) }
		shortcut(*data, "Lockdown Server")
	}
	if err := os.MkdirAll(*data, 0o700); err != nil {
		return err
	}
	portFile := filepath.Join(*data, "port")

	st, err := openStore(*data, time.Duration(*keep)*24*time.Hour)
	if err == berr.ErrTimeout {
		// Already running: a second double-click just reopens the control page.
		raw, rerr := os.ReadFile(portFile)
		if rerr != nil {
			return fmt.Errorf("server is already running, but its port is unknown: %w", rerr)
		}
		u := "http://localhost:" + strings.TrimSpace(string(raw)) + "/admin"
		fmt.Println("Already running:", u)
		if !*noBrowser {
			openBrowser(u)
		}
		return nil
	}
	// Only now, because until the data is open a running server may own the files of the journal.
	if perr := openProblems(*data); perr != nil {
		log.Print("journal: ", perr)
	}
	if err != nil {
		return err
	}
	defer st.Close()
	if f, err := keptLog(*data, "server.log"); err == nil {
		defer f.Close()
		log.SetOutput(io.MultiWriter(f, os.Stderr))
		if !hasConsole {
			log.SetOutput(f)
		}
	}
	exe, exeErr := os.Executable()
	if exeErr == nil {
		exe, exeErr = filepath.EvalSymlinks(exe)
	}
	if exeErr == nil {
		if back := tooManyStarts(filepath.Join(*data, "updates"), exe); back != nil {
			log.Print("updates: this version keeps stopping, going back to the one before")
			next = back
			return nil
		}
	}
	if err := st.Sweep(time.Now()); err != nil {
		return err
	}

	cert, fp, err := loadCert(st)
	if err != nil {
		return err
	}
	l, p, err := listen(*port)
	if err != nil {
		return err
	}
	tl, tp, err := listen(*tlsPort)
	if err != nil {
		return err
	}
	if err := os.WriteFile(portFile, []byte(strconv.Itoa(p)), 0o600); err != nil {
		return err
	}

	ctx, cancel := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer cancel()
	hub := newHub(st)
	mesh := newMesh(st, hub, fp)
	bridge, err := newBridge(hub)
	if err != nil {
		return err
	}
	hub.bridge = bridge
	hub.record.Started()
	hub.radios = newRadios(hub)
	if err := mesh.up.Load(); err != nil {
		return err
	}
	beside := ""
	if exeErr == nil {
		go mesh.up.ImportBeside(filepath.Dir(exe))
		beside = filepath.Join(filepath.Dir(exe), "app.apk")
	}
	app := &App{exe: exe, apkBeside: beside, bridge: bridge, hotspot: &Hotspot{}, lock: newLock(st, hub.record), st: st, hub: hub, mesh: mesh, httpPort: p, tlsPort: tp, certFP: fp, apk: filepath.Join(*data, "app.apk")}
	var once sync.Once
	app.stop = func() { once.Do(func() { time.Sleep(300 * time.Millisecond); cancel() }) }
	app.mdns, app.announce = &Discovery{app: app}, *mdns
	app.beacon, app.local = &Beacon{app: app, port: beaconPort}, &LocalName{app: app, again: make(chan struct{}, 1)}
	bridge.cast = app.castFrames
	if st.Settings().Always {
		app.always.Awake(true)
	}
	defer app.always.Awake(false)
	if *mdns {
		if err := app.mdns.Start(ctx); err != nil {
			log.Print("discovery is off: ", err)
			problem("error", "discovery.start", err)
		}
	}
	go mesh.Run(ctx)
	go app.watchNetwork(ctx)
	var links sync.WaitGroup
	if *mdns {
		links.Go(func() { app.beacon.Run(ctx) })
		links.Go(func() {
			if err := app.local.Run(ctx); err != nil {
				log.Print("local name is off: ", err)
				problem("error", "discovery.name", err)
			}
		})
	}
	links.Go(func() { bridge.Run(ctx) })
	links.Go(func() { hub.record.Run(ctx.Done()) })
	links.Go(func() { hub.radios.Run(ctx) })
	links.Go(func() { hub.reports.Run(ctx) })

	srv := &http.Server{Handler: app.routes(), ReadHeaderTimeout: 10 * time.Second, IdleTimeout: 2 * time.Minute}
	// Admin is loopback-only, so the app port serves just the public routes.
	ssrv := &http.Server{Handler: headers(app.appRoutes()), ReadHeaderTimeout: 10 * time.Second, IdleTimeout: 2 * time.Minute,
		TLSConfig: &tls.Config{Certificates: []tls.Certificate{cert}, MinVersion: tls.VersionTLS12, NextProtos: []string{"http/1.1"}}, ErrorLog: log.New(io.Discard, "", 0)}
	errc := make(chan error, 3)
	if *port80 {
		if l80, err := net.Listen("tcp", ":80"); err == nil {
			app.port80 = true
			go srv.Serve(smallBuffer{l80})
		}
	}
	go func() { errc <- srv.Serve(smallBuffer{l}) }()
	go func() { errc <- ssrv.ServeTLS(smallBuffer{tl}, "", "") }()
	go func() {
		t, last := time.NewTicker(10*time.Minute), time.Now()
		defer t.Stop()
		for range t.C {
			hub.carryOut(time.Since(last)) // not by the clock, which can be set
			last = time.Now()
		}
	}()
	go func() {
		t := time.NewTicker(time.Hour)
		defer t.Stop()
		for range t.C {
			st.Seen(slices.Collect(maps.Keys(hub.People()))...)
			if err := st.Sweep(time.Now()); err != nil {
				log.Print("sweep: ", err)
				problem("error", "store.sweep", err)
			}
		}
	}()

	mesh.up.Started(exe)
	time.AfterFunc(wellAfter, func() {
		if err := st.Settle(); err != nil {
			log.Print("old data: ", err)
			problem("error", "store.settle", err)
		}
	})

	admin := fmt.Sprintf("http://localhost:%d/admin", p)
	fmt.Println("Control page (this computer only):", admin)
	if addrs := localAddrs(); len(addrs) > 0 {
		u := app.joinURL(addrs[0].IP)
		fmt.Println("Phones join at:", u)
		if q, err := qrcode.New(u, qrcode.Low); err == nil && hasConsole {
			fmt.Println(q.ToSmallString(false))
		}
	}
	if !*noBrowser {
		openBrowser(admin)
	}

	select {
	case <-ctx.Done():
	case err = <-errc:
		return err
	}
	app.mdns.Stop()
	app.hotspot.Stop()
	links.Wait()
	srv.Close()
	ssrv.Close()
	return nil
}
