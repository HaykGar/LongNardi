// Standalone native driver for the plain-C API. Compiled WITHOUT pybind11 or
// Python (see native_test.sh) to prove the engine core + C API link and run
// with zero Python dependency -- the configuration the iOS static lib will use.
//
// Usage: test_c_api_native <model_blob_path> [shared/fixtures/start_position.json]

#include <cstdio>
#include <cstdlib>
#include <cctype>
#include <cstring>
#include <fstream>
#include <map>
#include <sstream>
#include <string>
#include <vector>

#include "../../nardi_c_api.h"

namespace
{

int g_failures = 0;

void check(bool cond, const char* msg)
{
    if(!cond)
    {
        std::fprintf(stderr, "FAIL: %s\n", msg);
        ++g_failures;
    }
}

// --- Minimal JSON reader for the shared fixtures (objects, arrays, numbers,
// strings, true/false/null). Enough for shared/fixtures/*.json; no escapes
// beyond skipping the escaped character.
struct Json
{
    enum Kind { Null, Bool, Number, String, Array, Object } kind = Null;
    double number = 0;
    std::string text;
    std::vector<Json> items;
    std::map<std::string, Json> fields;

    const Json& operator[](const char* key) const
    {
        static const Json missing;
        auto it = fields.find(key);
        return it == fields.end() ? missing : it->second;
    }
    std::vector<int> ints() const
    {
        std::vector<int> out;
        for(const Json& j : items)
            out.push_back(static_cast<int>(j.number));
        return out;
    }
};

struct JsonParser
{
    const std::string& s;
    size_t i = 0;

