# 4. Native app shells over a shared C engine

**Status:** Accepted (2026-10-22)

## Context
The iOS app is a SwiftUI shell over the C++ engine, reached through the plain-C API (`nardi_c_api.h`). We now want an Android app with full iOS parity. About a third of the iOS app's Swift is game logic: the per-turn game record, the review computation (evals, best-vs-played blunders) and the analyzer's undo across confirmed turns. A second app would have to duplicate that logic, and the two copies could drift apart.

## Decision
Each platform gets a native UI shell over the same engine, and all game logic lives in C++.

- **Android:** Kotlin + Jetpack Compose. The NDK builds the same pybind-free, SFML-free C++ subset that iOS compiles, through CMake. JNI is a thin 1:1 mirror of `nardi_c_api.h` with no logic in it. One Kotlin `NardiEngine` owns the handle, and all its calls run on one dedicated engine thread.
- **Before porting, move the shared logic into C++ and the C API:** the game record (pre-board, side, dice and post-board for each turn), its serialization to the ADR-0002 moves format, the review computation, and the analyzer's line with undo. The iOS app is moved onto these APIs first.
- **Each shell keeps only what's specific to its platform:** rendering, animation timing, input, persistence of saved games, the upload transport, and sign-in.
- **Golden fixtures** (recorded games with their expected evals, blunders and serialization) are checked in the C++ tests and smoke-tested through both the Swift and JNI wrappers in CI, so the apps can't silently disagree.
- Models (`.nardiw`) and board art live in one shared asset location that both builds read.

## Alternatives
- **Skip (SwiftUI transpiled to Compose):** one UI codebase, but the custom Canvas board, the animations and the Supabase client are the parts most likely to break in translation, and it adds a third-party toolchain to the critical path.
- **Rewrite both apps in Flutter, KMP or Compose Multiplatform:** one UI, but it throws away a working, verified iOS app, and the engine still needs FFI on every platform.
- **Port the Swift logic to Kotlin as it is:** fastest start, but two implementations of review and analysis would drift, and the game server (ADR-0003) would need a third.

## Consequences
- Every UI feature is built twice. The design is shared (the board, theme tokens and layout), and layouts adapt to Android screen sizes.
- Phase 0 is iOS refactoring with no user-visible change. It has to keep the iOS tests green.
- The C API grows (game record, review, analyzer line), which also gives the ADR-0003 server what it needs to replay and validate games.
- New code uses glossary terms (**Game**, not "match"). The legacy iOS names are renamed separately.
