#include "nardi_c_api.h"

#include <exception>
#include <array>
#include <new>
#include <string>
#include <utility>
#include <vector>

#include "analyzer_line.h"
#include "counterfactual.h"
#include "game_record.h"
#include "game_review.h"
#include "nardi_engine.h"
#include "../CoreEngine/Auxilaries.h"

// Opaque handle: owns a live engine plus the last error string surfaced to C.
struct NardiHandle
{
    nardi_py::NardiEngine engine;
    nardi_py::AnalyzerLine line{engine};   // the analyzer line over `engine`
    nardi_py::Counterfactual counterfactual{engine};   // the counterfactual rollout over `engine`
    nardi_py::GameReview review{engine};   // the game review, ranked on `engine`
    std::string last_error;
};

namespace
{

void fill_board(const Nardi::BoardConfig& board, signed char* out)
{
    for(int r = 0; r < Nardi::ROWS; ++r)
        for(int c = 0; c < Nardi::COLS; ++c)
            out[r * Nardi::COLS + c] = static_cast<signed char>(board[static_cast<size_t>(r)][static_cast<size_t>(c)]);
}

Nardi::BoardConfig read_board(const signed char* in)
{
    Nardi::BoardConfig board{};
    for(int r = 0; r < Nardi::ROWS; ++r)
        for(int c = 0; c < Nardi::COLS; ++c)
            board[static_cast<size_t>(r)][static_cast<size_t>(c)] =
                static_cast<int8_t>(in[r * Nardi::COLS + c]);
    return board;
}

// n rolls packed as {d1,d2} pairs.
std::vector<std::array<int, 2>> read_rolls(const int* dice, int n)
{
    std::vector<std::array<int, 2>> out;
    for(int i = 0; i < n; ++i)
        out.push_back({dice[2 * i], dice[2 * i + 1]});
    return out;
}

// n boards packed back to back, NARDI_BOARD_CELLS each.
std::vector<Nardi::BoardConfig> read_boards(const signed char* boards, int n)
{
    std::vector<Nardi::BoardConfig> out;
    for(int i = 0; i < n; ++i)
        out.push_back(read_board(boards + i * NARDI_BOARD_CELLS));
    return out;
}

// snprintf-style copy of `s` into out[cap]: returns s's length and writes it,
// NUL-terminated, only when cap > length.
int copy_out(const std::string& s, char* out, int cap)
{
    const int n = static_cast<int>(s.size());
    if(out != nullptr && cap > n)
    {
        s.copy(out, s.size());
        out[n] = '\0';
    }
    return n;
}

} // namespace

// Run `body` guarded; on C++ exception, record the message and return `errret`.
#define NARDI_GUARD(h, errret, body)                                  \
    do {                                                              \
        if((h) == nullptr)                                            \
            return errret;                                            \
        try { body }                                                  \
        catch(const std::exception& e) { (h)->last_error = e.what(); return errret; } \
        catch(...) { (h)->last_error = "unknown error"; return errret; } \
    } while(0)

extern "C" {

NardiHandle* nardi_create(void)
{
    try { return new NardiHandle(); }
    catch(...) { return nullptr; }
}

void nardi_destroy(NardiHandle* h)
{
    delete h;
}

NardiStatus nardi_reset(NardiHandle* h)
{
    NARDI_GUARD(h, NARDI_ERR, {
        h->engine.reset();
        h->last_error.clear();
        return NARDI_OK;
    });
}

NardiStatus nardi_load_model(NardiHandle* h, const char* blob_path)
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(blob_path == nullptr)
        {
            h->last_error = "nardi_load_model: null path";
            return NARDI_ERR;
        }
        h->engine.load_target_network(blob_path);
        return NARDI_OK;
    });
}

NardiStatus nardi_configure_players(NardiHandle* h, NardiStrategy white, NardiStrategy black)
{
    NARDI_GUARD(h, NARDI_ERR, {
        h->engine.configure_players(static_cast<nardi_py::Strategy>(white),
                                    static_cast<nardi_py::Strategy>(black));
        return NARDI_OK;
    });
}

