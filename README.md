# IRC Fiber for Android

Native Android client for IRC Fiber. Sign in and use your IRC networks,
channels, and conversations with a cloud bouncer that stays joined while the
phone is offline.

Get the app at <https://ircfiber.com/downloads>. Support:
<https://ircfiber.com/support>.

## Requirements

- JDK 21 (CI uses Temurin 21).
- Android SDK with `platforms;android-37.2` and `build-tools;36.0.0`.
  The project compiles against Android API 37.2 with `minSdk = 26` and `targetSdk = 36`.
- No Gradle install needed; use the wrapper (`gradle-9.6.0`).

## Build and test

Same build and unit tests as CI (`.github/workflows/android.yml`):

```sh
./gradlew --no-daemon :app:assembleDebug :app:testDebugUnitTest
```

UI tests run through TestLab on Gradle-managed emulators
(`tools/testlab`, results in `build/testlab/runs/latest/`):

```sh
make uitest-smoke     # small smoke tier
make uitest           # full tier
make uitest-failed    # rerun only the last run's failures
make uitest-only ONLY='LoginSessionsLayoutTest'  # one class (regex over Class#method)
```

`connected*AndroidTest` tasks install on every attached device, so set
`ANDROID_SERIAL` to one device from `adb devices` first.

## Configuration

The app talks to `https://ircfiber.com` by default. Override it per build:

```sh
./gradlew :app:assembleDebug -Pfiberirc.apiBaseUrl=https://staging.example
```

Release builds send crash reports to our Bugsink: what failed, where, and on
which versions, never messages or account details. Debug builds send none, and
`-Pfiberirc.sentryDsn=` turns them off for a release build too.

A copy installed from the website's APK updates itself from the GitHub releases
of `ircfiber/pages`. A debug build can take them from a local server instead
(`-Pfiberirc.updateTestOrigin=http://10.0.2.2:8000` for an emulator); release
builds never carry that address. For a signed APK, Play bundle or both, run
`python3 -B tools/release.py apk`, `play` or `both` as described in the
[signing instructions](store/LISTING.md#app-signing). Each run reserves one
Android versionCode. The Play bundle leaves updating to Google Play.
Manual Codemagic builds sign only by default. Pushing a new `beta-*` tag at
the tip of `main` automatically publishes to Google Play internal testing only.

Push notifications stay off unless configured; pass the
`fiberirc.fcmSenderId`, `fiberirc.fcmApiKey`, `fiberirc.fcmAppId` and
`fiberirc.fcmProjectId` properties to enable them.

## Layout

- `app/` — Jetpack Compose client (minSdk 26, targetSdk 36).
- `tools/testlab/` — UI test runner over Gradle-managed devices.
- `store/` — Play Store artwork and listing copy.
- `demo/` — product demo video.

## License

You can read, run and change this app under the [PolyForm Shield License 1.0.0](LICENSE.md). The license doesn't allow using it in a product that competes with IRC Fiber. To ask about anything else, [contact support](https://ircfiber.com/support).

Third-party code and fonts bundled with the app keep their own licenses.
