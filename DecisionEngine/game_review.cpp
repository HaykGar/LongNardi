#include "game_review.h"

#include <algorithm>
#include <limits>
#include <stdexcept>

namespace nardi_py
{

namespace
{

// Point number 1..24 of (row, col) along the mover's path: their head row first.
int point_number(int row, int col, bool black)
{
    const bool on_head_row = row == (black ? 1 : 0);
    return (on_head_row ? col : Nardi::COLS + col) + 1;
}

std::string joined(const std::vector<std::string>& parts)
{
    std::string out;
    for(size_t k = 0; k < parts.size(); ++k)
        out += (k ? "," : "") + parts[k];
    return out;
}

} // namespace

std::string move_caption(const Nardi::BoardConfig& before, const Nardi::BoardConfig& after, bool mover_black)
{
    const int s = mover_black ? -1 : 1;
    std::vector<int> srcs, dsts;
    for(int row = 0; row < Nardi::ROWS; ++row)
        for(int col = 0; col < Nardi::COLS; ++col)
        {
            const int d = (after[static_cast<size_t>(row)][static_cast<size_t>(col)]
                           - before[static_cast<size_t>(row)][static_cast<size_t>(col)]) * s;
            const int pt = point_number(row, col, mover_black);
            for(int k = 0; k < -d; ++k) srcs.push_back(pt);
            for(int k = 0; k < d; ++k) dsts.push_back(pt);
        }
    if(srcs.empty())
        return "—";   // em dash
    std::sort(srcs.begin(), srcs.end());
    std::sort(dsts.begin(), dsts.end());
    std::vector<std::string> from, to;
    for(int p : srcs) from.push_back(std::to_string(p));
    for(int p : dsts) to.push_back(std::to_string(p));
    for(size_t k = dsts.size(); k < srcs.size(); ++k) to.push_back("off");
    return joined(from) + " → " + joined(to);   // right arrow
}

GameReview::GameReview(NardiEngine& engine) : _engine(engine) {}

void GameReview::begin(bool review_side)
{
    _review_side = review_side;
    _turns.clear();
    _points.clear();
    _values.clear();
    _computed = 0;
    _cancelled.store(false);
    _progress.store(0.f);
}

void GameReview::add_turn(const Turn& t)
{
    if(t.dice[0] < 1 || t.dice[0] > 6 || t.dice[1] < 1 || t.dice[1] > 6)
        throw std::runtime_error("review turn: dice must be 1..6");
    if(_computed > 0)
        throw std::runtime_error("review turn: the review has started computing");
    auto pips_of = [this](const Nardi::BoardConfig& b, bool side) {
        _engine.set_position(b, side);
        return _engine.pip_counts();
    };
    if(_points.empty())
    {
        Point start;
        start.board = t.pre;
        start.side_to_move = t.side;
        start.caption = "Start";
        start.pips = pips_of(t.pre, t.side);
        _points.push_back(start);
    }
    Point p;
    p.board = t.post;
    p.side_to_move = !t.side;
    p.mover = t.side ? 1 : 0;
    p.dice = t.dice;
    p.moved = t.moved;
    p.caption = t.moved ? move_caption(t.pre, t.post, t.side) : "pass";
    p.pips = pips_of(t.post, !t.side);
    _turns.push_back(t);
    _points.push_back(p);
}

void GameReview::add_record(const std::vector<Nardi::Game::RecordedTurn>& record)
{
    for(const auto& r : record)
    {
        Turn t;
        t.pre = r.pre;
        t.side = r.side;
        t.dice = {r.dice[0], r.dice[1]};
        t.post = r.post;
        t.moved = !r.moves.empty();
        add_turn(t);
    }
}

void GameReview::require_point(int i, const char* what) const
{
    if(i < 0 || i >= point_count())
        throw std::runtime_error(std::string(what) + ": point index out of range");
}

const GameReview::Point& GameReview::point(int i) const
{
    require_point(i, "review point");
    return _points[static_cast<size_t>(i)];
}

const GameReview::Values& GameReview::values(int i) const
{
    require_point(i, "review values");
    if(static_cast<size_t>(i) >= _computed)
        throw std::runtime_error("review values: point not computed yet");
    return _values[static_cast<size_t>(i)];
}

std::optional<float> GameReview::static_eval(NardiEngine& eval_engine, const Nardi::BoardConfig& b,
                                             bool side) const
{
    if(!eval_engine.has_target_network())
        return std::nullopt;
    eval_engine.set_position(b, side);
    if(eval_engine.is_terminal())
    {
        // The exact result in the winner's frame; the winner has nothing left.
        int white_on = 0;
        for(const auto& row : b)
            for(const int8_t v : row)
                white_on += std::max(0, static_cast<int>(v));
        const bool winner_black = white_on != 0;
        const float margin = static_cast<float>(eval_engine.winner_result());
        return winner_black == _review_side ? margin : -margin;
    }
    const float v = eval_engine.evaluate_position();
    return side == _review_side ? v : -v;
}

void GameReview::blunder_for(const Turn& t, Values& out)
{
    if(!_engine.has_target_network())
        return;
    _engine.set_position(t.pre, t.side);
    const auto ranked = _engine.analyze_dice(t.dice[0], t.dice[1]);
    if(ranked.size() <= 1)
        return;   // forced: no real choice
    float best = -std::numeric_limits<float>::infinity();
    std::optional<float> played;
    for(const auto& [board, v] : ranked)
    {
        best = std::max(best, v);   // mover == reviewed side: already its frame
        if(board == t.post)
            played = v;
    }
    if(!played)
        return;
    out.blunder = std::max(0.f, best - *played);
    out.best = best;
    out.played = *played;
}

void GameReview::compute_point(NardiEngine& eval_engine, size_t i)
{
    Values v;
    const Point& p = _points[i];
    v.eval = static_eval(eval_engine, p.board, p.side_to_move);
    if(i > 0)
    {
        const Turn& t = _turns[i - 1];
        if(t.moved && t.side == _review_side)
            blunder_for(t, v);
    }
    _values.push_back(v);
}

int GameReview::step(NardiEngine& eval_engine)
{
    if(_points.empty())
        throw std::runtime_error("review: no turns to review");
    if(cancelled() || ready())
        return 0;
    compute_point(eval_engine, _computed);
    ++_computed;
    _progress.store(static_cast<float>(_computed) / static_cast<float>(_points.size()));
    return static_cast<int>(_points.size() - _computed);
}

bool GameReview::compute(NardiEngine& eval_engine)
{
    if(_points.empty())
        throw std::runtime_error("review: no turns to review");
    while(!cancelled() && !ready())
        step(eval_engine);
    return ready();
}

int GameReview::biggest_blunder(float* delta) const
{
    if(!ready())
        throw std::runtime_error("biggest blunder: review not computed");
    int arg = 0;
    float max_d = 0;
    for(size_t i = 0; i < _values.size(); ++i)
        if(_values[i].blunder && *_values[i].blunder > max_d)
        {
            max_d = *_values[i].blunder;
            arg = static_cast<int>(i);
        }
    if(delta)
        *delta = max_d;
    return arg;
}

std::vector<std::array<int, 2>> GameReview::dice_from(int i) const
{
    require_point(i, "dice from point");
    std::vector<std::array<int, 2>> out;
    for(size_t k = static_cast<size_t>(i); k < _turns.size(); ++k)
        out.push_back(_turns[k].dice);
    return out;
}

std::vector<Nardi::BoardConfig> GameReview::boards_from(int i) const
{
    require_point(i, "boards from point");
    std::vector<Nardi::BoardConfig> out;
    for(size_t k = static_cast<size_t>(i); k < _points.size(); ++k)
        out.push_back(_points[k].board);
    return out;
}

} // namespace nardi_py
