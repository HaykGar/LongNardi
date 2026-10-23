// Golden-fixture checks through the plain-C API (no Python, no SFML). Reads every
// shared/fixtures/golden/*.json (recorded Games with the outputs today's iOS code
// produced; see shared/fixtures/golden/README.md) and checks what the C API can already
// reproduce: each turn's moves replay to the recorded boards, the ADR-0002 string
// matches the turns, and every point's eval / blunder / pip counts match within
// the fixture's tolerance. Later tickets extend this to the engine's own record,
// review, captions and counterfactual.
//
// Usage: test_golden_native <fixtures_dir> <res2.nardiw> <vzg0.nardiw>

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <limits>
#include <sstream>
#include <string>
#include <vector>

#include "../../nardi_c_api.h"
#include "mini_json.h"

namespace
{

using mini_json::Value;
using Board = std::vector<signed char>;

int g_failures = 0;
std::string g_ctx;

void check(bool cond, const std::string& msg)
{
    if(!cond)
    {
        std::fprintf(stderr, "FAIL [%s]: %s\n", g_ctx.c_str(), msg.c_str());
        ++g_failures;
    }
}

Board board_of(const Value& v)
{
    Board b;
    for(const auto& x : v.arr)
        b.push_back(static_cast<signed char>(x.as_int()));
    return b;
}

Board read_board(NardiHandle* h)
{
    Board b(NARDI_BOARD_CELLS);
    nardi_board(h, b.data());
    return b;
}

bool near(double a, double b, double tol) { return std::fabs(a - b) <= tol; }

// The graph eval of a position in the reviewed side's frame: the exact result
// (+1 oin / +2 mars, winner's frame) when terminal, else the res2 value pinned
// from the side-to-move frame.
double static_eval(NardiHandle* res2, const Board& b, bool black_to_move, bool review_black)
{
    nardi_set_position(res2, b.data(), black_to_move ? 1 : 0);
    if(nardi_is_terminal(res2) == 1)
    {
        int white_on = 0;
        for(signed char c : b)
            white_on += std::max(0, static_cast<int>(c));
        const bool winner_black = white_on != 0;
        return nardi_winner_result(res2) * (winner_black == review_black ? 1.0 : -1.0);
    }
    float v = 0;
    nardi_evaluate_position(res2, &v);
    return v * (black_to_move == review_black ? 1.0 : -1.0);
}

struct Blunder
{
    bool present = false;
    double delta = 0, best = 0, played = 0;
};

// Best-vs-played lookahead values for a reviewed-side turn with >1 option.
Blunder blunder_for(NardiHandle* vzg0, const Board& pre, bool black, int d0, int d1, const Board& post)
{
    Blunder r;
    nardi_set_position(vzg0, pre.data(), black ? 1 : 0);
    const int n = nardi_analyze_dice(vzg0, d0, d1);
    if(n <= 1)
        return r;
    double best = -std::numeric_limits<double>::infinity();
    bool found = false;
    double played = 0;
    for(int i = 0; i < n; ++i)
    {
        Board b(NARDI_BOARD_CELLS);
        float v = 0;
        if(nardi_analyzed_move(vzg0, i, b.data(), &v) != NARDI_OK)
            continue;
        best = std::max(best, static_cast<double>(v));
        if(b == post) { played = v; found = true; }
    }
    if(!found)
        return r;
    r.present = true;
    r.best = best;
    r.played = played;
    r.delta = std::max(0.0, best - played);
    return r;
}

void check_optional(const Value& v, bool present, double got, double tol, const std::string& what)
{
    check(v.is_null() != present, what + (present ? " missing" : " should be null"));
    if(present && !v.is_null())
        check(near(v.num, got, tol), what + " " + std::to_string(v.num) + " vs C API " + std::to_string(got));
}

struct Coverage
{
    int fixtures = 0, passes = 0, forced = 0, mars = 0, bot = 0, local = 0;
};

void check_fixture(const Value& f, NardiHandle* play, NardiHandle* res2, NardiHandle* vzg0, Coverage& cov)
{
    check(f["schema"].as_int() == 1, "schema 1");
    const std::string kind = f["opponent_kind"].str;
    (kind == "local_human" ? cov.local : cov.bot)++;
    check(f["first_side"].str == "white", "first side is white");
    const bool review_black = f["review_side"].str == "black";
    const double tol = f["eval_tolerance"].num;
    check(tol > 0 && tol < 0.01, "sane eval tolerance");
    if(f["mars"].b)
        ++cov.mars;

    const Value& turns = f["turns"];
    check(turns.size() > 0, "has turns");

    // ADR-0002 string carries exactly the turns' dice + moves.
    const Value adr = mini_json::parse(f["adr0002"].str);
    check(adr.size() == turns.size(), "adr0002 turn count");

    // Turn 0 starts from the engine's opening position.
    nardi_configure_players(play, NARDI_HUMAN, NARDI_HUMAN);
    nardi_reset(play);
    check(board_of(turns[0]["pre"]) == read_board(play), "turn 0 starts from the opening position");

    bool black = false;
    for(size_t k = 0; k < turns.size(); ++k)
    {
        const Value& t = turns[k];
        g_ctx = f["name"].str + " turn " + std::to_string(k);
        check(t["side"].str == (black ? "black" : "white"), "sides alternate from the first side");
        const Board pre = board_of(t["pre"]), post = board_of(t["post"]);
        if(k + 1 < turns.size())
            check(board_of(turns[k + 1]["pre"]) == post, "next turn starts where this one ended");
        const int d0 = t["d"][0].as_int(), d1 = t["d"][1].as_int();
        check(d0 >= d1, "dice larger first");
        if(k < adr.size())
        {
            check(adr[k]["d"][0].as_int() == d0 && adr[k]["d"][1].as_int() == d1, "adr0002 dice");
            check(adr[k]["m"].size() == t["m"].size(), "adr0002 move count");
            for(size_t j = 0; j < t["m"].size() && j < adr[k]["m"].size(); ++j)
                check(adr[k]["m"][j][0].as_int() == t["m"][j][0].as_int() &&
                          adr[k]["m"][j][1].as_int() == t["m"][j][1].as_int(),
                      "adr0002 move");
        }

        // Replay the recorded moves by hand: they reach the recorded board.
        nardi_set_position(play, pre.data(), black ? 1 : 0);
        const int n = nardi_set_dice(play, d0, d1);
        check(n == t["options"].as_int(), "legal option count");
        if(n == 0)
        {
            ++cov.passes;
            check(t["m"].size() == 0 && post == pre, "a pass has no moves and keeps the board");
        }
        if(n == 1)
            ++cov.forced;
        for(const auto& m : t["m"].arr)
        {
            const int start = m[0].as_int();
            check(nardi_human_select(play, start / 12, start % 12) == NARDI_OK, "select " + std::to_string(start));
            check(nardi_human_move_die(play, m[1].as_int()) == NARDI_OK, "move die " + std::to_string(m[1].as_int()));
        }
        check(read_board(play) == post, "moves replay to the recorded post board");
        nardi_confirm_turn(play); // an unconfirmed turn would refuse the next set_dice
        black = !black;
    }

    // Review points: 0 = start, i = after turn i.
    const Value& pts = f["points"];
    check(pts.size() == turns.size() + 1, "one point per turn plus the start");
    int argmax = -1;
    double maxd = 0;
    for(size_t i = 0; i < pts.size() && i <= turns.size(); ++i)
    {
        g_ctx = f["name"].str + " point " + std::to_string(i);
        const Value& p = pts[i];
        const Value& t = turns[i == 0 ? 0 : i - 1];
        const Board b = board_of(i == 0 ? t["pre"] : t["post"]);
        const bool mover_black = t["side"].str == "black";
        const bool stm_black = i == 0 ? mover_black : !mover_black;
        check_optional(p["eval"], true, static_eval(res2, b, stm_black, review_black), tol, "eval");

        Blunder bl;
        if(i > 0 && mover_black == review_black && t["m"].size() > 0)
            bl = blunder_for(vzg0, board_of(t["pre"]), mover_black, t["d"][0].as_int(), t["d"][1].as_int(), b);
        check_optional(p["blunder"], bl.present, bl.delta, tol, "blunder");
        check_optional(p["best"], bl.present, bl.best, tol, "best");
        check_optional(p["played"], bl.present, bl.played, tol, "played");
        if(!p["blunder"].is_null() && p["blunder"].num > maxd)
        {
            maxd = p["blunder"].num;
            argmax = static_cast<int>(i);
        }

        int pips[2] = {0, 0};
        nardi_set_position(res2, b.data(), stm_black ? 1 : 0);
        nardi_pip_counts(res2, pips);
        check(p["pips"][0].as_int() == pips[0] && p["pips"][1].as_int() == pips[1], "pip counts");
        check(p["caption"].kind == Value::Kind::String && !p["caption"].str.empty(), "has a caption");
    }

    g_ctx = f["name"].str;
    const Value& bb = f["biggest_blunder"];
    if(argmax < 0)
        check(bb.is_null(), "no blunder, no biggest blunder");
    else
        check(!bb.is_null() && bb["point"].as_int() == argmax, "biggest blunder is the largest delta");
    const Value& cf = f["counterfactual"];
    check(cf["reviewed_won"].kind == Value::Kind::Bool && cf["mars"].kind == Value::Kind::Bool &&
              cf["finished"].kind == Value::Kind::Bool,
          "counterfactual outcome");
    ++cov.fixtures;
}

} // namespace

