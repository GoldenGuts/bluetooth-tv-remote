# Bluetooth TV Remote

Use your Android phone as a TV remote without looking at it. The phone pairs with the TV as a Bluetooth LE keyboard, so the TV needs no Wi-Fi and no app. An LG TV can also use Wi-Fi (it can then be turned on from the phone), and an Android TV or Kodi box on the TV gets the same gestures over Wi-Fi. One app does it all.

- Swipe anywhere = arrows: one swipe = one step, with a tick. A long drag or a hold adds steps
- Tap = OK; two-finger tap or swipe in from the edge = Back
- Hold, then slide = Home / Input / Mute / Settings; lift = Play/Pause. While you hold, the choices show as large labels with icons
- Hold, then twist the wrist = seek
- A different vibration for each action; volume keys control the TV, or a soundbar through HDMI-CEC
- Text and voice typing, lock screen use, Galaxy Flip cover screen widget
- Optional: an Android TV or Kodi box over Wi-Fi, with the same gestures, typing and a touchpad (Kodi)
- Top bar: a power button (tap = on, hold = off) and a TV ↔ box switch that shows where the keys go
- The app remembers the paired TV and box and connects again by itself

## Works with

| Device | Link | Status |
|---|---|---|
| Galaxy Z Flip7 | the phone | tested |
| LG G5 TV (webOS 25) | Bluetooth LE keyboard | tested |
| LG webOS TV | Wi-Fi, LG's remote-app connection (ports 3000 and 3001) | tested with a mock, not yet on a TV |
| Ugoos AM9 Pro, Android TV | Wi-Fi, Google TV remote protocol version 1 | tested |
| Ugoos AM9 Pro, CoreELEC (Kodi) | Wi-Fi, Kodi JSON-RPC and EventServer | tested |
| Samsung soundbar, on HDMI between the box and the TV | volume and mute through HDMI-CEC | tested |
| A TV with Android TV, Google TV or Fire TV | Bluetooth LE keyboard (Settings → TV type) | not tested |
| Newer Google TV boxes | Wi-Fi, Google TV remote protocol version 2 | not tested |

The phone needs Android 13 or newer with Bluetooth LE peripheral support. The app finds the remote protocol
version of an Android TV box when it pairs.

## Android TV or Kodi box (Wi-Fi)

A box on an HDMI input of the TV gets its keys over Wi-Fi. Input and power still go to the TV.

- **Android TV, Google TV**: the Google TV remote service of the box (ports 6466 and 6467, TLS). Pair once.
- **Kodi** (for example CoreELEC): Kodi's JSON-RPC (port 9090) and EventServer (UDP 9777). No pairing.
  Touchpad mode moves Kodi's mouse pointer. If Kodi does not answer, turn on Settings → Services → Control →
  Allow remote control from applications on other systems.

A dual-boot box (Android TV and CoreELEC) keeps one address, and the remote follows the system that runs.

1. The setup, or Settings → Box: the app searches the Wi-Fi and finds the box. For Android TV, type the code that
   the box shows. A fixed IP address in the router keeps the box at the same address.
2. Switch with the TV ↔ box chip at the top of the remote, ••• → Send keys to, or put "TV ↔ box" on a thumb-menu slot.

Volume and mute go to the TV, or to the box when the TV link is down (Settings → Volume and mute go to). The box
changes the volume of the TV or the soundbar only with HDMI-CEC; without it, the box turns its own output down.

## Install

Install **Bluetooth TV Remote**. On first start it asks which TV and which box you have, and shows only
their steps, each with a check mark when it works. Then a short tutorial (5 gestures).

- **LG TVs**: Wi-Fi (recommended) or Bluetooth.
  - Wi-Fi: the app finds the TV on the network; the TV asks once to allow the phone. Updates of the app never
    break this pairing, and the power button can turn the TV on (turn on "Turn on via Wi-Fi" in the TV settings).
  - Bluetooth: works without Wi-Fi. The app shows where the TV pairs (Settings → All Settings → General →
    External Devices → Connect Bluetooth Controller) and a check mark with the TV's name when it is paired.
