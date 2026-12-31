#!/bin/sh
# Prints the SHA-256 of every file inside the archives of a folder: list-programs.sh FOLDER
set -e
cd "$1"
for f in lockdown-*; do
  t=$(mktemp -d)
  case $f in
    *.zip) python3 -m zipfile -e "$f" "$t" ;;
    *.tar.gz) tar xzf "$f" -C "$t" ;;
    *) cp "$f" "$t" ;;
  esac
  (cd "$t" && find . -type f -o -type l | sort | while read -r p; do echo "$(sha256sum < "$p" | cut -d' ' -f1)  $f  ${p#./}"; done)
  rm -rf "$t"
done