NardiStatus nardi_set_mcts_params(NardiHandle* h, int n_sims, float temperature,
                                  int exploratory, float c_uct, float dirichlet_eps,
                                  float dirichlet_alpha, int rollouts_per_leaf)
{
    NARDI_GUARD(h, NARDI_ERR, {
        h->engine.set_mcts_params(n_sims, temperature, exploratory != 0, c_uct,
                                  dirichlet_eps, dirichlet_alpha, rollouts_per_leaf);
        return NARDI_OK;
    });
}

NardiStep nardi_advance(NardiHandle* h)
{
    NARDI_GUARD(h, NARDI_STEP_ERROR, {
        return static_cast<NardiStep>(h->engine.advance());
    });
}

int nardi_current_player(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return h->engine.current_player() ? 1 : 0; });
}

int nardi_sign(NardiHandle* h)
{
    NARDI_GUARD(h, 0, { return h->engine.sign(); });
}

int nardi_is_terminal(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return h->engine.is_terminal() ? 1 : 0; });
}

int nardi_should_continue(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return h->engine.should_continue_game() ? 1 : 0; });
}

int nardi_winner_result(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return h->engine.winner_result(); });
}

NardiStatus nardi_dice(NardiHandle* h, int out_dice[2])
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(out_dice == nullptr) { h->last_error = "nardi_dice: null out"; return NARDI_ERR; }
        const auto d = h->engine.dice_values();
        out_dice[0] = d[0];
        out_dice[1] = d[1];
        return NARDI_OK;
    });
}

NardiStatus nardi_pip_counts(NardiHandle* h, int out_pips[2])
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(out_pips == nullptr) { h->last_error = "nardi_pip_counts: null out"; return NARDI_ERR; }
        const auto p = h->engine.pip_counts();
        out_pips[0] = p[0];
        out_pips[1] = p[1];
        return NARDI_OK;
    });
}

NardiStatus nardi_board(NardiHandle* h, signed char* out)
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(out == nullptr) { h->last_error = "nardi_board: null out"; return NARDI_ERR; }
        fill_board(h->engine.board_features().raw_data, out);
        return NARDI_OK;
    });
}

int nardi_legal_move_count(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return h->engine.legal_move_count(); });
}

NardiStatus nardi_option_board(NardiHandle* h, int idx, signed char* out)
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(out == nullptr) { h->last_error = "nardi_option_board: null out"; return NARDI_ERR; }
        const auto options = h->engine.current_options();
        if(idx < 0 || static_cast<size_t>(idx) >= options.size())
        {
            h->last_error = "nardi_option_board: index out of range";
            return NARDI_ERR;
        }
        fill_board(options[static_cast<size_t>(idx)].raw_data, out);
        return NARDI_OK;
    });
}

NardiStatus nardi_apply_human_move(NardiHandle* h, int idx)
{
    NARDI_GUARD(h, NARDI_ERR, {
        h->engine.apply_human_move(idx);
        return NARDI_OK;
    });
}

NardiStatus nardi_human_select(NardiHandle* h, int row, int col)
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(!h->engine.human_select(row, col))
        {
            h->last_error = "cannot select that point";
            return NARDI_ERR;
        }
        return NARDI_OK;
    });
}

NardiStatus nardi_human_move_die(NardiHandle* h, int die_idx)
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(!h->engine.human_move_die(die_idx))
        {
            h->last_error = "illegal move for that die";
            return NARDI_ERR;
        }
        return NARDI_OK;
    });
}

NardiStatus nardi_human_undo(NardiHandle* h)
{
    NARDI_GUARD(h, NARDI_ERR, { h->engine.human_undo(); return NARDI_OK; });
}

int nardi_can_use_die(NardiHandle* h, int die_idx)
{
    NARDI_GUARD(h, -1, { return h->engine.can_use_die(die_idx) ? 1 : 0; });
}

