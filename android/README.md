# Nardi — Android app

A Kotlin + Jetpack Compose shell over the shared C++ engine (ADR-0004). The NDK
builds, through CMake, the same pybind-free, SFML-free, torch-free engine subset
that iOS compiles (`../DecisionEngine` + `../CoreEngine`). Kotlin reaches it only
through the plain-C API (`nardi_c_api.h`), via a 1:1 JNI mirror with no logic in it.

Status: tracer. One landscape screen draws the starting position read from the
engine. Play, history, review, analyzer, tutorial and upload come in later tickets.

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
- **On device:** `NardiEngineDeviceTest` runs the same assertions against the APK's
  NDK build; the fixture is packaged as a test asset.
- CI: `.github/workflows/android.yml` runs the JVM tests, `assembleDebug` and the
  release-hooks check on every push to main and every pull request.

The version comes from `../shared/version.xcconfig` (`NARDI_APP_VERSION` ->
`versionName`, `NARDI_ENGINE_VERSION` -> `BuildConfig.ENGINE_VERSION`), shared with
iOS. `versionCode` is the Android build number, bumped per release in
`app/build.gradle.kts`.

## Layout

- `app/src/main/cpp/` — `CMakeLists.txt` (engine subset + JNI) and `nardi_jni.cpp`,
  the 1:1 JNI mirror.
- `app/src/main/java/com/haykg/nardi/engine/` — `NardiNative` (the `external`
  declarations) and `NardiEngine`, the AutoCloseable wrapper that owns one handle
  and runs every call on its own single engine thread. Each concurrent consumer
  (game, review, counterfactual, analyzer) owns its own `NardiEngine`.
- `app/src/main/java/com/haykg/nardi/ui/` — `BoardMap` (engine <-> visual points, the
  180° flip, copied from iOS `BoardGeometry.swift`), `BoardCanvas` (Compose Canvas
  board mirroring iOS `BoardCanvas`), `Theme.kt` (tokens copied from iOS `Theme.swift`).
- `app/src/debug/` — dev hooks; `app/src/release/` — their no-op stub.
- `app/src/sharedTest/` — fixture model and assertions used by both test source sets.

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
adb shell am start -n com.haykg.nardi/.MainActivity --es hooks "'--dice 6 6 --flip'"
```

| Hook | Effect |
|------|--------|
| `--dice D1 D2` | Roll D1-D2 on the starting position (white to move); legal starts get the green dot |
| `--flip` | Draw from black's side (the 180° flip) |

Add a hook by extending `DevLaunch` (main) and `DevHooks.parse` (debug), with a test
in `app/src/testDebug`.
