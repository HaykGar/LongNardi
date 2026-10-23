// Golden-fixture checks through the plain-C API (no Python, no SFML). Reads every
// shared/fixtures/golden/*.json (recorded Games with the outputs today's iOS code
// produced; see shared/fixtures/golden/README.md) and checks what the C API can already
// reproduce: each turn's moves replay to the recorded boards, the ADR-0002 string
// matches the turns, and every point's eval / blunder / pip counts match within
// the fixture's tolerance; the engine's game record round-trips; and the engine's
// review (nardi_review_*) and move captions reproduce every number and caption.
// Later tickets extend this to the counterfactual.
//
// Usage: test_golden_native <fixtures_dir> <res2.nardiw> <vzg0.nardiw>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <limits>
#include <sstream>
#include <string>
#include <thread>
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

// One turn of the engine's game record, read through the C API.
struct RecordTurn
{
    Board pre = Board(NARDI_BOARD_CELLS), post = Board(NARDI_BOARD_CELLS);
    int side = -1, dice[2] = {0, 0}, n_moves = -1;
    int moves[2 * NARDI_MAX_TURN_MOVES] = {};
};

bool read_record_turn(NardiHandle* h, int i, RecordTurn& t)
{
    return nardi_record_turn(h, i, t.pre.data(), &t.side, t.dice, t.post.data(), t.moves, &t.n_moves) == NARDI_OK;
}

// The handle's record holds exactly the fixture's turns: boards, mover, dice, moves.
void check_record_matches(NardiHandle* h, const Value& f, const std::string& how)
{
    const Value& turns = f["turns"];
    check(nardi_record_count(h) == static_cast<int>(turns.size()), how + ": record turn count");
    for(size_t k = 0; k < turns.size() && static_cast<int>(k) < nardi_record_count(h); ++k)
    {
        g_ctx = f["name"].str + " " + how + " turn " + std::to_string(k);
        const Value& t = turns[k];
        RecordTurn r;
        check(read_record_turn(h, static_cast<int>(k), r), "read record turn");
        check(r.pre == board_of(t["pre"]), "pre board");
        check(r.post == board_of(t["post"]), "post board");
        check(r.side == (t["side"].str == "black" ? 1 : 0), "side");
        check(r.dice[0] == t["d"][0].as_int() && r.dice[1] == t["d"][1].as_int(), "dice");
        check(r.n_moves == static_cast<int>(t["m"].size()), "move count");
        for(size_t j = 0; j < t["m"].size() && static_cast<int>(j) < r.n_moves; ++j)
            check(r.moves[2 * j] == t["m"][j][0].as_int() && r.moves[2 * j + 1] == t["m"][j][1].as_int(), "move");
    }
}

// Play the fixture as one continuous game on `h` (rolls set, moves tapped,
// turns confirmed): the engine keeps the record by itself.
void play_continuous(NardiHandle* h, const Value& f)
{
    nardi_configure_players(h, NARDI_HUMAN, NARDI_HUMAN);
    nardi_reset(h);
    for(const auto& t : f["turns"].arr)
    {
        nardi_set_dice(h, t["d"][0].as_int(), t["d"][1].as_int());
        for(const auto& m : t["m"].arr)
        {
            nardi_human_select(h, m[0].as_int() / 12, m[0].as_int() % 12);
            nardi_human_move_die(h, m[1].as_int());
        }
        nardi_confirm_turn(h);
    }
}

// The record serialized through the C API (sized first, snprintf-style).
std::string record_json(NardiHandle* h)
{
    const int n = nardi_record_adr0002(h, nullptr, 0);
    if(n < 0)
        return "<error: " + std::string(nardi_last_error(h)) + ">";
    std::string out(static_cast<size_t>(n) + 1, '\0');
    check(nardi_record_adr0002(h, out.data(), n + 1) == n, "serialize writes the sized length");
    out.resize(static_cast<size_t>(n));
    return out;
}