int nardi_starts_mask(NardiHandle* h, int die_idx)
{
    NARDI_GUARD(h, -1, { return h->engine.starts_mask(die_idx); });
}

int nardi_dests_mask(NardiHandle* h, int row, int col)
{
    NARDI_GUARD(h, -1, { return h->engine.dests_mask(row, col); });
}

NardiStatus nardi_human_move_to(NardiHandle* h, int row, int col, int dest, int first_die)
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(!h->engine.human_move_to(row, col, dest, first_die))
        {
            h->last_error = "that checker cannot go there";
            return NARDI_ERR;
        }
        return NARDI_OK;
    });
}

int nardi_start_selected(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return h->engine.start_is_selected() ? 1 : 0; });
}

NardiStatus nardi_selected_start(NardiHandle* h, int out_rc[2])
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(out_rc == nullptr) { h->last_error = "nardi_selected_start: null out"; return NARDI_ERR; }
        const auto rc = h->engine.selected_start();
        out_rc[0] = rc[0];
        out_rc[1] = rc[1];
        return NARDI_OK;
    });
}

int nardi_turn_in_progress(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return h->engine.turn_in_progress() ? 1 : 0; });
}

int nardi_turn_is_complete(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return h->engine.turn_is_complete() ? 1 : 0; });
}

NardiStatus nardi_confirm_turn(NardiHandle* h)
{
    NARDI_GUARD(h, NARDI_ERR, { h->engine.confirm_turn(); return NARDI_OK; });
}

int nardi_move_count(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return static_cast<int>(h->engine.recent_moves().size()); });
}

NardiStatus nardi_get_move(NardiHandle* h, int idx, int out_move[4])
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(out_move == nullptr) { h->last_error = "nardi_get_move: null out"; return NARDI_ERR; }
        const auto moves = h->engine.recent_moves();
        if(idx < 0 || static_cast<size_t>(idx) >= moves.size())
        {
            h->last_error = "nardi_get_move: index out of range";
            return NARDI_ERR;
        }
        for(int k = 0; k < 4; ++k)
            out_move[k] = moves[static_cast<size_t>(idx)][static_cast<size_t>(k)];
        return NARDI_OK;
    });
}

int nardi_turn_record_count(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return static_cast<int>(h->engine.turn_record().size()); });
}

NardiStatus nardi_turn_record_get(NardiHandle* h, int idx, int out_dice[2],
                                  int out_moves[2 * NARDI_MAX_TURN_MOVES], int* out_n_moves)
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(out_dice == nullptr || out_moves == nullptr || out_n_moves == nullptr)
        {
            h->last_error = "nardi_turn_record_get: null out";
            return NARDI_ERR;
        }
        const auto& rec = h->engine.turn_record();
        if(idx < 0 || static_cast<size_t>(idx) >= rec.size())
        {
            h->last_error = "nardi_turn_record_get: index out of range";
            return NARDI_ERR;
        }
        const auto& turn = rec[static_cast<size_t>(idx)];
        if(turn.moves.size() > NARDI_MAX_TURN_MOVES)
        {
            h->last_error = "nardi_turn_record_get: too many moves in turn";
            return NARDI_ERR;
        }
        out_dice[0] = turn.dice[0];
        out_dice[1] = turn.dice[1];
        for(size_t k = 0; k < turn.moves.size(); ++k)
        {
            const auto& sd = turn.moves[k];
            out_moves[2 * k] = sd._from.row * Nardi::COLS + sd._from.col;
            out_moves[2 * k + 1] = sd._diceIdx ? 1 : 0;
        }
        *out_n_moves = static_cast<int>(turn.moves.size());
        return NARDI_OK;
    });
}

int nardi_record_count(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return static_cast<int>(h->engine.turn_record().size()); });
}

