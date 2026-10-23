#pragma once

#include <array>
#include <cstdint>
#include <optional>
#include <vector>

#include "nardi_engine.h"

namespace nardi_py
{

// The "computer in your seat" counterfactual: the game replayed with the
// engine's network picking the reviewed side's moves on the game's own dice. The
// opponent keeps their real move while every position so far matched the game's
// (so an unchanged line reproduces the game); after the first deviation those
// moves never happened, so the network plays that side too.
//
// Turns are fed as the game plays them, so a live game can drive the rollout
// while it is still being played. A step plays one rollout turn; when the
// rollout needs turn k's roll before the game has played turn k it parks
// (NeedsTurn) until the next feed or close. Past the game's last turn the dice
// come from splitmix64 seeded with "nardi", so a game always reproduces the same
// line. No threads here: the shell runs steps on its own background thread.
//
// The rollout plays on `engine` (its position is overwritten), so it needs an
// engine of its own.
class Counterfactual
{
public:
    struct Turn
    {
        Nardi::BoardConfig pre{};
        bool side = false;
        std::array<int, 2> dice{};
        Nardi::BoardConfig post{};
    };

    struct Outcome
    {
        bool reviewed_won = false;
        bool mars = false;
        bool finished = false;   // reached a terminal position (false = hit the turn cap)
    };

    enum class Step { NeedsTurn, Stepped, Done };

    static constexpr int TURN_CAP = 600;   // safety net; real games are far shorter

    explicit Counterfactual(NardiEngine& engine);

    void start(bool review_side);
    void feed(const Turn& turn);   // throws once closed or cancelled; counted after an early finish
    void close();
    void cancel();                 // ignored once closed
    Step step();
    Step run();                    // step until NeedsTurn or Done

    bool done() const { return _done; }
    int turn_count() const { return static_cast<int>(_turns.size()); }
    int turns_played() const { return _t; }   // rollout turns so far (passes included)
    float progress() const { return _done ? 1.0f : _fraction; }
    const std::optional<Outcome>& outcome() const { return _outcome; }

private:
    Step finish(std::optional<Outcome> o);
    std::optional<Outcome> terminal_outcome();
    int next_die();

    NardiEngine& _engine;
    bool _review_side = false;
    std::vector<Turn> _turns;
    bool _closed = false, _cancelled = false, _done = false;
    std::optional<Outcome> _outcome;
    float _fraction = 0;

    // The rollout's own line.
    bool _begun = false;
    Nardi::BoardConfig _board{};
    bool _side = false;
    bool _on_game_line = true;
    int _t = 0;
    uint64_t _rng = 0;
};

} // namespace nardi_py
