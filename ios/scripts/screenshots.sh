#!/bin/sh
# App Store screenshots on the 6.9-inch simulator: debug build, fixed screens (TVRemote/App/Shots.swift),
# a mock LG TV and a mock Kodi box on this Mac for the "connected" state. Output: ios/store/screenshots/
# With DOCS=<dir>: also the remote at rest, the menu without a pick and the setup list, into that folder.
# Usage: ios/scripts/screenshots.sh [simulator name]   (default: iPhone 18 Pro Max)
set -e
cd "$(dirname "$0")/.."
SIM=${1:-iPhone 18 Pro Max}
OUT=store/screenshots
DIR=$(mktemp -d)
trap 'kill $MOCK $MOCK_TV 2>/dev/null || true; rm -rf "$DIR"' EXIT

# Two simulators can share a name: pick one by its id
UDID=$(xcrun simctl list devices available | grep -F "    $SIM (" | head -1 | grep -oE '[0-9A-F]{8}-([0-9A-F]{4}-){3}[0-9A-F]{12}')
[ -n "$UDID" ] || { echo "no simulator named $SIM"; exit 1; }

xcodegen generate --quiet
xcrun simctl boot "$UDID" 2>/dev/null || true
xcrun simctl bootstatus "$UDID" -b >/dev/null
xcodebuild build -project TVRemote.xcodeproj -scheme TVRemote -destination "id=$UDID" -derivedDataPath build/dd -quiet
# A clean install: the TV and the box come from the launch line (the old keys, moved into the records)
xcrun simctl uninstall "$UDID" in.weenja.tvremote 2>/dev/null || true
xcrun simctl install "$UDID" build/dd/Build/Products/Debug-iphonesimulator/TVRemote.app
xcrun simctl status_bar "$UDID" override --time 9:41 --batteryState charged --batteryLevel 100 --wifiBars 3 --cellularBars 4

mkdir -p "$DIR/kodi" "$DIR/tv"
MOCK_KODI_NAME=CoreELEC python3 scripts/mock-box.py kodi "$DIR/kodi" >/dev/null 2>&1 &
MOCK=$!
python3 scripts/mock-box.py webos "$DIR/tv" >/dev/null 2>&1 &
MOCK_TV=$!
sleep 1

mkdir -p $OUT
shot() {   # $1 output file, $2 screen, then extra launch arguments
    file=$1 screen=$2
    shift 2
    xcrun simctl terminate "$UDID" in.weenja.tvremote 2>/dev/null || true
    xcrun simctl launch "$UDID" in.weenja.tvremote -tutorialSeen YES -boxHost 127.0.0.1 -tvHost 127.0.0.1 -target 0 \
        -shot "$screen" "$@" >/dev/null
    sleep 4
    xcrun simctl io "$UDID" screenshot --type=png "$file" >/dev/null 2>&1
    echo "$file"
}
shot $OUT/1-thumb-menu.png menu -shotPick 0
shot $OUT/2-swipe.png drag
shot $OUT/4-panel.png panel
shot $OUT/5-settings.png settings
shot $OUT/6-tutorial.png tutorial -shotLesson 2
if [ -n "$DOCS" ]; then
    mkdir -p "$DOCS"
    shot "$DOCS/remote-at-rest.png" rest
    shot "$DOCS/hold-menu-open.png" menu
    shot "$DOCS/setup-paired-and-found.png" setup
fi

# Last: the prompt on the TV. This mock never accepts it, so the page waits at "Accept the prompt on the TV".
kill $MOCK_TV 2>/dev/null; wait $MOCK_TV 2>/dev/null || true
MOCK_WEBOS_ACCEPT=0 python3 scripts/mock-box.py webos "$DIR/tv" >/dev/null 2>&1 &
MOCK_TV=$!
sleep 1
shot $OUT/3-pairing.png pair
[ -n "$DOCS" ] && cp $OUT/3-pairing.png "$DOCS/pairing-accept-on-tv.png"

xcrun simctl terminate "$UDID" in.weenja.tvremote 2>/dev/null || true
xcrun simctl status_bar "$UDID" clear

# App Store Connect refuses PNGs with an alpha channel: flatten the store shots on black.
python3 - "$OUT" <<'PY' || echo "note: flatten the alpha channel of $OUT/*.png before the upload (needs Pillow)"
import glob, sys
from PIL import Image
for f in glob.glob(sys.argv[1] + "/*.png"):
    im = Image.open(f)
    if im.mode != "RGB":
        bg = Image.new("RGB", im.size, (0, 0, 0))
        bg.paste(im, mask=im.split()[-1] if im.mode in ("RGBA", "LA") else None)
        bg.save(f, optimize=True)
PY
