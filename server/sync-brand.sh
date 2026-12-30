#!/bin/sh
# Copies the brand files that the pages use. Usage: ./sync-brand.sh /path/to/brand
set -e
cd "$(dirname "$0")"
mkdir -p web/brand/tokens web/brand/fonts web/brand/logo web/brand/sky
cp "$1/tokens/tokens.css" web/brand/tokens/
cp "$1"/fonts/*.woff2 "$1"/fonts/OFL-*.txt web/brand/fonts/
cp "$1/logo/svg/latin-compact-on-dark.svg" "$1/logo/svg/latin-compact-on-light.svg" web/brand/logo/
cp "$1/web/favicon.svg" web/brand/
cp "$1/sky/stars-tile.svg" web/brand/sky/
