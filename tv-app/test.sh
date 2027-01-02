#!/bin/sh
# Runs the TV's server on this computer and checks it with the same tests as server.js. Needs a JDK.
set -eu
cd "$(dirname "$0")/.."
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
javac --release 17 -d "$OUT" $(find tv-app/src/io tv-app/test -name '*.java') \
  tv-app/src/local/karaoke/tv/Json.java tv-app/src/local/karaoke/tv/Queue.java tv-app/src/local/karaoke/tv/KaraokeServer.java
KARAOKE_JAVA="$OUT" node --test --test-timeout=30000 server.test.js tv-app/test/rules.test.js tv-app/test/setup.test.js