NardiStatus nardi_record_turn(NardiHandle* h, int idx, signed char* out_pre, int* out_side,
                              int out_dice[2], signed char* out_post,
                              int out_moves[2 * NARDI_MAX_TURN_MOVES], int* out_n_moves)
{
    NARDI_GUARD(h, NARDI_ERR, {
        const auto& rec = h->engine.turn_record();
        if(idx < 0 || static_cast<size_t>(idx) >= rec.size())
        {
            h->last_error = "nardi_record_turn: index out of range";
            return NARDI_ERR;
        }
        const auto& turn = rec[static_cast<size_t>(idx)];
        if(turn.moves.size() > NARDI_MAX_TURN_MOVES)
        {
            h->last_error = "nardi_record_turn: too many moves in turn";
            return NARDI_ERR;
        }
        if(out_pre)
            fill_board(turn.pre, out_pre);
        if(out_side)
            *out_side = turn.side ? 1 : 0;
        if(out_dice)
        {
            out_dice[0] = turn.dice[0];
            out_dice[1] = turn.dice[1];
        }
        if(out_post)
            fill_board(turn.post, out_post);
        if(out_moves)
            for(size_t k = 0; k < turn.moves.size(); ++k)
            {
                const auto& sd = turn.moves[k];
                out_moves[2 * k] = sd._from.row * Nardi::COLS + sd._from.col;
                out_moves[2 * k + 1] = sd._diceIdx ? 1 : 0;
            }
        if(out_n_moves)
            *out_n_moves = static_cast<int>(turn.moves.size());
        return NARDI_OK;
    });
}

int nardi_record_adr0002(NardiHandle* h, char* out, int cap)
{
    NARDI_GUARD(h, -1, {
        return copy_out(nardi_py::to_adr0002(h->engine.turn_record()), out, cap);
    });
}

NardiStatus nardi_record_rebuild(NardiHandle* h, const char* adr0002_json, int first_side)
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(adr0002_json == nullptr || (first_side != 0 && first_side != 1))
        {
            h->last_error = "nardi_record_rebuild: null json or first_side not 0/1";
            return NARDI_ERR;
        }
        nardi_py::rebuild_from_adr0002(h->engine, adr0002_json, first_side == 1);
        return NARDI_OK;
    });
}

NardiStatus nardi_set_position(NardiHandle* h, const signed char* board, int side)
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(board == nullptr) { h->last_error = "nardi_set_position: null board"; return NARDI_ERR; }
        h->engine.set_position(read_board(board), side != 0);
        return NARDI_OK;
    });
}

NardiStatus nardi_evaluate_position(NardiHandle* h, float* out_value)
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(out_value == nullptr) { h->last_error = "nardi_evaluate_position: null out"; return NARDI_ERR; }
        *out_value = h->engine.evaluate_position();
        return NARDI_OK;
    });
}

int nardi_set_dice(NardiHandle* h, int d1, int d2)
{
    // Cheap counterpart to nardi_analyze_dice: roll {d1,d2} on the current position
    // and enumerate the legal whole-turn options (the same set_and_enumerate that
    // analyze_dice runs), but WITHOUT the one-ply lookahead ranking or any net
    // evaluation. Leaves the handle ready for human play (select/move_die, or
    // option_board + apply_human_move) and needs no model loaded. Also refreshes the
    // per-die start sets so analysis can show the same start highlights as play.
    NARDI_GUARD(h, -1, {
        const int n = static_cast<int>(h->engine.set_and_enumerate(d1, d2).size());
        h->engine.refresh_forced();
        return n;
    });
}

int nardi_analyze_dice(NardiHandle* h, int d1, int d2)
{
    NARDI_GUARD(h, -1, { return static_cast<int>(h->engine.analyze_dice(d1, d2).size()); });
}

int nardi_analyzed_count(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return h->engine.analyzed_count(); });
}

NardiStatus nardi_analyzed_move(NardiHandle* h, int idx, signed char* out_board, float* out_value)
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(out_board == nullptr || out_value == nullptr)
        { h->last_error = "nardi_analyzed_move: null out"; return NARDI_ERR; }
        fill_board(h->engine.analyzed_board(idx), out_board);
        *out_value = h->engine.analyzed_value(idx);
        return NARDI_OK;
    });
}

