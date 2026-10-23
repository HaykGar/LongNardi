#!/usr/bin/env bash
# Build and run the standalone native C-API test in the same configuration the
# iOS static lib will use: NO pybind11 / Python AND NO SFML (NARDI_ENABLE_SFML
# left undefined, SFMLRW.cpp excluded, no -lsfml). If any engine-core header
# pulls in pybind or SFML, this fails -- exactly what we want to catch.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
DE="$(cd "$HERE/../.." && pwd)"          # DecisionEngine/
CE="$(cd "$DE/../CoreEngine" && pwd)"    # CoreEngine/
PY="${PYTHON:-$DE/venv/bin/python}"
SHARED="$(cd "$DE/../shared" && pwd)"
MODELS="${MODELS:-$SHARED/models}"   # the .nardiw blobs the apps ship
GOLDEN_BIN="${TMPDIR:-/tmp}/nardi_golden_test"
BLOB="${TMPDIR:-/tmp}/native_model.nardiw"
BIN="${TMPDIR:-/tmp}/nardi_native_test"
# The engine version, compiled in (nardi_engine_version) and checked against this file.
ENGINE_VERSION="$(sed -n 's/^NARDI_ENGINE_VERSION *= *//p' "$SHARED/version.xcconfig" | tr -d '[:space:]')"
# -mmacosx-version-min only means something to Apple clang; CI also runs this on Linux.
PLATFORM_FLAGS=()
[[ "$(uname)" == Darwin ]] && PLATFORM_FLAGS+=(-mmacosx-version-min=10.15)
CXXFLAGS=(-std=c++23 -O2 -Wall "${PLATFORM_FLAGS[@]}" -DNARDI_ENGINE_VERSION="$ENGINE_VERSION")

# NO_EXPORT=1 (CI, no torch): use the shipped shared/models/res2.nardiw, which
# scripts/make_model.sh exports from the same weights byte for byte.
if [[ "${NO_EXPORT:-0}" == 1 ]]; then
    echo "[1/5] using the shipped res2 blob (NO_EXPORT=1) ..."
    BLOB="$MODELS/res2.nardiw"
else
echo "[1/5] exporting model blob via Python ..."
cd "$DE"
"$PY" - "$BLOB" <<'PYEOF'
import sys, torch
from nardi_net import ResNardiNet, export_weights
m = ResNardiNet()
m.load_state_dict(torch.load("weights/res2.pt", map_location="cpu", weights_only=True))
m.eval()
export_weights(m, sys.argv[1])
print("   wrote", sys.argv[1])
PYEOF
fi

ENGINE_SRCS=(
    "$DE/nardi_c_api.cpp"
    "$DE/analyzer_line.cpp"
    "$DE/counterfactual.cpp"
    "$DE/game_record.cpp"
    "$DE/game_review.cpp"
    "$DE/nardi_engine.cpp"
    "$DE/nardi_infer.cpp"
    "$DE/nardi_core.cpp"
    "$DE/lookahead_batch.cpp"
    "$DE/mcts_node.cpp"
    "$DE/scenario_config.cpp"
    "$DE/target_model.cpp"
    "$CE/Auxilaries.cpp"
    "$CE/Board.cpp"
    "$CE/Controller.cpp"
    "$CE/Game.cpp"
    "$CE/Monitors.cpp"
    "$CE/ReaderWriter.cpp"
    "$CE/TerminalRW.cpp"
    "$CE/ScenarioBuilder.cpp"
)

echo "[2/5] compiling native test (no pybind / no Python / no SFML) ..."
clang++ "${CXXFLAGS[@]}" \
    -I"$DE" "$HERE/test_c_api_native.cpp" "${ENGINE_SRCS[@]}" -o "$BIN"

echo "[3/5] running ..."
"$BIN" "$BLOB" "$DE/../shared/fixtures/start_position.json" "$ENGINE_VERSION"

echo "[4/5] compiling golden-fixture test ..."
clang++ "${CXXFLAGS[@]}" \
    -I"$DE" "$HERE/test_golden_native.cpp" "${ENGINE_SRCS[@]}" -o "$GOLDEN_BIN"

echo "[5/5] checking golden fixtures (shared/fixtures/golden) ..."
"$GOLDEN_BIN" "$SHARED/fixtures/golden" "$MODELS/res2.nardiw" "$MODELS/vzg0.nardiw"