void check_game_record(const Value& f, NardiHandle* h)
{
    play_continuous(h, f);
    check_record_matches(h, f, "played");
    g_ctx = f["name"].str + " played";
    check(record_json(h) == f["adr0002"].str, "engine ADR-0002 JSON is the fixture's, byte for byte");

    // Rebuild from the ADR-0002 turns + first side on a fresh handle: the same
    // boards, a Game over with the fixture's result, and the same JSON again.
    NardiHandle* r = nardi_create();
    check(nardi_record_rebuild(r, f["adr0002"].str.c_str(), 0) == NARDI_OK,
          std::string("rebuild: ") + nardi_last_error(r));
    check_record_matches(r, f, "rebuilt");
    g_ctx = f["name"].str + " rebuilt";
    check(read_board(r) == board_of(f["turns"].arr.back()["post"]), "rebuilt board is the final position");
    check(nardi_is_terminal(r) == 1, "rebuilt game is over");
    check(nardi_winner_result(r) == (f["mars"].b ? 2 : 1), "rebuilt result (oin / mars)");
    check((nardi_current_player(r) == 1) == (f["winner"].str == "white"), "loser is to move");
    const std::string again = record_json(r);
    check(again == f["adr0002"].str, "serialize -> rebuild -> serialize is identical");
    NardiHandle* r2 = nardi_create();
    check(nardi_record_rebuild(r2, again.c_str(), 0) == NARDI_OK, "second rebuild");
    check_record_matches(r2, f, "rebuilt twice");
    nardi_destroy(r2);
    nardi_destroy(r);
}

// The engine's game review (nardi_review_*) of the fixture's Game, checked
// against the fixture's own numbers (computed by the pre-engine iOS review).
std::string review_caption(NardiHandle* h, int i)
{
    const int n = nardi_review_caption(h, i, nullptr, 0);
    if(n < 0)
        return "<error: " + std::string(nardi_last_error(h)) + ">";
    std::string out(static_cast<size_t>(n) + 1, '\0');
    check(nardi_review_caption(h, i, out.data(), n + 1) == n, "caption writes the sized length");
    out.resize(static_cast<size_t>(n));
    return out;
}

// Every point's structure, values, pips and caption, plus the biggest blunder,
// dice-from-point and boards-from-point, are the fixture's.
void check_review_values(NardiHandle* rv, const Value& f, const std::string& how)
{
    const Value& turns = f["turns"];
    const Value& pts = f["points"];
    const double tol = f["eval_tolerance"].num;
    g_ctx = f["name"].str + " " + how;
    check(nardi_review_ready(rv) == 1, "review ready");
    check(nardi_review_progress(rv) == 1.0f, "progress is 1 when done");
    check(nardi_review_point_count(rv) == static_cast<int>(pts.size()), "point count");
    for(size_t i = 0; i < pts.size() && static_cast<int>(i) < nardi_review_point_count(rv); ++i)
    {
        g_ctx = f["name"].str + " " + how + " point " + std::to_string(i);
        const int pi = static_cast<int>(i);
        const Value& p = pts[i];
        const Value& t = turns[i == 0 ? 0 : i - 1];
        const bool mover_black = t["side"].str == "black";

        Board b(NARDI_BOARD_CELLS);
        int side = -1, mover = -2, dice[2] = {-1, -1}, moved = -1;
        check(nardi_review_point(rv, pi, b.data(), &side, &mover, dice, &moved) == NARDI_OK, "read point");
        check(b == board_of(i == 0 ? t["pre"] : t["post"]), "board");
        check(side == ((i == 0 ? mover_black : !mover_black) ? 1 : 0), "side to move");
        if(i == 0)
            check(mover == -1 && dice[0] == 0 && dice[1] == 0 && moved == 1, "start has no mover or dice");
        else
            check(mover == (mover_black ? 1 : 0) && dice[0] == t["d"][0].as_int() && dice[1] == t["d"][1].as_int()
                      && moved == (t["m"].size() > 0 ? 1 : 0),
                  "mover, dice, moved");

        int flags = -1;
        float ev = 0, bl = 0, best = 0, played = 0;
        check(nardi_review_values(rv, pi, &flags, &ev, &bl, &best, &played) == NARDI_OK, "read values");
        check_optional(p["eval"], (flags & NARDI_REVIEW_HAS_EVAL) != 0, ev, tol, "eval");
        const bool has_bl = (flags & NARDI_REVIEW_HAS_BLUNDER) != 0;
        check_optional(p["blunder"], has_bl, bl, tol, "blunder");
        check_optional(p["best"], has_bl, best, tol, "best");
        check_optional(p["played"], has_bl, played, tol, "played");

        int pips[2] = {0, 0};
        check(nardi_review_pips(rv, pi, pips) == NARDI_OK, "read pips");
        check(pips[0] == p["pips"][0].as_int() && pips[1] == p["pips"][1].as_int(), "pip counts");
        const std::string cap = review_caption(rv, pi);
        check(cap == p["caption"].str, "caption '" + cap + "' vs '" + p["caption"].str + "'");

        // From this point on: the game's rolls (turn k's roll leaves point k) and
        // the positions, aligned so dice[k] leads from boards[k] to boards[k+1].
        const int nd = nardi_review_dice_from(rv, pi, nullptr, 0);
        check(nd == static_cast<int>(turns.size() - i), "dice-from count");
        std::vector<int> d(2 * static_cast<size_t>(std::max(nd, 0)) + 2);
        check(nardi_review_dice_from(rv, pi, d.data(), nd) == nd, "dice-from fill");
        for(int k = 0; k < nd; ++k)
            check(d[2 * k] == turns[i + k]["d"][0].as_int() && d[2 * k + 1] == turns[i + k]["d"][1].as_int(),
                  "dice-from roll " + std::to_string(k));
        const int nb = nardi_review_boards_from(rv, pi, nullptr, 0);
        check(nb == static_cast<int>(pts.size() - i), "boards-from count");
        if(nb > 0)
        {
            Board bs(static_cast<size_t>(nb) * NARDI_BOARD_CELLS);
            check(nardi_review_boards_from(rv, pi, bs.data(), nb) == nb, "boards-from fill");
            check(Board(bs.begin(), bs.begin() + NARDI_BOARD_CELLS) == b, "boards-from starts at this point");
            check(Board(bs.end() - NARDI_BOARD_CELLS, bs.end()) == board_of(turns.arr.back()["post"]),
                  "boards-from ends at the final position");
        }
    }

    g_ctx = f["name"].str + " " + how;
    float delta = -1;
    const int bb = nardi_review_biggest_blunder(rv, &delta);
    const Value& want = f["biggest_blunder"];
    if(want.is_null())
        check(bb == 0, "no biggest blunder");
    else
        check(bb == want["point"].as_int() && near(delta, want["delta"].num, tol),
              "biggest blunder point " + std::to_string(bb) + " delta " + std::to_string(delta));
}