NardiStatus nardi_apply_analyzed_move(NardiHandle* h, int idx)
{
    NARDI_GUARD(h, NARDI_ERR, { h->engine.apply_analyzed_move(idx); return NARDI_OK; });
}

// --- Analyzer line (logic in analyzer_line.cpp) ---

NardiStatus nardi_line_start(NardiHandle* h, const signed char* board, int side, int anchor)
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(board == nullptr) { h->last_error = "nardi_line_start: null board"; return NARDI_ERR; }
        h->line.start(read_board(board), side != 0, anchor != 0);
        return NARDI_OK;
    });
}

NardiStatus nardi_line_set_game_script(NardiHandle* h, const int* dice, int n_dice,
                                       const signed char* boards, int n_boards)
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(n_dice < 0 || n_boards < 0 || (n_dice > 0 && dice == nullptr)
           || (n_boards > 0 && boards == nullptr))
        { h->last_error = "nardi_line_set_game_script: bad arguments"; return NARDI_ERR; }
        h->line.set_game_script(read_rolls(dice, n_dice), read_boards(boards, n_boards));
        return NARDI_OK;
    });
}

int nardi_line_has_game_dice(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return h->line.has_game_dice() ? 1 : 0; });
}

int nardi_line_use_game_dice(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return h->line.use_game_dice() ? 1 : 0; });
}

NardiStatus nardi_line_set_use_game_dice(NardiHandle* h, int on)
{
    NARDI_GUARD(h, NARDI_ERR, { h->line.set_use_game_dice(on != 0); return NARDI_OK; });
}

int nardi_line_set_dice(NardiHandle* h, int d1, int d2)
{
    static_assert(nardi_py::AnalyzerLine::SCRIPT_EXHAUSTED == NARDI_LINE_SCRIPT_EXHAUSTED);
    NARDI_GUARD(h, -1, { return h->line.set_dice(d1, d2); });
}

NardiStatus nardi_line_dice(NardiHandle* h, int out_dice[2])
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(out_dice == nullptr) { h->last_error = "nardi_line_dice: null out"; return NARDI_ERR; }
        const auto d = h->line.dice();
        out_dice[0] = d[0];
        out_dice[1] = d[1];
        return NARDI_OK;
    });
}

int nardi_line_dice_applied(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return h->line.dice_applied() ? 1 : 0; });
}

int nardi_line_moved_this_turn(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return h->line.moved_this_turn() ? 1 : 0; });
}

int nardi_line_can_confirm(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return h->line.can_confirm() ? 1 : 0; });
}

NardiStatus nardi_line_confirm(NardiHandle* h)
{
    NARDI_GUARD(h, NARDI_ERR, { h->line.confirm(); return NARDI_OK; });
}

NardiStatus nardi_line_pass(NardiHandle* h)
{
    NARDI_GUARD(h, NARDI_ERR, { h->line.pass(); return NARDI_OK; });
}

NardiStatus nardi_line_play_board(NardiHandle* h, const signed char* end)
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(end == nullptr) { h->last_error = "nardi_line_play_board: null board"; return NARDI_ERR; }
        h->line.play_board(read_board(end));
        return NARDI_OK;
    });
}

int nardi_line_undo(NardiHandle* h)
{
    NARDI_GUARD(h, -1, {
        switch(h->line.undo())
        {
        case nardi_py::AnalyzerLine::Undo::SubMove: return NARDI_LINE_SUBMOVE;
        case nardi_py::AnalyzerLine::Undo::Turn: return NARDI_LINE_TURN;
        case nardi_py::AnalyzerLine::Undo::Nothing: break;
        }
        return NARDI_LINE_NOTHING;
    });
}

int nardi_line_can_undo(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return h->line.can_undo() ? 1 : 0; });
}

int nardi_line_side(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return h->line.side() ? 1 : 0; });
}

