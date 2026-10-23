#include "counterfactual.h"

#include <algorithm>
#include <stdexcept>

namespace nardi_py
{

namespace
{

constexpr uint64_t SEED = 0x6E61726469ULL;   // "nardi" in ASCII

bool white_on_board(const Nardi::BoardConfig& b)
{
    for(const auto& row : b)
        for(const int8_t v : row)
            if(v > 0)
                return true;
    return false;
}

} // namespace

Counterfactual::Counterfactual(NardiEngine& engine) : _engine(engine) { start(false); }

void Counterfactual::start(bool review_side)
{
    _review_side = review_side;
    _turns.clear();
    _closed = _cancelled = _done = false;
    _outcome.reset();
    _fraction = 0;
    _begun = false;
    _board = {};
    _side = false;
    _on_game_line = true;
    _t = 0;
    _rng = SEED;
}

void Counterfactual::feed(const Turn& turn)
{
    if(_closed || _cancelled)
        throw std::runtime_error("counterfactual: feed after the game was closed or cancelled");
    _turns.push_back(turn);
}

void Counterfactual::close() { _closed = true; }

void Counterfactual::cancel()
{
    if(!_closed)
        _cancelled = true;
}

// splitmix64, one die per call.
int Counterfactual::next_die()
{
    _rng += 0x9E3779B97F4A7C15ULL;
    uint64_t z = _rng;
    z = (z ^ (z >> 30)) * 0xBF58476D1CE4E5B9ULL;
    z = (z ^ (z >> 27)) * 0x94D049BB133111EBULL;
    z ^= (z >> 31);
    return static_cast<int>(z % 6) + 1;
}

Counterfactual::Step Counterfactual::finish(std::optional<Outcome> o)
{
    _outcome = o;
    _done = true;
    return Step::Done;
}

// Winner + mars in reviewed-side terms; a non-terminal board (the turn cap) is
// an unfinished outcome.
std::optional<Counterfactual::Outcome> Counterfactual::terminal_outcome()
{
    _engine.set_position(_board, _side);
    if(!_engine.is_terminal())
        return Outcome{false, false, false};
    const bool winner_black = white_on_board(_board);   // the winner has nothing left on board
    return Outcome{winner_black == _review_side, _engine.winner_result() == 2, true};
}

Counterfactual::Step Counterfactual::step()
{
    if(_done)
        return Step::Done;
    if(_cancelled)
        return finish(std::nullopt);
    if(!_begun)
    {
        if(_turns.empty())
            return _closed ? finish(std::nullopt) : Step::NeedsTurn;
        _board = _turns[0].pre;
        _side = _turns[0].side;
        _begun = true;
    }
    if(_t >= TURN_CAP)
        return finish(terminal_outcome());

    _engine.set_position(_board, _side);
    if(_engine.is_terminal())
        return finish(terminal_outcome());
    const auto pips = _engine.pip_counts();   // 360 each at the start; 0 = won
    _fraction = std::max(_fraction, 1.0f - static_cast<float>(std::min(pips[0], pips[1])) / 360.0f);

    // Turns alternate strictly in both games (a pass is still a turn), so the
    // game's turn t is this side's and its roll applies. Park until it's played.
    const bool played = static_cast<size_t>(_t) < _turns.size();
    if(!played && !_closed)
        return Step::NeedsTurn;
    _on_game_line = _on_game_line && played && _board == _turns[static_cast<size_t>(_t)].pre;
    std::array<int, 2> dice{};
    if(played)
        dice = _turns[static_cast<size_t>(_t)].dice;
    else
    {
        dice[0] = next_die();
        dice[1] = next_die();
    }

    std::vector<std::pair<Nardi::BoardConfig, float>> options;
    try { options = _engine.analyze_dice(dice[0], dice[1]); }
    catch(const std::exception&) { options.clear(); }   // treated as no legal move
    if(options.empty())   // pass: the side switches
    {
        _side = !_side;
        ++_t;
        return Step::Stepped;
    }

    // Index 0 is the network's pick. The opponent keeps their real move while the
    // line is intact; the reviewed side always gets the best.
    int choice = 0;
    if(_side != _review_side && _on_game_line)
    {
        const auto& real = _turns[static_cast<size_t>(_t)].post;
        const auto it = std::find_if(options.begin(), options.end(),
                                     [&](const auto& o) { return o.first == real; });
        if(it != options.end())
            choice = static_cast<int>(it - options.begin());
    }
    try { _engine.apply_analyzed_move(choice); }
    catch(const std::exception&) { return finish(terminal_outcome()); }

    _board = _engine.board_features().raw_data;
    _side = !_side;
    ++_t;
    return Step::Stepped;
}

Counterfactual::Step Counterfactual::run()
{
    Step s;
    while((s = step()) == Step::Stepped) {}
    return s;
}

} // namespace nardi_py