// Move captions on their own (no handle): the turn's text from its boards + mover.
void check_move_captions(const Value& f)
{
    const Value& turns = f["turns"];
    for(size_t k = 0; k < turns.size(); ++k)
    {
        g_ctx = f["name"].str + " move caption " + std::to_string(k);
        const Value& t = turns[k];
        if(t["m"].size() == 0)
            continue;   // a pass: the review says "pass", not a move text
        const Board pre = board_of(t["pre"]), post = board_of(t["post"]);
        const int mover = t["side"].str == "black" ? 1 : 0;
        const int n = nardi_move_caption(pre.data(), post.data(), mover, nullptr, 0);
        check(n > 0, "caption length");
        std::string s(static_cast<size_t>(std::max(n, 0)) + 1, '\0');
        check(nardi_move_caption(pre.data(), post.data(), mover, s.data(), n + 1) == n, "caption fill");
        s.resize(static_cast<size_t>(std::max(n, 0)));
        check(s == f["points"][k + 1]["caption"].str, "caption '" + s + "'");
    }
}

void check_review(const Value& f, NardiHandle* vzg0, NardiHandle* res2)
{
    g_ctx = f["name"].str + " review";
    const int review_side = f["review_side"].str == "black" ? 1 : 0;
    const Value& turns = f["turns"];

    // 1. From a Game's engine record, computed in one blocking call.
    NardiHandle* game = nardi_create();
    check(nardi_record_rebuild(game, f["adr0002"].str.c_str(), 0) == NARDI_OK, "rebuild for review");
    check(nardi_review_from_record(vzg0, game, review_side) == NARDI_OK,
          std::string("review from record: ") + nardi_last_error(vzg0));
    nardi_destroy(game);   // the review keeps its own copy of the turns
    check(nardi_review_ready(vzg0) == 0, "not ready before compute");
    check(nardi_review_progress(vzg0) == 0.0f, "progress 0 before compute");
    // Captions and pips are there before any compute (a cached review needs them).
    check(review_caption(vzg0, 0) == "Start", "start caption before compute");
    int pips[2] = {0, 0};
    check(nardi_review_pips(vzg0, 0, pips) == NARDI_OK && pips[0] == 360 && pips[1] == 360, "pips before compute");
    int flags = -1;
    check(nardi_review_values(vzg0, 1, &flags, nullptr, nullptr, nullptr, nullptr) == NARDI_ERR,
          "values not available before compute");
    check(nardi_review_compute(vzg0, res2) == 1, std::string("compute: ") + nardi_last_error(vzg0));
    check_review_values(vzg0, f, "from record");

    // 2. From explicit turns (a saved Game: boards only), stepped one turn at a time.
    g_ctx = f["name"].str + " review stepped";
    check(nardi_review_begin(vzg0, review_side) == NARDI_OK, "begin");
    for(const auto& t : turns.arr)
    {
        const Board pre = board_of(t["pre"]), post = board_of(t["post"]);
        check(nardi_review_add_turn(vzg0, pre.data(), t["side"].str == "black" ? 1 : 0, t["d"][0].as_int(),
                                    t["d"][1].as_int(), post.data(), t["m"].size() > 0 ? 1 : 0) == NARDI_OK,
              "add turn");
    }
    int remaining = 0, last = static_cast<int>(turns.size()) + 2;
    while((remaining = nardi_review_step(vzg0, res2)) > 0)
    {
        check(remaining < last, "steps make progress");
        last = remaining;
        const float p = nardi_review_progress(vzg0);
        check(p > 0.0f && p < 1.0f, "progress strictly between 0 and 1 mid-review");
    }
    check(remaining == 0, std::string("step: ") + nardi_last_error(vzg0));
    check(nardi_review_step(vzg0, res2) == 0, "stepping a finished review is a no-op");
    check_review_values(vzg0, f, "stepped");
}