int nardi_line_anchor(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return h->line.anchor() ? 1 : 0; });
}

int nardi_line_rel_turn(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return h->line.rel_turn(); });
}

int nardi_line_on_game_line(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return h->line.on_game_line() ? 1 : 0; });
}

int nardi_line_can_follow_game(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return h->line.can_follow_game() ? 1 : 0; });
}

int nardi_line_follow_game(NardiHandle* h)
{
    NARDI_GUARD(h, -1, {
        return h->line.follow_game() == nardi_py::AnalyzerLine::Follow::Passed ? NARDI_LINE_PASSED
                                                                               : NARDI_LINE_TURN;
    });
}

NardiStatus nardi_line_eval(NardiHandle* h, NardiHandle* eval_h, float* out_value)
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(eval_h == nullptr || out_value == nullptr)
        { h->last_error = "nardi_line_eval: null argument"; return NARDI_ERR; }
        *out_value = h->line.eval(eval_h->engine);
        return NARDI_OK;
    });
}

NardiStatus nardi_line_child_eval(NardiHandle* h, NardiHandle* eval_h, int idx, float* out_value)
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(eval_h == nullptr || out_value == nullptr)
        { h->last_error = "nardi_line_child_eval: null argument"; return NARDI_ERR; }
        *out_value = h->line.child_eval(eval_h->engine, idx);
        return NARDI_OK;
    });
}

int nardi_line_turn_count(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return static_cast<int>(h->line.turns().size()); });
}

NardiStatus nardi_line_turn_get(NardiHandle* h, int idx, signed char* out_pre, int* out_side,
                                int out_dice[2], signed char* out_post, int* out_moved)
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(out_pre == nullptr || out_side == nullptr || out_dice == nullptr
           || out_post == nullptr || out_moved == nullptr)
        { h->last_error = "nardi_line_turn_get: null out"; return NARDI_ERR; }
        const auto& turns = h->line.turns();
        if(idx < 0 || static_cast<size_t>(idx) >= turns.size())
        { h->last_error = "nardi_line_turn_get: index out of range"; return NARDI_ERR; }
        const auto& t = turns[static_cast<size_t>(idx)];
        fill_board(t.pre, out_pre);
        *out_side = t.side ? 1 : 0;
        out_dice[0] = t.dice[0];
        out_dice[1] = t.dice[1];
        fill_board(t.post, out_post);
        *out_moved = t.moved ? 1 : 0;
        return NARDI_OK;
    });
}

// --- Counterfactual rollout (logic in counterfactual.cpp) ---

namespace
{
int cf_code(nardi_py::Counterfactual::Step s)
{
    switch(s)
    {
    case nardi_py::Counterfactual::Step::NeedsTurn: return NARDI_CF_NEEDS_TURN;
    case nardi_py::Counterfactual::Step::Stepped: return NARDI_CF_STEPPED;
    case nardi_py::Counterfactual::Step::Done: return NARDI_CF_DONE;
    }
    return -1;
}
} // namespace

NardiStatus nardi_cf_start(NardiHandle* h, int review_side)
{
    NARDI_GUARD(h, NARDI_ERR, { h->counterfactual.start(review_side != 0); return NARDI_OK; });
}

NardiStatus nardi_cf_feed(NardiHandle* h, const signed char* pre, int side, int d1, int d2,
                          const signed char* post)
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(pre == nullptr || post == nullptr) { h->last_error = "nardi_cf_feed: null board"; return NARDI_ERR; }
        h->counterfactual.feed({read_board(pre), side != 0, {d1, d2}, read_board(post)});
        return NARDI_OK;
    });
}

NardiStatus nardi_cf_close(NardiHandle* h)
{
    NARDI_GUARD(h, NARDI_ERR, { h->counterfactual.close(); return NARDI_OK; });
}

NardiStatus nardi_cf_cancel(NardiHandle* h)
{
    NARDI_GUARD(h, NARDI_ERR, { h->counterfactual.cancel(); return NARDI_OK; });
}

