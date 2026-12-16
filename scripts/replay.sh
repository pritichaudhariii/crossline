#!/usr/bin/env bash
# Runs one replay. Needs a built project (./mvnw package) and an empty Postgres database it may wipe.
#   scripts/replay.sh --tape=day.tape --matcher=sorted --out=results/sorted.json [--speed=10 ...]
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
exec java -Xms4g -Xmx4g -cp "$here/bench/target/classes:$here/bench/target/lib/*" dev.crossline.bench.BenchMain "$@"
