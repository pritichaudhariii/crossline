#!/usr/bin/env bash
# Builds the trade tape for one recorded day from Nasdaq's public ITCH archive. The file is streamed
# (7.9 GB compressed for the default day) and only the trades are kept.
#   scripts/get-tape.sh OUTPUT.tape
set -euo pipefail
file="${ITCH_FILE:-S120925-v50.txt.gz}"
here="$(cd "$(dirname "$0")/.." && pwd)"
curl -fsS --retry 5 "https://emi.nasdaq.com/ITCH/Nasdaq%20ITCH/$file" | gunzip |
  java -Xmx3g -cp "$here/tape/target/classes" dev.crossline.tape.ExtractTape "$1"