int nardi_cf_step(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return cf_code(h->counterfactual.step()); });
}

int nardi_cf_run(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return cf_code(h->counterfactual.run()); });
}

int nardi_cf_done(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return h->counterfactual.done() ? 1 : 0; });
}

int nardi_cf_turn_count(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return h->counterfactual.turn_count(); });
}

int nardi_cf_turns_played(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return h->counterfactual.turns_played(); });
}

NardiStatus nardi_cf_progress(NardiHandle* h, float* out)
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(out == nullptr) { h->last_error = "nardi_cf_progress: null out"; return NARDI_ERR; }
        *out = h->counterfactual.progress();
        return NARDI_OK;
    });
}

int nardi_cf_result(NardiHandle* h, int out[3])
{
    NARDI_GUARD(h, -1, {
        if(out == nullptr) { h->last_error = "nardi_cf_result: null out"; return -1; }
        const auto& o = h->counterfactual.outcome();
        if(!h->counterfactual.done() || !o)
            return 0;
        out[0] = o->reviewed_won ? 1 : 0;
        out[1] = o->mars ? 1 : 0;
        out[2] = o->finished ? 1 : 0;
        return 1;
    });
}

// --- Game review (logic in game_review.cpp) ---

NardiStatus nardi_review_begin(NardiHandle* h, int review_side)
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(review_side != 0 && review_side != 1)
        { h->last_error = "nardi_review_begin: review_side not 0/1"; return NARDI_ERR; }
        h->review.begin(review_side == 1);
        return NARDI_OK;
    });
}

NardiStatus nardi_review_add_turn(NardiHandle* h, const signed char* pre, int side, int d1, int d2,
                                  const signed char* post, int moved)
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(pre == nullptr || post == nullptr || (side != 0 && side != 1))
        { h->last_error = "nardi_review_add_turn: null board or side not 0/1"; return NARDI_ERR; }
        nardi_py::GameReview::Turn t;
        t.pre = read_board(pre);
        t.side = side == 1;
        t.dice[0] = d1;
        t.dice[1] = d2;
        t.post = read_board(post);
        t.moved = moved != 0;
        h->review.add_turn(t);
        return NARDI_OK;
    });
}

NardiStatus nardi_review_from_record(NardiHandle* h, NardiHandle* record_h, int review_side)
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(record_h == nullptr || (review_side != 0 && review_side != 1))
        {
            h->last_error = "nardi_review_from_record: null record handle or review_side not 0/1";
            return NARDI_ERR;
        }
        h->review.begin(review_side == 1);
        h->review.add_record(record_h->engine.turn_record());
        return NARDI_OK;
    });
}

int nardi_review_point_count(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return h->review.point_count(); });
}

int nardi_review_step(NardiHandle* h, NardiHandle* eval_h)
{
    NARDI_GUARD(h, -1, {
        if(eval_h == nullptr) { h->last_error = "nardi_review_step: null eval handle"; return -1; }
        return h->review.step(eval_h->engine);
    });
}

int nardi_review_compute(NardiHandle* h, NardiHandle* eval_h)
{
    NARDI_GUARD(h, -1, {
        if(eval_h == nullptr) { h->last_error = "nardi_review_compute: null eval handle"; return -1; }
        return h->review.compute(eval_h->engine) ? 1 : 0;
    });
}

void nardi_review_cancel(NardiHandle* h)
{
    if(h != nullptr)
        h->review.cancel();
}

float nardi_review_progress(NardiHandle* h)
{
    return h == nullptr ? -1.f : h->review.progress();
}

int nardi_review_ready(NardiHandle* h)
{
    NARDI_GUARD(h, -1, { return h->review.ready() ? 1 : 0; });
}