- **Other TVs with Bluetooth keyboards**: Bluetooth, the same way.
- **Android TV or Google TV sets**: Wi-Fi, like a box. All keys go there, power and input too.
- **Android TV and Kodi boxes**: Wi-Fi. The setup searches the phone's network for the box (ports 6466 and
  9090), so no address to type. Android TV shows a code to type; Kodi needs none.

The app remembers each paired TV and box and connects again by itself. Settings → TV and ••• → Bluetooth link
show the paired TV with Pair again and Forget.

Run the setup again: ••• → Set up again, or Settings → TV → Set up again. ••• → All gestures has the full tutorial.

To save battery, the phone advertises (so the TV can find it and connect) only while the remote or the pairing
screen is open (up to a minute; a key starts a new minute), or for a minute after a key from a shortcut. It stops
as soon as the TV connects; the link itself stays.

### Bluetooth pairing and app updates

The TV pairs with a Bluetooth keyboard and remembers where its keys are (the GATT attribute handles). When the
app restarts, for example after an update, Android can give that keyboard new handles. Some TVs (tested: LG
webOS) do not look again, so the keys stop working. The app sees this ("pairing is stale") and the Bluetooth
link screen walks you through pairing again: remove the phone on the TV, then connect again. An LG TV on Wi-Fi
has no such problem.

Up to version 1.2 a second app, Remote Core, held the Bluetooth link. From 1.3 the remote holds it itself. If
Remote Core is still installed, the app asks you to uninstall it (two Bluetooth keyboards on one phone confuse
the TV); then pair the TV once more.

## Build

Needs the Android SDK (platform 36, build-tools 36.1.0) and a JDK. No Gradle.

```sh
./build.sh remote          # remote/remote.apk
./build.sh remote install  # also installs with adb
./build.sh remote aab      # Play bundle (see build.sh for the signing variables)
remote/test/run.sh         # gesture engine tests
```

## iPhone

`ios/` holds the iPhone app, **Eyes-Free TV Remote** (home screen: Eyes-Free TV; "TV Remote" is the name of an Apple app). It has no Bluetooth link: iOS does
not let an app act as a Bluetooth keyboard. It controls the TV and the box over Wi-Fi instead:

- **LG TV (webOS)**: the TV's own remote-app API (the one LG's ThinQ app uses): a WebSocket on port 3000, or
  3001 with TLS on newer firmware. The TV asks once to allow the iPhone. Buttons, volume, inputs, power off,
  typing and a mouse pointer. Power on is Wake-on-LAN: turn on "Turn on via Wi-Fi" in the TV settings.
- **Android TV or Kodi box**: the same protocols as the Android app.
- **Both**: like the Android app. Keys go to the box or the TV (••• → Send keys to, or "TV ↔ box" on a
  thumb-menu slot), input and power go to the TV, and Settings → Volume and mute go to picks the volume target.

Same as on Android: the gesture engine (a Swift port, with the same tests), the thumb menu, the knob, the
vibrations (Core Haptics), typing and voice, the touchpad, the tutorial, the cheat sheet and all settings.

Different on the iPhone:

- The app finds the TV and boxes on the Wi-Fi (Bonjour; an LG TV shows up through AirPlay). Typing an address
  works too: the app finds out whether an LG TV or a box answers there.
- Volume: ••• → Volume, a thumb-menu slot, or the knob. An app cannot take the iPhone volume buttons.
- No lock screen use, no cover screen widget.
- Wake-on-LAN goes to the TV's address (and its subnet). Without Apple's multicast entitlement iOS may block the
  subnet broadcast; the direct packet still reaches a TV in standby.

Build (Xcode 26 or newer and XcodeGen; no signing needed for the simulator):

```sh
cd ios && xcodegen
xcodebuild test -project ios/TVRemote.xcodeproj -scheme TVRemote -destination 'platform=iOS Simulator,name=iPhone 17'
ios/scripts/test-link.sh       # pairing and link against mocks: Android TV v2, v1, Kodi, LG webOS
ios/scripts/screenshots.sh     # App Store screenshots
```

For an iPhone or the App Store: copy `ios/Signing.example.xcconfig` to `ios/Signing.xcconfig` and set the team.
The listing and the release steps are in `ios/store/`.

## Support

The app is free and has no ads. If it helps you: [sponsor on GitHub](https://github.com/sponsors/GoldenGuts).

## License

GPL-3.0
