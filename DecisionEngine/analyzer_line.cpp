#include "analyzer_line.h"

#include <algorithm>
#include <stdexcept>
#include <utility>

namespace nardi_py
{

namespace
{

// Checkers each colour still has on the board: {white, black}.
std::array<int, 2> on_board(const Nardi::BoardConfig& b)
{
    std::array<int, 2> n{0, 0};
    for(const auto& row : b)
        for(const int8_t v : row)
        {
            if(v > 0) n[0] += v;
            if(v < 0) n[1] -= v;
        }
    return n;
}

} // namespace

AnalyzerLine::AnalyzerLine(NardiEngine& engine) : _engine(engine) {}

Nardi::BoardConfig AnalyzerLine::board() const
{
    return _engine.board_features().raw_data;
}

void AnalyzerLine::start(const Nardi::BoardConfig& board, bool side, bool anchor)
{
    _engine.set_position(board, side);
    _anchor = anchor;
    _turn_start.reset();
    _history.clear();
    _dice = {0, 0};
    _dice_applied = false;
    _no_legal_moves = false;
    _rel_turn = 0;
    _use_game_dice = false;
    _script_dice.clear();
    _script_boards.clear();
}

void AnalyzerLine::set_game_script(std::vector<std::array<int, 2>> dice,
                                   std::vector<Nardi::BoardConfig> boards)
{
    _script_dice = std::move(dice);
    _script_boards = std::move(boards);
    _use_game_dice = has_game_dice();
}

void AnalyzerLine::set_use_game_dice(bool on)
{
    if(!has_game_dice())
        throw std::runtime_error("no game dice to follow");
    if(moved_this_turn())
        throw std::runtime_error("dice are fixed once a checker has moved");
    _use_game_dice = on;
}

int AnalyzerLine::set_dice(int d1, int d2)
{
    if(moved_this_turn())
        throw std::runtime_error("dice are fixed once a checker has moved; undo first");
    if(_engine.is_terminal())
        throw std::runtime_error("position is terminal");
    if(_use_game_dice)
    {
        if(_rel_turn >= static_cast<int>(_script_dice.size()))
            return SCRIPT_EXHAUSTED;
        d1 = _script_dice[static_cast<size_t>(_rel_turn)][0];
        d2 = _script_dice[static_cast<size_t>(_rel_turn)][1];
    }
    if(d1 < 1 || d1 > 6 || d2 < 1 || d2 > 6)
        throw std::runtime_error("dice must be 1..6");

    Turn ts;
    ts.pre = _turn_start ? _turn_start->pre : board();
    ts.side = side();
    ts.dice = {d1, d2};
    _turn_start = ts;

    const int n = static_cast<int>(_engine.set_and_enumerate(d1, d2).size());
    _engine.refresh_forced();
    _dice = {d1, d2};
    _dice_applied = true;
    _no_legal_moves = (n == 0);
    return n;
}

bool AnalyzerLine::moved_this_turn() const
{
    // A sub-move always moves a checker forward, so the board differs from the
    // turn's start exactly when something has been played and not undone.
    return _turn_start && board() != _turn_start->pre;
}

bool AnalyzerLine::can_confirm() const
{
    return moved_this_turn() && _engine.turn_is_complete();
}

void AnalyzerLine::require_turn_start(const char* what) const
{
    if(!_dice_applied || !_turn_start)
        throw std::runtime_error(std::string(what) + ": roll the dice first");
}

void AnalyzerLine::close_turn(bool moved, const Nardi::BoardConfig& post)
{
    Turn t = *_turn_start;
    t.post = post;
    t.moved = moved;
    _history.push_back(t);
    _turn_start.reset();
    _dice_applied = false;
    _no_legal_moves = false;
    ++_rel_turn;
}

void AnalyzerLine::confirm()
{
    if(!can_confirm())
        throw std::runtime_error("confirm: the turn is not complete");
    const auto post = board();
    _engine.confirm_turn();
    close_turn(true, post);
}

void AnalyzerLine::pass()
{
    require_turn_start("pass");
    if(!_no_legal_moves)
        throw std::runtime_error("pass: this roll has a legal move");
    const auto b = board();
    const bool next = !side();
    _engine.set_position(b, next);
    close_turn(false, b);
}

void AnalyzerLine::play_board(const Nardi::BoardConfig& end)
{
    require_turn_start("play_board");
    if(moved_this_turn())
        throw std::runtime_error("play_board: a checker has already moved; undo first");
    const auto options = _engine.current_options();
    for(size_t i = 0; i < options.size(); ++i)
        if(options[i].raw_data == end)
        {
            _engine.apply_human_move(static_cast<int>(i));   // applies + confirms, records sub-moves
            close_turn(true, end);
            return;
        }
    throw std::runtime_error("play_board: no legal move reaches that board");
}

AnalyzerLine::Undo AnalyzerLine::undo()
{
    if(moved_this_turn())
    {
        if(_engine.is_terminal())
        {
            // A game-ending sub-move closed the game in the controller, which can't
            // peel it back: return to the turn start and re-apply the same roll.
            const Turn ts = *_turn_start;
            _engine.set_position(ts.pre, ts.side);
            _engine.set_and_enumerate(ts.dice[0], ts.dice[1]);
            _engine.refresh_forced();
            _dice = ts.dice;
            _dice_applied = true;
            return Undo::SubMove;
        }
        _engine.human_undo();
        return Undo::SubMove;
    }
    if(_history.empty())
        return Undo::Nothing;
    const Turn t = _history.back();
    _history.pop_back();
    _engine.set_position(t.pre, t.side);
    _turn_start.reset();
    _dice = t.dice;                  // that turn's own roll, for the caller to re-apply
    _dice_applied = false;
    _no_legal_moves = false;
    _rel_turn = std::max(0, _rel_turn - 1);
    return Undo::Turn;
}

bool AnalyzerLine::on_game_line() const
{
    return has_game_dice() && _rel_turn < static_cast<int>(_script_boards.size())
        && board() == _script_boards[static_cast<size_t>(_rel_turn)];
}

bool AnalyzerLine::can_follow_game() const
{
    return !moved_this_turn() && !_engine.is_terminal()
        && _rel_turn + 1 < static_cast<int>(_script_boards.size())
        && _rel_turn < static_cast<int>(_script_dice.size()) && on_game_line();
}

AnalyzerLine::Follow AnalyzerLine::follow_game()
{
    if(!can_follow_game())
        throw std::runtime_error("follow_game: not on the game line");
    const auto& roll = _script_dice[static_cast<size_t>(_rel_turn)];
    const auto& target = _script_boards[static_cast<size_t>(_rel_turn) + 1];
    const auto cur = board();

    Turn ts;
    ts.pre = cur;
    ts.side = side();
    ts.dice = roll;
    _turn_start = ts;
    _dice = roll;

    if(target == cur)   // the game's turn here was a pass
    {
        _engine.set_position(cur, !side());
        close_turn(false, cur);
        return Follow::Passed;
    }
    _engine.set_and_enumerate(roll[0], roll[1]);
    _engine.refresh_forced();
    _dice_applied = true;
    play_board(target);
    return Follow::Turn;
}

float AnalyzerLine::value_of(NardiEngine& eval_engine, const Nardi::BoardConfig& b, bool side) const
{
    const auto left = on_board(b);
    if(left[0] == 0 || left[1] == 0)
    {
        // Terminal: the winner has borne everything off; mars iff the loser has
        // borne none off (all 15 still on the board).
        const bool winner = (left[0] == 0) ? Nardi::white : Nardi::black;
        const float margin = (left[!winner] == Nardi::PIECES_PER_PLAYER) ? 2.f : 1.f;
        return winner == _anchor ? margin : -margin;
    }
    eval_engine.set_position(b, side);
    const float v = eval_engine.evaluate_position();
    return side == _anchor ? v : -v;
}

float AnalyzerLine::eval(NardiEngine& eval_engine) const
{
    return value_of(eval_engine, board(), side());
}

float AnalyzerLine::child_eval(NardiEngine& eval_engine, int idx) const
{
    if(!_dice_applied)
        throw std::runtime_error("child_eval: roll the dice first");
    const auto options = _engine.current_options();
    if(idx < 0 || static_cast<size_t>(idx) >= options.size())
        throw std::runtime_error("child_eval: index out of range");
    return value_of(eval_engine, options[static_cast<size_t>(idx)].raw_data, !side());
}

} // namespace nardi_py
