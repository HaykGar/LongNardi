#include "game_record.h"

#include <cctype>
#include <stdexcept>

#include "../CoreEngine/Auxilaries.h"

namespace nardi_py
{

std::string to_adr0002(const std::vector<Nardi::Game::RecordedTurn>& record)
{
    std::string out = "[";
    for(size_t t = 0; t < record.size(); ++t)
    {
        const auto& turn = record[t];
        if(t > 0)
            out += ',';
        out += "{\"d\":[" + std::to_string(turn.dice[0]) + ',' + std::to_string(turn.dice[1]) + "],\"m\":[";
        for(size_t k = 0; k < turn.moves.size(); ++k)
        {
            const auto& sd = turn.moves[k];
            if(k > 0)
                out += ',';
            out += '[' + std::to_string(sd._from.row * Nardi::COLS + sd._from.col) + ',' +
                   (sd._diceIdx ? '1' : '0') + ']';
        }
        out += "]}";
    }
    out += ']';
    return out;
}

namespace
{

// Strict reader for the ADR-0002 subset of JSON: arrays, small non-negative
// integers and objects with the keys "d" and "m".
class Adr0002Reader
{
public:
    explicit Adr0002Reader(const std::string& s) : _s(s) {}

    std::vector<Nardi::Game::RecordedTurn> turns()
    {
        std::vector<Nardi::Game::RecordedTurn> out;
        expect('[');
        if(!peek_is(']'))
            do
                out.push_back(turn(out.size()));
            while(accept(','));
        expect(']');
        skip_ws();
        if(_i != _s.size())
            fail("trailing characters after the turn list");
        return out;
    }

private:
    Nardi::Game::RecordedTurn turn(size_t idx)
    {
        _turn = idx;
        Nardi::Game::RecordedTurn t{};
        bool have_d = false, have_m = false;
        expect('{');
        do
        {
            const std::string key = string();
            expect(':');
            if(key == "d" && !have_d)
            {
                have_d = true;
                expect('[');
                t.dice[0] = integer(1, 6, "die");
                expect(',');
                t.dice[1] = integer(1, 6, "die");
                expect(']');
                if(t.dice[0] < t.dice[1])
                    fail("dice must be larger first");
            }
            else if(key == "m" && !have_m)
            {
                have_m = true;
                expect('[');
                if(!peek_is(']'))
                    do
                    {
                        expect('[');
                        const int start = integer(0, Nardi::ROWS * Nardi::COLS - 1, "start");
                        expect(',');
                        const int die = integer(0, 1, "die index");
                        expect(']');
                        t.moves.emplace_back(Nardi::Coord(start / Nardi::COLS, start % Nardi::COLS), die == 1);
                    } while(accept(','));
                expect(']');
                if(t.moves.size() > 4)
                    fail("more than 4 moves");
            }
            else
                fail("unexpected or repeated key \"" + key + "\"");
        } while(accept(','));
        expect('}');
        if(!have_d || !have_m)
            fail("a turn needs both \"d\" and \"m\"");
        _turn = SIZE_MAX;
        return t;
    }

    std::string string()
    {
        expect('"');
        std::string out;
        while(_i < _s.size() && _s[_i] != '"')
        {
            if(_s[_i] == '\\')
                fail("escapes are not part of ADR-0002");
            out += _s[_i++];
        }
        expect('"');
        return out;
    }

    int integer(int lo, int hi, const char* what)
    {
        skip_ws();
        const size_t begin = _i;
        long v = 0;
        while(_i < _s.size() && std::isdigit(static_cast<unsigned char>(_s[_i])) && _i - begin < 6)
            v = v * 10 + (_s[_i++] - '0');
        if(_i == begin)
            fail(std::string("expected a number for ") + what);
        if(v < lo || v > hi)
            fail(std::string(what) + " " + std::to_string(v) + " out of range");
        return static_cast<int>(v);
    }

    void skip_ws()
    {
        while(_i < _s.size() && std::isspace(static_cast<unsigned char>(_s[_i])))
            ++_i;
    }
    bool peek_is(char c)
    {
        skip_ws();
        return _i < _s.size() && _s[_i] == c;
    }
    bool accept(char c)
    {
        if(!peek_is(c))
            return false;
        ++_i;
        return true;
    }
    void expect(char c)
    {
        if(!accept(c))
            fail(std::string("expected '") + c + "'");
    }
    [[noreturn]] void fail(const std::string& why) const
    {
        std::string where = "ADR-0002 JSON";
        if(_turn != SIZE_MAX)
            where += " turn " + std::to_string(_turn);
        throw std::runtime_error(where + " (offset " + std::to_string(_i) + "): " + why);
    }

    const std::string& _s;
    size_t _i = 0;
    size_t _turn = SIZE_MAX;
};

void to_opening(NardiEngine& engine, bool first_side)
{
    if(first_side)
        engine.set_position(TestGlobals::start_brd, true);
    else
        engine.reset();
}

void replay_turn(NardiEngine& engine, const Nardi::Game::RecordedTurn& t)
{
    if(engine.is_terminal())
        throw std::runtime_error("the game is already over");
    const auto children = engine.set_and_enumerate(t.dice[0], t.dice[1]);
    if(children.empty())
    {
        if(!t.moves.empty())
            throw std::runtime_error("the roll has no legal move, but the turn has moves");
        engine.confirm_turn();
        return;
    }
    if(t.moves.empty())
        throw std::runtime_error("the roll has a legal move, but the turn is a pass");
    for(size_t k = 0; k < t.moves.size(); ++k)
    {
        const auto& sd = t.moves[k];
        if(engine.is_terminal() || !engine.human_select(sd._from.row, sd._from.col) ||
           !engine.human_move_die(sd._diceIdx ? 1 : 0))
            throw std::runtime_error("move " + std::to_string(k) + " is illegal");
    }
    if(engine.is_terminal())
        return;   // the game-ending sub-move finalized the turn
    if(!engine.turn_is_complete())
        throw std::runtime_error("the turn leaves a legal move unplayed");
    engine.confirm_turn();
}

} // namespace

void rebuild_from_adr0002(NardiEngine& engine, const std::string& json, bool first_side)
{
    const auto turns = [&] {
        try
        {
            return Adr0002Reader(json).turns();
        }
        catch(...)
        {
            to_opening(engine, first_side);
            throw;
        }
    }();
    to_opening(engine, first_side);
    for(size_t k = 0; k < turns.size(); ++k)
    {
        try
        {
            replay_turn(engine, turns[k]);
        }
        catch(const std::exception& e)
        {
            to_opening(engine, first_side);
            throw std::runtime_error("rebuild: turn " + std::to_string(k) + ": " + e.what());
        }
    }
}

} // namespace nardi_py
