#pragma once

#include <array>
#include <atomic>
#include <optional>
#include <string>
#include <vector>

#include "nardi_engine.h"

namespace nardi_py
{

// Move caption: the text describing one turn's checker moves, in point numbers
// 1..24 along the mover's path (their head point is 1): the sorted source points,
// an arrow, then the sorted destination points with "off" for each checker borne
// off, e.g. "1,12 → 5,18" or "24,24 → off,off". "—" when no checker moved.
std::string move_caption(const Nardi::BoardConfig& before, const Nardi::BoardConfig& after, bool mover_black);

// A post-game review of one Game from the reviewed side's view.
//
// Points: 0 is the start (the board before turn 0), i >= 1 the position after
// turn i-1. Each point carries the board, side to move, mover and dice of the turn
// that reached it, a caption and pip counts (all known once the turns are added),
// and, once computed, its eval and, for the reviewed side's non-forced turns, the
// blunder (best - played, >= 0) with the best and played values.
//
// Evals are expected score in [-2, +2] from the display net on a separate eval
// engine (side-to-move value pinned to the reviewed side's frame; a terminal
// position reports the exact result, +/-1 or +/-2 mars, instead). Blunders come
// from the selection net on the review's own engine (one-ply lookahead, mover
// frame = reviewed side). Both engines' positions are overwritten.
//
// Computation is step-wise (one turn per step) or blocking with a cancel flag;
// cancel() and progress() may be called from another thread while compute runs.
class GameReview
{
public:
    struct Turn
    {
        Nardi::BoardConfig pre{};
        bool side = false;               // mover: false = white
        std::array<int, 2> dice{};
        Nardi::BoardConfig post{};
        bool moved = false;              // false = pass
    };

    struct Values
    {
        std::optional<float> eval;
        std::optional<float> blunder, best, played;   // all present or all absent
    };

    struct Point
    {
        Nardi::BoardConfig board{};
        bool side_to_move = false;
        int mover = -1;                  // -1 for the start, else 0 white / 1 black
        std::array<int, 2> dice{};       // {0,0} for the start
        bool moved = true;
        std::string caption;
        std::array<int, 2> pips{};       // {white, black}
    };

    explicit GameReview(NardiEngine& engine);

    // Start an empty review of `review_side` (false = white). Clears any cancel.
    void begin(bool review_side);
    // Append the next turn. Its caption and pip counts are computed here (on the
    // review's engine, whose position is overwritten).
    void add_turn(const Turn& t);
    void add_record(const std::vector<Nardi::Game::RecordedTurn>& record);

    bool review_side() const { return _review_side; }
    int point_count() const { return static_cast<int>(_points.size()); }
    const Point& point(int i) const;
    // Values of point i; throws until that point has been computed.
    const Values& values(int i) const;

    // Compute the next point's values. Returns the number of points still to
    // compute (0 = done or cancelled).
    int step(NardiEngine& eval_engine);
    // Compute every remaining point. True when done, false when cancelled.
    bool compute(NardiEngine& eval_engine);
    void cancel() { _cancelled.store(true); }
    bool cancelled() const { return _cancelled.load(); }
    bool ready() const { return !_points.empty() && _computed == _points.size(); }
    float progress() const { return _progress.load(); }

    // The point with the largest blunder (first on ties); 0 when no turn lost
    // anything. Throws until the review is ready.
    int biggest_blunder(float* delta) const;

    // The game's rolls from point i on (turn k's roll leads out of point k) and its
    // positions from point i on (aligned: dice[k] leads boards[k] -> boards[k+1]).
    std::vector<std::array<int, 2>> dice_from(int i) const;
    std::vector<Nardi::BoardConfig> boards_from(int i) const;

private:
    void require_point(int i, const char* what) const;
    std::optional<float> static_eval(NardiEngine& eval_engine, const Nardi::BoardConfig& b, bool side) const;
    void blunder_for(const Turn& t, Values& out);
    void compute_point(NardiEngine& eval_engine, size_t i);

    NardiEngine& _engine;
    bool _review_side = false;
    std::vector<Turn> _turns;
    std::vector<Point> _points;
    std::vector<Values> _values;     // computed points, in order
    size_t _computed = 0;
    std::atomic<bool> _cancelled{false};
    std::atomic<float> _progress{0.f};
};

} // namespace nardi_py
