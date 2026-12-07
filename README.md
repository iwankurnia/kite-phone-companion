# KiteOS Phone companion

A small Android app that helps [KiteOS](https://github.com/iwankurnia/kite-os) show a phone's apps as windows on
the computer (the `kite-phone` package, through scrcpy and adb). You don't open it yourself: KiteOS installs it
over adb when you pair a phone.

It has no internet permission and runs nothing when not in use. Only adb's shell can use it: every part asks for
`android.permission.DUMP`, which ordinary apps cannot hold.

- **App list with icons** (`CatalogProvider`). Android only tells adb the package names. The companion gives
  KiteOS each app's name and a 128 px icon:
  - `content://org.kiteos.phone.companion/catalog`: JSON `{"version", "apps": [{"package", "label", "system",
    "icon_hash"}]}`
  - `content://org.kiteos.phone.companion/icon/<package>`: PNG
- **Keep-awake screen** (`AwakeActivity`, version 2). A locked phone sleeps about 10 seconds after it is woken,
  and a sleeping phone switches every display off, so the windows on KiteOS would go black. While windows are
  open, KiteOS shows this black screen over the lock screen. It keeps the screen on and unlocks nothing; Back
  takes it away.
  - `am start -n org.kiteos.phone.companion/.AwakeActivity --ei for 300` opens it for 300 seconds.
  - The broadcast `org.kiteos.phone.companion.RENEW` (with `-p org.kiteos.phone.companion`) renews it if it is
    open.
  - The broadcast `org.kiteos.phone.companion.STOP` closes it.
  - It closes itself when its time runs out, so a computer that went away cannot leave it up.

Android 11 (API 30) or later.

## Building

```
./gradlew assembleRelease      # app/build/outputs/apk/release/app-release.apk
```

Bump `buildNumber` in `version.properties` for every APK handed out. KiteOS reinstalls the companion when the
phone has an older version than its `MIN_VERSION` (`kitephone/companion.py` in kite-os).

## Releases

Push a tag `v<marketingVersion>.<buildNumber>`, for example `v1.0.2`. The `release` workflow builds and checks
the APK and publishes it as a release. Releases are signed with the keystore in the `DEBUG_KEYSTORE_BASE64`
secret (the same key as local builds), so a phone accepts each one as an update.
