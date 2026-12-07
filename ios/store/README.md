# App Store listing: Eyes-Free TV Remote (iPhone)

The listing text is in the `asc` metadata format: `app-info/en-US.json` (name, subtitle, privacy URL) and
`version/1.0.0/en-US.json` (description, keywords, promotional text, support URL). The word "Bluetooth" is
not in the listing: the iPhone app has no Bluetooth link (iOS does not let an app act as a Bluetooth keyboard).
Screenshots (6.9-inch, 1320 x 2868) are in `screenshots/`: the thumb menu, a swipe, pairing an LG TV (accept the
prompt), the ••• panel, Settings and the tutorial. `../scripts/screenshots.sh` makes them again against mocks on this Mac
(`DOCS=<dir>` adds the remote at rest, the menu without a pick and the setup list).

Check the text offline:

```sh
asc metadata validate --dir ios/store
```

## App Store Connect answers

| Field | Value |
|---|---|
| Name | Eyes-Free TV Remote (home screen: Eyes-Free TV; "TV Remote" is the name of an Apple app) |
| Bundle ID | in.weenja.tvremote |
| SKU | TVREMOTE-IOS |
| Primary category | Utilities |
| Secondary category | Entertainment |
| Price | Free |
| Age rating | 4+ (no objectionable content, no web access, no user content) |
| App Privacy | Data Not Collected |
| Encryption | Exempt: only the system TLS (`ITSAppUsesNonExemptEncryption` = NO in Info.plist) |
| Copyright | 2026 Weenja |
| Devices | iPhone only, iOS 17 or newer |

## App Review notes

> The app is a remote control for an LG TV (webOS), an Android TV / Google TV box, or a Kodi box on the same
> Wi-Fi network. It connects only to the addresses that the user picks (Bonjour or typed). Without a box, you can try every
> gesture: the tutorial opens on the first launch, and ••• → Practice mode shows each gesture's name. The
> Local Network permission is used to reach the TV and the box; the microphone and speech recognition only for the Voice
> button (typing into TV search boxes).

Apple can ask for a video of the app with a real TV or box. Record one with the iPhone screen recorder and a phone
camera on the TV, and add the link to the notes.

## Steps (the user runs these: they need the Apple account)

1. Set the team: `cp ios/Signing.example.xcconfig ios/Signing.xcconfig` and fill in `TVREMOTE_TEAM_ID`.
2. Create the app record (web login, asks for the password and 2FA):

   ```sh
   asc web apps create --name "Eyes-Free TV Remote" --bundle-id in.weenja.tvremote --sku TVREMOTE-IOS --version 1.0.0 --apple-id YOUR_APPLE_ID
   ```

3. An API key for the other commands: `asc auth login --name tvremote ...` (App Store Connect → Users and Access → Integrations).
4. Push the text, then the screenshots:

   ```sh
   asc metadata push --app APP_ID --version 1.0.0 --platform IOS --dir ios/store --dry-run
   asc metadata push --app APP_ID --version 1.0.0 --platform IOS --dir ios/store
   asc screenshots upload --app APP_ID --version 1.0.0 --locale en-US --path ios/store/screenshots --device-type IPHONE_69
   ```

5. Archive and upload the build from Xcode (Product → Archive → Distribute), or with `xcodebuild archive` and
   `asc builds upload`. Then answer the questions above in App Store Connect and submit for review.

## Done for 1.0.0 (2026-12-07)

- App record: App Store ID `6844047191` (bundle ID `in.weenja.tvremote`, SKU `TVREMOTE-IOS`), created with
  `asc web apps create`. Home screen name "Eyes-Free TV": "TV Remote" is the name of Apple's own app, and App Store
  Connect refuses the build with it (ITMS-90129).
- Signing: manual, with the App Store profile "TVRemote AppStore in.weenja.tvremote" (made with
  `asc profiles create --profile-type IOS_APP_STORE --certificate J7S7676AP3`). Archive and export:

  ```sh
  cd ios && xcodegen && cd ..
  xcodebuild archive -project ios/TVRemote.xcodeproj -scheme TVRemote -configuration Release \
    -destination 'generic/platform=iOS' -archivePath ios/build/TVRemote-N.xcarchive \
    CODE_SIGN_STYLE=Manual "CODE_SIGN_IDENTITY=iPhone Distribution" \
    "PROVISIONING_PROFILE_SPECIFIER=TVRemote AppStore in.weenja.tvremote" DEVELOPMENT_TEAM=HRU337872A
  xcodebuild -exportArchive -archivePath ios/build/TVRemote-N.xcarchive -exportPath ios/build/export-N \
    -exportOptionsPlist ios/build/ExportOptions-AppStore.plist   # method app-store-connect, manual, that profile
  asc builds upload --app 6844047191 --ipa "ios/build/export-N/Eyes-Free TV.ipa" --wait
  ```

- Screenshots must have no alpha channel (`scripts/screenshots.sh` now flattens them).
- iPhone only: `TARGETED_DEVICE_FAMILY: "1"` must be in the target's settings in `project.yml`. XcodeGen gives
  app targets "1,2", which overrides the project-level value, and then App Store Connect asks for iPad 13"
  screenshots (build 2 had this; build 3 is iPhone only).
- Age rating: `datingAndRelationships` and `sharedLocation` (booleans) are not in `asc age-rating edit`. When they
  are empty, review submit fails with "unfulfilled compliance requirement" on the app info. Set them with
  `asc api PATCH /v1/ageRatingDeclarations/<id> --confirm --body '{"data":{"type":"ageRatingDeclarations","id":"<id>","attributes":{"datingAndRelationships":false,"sharedLocation":false}}}'`.
- Content rights: `asc apps update --id 6844047191 --content-rights DOES_NOT_USE_THIRD_PARTY_CONTENT`.
- Medical device declaration: `asc web apps medical-device set --app 6844047191 --declared false`.
- China mainland is off sale: it adds two China-only compliance declarations (no API for them) that block
  review submit with "unfulfilled compliance requirement", and selling there needs an ICP filing number.
  Turned off with `asc pricing availability edit --app 6844047191 --territory CHN --available false`.
- Submitted for review 2026-12-07 (build 3, submission `cf46fffa-ce9c-4358-ae4f-0d0e7bdd815b`).
- Privacy: Data Not Collected (published with `asc web privacy apply` and `publish`). Age rating: all none (4+).