    void ws() { while(i < s.size() && std::isspace(static_cast<unsigned char>(s[i]))) ++i; }
    std::string str()
    {
        std::string out;
        ++i; // opening quote
        while(i < s.size() && s[i] != '"')
        {
            if(s[i] == '\\') ++i;
            out += s[i++];
        }
        ++i; // closing quote
        return out;
    }
    Json value()
    {
        ws();
        Json j;
        if(i >= s.size()) return j;
        char c = s[i];
        if(c == '{')
        {
            j.kind = Json::Object;
            ++i; ws();
            while(i < s.size() && s[i] != '}')
            {
                std::string key = str();
                ws(); ++i; // ':'
                j.fields[key] = value();
                ws();
                if(s[i] == ',') { ++i; ws(); }
            }
            ++i;
        }
        else if(c == '[')
        {
            j.kind = Json::Array;
            ++i; ws();
            while(i < s.size() && s[i] != ']')
            {
                j.items.push_back(value());
                ws();
                if(s[i] == ',') ++i;
            }
            ++i;
        }
        else if(c == '"') { j.kind = Json::String; j.text = str(); }
        else if(s.compare(i, 4, "true") == 0) { j.kind = Json::Bool; j.number = 1; i += 4; }
        else if(s.compare(i, 5, "false") == 0) { j.kind = Json::Bool; i += 5; }
        else if(s.compare(i, 4, "null") == 0) { i += 4; }
        else
        {
            j.kind = Json::Number;
            size_t used = 0;
            j.number = std::stod(s.substr(i), &used);
            i += used;
        }
        return j;
    }
};

bool load_json(const char* path, Json& out)
{
    std::ifstream f(path);
    if(!f) return false;
    std::stringstream buf;
    buf << f.rdbuf();
    std::string text = buf.str();
    JsonParser p{text};
    out = p.value();
    return out.kind == Json::Object;
}

std::vector<int> board_vec(const signed char* b)
{
    return std::vector<int>(b, b + NARDI_BOARD_CELLS);
}

// The shared start-position fixture (shared/fixtures/start_position.json) is
// what the C API reports; the Android JNI smoke test asserts the same file.
void check_start_fixture(NardiHandle* h, const char* path)
{
    Json fx;
    if(!load_json(path, fx))
    {
        check(false, "load start_position fixture");
        return;
    }
    check(nardi_reset(h) == NARDI_OK, "fixture: reset");
    signed char board[NARDI_BOARD_CELLS];
    check(nardi_board(h, board) == NARDI_OK, "fixture: read board");
    check(board_vec(board) == fx["board"].ints(), "fixture: start board");
    check(nardi_current_player(h) == static_cast<int>(fx["side_to_move"].number), "fixture: side to move");
    int pips[2];
    check(nardi_pip_counts(h, pips) == NARDI_OK, "fixture: pip counts");
    check(std::vector<int>(pips, pips + 2) == fx["pip_counts"].ints(), "fixture: pip count values");

    const std::vector<int> start = fx["board"].ints();
    signed char start_board[NARDI_BOARD_CELLS];
    for(int k = 0; k < NARDI_BOARD_CELLS; ++k)
        start_board[k] = static_cast<signed char>(start[static_cast<size_t>(k)]);

    for(const Json& roll : fx["rolls"].items)
    {
        const std::vector<int> dice = roll["dice"].ints();
        check(nardi_set_position(h, start_board, static_cast<int>(roll["side"].number)) == NARDI_OK,
              "fixture: set_position");
        const int n = nardi_set_dice(h, dice[0], dice[1]);
        const std::vector<Json>& boards = roll["option_boards"].items;
        check(n == static_cast<int>(boards.size()), "fixture: option count");
        const std::vector<int> masks = roll["starts_mask"].ints();
        check(nardi_starts_mask(h, 0) == masks[0] && nardi_starts_mask(h, 1) == masks[1],
              "fixture: starts masks");
        for(int k = 0; k < n && k < static_cast<int>(boards.size()); ++k)
        {
            signed char opt[NARDI_BOARD_CELLS];
            check(nardi_option_board(h, k, opt) == NARDI_OK, "fixture: option board");
            check(board_vec(opt) == boards[static_cast<size_t>(k)].ints(), "fixture: option board values");
        }
    }
}

// Play one game; human side picks legal option 0. Returns winner_result or -1.
int play(NardiHandle* h, NardiStrategy white, NardiStrategy black)
{
    check(nardi_configure_players(h, white, black) == NARDI_OK, "configure_players");
    check(nardi_reset(h) == NARDI_OK, "reset");

    for(int step = 0; step < 5000; ++step)
    {
        NardiStep s = nardi_advance(h);
        if(s == NARDI_STEP_ERROR)
        {
            std::fprintf(stderr, "advance error: %s\n", nardi_last_error(h));
            return -1;
        }
        if(s == NARDI_STEP_GAME_OVER)
            return nardi_winner_result(h);
        if(s == NARDI_STEP_AWAITING_HUMAN)
        {
            int n = nardi_legal_move_count(h);
            check(n > 0, "human options available");
            check(nardi_apply_human_move(h, 0) == NARDI_OK, "apply_human_move");
        }
    }
    return -1;
}

// ---- analyzer line -------------------------------------------------------

bool same_board(const signed char* a, const signed char* b)
{
    return std::memcmp(a, b, NARDI_BOARD_CELLS) == 0;
}

void standard_start(signed char* b)
{
    std::memset(b, 0, NARDI_BOARD_CELLS);
    b[0] = 15;   // white head (row 0, col 0)
    b[12] = -15; // black head (row 1, col 0)
}

// One sub-move by hand: the lowest startable square for the first usable die.
bool hand_submove(NardiHandle* h)
{
    for(int die = 0; die < 2; ++die)
    {
        const int mask = nardi_starts_mask(h, die);
        if(mask <= 0)
            continue;
        int sq = 0;
        while(!(mask & (1 << sq)))
            ++sq;
        if(nardi_human_select(h, sq / 12, sq % 12) != NARDI_OK)
            return false;
        return nardi_human_move_die(h, die) == NARDI_OK;
    }
    return false;
}

// Play the rest of the turn by hand (sub-move by sub-move) and confirm it.
bool hand_turn(NardiHandle* h)
{
    for(int i = 0; i < 4 && nardi_line_can_confirm(h) != 1; ++i)
        if(!hand_submove(h))
            return false;
    return nardi_line_confirm(h) == NARDI_OK;
}

// Play option 0 of a roll from (board, side) on a scratch handle; write the result.
void scratch_play(const signed char* board, int side, int d1, int d2, signed char* out)
{
    NardiHandle* s = nardi_create();
    nardi_set_position(s, board, side);
    nardi_set_dice(s, d1, d2);
    nardi_apply_human_move(s, 0);
    nardi_board(s, out);
    nardi_destroy(s);
}

void test_line_undo_crosses_confirmed_turns()
{
    NardiHandle* h = nardi_create();
    signed char start[NARDI_BOARD_CELLS], b[NARDI_BOARD_CELLS], after_white[NARDI_BOARD_CELLS];
    standard_start(start);
    check(nardi_line_start(h, start, 0, 0) == NARDI_OK, "line: start");
    check(nardi_line_can_undo(h) == 0, "line: nothing to undo at start");

    check(nardi_line_set_dice(h, 6, 5) > 0, "line: white rolls 6-5");
    check(hand_submove(h), "line: white sub-move");
    check(nardi_line_moved_this_turn(h) == 1, "line: moved this turn after a sub-move");
    check(nardi_line_can_undo(h) == 1, "line: sub-move undoable");
    check(nardi_line_undo(h) == NARDI_LINE_SUBMOVE, "line: undo peels the sub-move");
    check(nardi_line_moved_this_turn(h) == 0, "line: back at the turn start");
    nardi_board(h, b);
    check(same_board(b, start), "line: sub-move undo restores the board");

    check(hand_turn(h), "line: white plays and confirms");
    check(nardi_line_side(h) == 1, "line: black to move after confirm");
    check(nardi_line_rel_turn(h) == 1, "line: relative turn 1");
    nardi_board(h, after_white);
    check(nardi_line_set_dice(h, 3, 1) > 0, "line: black rolls 3-1");
    check(hand_turn(h), "line: black plays and confirms");
    check(nardi_line_turn_count(h) == 2, "line: two turns logged");
    check(nardi_line_set_dice(h, 2, 2) > 0, "line: white rolls 2-2");

    int dice[2];
    check(nardi_line_undo(h) == NARDI_LINE_TURN, "line: undo at turn start steps back a turn");
    nardi_board(h, b);
    check(same_board(b, after_white), "line: back to black's turn start");
    check(nardi_line_side(h) == 1, "line: black to move again");
    nardi_line_dice(h, dice);
    check(dice[0] == 3 && dice[1] == 1, "line: black's own roll restored");
    check(nardi_line_dice_applied(h) == 0, "line: restored roll not yet applied");
    check(nardi_line_turn_count(h) == 1, "line: turn log follows the undo");

    check(nardi_line_undo(h) == NARDI_LINE_TURN, "line: second step back");
    nardi_board(h, b);
    check(same_board(b, start), "line: undo reaches the start position");
    check(nardi_line_side(h) == 0 && nardi_line_rel_turn(h) == 0, "line: white to move at turn 0");
    nardi_line_dice(h, dice);
    check(dice[0] == 6 && dice[1] == 5, "line: white's opening roll restored");
    check(nardi_line_can_undo(h) == 0, "line: nothing left to undo");
    check(nardi_line_undo(h) == NARDI_LINE_NOTHING, "line: undo at the start is a no-op");
    nardi_destroy(h);
}

// Bearing off the last checker ends the game at once (nothing to confirm). Undo
// still takes it back: the line is at the turn start again with the same roll.
void test_line_undo_after_a_game_ending_submove()
{
    NardiHandle* h = nardi_create();
    signed char end[NARDI_BOARD_CELLS] = {0};
    end[23] = 1;      // White's last checker, on its last point
    end[5] = -15;     // Black, none borne off
    check(nardi_line_start(h, end, 0, 0) == NARDI_OK, "end undo: start");
    check(nardi_line_set_dice(h, 6, 5) > 0, "end undo: white rolls 6-5");
    check(nardi_human_select(h, 1, 11) == NARDI_OK && nardi_human_move_die(h, 0) == NARDI_OK,
          "end undo: white bears off its last checker");
    check(nardi_is_terminal(h) == 1, "end undo: the game is over");
    check(nardi_line_can_undo(h) == 1, "end undo: undoable");
    check(nardi_line_undo(h) == NARDI_LINE_SUBMOVE, "end undo: undo peels the bear-off");
    signed char b[NARDI_BOARD_CELLS];
    nardi_board(h, b);
    check(std::memcmp(b, end, sizeof b) == 0, "end undo: the board is back");
    check(nardi_is_terminal(h) == 0, "end undo: no longer over");
    check(nardi_line_moved_this_turn(h) == 0, "end undo: at the turn start");
    check(nardi_line_side(h) == 0, "end undo: still white to move");
    int dice[2] = {0, 0};
    nardi_line_dice(h, dice);
    check(dice[0] == 6 && dice[1] == 5 && nardi_line_dice_applied(h) == 1, "end undo: the same roll, applied");
    check(nardi_starts_mask(h, 0) != 0, "end undo: the bear-off can be played again");
    check(nardi_line_undo(h) == NARDI_LINE_NOTHING, "end undo: nothing more to undo");
    nardi_destroy(h);
}

// nardi_dests_mask for `sq` with White on roll at `board`.
int dests(NardiHandle* h, const signed char* board, int d1, int d2, int sq)
{
    nardi_set_position(h, board, 0);
    nardi_set_dice(h, d1, d2);
    return nardi_dests_mask(h, sq / 12, sq % 12);
}

// Independent check of nardi_dests_mask: really play the checker on, hop by hop
// (undoing each), and collect where it lands.
int played_dests(NardiHandle* h, int sq)
{
    int out = 0;
    for(int die = 0; die < 2; ++die)
    {
        if(!(nardi_starts_mask(h, die) & (1 << sq)))
            continue;
        nardi_human_select(h, sq / 12, sq % 12);
        if(nardi_human_move_die(h, die) != NARDI_OK)
            continue;
        int mv[4];
        nardi_get_move(h, 0, mv);
        if(mv[2] < 0)
            out |= NARDI_DEST_OFF;
        else
        {
            const int to = mv[2] * 12 + mv[3];
            out |= (1 << to) | played_dests(h, to);
        }
        nardi_human_undo(h);
    }
    return out;
}

// Move `sq` to each point in `mask` in turn: exactly that checker lands exactly there,
// by a connected run of sub-moves, and undoing them restores the board.
void check_move_to(NardiHandle* h, int sq, int mask)
{
    signed char before[NARDI_BOARD_CELLS], b[NARDI_BOARD_CELLS];
    nardi_board(h, before);
    const int sign = before[sq] > 0 ? 1 : -1;
    for(int dest = 0; dest <= NARDI_BOARD_CELLS; ++dest)
    {
        const bool ok = nardi_human_move_to(h, sq / 12, sq % 12, dest, 0) == NARDI_OK;
        check(ok == (((mask >> dest) & 1) != 0), "move_to: goes exactly where the preview says");
        if(!ok)
            continue;
        const int hops = nardi_move_count(h);
        int at = sq;
        for(int k = 0; k < hops; ++k)
        {
            int mv[4];
            nardi_get_move(h, k, mv);
            check(mv[0] * 12 + mv[1] == at, "move_to: each hop starts where the last ended");
            at = mv[2] < 0 ? NARDI_BOARD_CELLS : mv[2] * 12 + mv[3];
        }
        check(at == dest, "move_to: ends on the point asked for");
        signed char want[NARDI_BOARD_CELLS];
        std::memcpy(want, before, sizeof want);
        want[sq] = static_cast<signed char>(want[sq] - sign);
        if(dest < NARDI_BOARD_CELLS)
            want[dest] = static_cast<signed char>(want[dest] + sign);
        nardi_board(h, b);
        check(same_board(b, want), "move_to: only that checker moved");
        for(int k = 0; k < hops; ++k)
            nardi_human_undo(h);
        nardi_board(h, b);
        check(same_board(b, before), "move_to: undo restores the board");
    }
}

// The die played first is the caller's choice when two routes are equally short.
void test_move_to_die_choice()
{
    signed char b[NARDI_BOARD_CELLS];
    standard_start(b);
    for(int first = 0; first < 2; ++first)
    {
        NardiHandle* h = nardi_create();
        nardi_set_position(h, b, 0);
        nardi_set_dice(h, 6, 5);
        check(nardi_human_move_to(h, 0, 0, 11, first) == NARDI_OK && nardi_move_count(h) == 2,
              "move_to: both dice in one go");
        int mv[4];
        nardi_get_move(h, 0, mv);
        check(mv[3] == (first == 0 ? 6 : 5), "move_to: the preferred die goes first");
        check(nardi_turn_is_complete(h) == 1, "move_to: the turn is complete");
        nardi_destroy(h);
    }
    // One die is enough to bear off from here, so the other stays unplayed.
    std::memset(b, 0, sizeof b);
    b[23] = 2; b[5] = -15;
    NardiHandle* h = nardi_create();
    nardi_set_position(h, b, 0);
    nardi_set_dice(h, 6, 5);
    check(nardi_human_move_to(h, 1, 11, NARDI_BOARD_CELLS, 1) == NARDI_OK && nardi_move_count(h) == 1,
          "move_to: bears off with one die");
    check(nardi_can_use_die(h, 0) == 1 && nardi_can_use_die(h, 1) == 0, "move_to: with the preferred die");
    check(nardi_human_move_to(h, 1, 11, NARDI_BOARD_CELLS, 0) == NARDI_OK && nardi_is_terminal(h) == 1,
          "move_to: bearing off the last checker ends the game");
    nardi_destroy(h);
}

void test_dests_mask()
{
    NardiHandle* h = nardi_create();
    signed char b[NARDI_BOARD_CELLS];

    standard_start(b);
    check(dests(h, b, 6, 5, 0) == ((1 << 5) | (1 << 6) | (1 << 11)), "dests: either die, then both");
    check(nardi_dests_mask(h, 0, 3) == 0, "dests: an empty point goes nowhere");
    check(nardi_dests_mask(h, 1, 0) == 0, "dests: the opponent's checkers go nowhere");
    check(nardi_dests_mask(h, 7, 0) == 0, "dests: off the board is not a start");
    check(dests(h, b, 2, 2, 0) == ((1 << 2) | (1 << 4) | (1 << 6) | (1 << 8)), "dests: doubles chain four hops");

    std::memset(b, 0, sizeof b);
    b[23] = 2; b[18] = 1; b[5] = -15;
    check((dests(h, b, 6, 1, 18) & NARDI_DEST_OFF) != 0, "dests: bear-off reported");

    // Over random games, the preview matches really playing the moves, and asking
    // changes nothing.
    int compared = 0;
    for(int g = 0; g < 6; ++g)
    {
        nardi_configure_players(h, NARDI_HUMAN, NARDI_RANDOM);
        nardi_reset(h);
        for(int step = 0; step < 400; ++step)
        {
            const NardiStep s = nardi_advance(h);
            if(s == NARDI_STEP_GAME_OVER || s == NARDI_STEP_ERROR)
                break;
            if(s != NARDI_STEP_AWAITING_HUMAN)
                continue;
            signed char before[NARDI_BOARD_CELLS], after[NARDI_BOARD_CELLS];
            nardi_board(h, before);
            int preview[NARDI_BOARD_CELLS];
            const int starts = nardi_starts_mask(h, 0) | nardi_starts_mask(h, 1);
            for(int sq = 0; sq < NARDI_BOARD_CELLS; ++sq)
            {
                preview[sq] = nardi_dests_mask(h, sq / 12, sq % 12);
                check((preview[sq] != 0) == (((starts >> sq) & 1) != 0), "dests: exactly the startable points move");
            }
            nardi_board(h, after);
            check(same_board(before, after)
                  && (nardi_starts_mask(h, 0) | nardi_starts_mask(h, 1)) == starts, "dests: a query changes nothing");
            for(int sq = 0; sq < NARDI_BOARD_CELLS; ++sq)
                // A checker that ends the game can't be undone here: skip the last one.
                if(preview[sq] && nardi_board(h, after) == NARDI_OK)
                {
                    int left = 0;
                    for(signed char v : after) left += v > 0 ? v : 0;
                    if(left <= 4)
                        continue;
                    check(played_dests(h, sq) == preview[sq], "dests: preview matches playing it");
                    check_move_to(h, sq, preview[sq]);
                    ++compared;
                }
            check(nardi_apply_human_move(h, 0) == NARDI_OK, "dests: play on");
        }
    }
    check(compared > 200, "dests: enough positions compared");
    nardi_destroy(h);
}

void test_line_dice_change_until_submove()
{
    NardiHandle* h = nardi_create();
    signed char start[NARDI_BOARD_CELLS];
    standard_start(start);
    nardi_line_start(h, start, 0, 0);
    int dice[2];
    check(nardi_line_set_dice(h, 6, 5) > 0, "dice: first roll");
    check(nardi_line_set_dice(h, 2, 1) > 0, "dice: changed before moving");
    nardi_line_dice(h, dice);
    check(dice[0] == 2 && dice[1] == 1, "dice: latest roll applies");
    check(hand_submove(h), "dice: sub-move");
    check(nardi_line_set_dice(h, 4, 4) == -1, "dice: locked once a sub-move is made");
    nardi_line_dice(h, dice);
    check(dice[0] == 2 && dice[1] == 1, "dice: unchanged by the refused roll");
    nardi_line_undo(h);
    check(nardi_line_set_dice(h, 4, 4) > 0, "dice: free again after undoing the sub-move");
    check(hand_turn(h), "dice: play 4-4");
    nardi_line_undo(h);
    nardi_line_dice(h, dice);
    check(dice[0] == 4 && dice[1] == 4, "dice: turn undo restores the last roll set (4-4)");
    nardi_destroy(h);
}

void test_line_game_dice_script()
{
    NardiHandle* h = nardi_create();
    signed char boards[3 * NARDI_BOARD_CELLS], b[NARDI_BOARD_CELLS];
    const int script[4] = {6, 5, 3, 1};
    standard_start(boards);
    scratch_play(boards, 0, 6, 5, boards + NARDI_BOARD_CELLS);
    scratch_play(boards + NARDI_BOARD_CELLS, 1, 3, 1, boards + 2 * NARDI_BOARD_CELLS);

    // Opened at the game's start, eval pinned to black (the reviewed side). The
    // script has both rolls but only the first two positions, so the line can
    // follow turn 0 only and must be played by hand at turn 1.
    check(nardi_line_start(h, boards, 0, 1) == NARDI_OK, "script: start");
    check(nardi_line_has_game_dice(h) == 0, "script: none yet");
    check(nardi_line_set_game_script(h, script, 2, boards, 2) == NARDI_OK, "script: attach");
    check(nardi_line_has_game_dice(h) == 1 && nardi_line_use_game_dice(h) == 1, "script: locked by default");
    check(nardi_line_anchor(h) == 1 && nardi_line_side(h) == 0, "script: anchor black, white to move");
    check(nardi_line_on_game_line(h) == 1, "script: on the game line at the start");

    int dice[2];
    check(nardi_line_set_dice(h, 1, 1) > 0, "script: roll while locked");
    nardi_line_dice(h, dice);
    check(dice[0] == 6 && dice[1] == 5, "script: locked to the game's roll at turn 0");
    check(nardi_line_can_follow_game(h) == 1, "script: can follow the game");
    check(nardi_line_follow_game(h) == NARDI_LINE_TURN, "script: follow plays the game's move");
    check(nardi_move_count(h) > 0, "script: followed move recorded for animation");
    nardi_board(h, b);
    check(same_board(b, boards + NARDI_BOARD_CELLS), "script: board is the game's turn-1 position");
    check(nardi_line_on_game_line(h) == 1 && nardi_line_rel_turn(h) == 1, "script: still on the line");

    check(nardi_line_set_dice(h, 6, 6) > 0, "script: roll turn 1");
    nardi_line_dice(h, dice);
    check(dice[0] == 3 && dice[1] == 1, "script: locked to the game's roll at turn 1");
    check(nardi_line_can_follow_game(h) == 0, "script: no next game position to follow to");
    check(hand_turn(h), "script: play turn 1 by hand");
    check(nardi_line_rel_turn(h) == 2, "script: relative turn 2");
    check(nardi_line_on_game_line(h) == 0, "script: past the game's positions");
    check(nardi_line_set_dice(h, 2, 2) == NARDI_LINE_SCRIPT_EXHAUSTED, "script: reports exhausted");
    check(nardi_line_dice_applied(h) == 0, "script: nothing applied when exhausted");
    check(nardi_line_set_use_game_dice(h, 0) == NARDI_OK, "script: unlock");
    check(nardi_line_set_dice(h, 2, 2) > 0, "script: free dice after unlocking");
    nardi_line_dice(h, dice);
    check(dice[0] == 2 && dice[1] == 2, "script: own roll applies");

    check(nardi_line_undo(h) == NARDI_LINE_TURN, "script: step back to turn 1");
    check(nardi_line_rel_turn(h) == 1 && nardi_line_on_game_line(h) == 1, "script: back on the line at turn 1");
    check(nardi_line_set_use_game_dice(h, 1) == NARDI_OK, "script: relock");
    check(nardi_line_set_dice(h, 5, 5) > 0, "script: roll relocked");
    nardi_line_dice(h, dice);
    check(dice[0] == 3 && dice[1] == 1, "script: relocked dice follow the relative turn");
    check(hand_submove(h), "script: sub-move");
    check(nardi_line_set_use_game_dice(h, 0) != NARDI_OK, "script: lock fixed once moved");
    nardi_destroy(h);
}

void test_line_pass_and_evals(const char* blob)
{
    NardiHandle* h = nardi_create();
    NardiHandle* e = nardi_create();
    check(nardi_load_model(e, blob) == NARDI_OK, "eval: load model");

    // Frame: white to move at the standard start, pinned to black, is the
    // negation of white's side-to-move value.
    signed char start[NARDI_BOARD_CELLS];
    standard_start(start);
    float raw = 0.f, pinned = 0.f;
    nardi_set_position(e, start, 0);
    nardi_evaluate_position(e, &raw);
    nardi_line_start(h, start, 0, 1);
    check(nardi_line_eval(h, e, &pinned) == NARDI_OK, "eval: line eval");
    check(pinned == -raw, "eval: pinned to the anchor (black) frame");
    nardi_line_start(h, start, 0, 0);
    nardi_line_eval(h, e, &pinned);
    check(pinned == raw, "eval: anchor white keeps white's value");

    // Endgame: white's last checker bears off with any roll; black has all 15 on
    // the board, so it is a mars: exactly +2 for a white anchor, -2 for black.
    signed char end[NARDI_BOARD_CELLS] = {0};
    end[12 + 11] = 1;   // white's last checker on its final point (row 1, col 11)
    end[5] = -15;       // black stack outside its home
    nardi_line_start(h, end, 0, 0);
    const int n = nardi_line_set_dice(h, 6, 5);
    check(n > 0, "eval: bear-off roll has moves");
    float child = 0.f;
    check(nardi_line_child_eval(h, e, 0, &child) == NARDI_OK, "eval: child eval");
    check(child == 2.f, "eval: bearing off the last checker is a mars win (+2) for white");
    check(nardi_line_child_eval(h, e, n, &child) != NARDI_OK, "eval: child index out of range");
    check(hand_submove(h), "eval: bear off by hand");
    float v = 0.f;
    nardi_line_eval(h, e, &v);
    check(v == 2.f, "eval: terminal position reports the exact result");
    nardi_line_start(h, end, 0, 1);
    nardi_line_set_dice(h, 6, 5);
    nardi_line_child_eval(h, e, 0, &child);
    check(child == -2.f, "eval: same child is -2 for a black anchor");

    // A non-terminal child is the network's value of the child position from
    // the opponent's (side-to-move) frame, pinned to the anchor.
    signed char kid[NARDI_BOARD_CELLS];
    nardi_line_start(h, start, 0, 0);
    nardi_line_set_dice(h, 4, 2);
    nardi_option_board(h, 0, kid);
    nardi_set_position(e, kid, 1);
    nardi_evaluate_position(e, &raw);
    nardi_line_child_eval(h, e, 0, &child);
    check(child == -raw, "eval: child value in the anchor (white) frame");

    // Pass: with 6-6 black can only move its head checker or the one beside it
    // six points on, and white holds both landing points, so black has no move.
    // (Past black's first move, so the 6-6 head exception does not apply.)
    signed char blocked[NARDI_BOARD_CELLS] = {0};
    blocked[12] = -14;     // black head (row 1, col 0)
    blocked[12 + 1] = -1;  // black (row 1, col 1)
    blocked[12 + 6] = 1;   // white blockers (row 1, cols 6 and 7)
    blocked[12 + 7] = 1;
    blocked[0] = 13;       // rest of white on its head
    nardi_line_start(h, blocked, 1, 1);
    check(nardi_line_pass(h) != NARDI_OK, "pass: refused before a roll");
    check(nardi_line_set_dice(h, 6, 6) == 0, "pass: no legal move");
    check(nardi_line_can_confirm(h) == 0, "pass: nothing to confirm");
    check(nardi_line_pass(h) == NARDI_OK, "pass: passes");
    check(nardi_line_side(h) == 0 && nardi_line_rel_turn(h) == 1, "pass: white to move at turn 1");
    signed char pre[NARDI_BOARD_CELLS], post[NARDI_BOARD_CELLS];
    int side = -1, dice[2] = {0, 0}, moved = -1;
    check(nardi_line_turn_get(h, 0, pre, &side, dice, post, &moved) == NARDI_OK, "pass: logged");
    check(side == 1 && dice[0] == 6 && dice[1] == 6 && moved == 0 && same_board(pre, blocked)
              && same_board(post, blocked),
          "pass: log has black's 6-6 and no move");
    check(nardi_line_undo(h) == NARDI_LINE_TURN, "pass: undoable");
    check(nardi_line_side(h) == 1 && nardi_line_rel_turn(h) == 0, "pass: black to move again");
    nardi_destroy(e);
    nardi_destroy(h);
}

void test_line_play_board()
{
    NardiHandle* h = nardi_create();
    signed char start[NARDI_BOARD_CELLS], target[NARDI_BOARD_CELLS], b[NARDI_BOARD_CELLS];
    standard_start(start);
    scratch_play(start, 0, 4, 2, target);
    nardi_line_start(h, start, 0, 0);
    check(nardi_line_play_board(h, target) != NARDI_OK, "play_board: refused before a roll");
    nardi_line_set_dice(h, 4, 2);
    check(nardi_line_play_board(h, start) != NARDI_OK, "play_board: unreachable board refused");
    check(nardi_line_play_board(h, target) == NARDI_OK, "play_board: plays the matching option");
    check(nardi_move_count(h) > 0, "play_board: sub-moves recorded for animation");
    nardi_board(h, b);
    check(same_board(b, target) && nardi_line_side(h) == 1, "play_board: turn confirmed");
    signed char pre[NARDI_BOARD_CELLS], post[NARDI_BOARD_CELLS];
    int side = -1, dice[2] = {0, 0}, moved = -1;
    nardi_line_turn_get(h, 0, pre, &side, dice, post, &moved);
    check(nardi_line_turn_count(h) == 1 && side == 0 && dice[0] == 4 && dice[1] == 2 && moved == 1
              && same_board(pre, start) && same_board(post, target),
          "play_board: logged with pre/post boards");
    check(nardi_line_undo(h) == NARDI_LINE_TURN, "play_board: undoable");
    nardi_destroy(h);
}

} // namespace

