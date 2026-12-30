#!/bin/sh
# Builds the program for every system into dist/.
set -e
cd "$(dirname "$0")"
rm -rf dist && mkdir dist
b() { # os arch output [ldflags]
  CGO_ENABLED=0 GOOS=$1 GOARCH=$2 GOARM=7 go build -trimpath -ldflags "-s -w -X main.edition=${EDITION:-public} $4" -o "dist/$3" .
}
b windows amd64 lockdown-server-windows.exe "-H windowsgui"
b windows arm64 lockdown-server-windows-arm.exe "-H windowsgui"
b darwin arm64 lockdown-server-mac-apple
b darwin amd64 lockdown-server-mac-intel
b linux amd64 lockdown-server-linux
b linux arm64 lockdown-server-raspberry64
b linux arm lockdown-server-raspberry32
cd dist
for f in *.exe; do python3 -m zipfile -c "${f%.exe}.zip" "$f" && rm "$f"; done
for f in *mac* *linux *raspberry*; do tar czf "$f.tar.gz" "$f" && rm "$f"; done
cp ../LICENSES.txt ../README.md .
sha256sum lockdown-* > SHA256SUMS.txt
