#!/bin/sh
# Compiles the LG TV Wi-Fi link (src/.../tv, without its Android screens) with a plain JDK and runs its desktop test.
# With python3 and openssl, the link also runs against the LG webOS mock of the iPhone app
# (ios/scripts/mock-box.py webos: TLS WebSocket on 127.0.0.1:3001, Wake-on-LAN on UDP 19009). Nothing goes to a real TV.
set -e
cd "$(dirname "$0")/.."
OUT=test/out/lg
rm -rf "$OUT"
mkdir -p "$OUT"
javac -source 11 -target 11 -Xlint:-options -d "$OUT" \
    ../common/src/in/weenja/bttvremote/common/Protocol.java \
    $(find src/in/weenja/bttvremote/tv -name '*.java' ! -name 'LgSetup.java') \
    test/in/weenja/bttvremote/tv/LgLinkTest.java

MOCKDIR=""
if command -v python3 >/dev/null 2>&1 && command -v openssl >/dev/null 2>&1; then
    if nc -z -w 1 127.0.0.1 3001 >/dev/null 2>&1; then
        echo "(port 3001 is in use: the webOS mock cannot start, integration skipped)"
    else
        TMP=$(mktemp -d)
        MOCKDIR="$TMP/webos"
        python3 ../ios/scripts/mock-box.py webos "$MOCKDIR" > "$TMP/mock.out" 2>&1 &
        MOCK=$!
        # KEEP_LOG=1 remote/test/lg.sh prints what the mock TV received
        trap 'kill $MOCK 2>/dev/null; wait $MOCK 2>/dev/null || true; if [ -n "$KEEP_LOG" ]; then cat "$MOCKDIR/log.txt"; fi; rm -rf "$TMP"' EXIT
        i=0
        until nc -z -w 1 127.0.0.1 3001 >/dev/null 2>&1; do
            i=$((i + 1))
            if [ $i -gt 50 ]; then echo "the webOS mock did not start:"; cat "$TMP/mock.out"; exit 1; fi
            sleep 0.1
        done
    fi
else
    echo "(no python3 or openssl: integration against the webOS mock skipped)"
fi
java -Drepo=.. -cp "$OUT" in.weenja.bttvremote.tv.LgLinkTest $MOCKDIR