NardiStatus nardi_review_point(NardiHandle* h, int idx, signed char* out_board, int* out_side,
                               int* out_mover, int out_dice[2], int* out_moved)
{
    NARDI_GUARD(h, NARDI_ERR, {
        const auto& p = h->review.point(idx);
        if(out_board) fill_board(p.board, out_board);
        if(out_side) *out_side = p.side_to_move ? 1 : 0;
        if(out_mover) *out_mover = p.mover;
        if(out_dice) { out_dice[0] = p.dice[0]; out_dice[1] = p.dice[1]; }
        if(out_moved) *out_moved = p.moved ? 1 : 0;
        return NARDI_OK;
    });
}

NardiStatus nardi_review_values(NardiHandle* h, int idx, int* out_flags, float* out_eval,
                                float* out_blunder, float* out_best, float* out_played)
{
    NARDI_GUARD(h, NARDI_ERR, {
        const auto& v = h->review.values(idx);
        int flags = 0;
        if(v.eval) flags |= NARDI_REVIEW_HAS_EVAL;
        if(v.blunder) flags |= NARDI_REVIEW_HAS_BLUNDER;
        if(out_flags) *out_flags = flags;
        if(out_eval) *out_eval = v.eval.value_or(0.f);
        if(out_blunder) *out_blunder = v.blunder.value_or(0.f);
        if(out_best) *out_best = v.best.value_or(0.f);
        if(out_played) *out_played = v.played.value_or(0.f);
        return NARDI_OK;
    });
}

int nardi_review_biggest_blunder(NardiHandle* h, float* out_delta)
{
    NARDI_GUARD(h, -1, { return h->review.biggest_blunder(out_delta); });
}

NardiStatus nardi_review_pips(NardiHandle* h, int idx, int out_pips[2])
{
    NARDI_GUARD(h, NARDI_ERR, {
        if(out_pips == nullptr) { h->last_error = "nardi_review_pips: null out"; return NARDI_ERR; }
        const auto& p = h->review.point(idx);
        out_pips[0] = p.pips[0];
        out_pips[1] = p.pips[1];
        return NARDI_OK;
    });
}

int nardi_review_caption(NardiHandle* h, int idx, char* out, int cap)
{
    NARDI_GUARD(h, -1, { return copy_out(h->review.point(idx).caption, out, cap); });
}

int nardi_review_dice_from(NardiHandle* h, int idx, int* out_dice, int cap)
{
    NARDI_GUARD(h, -1, {
        const auto rolls = h->review.dice_from(idx);
        for(size_t k = 0; out_dice != nullptr && k < rolls.size() && static_cast<int>(k) < cap; ++k)
        {
            out_dice[2 * k] = rolls[k][0];
            out_dice[2 * k + 1] = rolls[k][1];
        }
        return static_cast<int>(rolls.size());
    });
}

int nardi_review_boards_from(NardiHandle* h, int idx, signed char* out_boards, int cap)
{
    NARDI_GUARD(h, -1, {
        const auto boards = h->review.boards_from(idx);
        for(size_t k = 0; out_boards != nullptr && k < boards.size() && static_cast<int>(k) < cap; ++k)
            fill_board(boards[k], out_boards + k * NARDI_BOARD_CELLS);
        return static_cast<int>(boards.size());
    });
}

int nardi_move_caption(const signed char* pre, const signed char* post, int mover, char* out, int cap)
{
    if(pre == nullptr || post == nullptr)
        return -1;
    try { return copy_out(nardi_py::move_caption(read_board(pre), read_board(post), mover == 1), out, cap); }
    catch(...) { return -1; }
}

const char* nardi_last_error(NardiHandle* h)
{
    if(h == nullptr)
        return "null handle";
    return h->last_error.c_str();
}

// Passed unquoted (-DNARDI_ENGINE_VERSION=1.0.0), so no build system has to escape quotes.
#define NARDI_STRINGIFY_(x) #x
#define NARDI_STRINGIFY(x) NARDI_STRINGIFY_(x)

const char* nardi_engine_version(void)
{
#ifdef NARDI_ENGINE_VERSION
    return NARDI_STRINGIFY(NARDI_ENGINE_VERSION);
#else
    return "unknown";
#endif
}

} // extern "C"
