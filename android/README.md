# Nardi — Android app

A Kotlin + Jetpack Compose shell over the shared C++ engine (ADR-0004). The NDK
builds, through CMake, the same pybind-free, SFML-free, torch-free engine subset
that iOS compiles (`../DecisionEngine` + `../CoreEngine`). Kotlin reaches it only
through the plain-C API (`nardi_c_api.h`), via a 1:1 JNI mirror with no logic in it.

Status: play vs the bot. Home -> New Game (easy / medium / hard, first / second /
random) -> the landscape game screen, in the iOS v2 design. History, review,
analyzer, tutorial, pass & play, move animation and upload come in later tickets.

## Toolchain

JDK 17, Android SDK platform 36, build-tools 36.1.0, NDK `27.3.13750724` (pinned
by `ndkVersion` in `app/build.gradle.kts`) and CMake 3.22.1 (the SDK package).
Gradle comes from the wrapper (`./gradlew`, Gradle 8.14.3; AGP 8.11, Kotlin 2.2).

```sh
export JAVA_HOME="$HOME/Library/Java/jdk-17.0.21+9/Contents/Home"   # any JDK 17
export ANDROID_HOME="$HOME/Library/Android/sdk"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
echo "sdk.dir=$ANDROID_HOME" > android/local.properties              # gitignored
```

Packages (`sdkmanager`): `platforms;android-36`, `build-tools;36.1.0`,
`ndk;27.3.13750724`, `cmake;3.22.1`, `platform-tools`, `emulator`, and an image
such as `system-images;android-36;google_apis;arm64-v8a` for the emulator.

## Build and test

Run from `android/`:

```sh
./gradlew assembleDebug                 # APK with libnardi.so for arm64-v8a + x86_64
./gradlew testDebugUnitTest             # JVM tests, incl. the JNI smoke test (no device)
./gradlew connectedDebugAndroidTest     # the same smoke test on a running emulator/device
scripts/check_release_hooks.sh          # release APK has no dev hooks (--source-only: no build)
```

- **JNI smoke test (JVM):** `NardiEngineJvmTest`. The Gradle task
  `:app:buildHostEngine` builds libnardi for the build machine from the same
  `app/src/main/cpp/CMakeLists.txt` (needs a host C++ compiler and JDK headers),
  and the test loads it through `-Dnardi.hostLib`. It checks that the wrapper hands
  back the C API's values unchanged for `../shared/fixtures/start_position.json`,
  the file the native C-API test (`DecisionEngine/tests/native`) also checks.
- **Game flow (JVM):** `GameSessionTest` plays games vs the bots through
  `GameSession` over the host libnardi: orientation, tap / undo / confirm, a whole
  game to oin or mars, a mid-game start, and that the UI thread stays free while
  the engine thread is busy. `BoardLayoutTest` checks tap hit-testing.
- **On device:** `NardiEngineDeviceTest` runs the same assertions against the APK's
  NDK build; the fixture is packaged as a test asset.
- CI: `.github/workflows/android.yml` runs the JVM tests, `assembleDebug` and the
  release-hooks check on every push to main and every pull request.

The version comes from `../shared/version.xcconfig` (`NARDI_APP_VERSION` ->
`versionName`, `NARDI_ENGINE_VERSION` -> `BuildConfig.ENGINE_VERSION`), shared with
iOS. The engine version is also compiled into libnardi (`nardi_engine_version()`,
`NardiEngine.engineVersion()`). `versionCode` is the Android build number: bump
`nardi.versionCode` in `gradle.properties` before each Play upload (or pass
`-Pnardi.versionCode=N`); every uploaded game reports it as `build`.

## Layout

- `app/src/main/cpp/` — `CMakeLists.txt` (engine subset + JNI) and `nardi_jni.cpp`,
  the 1:1 JNI mirror.
- `app/src/main/java/com/haykg/nardi/engine/` — `NardiNative` (the `external`
  declarations) and `NardiEngine`, the AutoCloseable wrapper that owns one handle
  and runs every call on its own single engine thread. Each concurrent consumer
  (game, review, counterfactual, analyzer) owns its own `NardiEngine`.
- `app/src/main/java/com/haykg/nardi/game/` — `GameSession`, the play flow (port of
  iOS `NardiGame`): sequences engine calls, publishes `GameState` as a StateFlow.
  Every engine call suspends onto the engine thread, so bot search never blocks the UI.
