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

int main(int argc, char** argv)
{
    if(argc < 2)
    {
        std::fprintf(stderr, "usage: %s <model_blob_path> [start_position.json]\n", argv[0]);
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

    test_line_undo_crosses_confirmed_turns();
    test_line_dice_change_until_submove();
    test_line_game_dice_script();
    test_line_pass_and_evals(argv[1]);
    test_line_play_board();

    if(g_failures == 0)
        std::printf("NATIVE C API OK (zero-Python build)\n");
    else
        std::printf("%d CHECK(S) FAILED\n", g_failures);
    return g_failures == 0 ? 0 : 1;
}
