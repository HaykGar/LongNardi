# Golden fixtures

Recorded **Games** with the outputs the iOS app computed for them before the game
logic moved into the shared C++ engine (ADR-0004). The engine, the Swift wrapper
and the Kotlin/JNI wrapper must all reproduce these numbers, so any drift between
the apps fails a test.

Every `*.json` file here is one Game. Plain JSON, one turn / point per line.

| Reader | What it checks today |
|---|---|
| `DecisionEngine/tests/native/test_golden_native.cpp` (run by `native_test.sh`) | moves replay to the recorded boards through the C API; ADR-0002 string matches the turns; evals, blunders, pip counts within tolerance; set covers a pass, a forced turn, a mars, bot and pass & play games; the engine's game record (`nardi_record_*`) of the game played continuously holds every turn's boards, mover, dice and moves and serializes to `adr0002` byte for byte, and `nardi_record_rebuild` from `adr0002` reproduces the same boards and result and round-trips; the engine review (`nardi_review_*`), from the record and from explicit turns, step-wise and blocking, reproduces every point's eval, blunder / best / played, pips and caption, the biggest blunder and dice / boards from each point, and a cancel mid-compute stops promptly; `nardi_move_caption` gives each turn's caption |
| `ios/NardiTests/GoldenFixtureTests.swift` | ADR-0002 string round-trips byte-for-byte through the uploader's `RecordedTurn`; an uploaded row's `turns` are the `adr0002` bytes |
| `DecisionEngine/tests/native/swift/main.swift` (run by `swift_test.sh`) | the app's Swift wrapper (`GameRecord.swift`) rebuilds each game and reads back its turns and `adr0002` unchanged; `GameReviewEngine.swift` reviews each game and reads back the fixture's points, captions, pips and biggest blunder |
| `android/.../GameRecordJvmTest.kt` (JVM, host-built libnardi) | the JNI wrapper rebuilds each game and reads back its turns and `adr0002` unchanged; `GameReviewJvmTest` reads back each review unchanged and cancels a compute from another thread |

## Format (schema 1)

| Field | Meaning |
|---|---|
| `name`, `description` | the fixture |
| `opponent_kind` | `bot_easy` / `bot_medium` / `bot_hard` / `local_human` (the upload column's values) |
| `user_first` | seat 1 (the device's player) took the first turn and plays White |
| `first_side` | colour of turn 0 — always `"white"` (White moves first from the opening position) |
| `review_side` | reviewed colour: the user vs a bot, White in pass & play |
| `winner`, `mars` | how the Game ended (oin / mars), by bearing off |
| `eval_tolerance` | absolute tolerance for every float below (`eval`, `blunder`, `best`, `played`, `biggest_blunder.delta`) |
| `adr0002` | the turns in canonical ADR-0002 form: `[RecordedTurn]` encoded with sorted keys, i.e. `[{"d":[6,5],"m":[[0,0],[6,1]]},…]`. The current uploader encodes the same values but with no fixed key order (even between turns of one game); the `jsonb` column doesn't care. The engine's serializer must emit this canonical form byte for byte. |
| `turns[k]` | `side` (mover), `d` dice (larger first), `m` moves `[start, die_idx]` (start = row*12+col), `options` (legal whole-turn options: 0 = pass, 1 = forced), `pre` / `post` boards (24 cells, +White / −Black) |
| `points[i]` | review point: 0 = start, i = after turn i. `eval` (expected score in [−2, +2], reviewed side's frame; ±1/±2 exactly at the end), `blunder` / `best` / `played` (non-null only for the reviewed side's non-forced turns; vzg0 lookahead values), `pips` `[white, black]`, `caption` (the move text the review shows, mover's point numbers) |
| `biggest_blunder` | `{point, delta}`: the point with the largest `blunder` (first on ties), or null. The engine computes it (`nardi_review_biggest_blunder`); the iOS review screen doesn't mark it yet. |
| `counterfactual` | "computer in your seat": `reviewed_won`, `mars`, `finished` |

Evals come from `res2.nardiw`, blunders and the counterfactual from `vzg0.nardiw`
(the blobs the app ships). Tolerance covers float summation-order differences
only: the C API path reproduces them to well under it.

## Regenerating

```sh
shared/fixtures/golden/regenerate.sh --recompute  # same games, recompute every expected output
shared/fixtures/golden/regenerate.sh --record     # self-play new games (different each run)
```

It builds the Debug app, boots a throwaway simulator, runs the
`--golden-fixtures` dev hook (`ios/Nardi/Sources/GoldenFixtures.swift`) and copies
the files back. The outputs come from the app's own `GameReview` (since ticket 04 a
wrapper over the engine review, so regenerating no longer proves the port) and
`CounterfactualRunner` and the uploader's turn encoding. The specs (which bot,
which seat, what each game must contain) are in `GoldenFixtures.specs`. While
recording, the user's seat is played by an engine strategy (random, heuristic
or greedy) so the reviews contain real blunders.

Both modes overwrite the expected outputs, and with no flag the script refuses.
Recompute the outputs only on purpose (retrained nets, a deliberate review
change): after ticket 04 a recompute validates the engine against itself. Once the engine owns review, these files are the baseline it must
match. Don't regenerate them to make a failing engine test pass.