// ---- game record ---------------------------------------------------------

std::string record_json(NardiHandle* h)
{
    const int n = nardi_record_adr0002(h, nullptr, 0);
    if(n < 0)
        return "";
    std::string s(static_cast<size_t>(n) + 1, '\0');
    nardi_record_adr0002(h, s.data(), n + 1);
    s.resize(static_cast<size_t>(n));
    return s;
}

struct RecTurn
{
    signed char pre[NARDI_BOARD_CELLS], post[NARDI_BOARD_CELLS];
    int side = -1, dice[2] = {0, 0}, moves[2 * NARDI_MAX_TURN_MOVES] = {}, n = -1;
};

bool rec_turn(NardiHandle* h, int i, RecTurn& t)
{
    return nardi_record_turn(h, i, t.pre, &t.side, t.dice, t.post, t.moves, &t.n) == NARDI_OK;
}

// A bot game driven by nardi_advance: every turn (bot moves, forced turns,
// passes) lands in the record by itself, chained board to board, and the
// serialized record rebuilds to the same boards on a fresh handle.
void test_record_bot_game()
{
    NardiHandle* h = nardi_create();
    int passes = 0, turns_seen = 0;
    for(int game = 0; game < 6; ++game)
    {
        nardi_configure_players(h, NARDI_RANDOM, NARDI_HEURISTIC);
        nardi_reset(h);
        int steps = 0;
        for(NardiStep s; (s = nardi_advance(h)) != NARDI_STEP_GAME_OVER && steps < 2000; ++steps)
        {
            check(s != NARDI_STEP_ERROR, "record: advance");
            if(s == NARDI_STEP_TURN_PASSED)
                ++passes;
        }
        const int n = nardi_record_count(h);
        check(n == steps, "record: one turn per advance step");
        check(n == nardi_turn_record_count(h), "record: same turns as the move record");
        signed char start[NARDI_BOARD_CELLS], board[NARDI_BOARD_CELLS];
        standard_start(start);
        const signed char* prev = start;
        RecTurn t[2];
        for(int i = 0; i < n; ++i)
        {
            RecTurn& cur = t[i % 2];
            check(rec_turn(h, i, cur), "record: read turn");
            check(same_board(cur.pre, prev), "record: turn starts where the last ended");
            check(cur.side == i % 2, "record: sides alternate from white");
            int d[2], m[2 * NARDI_MAX_TURN_MOVES], nm = -1;
            nardi_turn_record_get(h, i, d, m, &nm);
            check(d[0] == cur.dice[0] && d[1] == cur.dice[1] && nm == cur.n &&
                      std::memcmp(m, cur.moves, sizeof(int) * 2 * static_cast<size_t>(nm)) == 0,
                  "record: dice and moves match nardi_turn_record_get");
            if(cur.n == 0)
                check(same_board(cur.pre, cur.post), "record: a pass keeps the board");
            prev = cur.post;
        }
        nardi_board(h, board);
        check(n > 0 && same_board(prev, board), "record: last turn ends on the final board");
        turns_seen += n;

        const std::string json = record_json(h);
        NardiHandle* r = nardi_create();
        check(nardi_record_rebuild(r, json.c_str(), 0) == NARDI_OK, "record: rebuild a bot game");
        check(nardi_record_count(r) == n, "record: rebuilt turn count");
        for(int i = 0; i < n; ++i)
        {
            RecTurn a, b;
            rec_turn(h, i, a);
            rec_turn(r, i, b);
            check(same_board(a.pre, b.pre) && same_board(a.post, b.post) && a.side == b.side,
                  "record: rebuilt boards identical");
        }
        check(record_json(r) == json, "record: rebuilt JSON identical");
        nardi_destroy(r);
    }
    check(turns_seen > 0, "record: games played");
    std::printf("game record: %d bot turns (%d passes) recorded and rebuilt\n", turns_seen, passes);
    nardi_destroy(h);
}

