#!/bin/sh
# Makes the name and icon that Windows shows for one of the programs: winres.sh server|chat VERSION OUTPUT-PREFIX
set -e
case $1 in
  server) name="Lockdown Server" ;;
  chat) name="Lockdown Chat" ;;
  *) exit 1 ;;
esac
cd "$(dirname "$0")"
go run github.com/tc-hib/go-winres@v0.3.3 simply --arch amd64,arm64 --icon "$1.ico" --product-name "$name" --file-description "$name" --product-version "$2" --file-version "$2.0" --copyright "Abdullah sm, GPL-3.0" --original-filename "lockdown-$1-windows.exe" --out "$3" --manifest none