int main(int argc, char** argv)
{
    if(argc < 4)
    {
        std::fprintf(stderr, "usage: %s <fixtures_dir> <res2.nardiw> <vzg0.nardiw>\n", argv[0]);
        return 2;
    }
    NardiHandle* play = nardi_create();
    NardiHandle* res2 = nardi_create();
    NardiHandle* vzg0 = nardi_create();
    check(nardi_load_model(res2, argv[2]) == NARDI_OK, "load res2");
    check(nardi_load_model(vzg0, argv[3]) == NARDI_OK, "load vzg0");

    std::vector<std::filesystem::path> files;
    for(const auto& e : std::filesystem::directory_iterator(argv[1]))
        if(e.path().extension() == ".json")
            files.push_back(e.path());
    std::sort(files.begin(), files.end());

    Coverage cov;
    for(const auto& path : files)
    {
        g_ctx = path.filename().string();
        try
        {
            std::ifstream in(path);
            std::stringstream ss;
            ss << in.rdbuf();
            check_fixture(mini_json::parse(ss.str()), play, res2, vzg0, cov);
        }
        catch(const std::exception& e)
        {
            check(false, e.what());
        }
    }

    g_ctx = "fixture set";
    check(cov.fixtures >= 3 && cov.fixtures <= 5, "3-5 fixtures");
    check(cov.bot > 0 && cov.local > 0, "bot and pass & play games");
    check(cov.passes > 0, "a pass");
    check(cov.forced > 0, "a forced turn");
    check(cov.mars > 0, "a mars");

    nardi_destroy(play);
    nardi_destroy(res2);
    nardi_destroy(vzg0);
    std::printf("golden fixtures: %d checked (%d passes, %d forced turns, %d mars)\n", cov.fixtures,
                cov.passes, cov.forced, cov.mars);
    if(g_failures == 0)
        std::printf("GOLDEN FIXTURES OK\n");
    else
        std::printf("%d CHECK(S) FAILED\n", g_failures);
    return g_failures == 0 ? 0 : 1;
}
