#pragma once

#include <string>
#include <vector>

#include "nardi_engine.h"

namespace nardi_py
{

// The ADR-0002 turn format of a Game record (docs/adr/0002): per turn, the two
// dice (larger first) and the sub-moves played as [start, die_idx] pairs, start =
// row*12 + col. The moving side is implied: turns alternate from the first side.
//
// The record itself is kept by the engine (Game::TurnRecord, appended as each
// turn is confirmed); this module turns it into ADR-0002 JSON and back.

// Canonical ADR-0002 JSON: no whitespace, keys "d" then "m", e.g.
// [{"d":[6,5],"m":[[0,0],[6,1]]},{"d":[2,2],"m":[]}]. Both apps upload exactly this.
std::string to_adr0002(const std::vector<Nardi::Game::RecordedTurn>& record);

// Replay ADR-0002 `json` (any key order, any whitespace) on `engine` from the
// opening position with `first_side` (false = white) to move, checking each roll
// and move is legal, as if the Game were played there: the engine ends at its last
// position with the full record (boards, sides) rebuilt. On malformed JSON or an
// illegal turn, resets the engine to the opening and throws std::runtime_error
// naming the turn and the problem.
void rebuild_from_adr0002(NardiEngine& engine, const std::string& json, bool first_side);

} // namespace nardi_py
