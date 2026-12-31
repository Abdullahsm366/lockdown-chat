#!/bin/sh
# Builds the programs into dist/: the server for every system, and Lockdown Chat for computers with Windows.
set -e
cd "$(dirname "$0")"
rm -rf dist && mkdir dist
version=$(sed -n 's/^\tversion = "\(.*\)"$/\1/p' main.go)
here=$(pwd)
trap 'rm -f "$here"/rsrc_windows_amd64.syso "$here"/rsrc_windows_arm64.syso' EXIT
b() { # os arch output [ldflags]
  CGO_ENABLED=0 GOOS=$1 GOARCH=$2 GOARM=7 go build -trimpath -ldflags "-s -w -X main.edition=${EDITION:-public} $4" -o "dist/$3" .
}
for p in chat server; do
  winres/winres.sh $p "$version" ../rsrc
  [ $p = chat ] && product=messages || product=server
  b windows amd64 lockdown-$p-windows.exe "-H windowsgui -X main.product=$product"
  b windows arm64 lockdown-$p-windows-arm.exe "-H windowsgui -X main.product=$product"
done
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