// Human turns: sub-moves undone before the confirm never reach the record, the
// turn lands at confirm, and set_position starts a fresh record there.
void test_record_human_turns()
{
    NardiHandle* h = nardi_create();
    nardi_configure_players(h, NARDI_HUMAN, NARDI_HUMAN);
    nardi_reset(h);
    check(nardi_record_count(h) == 0, "record: empty at reset");
    check(record_json(h) == "[]", "record: empty serializes to []");
    nardi_set_dice(h, 5, 3);
    check(nardi_human_select(h, 0, 0) == NARDI_OK && nardi_human_move_die(h, 0) == NARDI_OK, "record: 5 off the head");
    check(nardi_human_undo(h) == NARDI_OK, "record: undo it");
    check(nardi_human_select(h, 0, 0) == NARDI_OK && nardi_human_move_die(h, 1) == NARDI_OK, "record: 3 off the head");
    check(nardi_human_select(h, 0, 3) == NARDI_OK && nardi_human_move_die(h, 0) == NARDI_OK, "record: then the 5");
    check(nardi_record_count(h) == 0, "record: unconfirmed turn not recorded");
    check(nardi_confirm_turn(h) == NARDI_OK, "record: confirm");
    check(record_json(h) == "[{\"d\":[5,3],\"m\":[[0,1],[3,0]]}]", "record: only the confirmed moves");

    signed char b[NARDI_BOARD_CELLS];
    standard_start(b);
    b[0] = 14;
    b[5] = 1;
    nardi_set_position(h, b, 1);
    check(nardi_record_count(h) == 0, "record: set_position starts a fresh record");
    nardi_set_dice(h, 2, 1);
    hand_submove(h);
    hand_submove(h);
    nardi_confirm_turn(h);
    RecTurn t;
    check(nardi_record_count(h) == 1 && rec_turn(h, 0, t), "record: turn after set_position");
    check(same_board(t.pre, b) && t.side == 1, "record: pre board and side from set_position");
    nardi_destroy(h);
}

