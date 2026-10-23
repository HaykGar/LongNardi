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

    if(g_failures == 0)
        std::printf("NATIVE C API OK (zero-Python build)\n");
    else
        std::printf("%d CHECK(S) FAILED\n", g_failures);
    return g_failures == 0 ? 0 : 1;
}
