#!/usr/bin/env bash
# Export the trained PyTorch value networks to the flat .nardiw blobs the apps
# bundle (DecisionEngine/nardi_net.export_weights). Regenerate whenever you
# retrain. They land in the shared asset location, shared/models/, which both the
# iOS and the Android build read; the names stay the same, so they overwrite in
# place and both builds pick them up. If you add a new/renamed blob, add it to the
# shared > models group in the Xcode project once.
#
# Produces three blobs in shared/models:
#   mlp.nardiw   <- weights/mlp.pt   (NardiNet / MLP)   -> Medium (greedy)
#   vzg0.nardiw  <- weights/vzg0mk2.pt  (ResNardiNet)      -> Hard (1-ply lookahead)
#                                                          + analyzer/review MOVE SELECTION
#   res2.nardiw  <- weights/res2.pt  (ResNardiNet)      -> analyzer/review DISPLAY eval
#                  (well-calibrated: ~0 at the symmetric start, near-antisymmetric,
#                   so the eval graph is smooth; vzg0 is biased and swings)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DE="$ROOT/DecisionEngine"
RES="$ROOT/shared/models"
PY="${PYTHON:-$DE/venv/bin/python}"
mkdir -p "$RES"

"$PY" - "$DE" "$RES" <<'PY'
import sys, os, torch
de, res = sys.argv[1], sys.argv[2]
sys.path.insert(0, de)
from nardi_net import NardiNet, ResNardiNet, export_weights

def export(model, pt, out):
    model.load_state_dict(torch.load(os.path.join(de, "weights", pt),
                                     map_location="cpu", weights_only=True))
    model.eval()
    export_weights(model, os.path.join(res, out))
    print("wrote", os.path.join(res, out))

# Medium = greedy over the small MLP; Hard / analysis = 1-ply lookahead over the
# Polyak-averaged ResNardiNet.
export(NardiNet(64, 16), "mlp.pt",  "mlp.nardiw")
export(ResNardiNet(),    "vzg0mk2.pt", "vzg0.nardiw")
export(ResNardiNet(),    "res2.pt", "res2.nardiw")
PY