void test_record_rebuild_errors()
{
    NardiHandle* h = nardi_create();
    signed char start[NARDI_BOARD_CELLS], board[NARDI_BOARD_CELLS];
    standard_start(start);

    // Whitespace and key order are free on input; output is canonical.
    check(nardi_record_rebuild(h, " [ { \"m\" : [ [0,0] , [6,1] ] , \"d\" : [6,5] } ] ", 0) == NARDI_OK,
          "rebuild: tolerant input");
    check(record_json(h) == "[{\"d\":[6,5],\"m\":[[0,0],[6,1]]}]", "rebuild: canonical output");
    check(nardi_current_player(h) == 1, "rebuild: black to move after one white turn");
    check(nardi_turn_in_progress(h) == 0, "rebuild: next turn not rolled");

    // A black-first record (first side 1).
    check(nardi_record_rebuild(h, "[{\"d\":[6,5],\"m\":[[12,0],[18,1]]}]", 1) == NARDI_OK, "rebuild: black first");
    RecTurn t;
    check(rec_turn(h, 0, t) && t.side == 1 && same_board(t.pre, start), "rebuild: black opened");
    check(nardi_record_rebuild(h, "[]", 1) == NARDI_OK && nardi_current_player(h) == 1 &&
              nardi_record_count(h) == 0,
          "rebuild: empty record, black to move");

    const char* bad[] = {
        "",                                          // not JSON
        "[{\"d\":[6,5]}]",                           // no moves key
        "[{\"d\":[3,5],\"m\":[]}]",                  // smaller die first
        "[{\"d\":[7,5],\"m\":[]}]",                  // die out of range
        "[{\"d\":[6,5],\"m\":[[0,0],[6,1]],\"x\":1}]", // unknown key
        "[{\"d\":[6,5],\"m\":[[1,0],[6,1]]}]",       // empty source point
        "[{\"d\":[6,5],\"m\":[[0,0]]}]",             // incomplete turn
        "[{\"d\":[6,5],\"m\":[]}]",                  // a pass with a legal move
        "[{\"d\":[6,5],\"m\":[[0,0],[6,1]]}] x",     // trailing junk
    };
    for(const char* json : bad)
    {
        nardi_record_rebuild(h, "[{\"d\":[2,1],\"m\":[[0,0],[2,1]]}]", 0);
        check(nardi_record_rebuild(h, json, 0) == NARDI_ERR, (std::string("rebuild rejects: ") + json).c_str());
        check(std::strlen(nardi_last_error(h)) > 0, "rebuild: error message");
        nardi_board(h, board);
        check(nardi_record_count(h) == 0 && same_board(board, start) && nardi_current_player(h) == 0,
              "rebuild: ERR leaves the opening position");
    }
    check(nardi_record_rebuild(h, nullptr, 0) == NARDI_ERR, "rebuild: null json");
    check(nardi_record_rebuild(h, "[]", 2) == NARDI_ERR, "rebuild: first side 0/1");

    // Buffer sizing: a too-small buffer is left untouched.
    nardi_record_rebuild(h, "[{\"d\":[2,1],\"m\":[[0,0],[2,1]]}]", 0);
    char small[8] = "unset";
    const int n = nardi_record_adr0002(h, small, sizeof small);
    check(n == static_cast<int>(std::strlen("[{\"d\":[2,1],\"m\":[[0,0],[2,1]]}]")), "serialize: returns length");
    check(std::strcmp(small, "unset") == 0, "serialize: no partial write");
    check(nardi_record_turn(h, 1, nullptr, nullptr, nullptr, nullptr, nullptr, nullptr) == NARDI_ERR,
          "record_turn: index out of range");
    nardi_destroy(h);
}

