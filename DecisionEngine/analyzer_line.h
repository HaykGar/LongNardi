#pragma once

#include <array>
#include <optional>
#include <vector>

#include "nardi_engine.h"

namespace nardi_py
{

// The analyzer's line of play over one engine: a start position, then turns
// played by hand (the engine's incremental human-move API) or as whole end
// boards, confirmed or passed, and undone a sub-move at a time or, at a turn
// start, back across confirmed turns. Each turn's start is kept as a snapshot and
// restored with set_position, because the controller's own undo cannot cross a
// confirmed turn. An optional game-dice script (a reviewed game's rolls and
// positions from the jump-in point, indexed by the relative turn) locks the dice
// and lets the line follow the game.
//
// Evals are expected score in [-2, +2] in the anchor side's frame (fixed at
// start), computed on a separate eval engine whose position is overwritten; a
// terminal board reports the exact result instead of the network's estimate.
//
// Rule breaches (rolling after a move, confirming an incomplete turn, ...) throw
// std::runtime_error, which the C API reports as an error.
class AnalyzerLine
{
public:
    // A turn played on the line: board and side before it, its dice, the board
    // after it, and whether a checker moved (false = pass).
    struct Turn
    {
        Nardi::BoardConfig pre{};
        bool side = false;
        std::array<int, 2> dice{};
        Nardi::BoardConfig post{};
        bool moved = false;
    };

    enum class Undo { Nothing, SubMove, Turn };
    enum class Follow { Turn, Passed };

    // set_dice result when the dice are locked to the script and it has run out.
    static constexpr int SCRIPT_EXHAUSTED = -2;

    explicit AnalyzerLine(NardiEngine& engine);

    void start(const Nardi::BoardConfig& board, bool side, bool anchor);
    void set_game_script(std::vector<std::array<int, 2>> dice, std::vector<Nardi::BoardConfig> boards);

    bool has_game_dice() const { return !_script_dice.empty(); }
    bool use_game_dice() const { return _use_game_dice; }
    void set_use_game_dice(bool on);

    // Roll this turn's dice ({d1,d2}, or the script's roll while locked). Returns
    // the legal option count, or SCRIPT_EXHAUSTED (nothing applied).
    int set_dice(int d1, int d2);
    std::array<int, 2> dice() const { return _dice; }
    bool dice_applied() const { return _dice_applied; }

    bool moved_this_turn() const;
    bool can_confirm() const;
    void confirm();
    void pass();
    void play_board(const Nardi::BoardConfig& end);
    Undo undo();
    bool can_undo() const { return moved_this_turn() || !_history.empty(); }

    bool side() const { return _engine.current_player(); }
    bool anchor() const { return _anchor; }
    int rel_turn() const { return _rel_turn; }

    bool on_game_line() const;
    bool can_follow_game() const;
    Follow follow_game();

    float eval(NardiEngine& eval_engine) const;
    float child_eval(NardiEngine& eval_engine, int idx) const;

    const std::vector<Turn>& turns() const { return _history; }

private:
    Nardi::BoardConfig board() const;
    // Value of `board` with `side` to move, in the anchor frame.
    float value_of(NardiEngine& eval_engine, const Nardi::BoardConfig& board, bool side) const;
    void require_turn_start(const char* what) const;
    // Log the turn that just ended (its start snapshot + the board now).
    void close_turn(bool moved, const Nardi::BoardConfig& post);

    NardiEngine& _engine;
    bool _anchor = false;
    std::optional<Turn> _turn_start;   // pre/side/dice of the current turn once rolled
    std::vector<Turn> _history;        // completed turns, oldest first
    std::array<int, 2> _dice{};
    bool _dice_applied = false;
    bool _no_legal_moves = false;
    int _rel_turn = 0;
    bool _use_game_dice = false;
    std::vector<std::array<int, 2>> _script_dice;
    std::vector<Nardi::BoardConfig> _script_boards;
};

} // namespace nardi_py