- `app/src/main/java/com/haykg/nardi/ui/` — `BoardMap` (engine <-> visual points, the
  180° flip, copied from iOS `BoardGeometry.swift`), `BoardLayout` (board geometry and
  tap hit-testing), `BoardCanvas` (Compose Canvas board mirroring iOS `BoardCanvas`),
  `Components.kt` (dice, buttons, chips), `Theme.kt` (tokens copied from iOS
  `Theme.swift`), the Home / PlaySetup / Game screens and `NardiViewModel` (route,
  setup prefs, the game's engine).
- Models: `../shared/models/*.nardiw` are packaged as `assets/models/` by the
  `sharedModels` task and copied to app storage on first use (the engine reads a path).
- `app/src/debug/` — dev hooks; `app/src/release/` — their no-op stub.
- `app/src/sharedTest/` — fixture model and assertions used by both test source sets.

## Cloud upload

`upload/` mirrors the iOS uploader (see `docs/cloud-game-history-runbook.md`):
`GameUploader` queues each finished game as a `games` row in `files/GameUploads/`
(one file per game), sends it through `SupabaseTransport` (anonymous sign-in for the
Install ID, PostgREST insert, OkHttp, no SDK), retries on launch and when the network
returns, and sets refused or unreadable rows aside in `GameUploads/Rejected/`. The
`turns` sent are the engine's ADR-0002 string from the saved game, byte for byte.

- Consent: nothing is queued until the first-launch notice (`SharingConsent`, iOS
  keys) is acknowledged, and not while "Share anonymous game data" is off in Settings.
  Consent is checked when the game ends.
- Credentials: copy `supabase.example.properties` to `supabase.properties`
  (gitignored) and fill it in. Without it (or with the example values) there is no
  transport: the app builds and queues games, and never sends anything. The build
  never contacts Supabase; the JVM tests use fakes.
- Platform: every row sent carries `platform = 'android'`, `app_version` (shared) and
  `build` (`versionCode`). Until `supabase.sendPlatform=true` (set it only once the
  `games_platform` migration is applied) games stay queued, rather than landing as
  the column default `ios` or being refused.

## Emulator

```sh
emulator -avd nardi_phone -no-window -no-audio -no-boot-anim -no-snapshot-save &
adb wait-for-device
until [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ]; do sleep 2; done
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.haykg.nardi/.MainActivity
adb exec-out screencap -p > shot.png
adb emu kill
```

The activity is locked to landscape (`sensorLandscape`), so no rotation setup is
needed. To check a tablet size on the phone AVD: `adb shell wm size 2560x1600` and
`adb shell wm density 320` (undo with `wm size reset` / `wm density reset`).

## Dev launch hooks

Debug builds read hooks from one string extra, `hooks`; release builds compile them
out (the parser lives in `app/src/debug/.../DevHooks.kt`, `src/release` has a stub,
and `scripts/check_release_hooks.sh` checks the release dex).

```sh
adb shell am start -n com.haykg.nardi/.MainActivity --es hooks "'--game-mid 28'"
```

| Hook | Effect |
|------|--------|
| `--play-setup` | Open the New Game screen |
| `--game [--opponent easy\|medium\|hard] [--first first\|second\|random]` | Start a game vs the bot |
| `--game-mid N [--opponent ...]` | A self-played position N turns in, you (White) to roll (default Medium) |
| `--game-end oin\|mars` | One checker from winning: the forced bear-off ends the game on the game-over panel |
| `--pass-and-play` | With `--game` / `--game-mid`: a pass & play game (the board turns to the mover) |
| `--history` | Open the History screen |
| `--seed-history` | Add four self-played games to the saved history (combine with any screen) |
| `--reset-consent-notice` | Show the first-launch sharing notice again (another screen hook still wins) |

Finished games played from the opening (also by resignation) are saved to
`files/games.json` (`history/GameStore.kt`, one `SavedGame` per game holding the
engine's ADR-0002 record). `adb shell pm clear com.haykg.nardi` empties it.

A game in progress survives process death (route + `GameSnapshot` in saved instance
state). To check: background the app, `adb shell am kill com.haykg.nardi`, relaunch.
Saved state wins over a hook on that relaunch.

Add a hook by extending `DevLaunch` (main) and `DevHooks.parse` (debug), with a test
in `app/src/testDebug`.