int main(int argc, char** argv)
{
    if(argc < 2)
    {
        std::fprintf(stderr, "usage: %s <model_blob_path> [start_position.json [engine_version]]\n", argv[0]);
        return 2;
    }

    NardiHandle* h = nardi_create();
    check(h != nullptr, "create handle");
    if(!h)
        return 1;

    check(nardi_load_model(h, argv[1]) == NARDI_OK, "load_model");

    // initial board has all 30 checkers
    check(nardi_reset(h) == NARDI_OK, "reset");
    signed char board[NARDI_BOARD_CELLS];
    check(nardi_board(h, board) == NARDI_OK, "read board");
    int total = 0;
    for(int i = 0; i < NARDI_BOARD_CELLS; ++i)
        total += board[i] < 0 ? -board[i] : board[i];
    check(total == 30, "initial board has 30 checkers");

    if(argc >= 3)
        check_start_fixture(h, argv[2]);

    // The version compiled in is the one in shared/version.xcconfig.
    check(nardi_engine_version() != nullptr && std::strcmp(nardi_engine_version(), "unknown") != 0,
          "engine version compiled in");
    if(argc >= 4)
        check(std::strcmp(nardi_engine_version(), argv[3]) == 0, "engine version is shared/version.xcconfig's");

    // a few configurations finish
    check(play(h, NARDI_HUMAN, NARDI_GREEDY) > 0, "human vs greedy finishes");
    check(play(h, NARDI_HUMAN, NARDI_LOOKAHEAD) > 0, "human vs lookahead finishes");
    check(play(h, NARDI_GREEDY, NARDI_HEURISTIC) > 0, "greedy vs heuristic finishes");
    nardi_set_mcts_params(h, 20, 1.0f, 0, 0.1f, 0.25f, 0.3f, 0);
    check(play(h, NARDI_MCTS, NARDI_HEURISTIC) > 0, "mcts vs heuristic finishes");

    // strength sanity: greedy(model, white) should dominate heuristic
    int model_wins = 0;
    const int games = 12;
    for(int g = 0; g < games; ++g)
    {
        int w = play(h, NARDI_GREEDY, NARDI_HEURISTIC);
        if(w > 0 && nardi_current_player(h) == 1) // white won (loser to move)
            ++model_wins;
    }
    std::printf("greedy(model) vs heuristic: %d/%d wins for model\n", model_wins, games);
    check(model_wins > games / 2, "model beats heuristic majority");

    // error path: out-of-range human move reports error without crashing
    nardi_configure_players(h, NARDI_HUMAN, NARDI_GREEDY);
    nardi_reset(h);
    nardi_advance(h);
    check(nardi_apply_human_move(h, 9999) != NARDI_OK, "bad human idx returns error");
    check(std::strlen(nardi_last_error(h)) > 0, "error message set");

    nardi_destroy(h);

    test_dests_mask();
    test_move_to_die_choice();
    test_line_undo_crosses_confirmed_turns();
    test_line_undo_after_a_game_ending_submove();
    test_line_dice_change_until_submove();
    test_line_game_dice_script();
    test_line_pass_and_evals(argv[1]);
    test_line_play_board();
    test_record_bot_game();
    test_record_human_turns();
    test_record_rebuild_errors();

    if(g_failures == 0)
        std::printf("NATIVE C API OK (zero-Python build)\n");
    else
        std::printf("%d CHECK(S) FAILED\n", g_failures);
    return g_failures == 0 ? 0 : 1;
}