// Cancelling a compute running on another thread stops it promptly, leaves a
// consistent not-ready review, and a fresh begin computes it in full.
void check_review_cancel(const Value& f, NardiHandle* vzg0, NardiHandle* res2)
{
    g_ctx = f["name"].str + " cancel";
    const int review_side = f["review_side"].str == "black" ? 1 : 0;
    NardiHandle* game = nardi_create();
    check(nardi_record_rebuild(game, f["adr0002"].str.c_str(), 0) == NARDI_OK, "rebuild");

    check(nardi_review_from_record(vzg0, game, review_side) == NARDI_OK, "begin");
    nardi_review_cancel(vzg0);   // a cancel that lands before compute starts still counts
    check(nardi_review_compute(vzg0, res2) == 0, "cancelled before start");
    check(nardi_review_ready(vzg0) == 0, "not ready after an early cancel");

    check(nardi_review_from_record(vzg0, game, review_side) == NARDI_OK, "begin again");
    int result = -9;
    std::thread worker([&] { result = nardi_review_compute(vzg0, res2); });
    while(nardi_review_progress(vzg0) <= 0.0f)
        std::this_thread::yield();
    const auto t0 = std::chrono::steady_clock::now();
    nardi_review_cancel(vzg0);
    worker.join();
    const double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
    g_ctx = f["name"].str + " cancel";
    check(result == 0, "compute reports the cancel (got " + std::to_string(result) + ")");
    check(ms < 250.0, "stops promptly (" + std::to_string(ms) + " ms)");
    check(nardi_review_ready(vzg0) == 0 && nardi_review_progress(vzg0) < 1.0f, "a cancelled review is not ready");
    check(nardi_review_step(vzg0, res2) == 0, "a cancelled review does not step");
    float d = 0;
    check(nardi_review_biggest_blunder(vzg0, &d) == -1, "no biggest blunder from an unfinished review");

    check(nardi_review_from_record(vzg0, game, review_side) == NARDI_OK, "begin after cancel");
    check(nardi_review_compute(vzg0, res2) == 1, "full compute after a cancel");
    check_review_values(vzg0, f, "after cancel");
    nardi_destroy(game);
}

void check_review_errors(NardiHandle* vzg0, NardiHandle* res2)
{
    g_ctx = "review errors";
    check(nardi_review_begin(vzg0, 2) == NARDI_ERR, "review side must be 0/1");
    check(nardi_review_begin(vzg0, 0) == NARDI_OK, "begin");
    check(nardi_review_point_count(vzg0) == 0, "an empty review has no points");
    check(nardi_review_compute(vzg0, res2) == -1, "an empty review cannot compute");
    Board b(NARDI_BOARD_CELLS, 0);
    check(nardi_review_add_turn(vzg0, b.data(), 0, 7, 1, b.data(), 0) == NARDI_ERR, "dice out of range");
    check(nardi_review_add_turn(vzg0, nullptr, 0, 6, 1, b.data(), 0) == NARDI_ERR, "null board");
    check(nardi_review_point(vzg0, 0, b.data(), nullptr, nullptr, nullptr, nullptr) == NARDI_ERR,
          "point out of range");
    check(nardi_review_from_record(vzg0, nullptr, 0) == NARDI_ERR, "null record handle");
    check(nardi_review_compute(vzg0, nullptr) == -1, "null eval handle");
    check(nardi_move_caption(nullptr, b.data(), 0, nullptr, 0) == -1, "caption of a null board");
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
            const Value f = mini_json::parse(ss.str());
            check_fixture(f, play, res2, vzg0, cov);
            check_game_record(f, play);
            check_move_captions(f);
            check_review(f, vzg0, res2);
            if(path == files.front())
                check_review_cancel(f, vzg0, res2);
        }
        catch(const std::exception& e)
        {
            check(false, e.what());
        }
    }

    check_review_errors(vzg0, res2);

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
