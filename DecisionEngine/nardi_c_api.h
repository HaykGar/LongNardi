#ifndef NARDI_C_API_H
#define NARDI_C_API_H

/*
 * Plain-C state-machine API over the Nardi C++ engine. This is the single
 * integration seam intended for non-Python consumers (notably an iOS app via a
 * thin Objective-C++ bridge). It mirrors the in-C++ match orchestrator
 * (NardiEngine::advance): the caller drives the game one step at a time, the
 * engine handles dice, bots, and turn switching internally, and the caller
 * supplies only human moves.
 *
 * All functions are exception-safe: C++ exceptions are caught at the boundary,
 * reported via nardi_last_error(), and surfaced as a NARDI_ERR return code (or a
 * NARDI_STEP_ERROR step). No C++ types cross this boundary.
 *
 * Threading: a NardiHandle is not thread-safe; use one per thread or serialize.
 */

#ifdef __cplusplus
extern "C" {
#endif

/* Board geometry: 2 rows x 12 columns, row-major. */
#define NARDI_BOARD_CELLS 24

/* Per-player move strategy (must match nardi_py::Strategy ordering). */
typedef enum
{
    NARDI_HUMAN = 0,
    NARDI_GREEDY = 1,
    NARDI_LOOKAHEAD = 2,
    NARDI_MCTS = 3,
    NARDI_HEURISTIC = 4,
    NARDI_RANDOM = 5
} NardiStrategy;

/* Result of nardi_advance (must match nardi_py::StepResult ordering, with an
 * extra error sentinel that only the C boundary can produce). */
typedef enum
{
    NARDI_STEP_GAME_OVER = 0,
    NARDI_STEP_AWAITING_HUMAN = 1,
    NARDI_STEP_BOT_MOVED = 2,
    NARDI_STEP_TURN_PASSED = 3,
    NARDI_STEP_ERROR = -1
} NardiStep;

/* Generic return code for non-step functions. */
typedef enum
{
    NARDI_OK = 0,
    NARDI_ERR = -1
} NardiStatus;

typedef struct NardiHandle NardiHandle;

/* Lifecycle. nardi_create returns NULL only on allocation failure. */
NardiHandle* nardi_create(void);
void nardi_destroy(NardiHandle* h);
NardiStatus nardi_reset(NardiHandle* h);

/* Configuration. Load the value network used by model bots (greedy / lookahead /
 * mcts) from a weight blob produced by nardi_net.export_weights. */
NardiStatus nardi_load_model(NardiHandle* h, const char* blob_path);
NardiStatus nardi_configure_players(NardiHandle* h, NardiStrategy white, NardiStrategy black);
NardiStatus nardi_set_mcts_params(NardiHandle* h, int n_sims, float temperature,
                                  int exploratory, float c_uct, float dirichlet_eps,
                                  float dirichlet_alpha, int rollouts_per_leaf);

/* Drive the match one step. See NardiStep. */
NardiStep nardi_advance(NardiHandle* h);

/* Queries. */
int nardi_current_player(NardiHandle* h); /* 0 = white, 1 = black; -1 on error */
int nardi_sign(NardiHandle* h);           /* +1 white to move, -1 black; 0 on error */
int nardi_is_terminal(NardiHandle* h);    /* 1 / 0; -1 on error */
int nardi_should_continue(NardiHandle* h);/* 1 / 0; -1 on error */
int nardi_winner_result(NardiHandle* h);  /* 1 normal, 2 mars; -1 on error/not over */

/* Write the two dice into out_dice[2]. */
NardiStatus nardi_dice(NardiHandle* h, int out_dice[2]);

/* Write each colour's pip count (1-moves to bear all pieces off) into
 * out_pips[2]: index 0 = white, 1 = black. Reflects the current board,
 * including any partial moves played this turn. */
NardiStatus nardi_pip_counts(NardiHandle* h, int out_pips[2]);

/* Write the current board (NARDI_BOARD_CELLS signed bytes, row-major) into out. */
NardiStatus nardi_board(NardiHandle* h, signed char* out /* [NARDI_BOARD_CELLS] */);

/* Human move interface — whole-end-board style (valid after AWAITING_HUMAN). */
int nardi_legal_move_count(NardiHandle* h); /* >=0; -1 on error */
/* Write the board that legal option `idx` would produce into out. */
NardiStatus nardi_option_board(NardiHandle* h, int idx, signed char* out /* [NARDI_BOARD_CELLS] */);
/* Play legal option `idx`. */
NardiStatus nardi_apply_human_move(NardiHandle* h, int idx);

/* Human move interface — incremental (select a source point, then a die),
 * mirroring the desktop UI. Coordinates are engine (logical) coords: row 0/1,
 * col 0..11. A sub-move that uses the last die ends the turn (the engine switches
 * players); poll nardi_turn_in_progress to detect that. */
NardiStatus nardi_human_select(NardiHandle* h, int row, int col); /* select source point */
NardiStatus nardi_human_move_die(NardiHandle* h, int die_idx);    /* 0 or 1; OK if applied */
NardiStatus nardi_human_undo(NardiHandle* h);                     /* undo last sub-move */
int nardi_can_use_die(NardiHandle* h, int die_idx);  /* 1/0; -1 on error */
/* Bitmask of squares from which a move with die `die_idx` (0/1) can start: bit
 * (row*12 + col) is set for each legal starting square, from the engine's
 * precomputed per-die start sets (refreshed on every roll/move/undo). Use it to
 * highlight startable points and to grey a die out when its mask is 0. -1 on error. */
int nardi_starts_mask(NardiHandle* h, int die_idx);
/* Bitmask of the points the checker at {row,col} can legally reach this turn, with
 * one die or by chaining several: same bits as nardi_starts_mask, plus
 * NARDI_DEST_OFF when it can be borne off. 0 when nothing there can move; -1 on
 * error. Read-only: use it to preview a move. */
#define NARDI_DEST_OFF (1 << NARDI_BOARD_CELLS)
int nardi_dests_mask(NardiHandle* h, int row, int col);
/* Move the checker at {row,col} to `dest`: a bit index of its nardi_dests_mask (0..23,
 * or NARDI_BOARD_CELLS to bear off). Plays the fewest dice that get there; between
 * equal routes, the one starting with `first_die`. Every die is an ordinary sub-move:
 * nardi_get_move lists each and nardi_human_undo takes back one at a time. ERR,
 * changing nothing, when it can't go there. */
NardiStatus nardi_human_move_to(NardiHandle* h, int row, int col, int dest, int first_die);
int nardi_start_selected(NardiHandle* h);            /* 1/0; -1 on error */
/* Write the currently selected source as {row,col} (or {-1,-1}) into out_rc. */
NardiStatus nardi_selected_start(NardiHandle* h, int out_rc[2]);
int nardi_turn_in_progress(NardiHandle* h);          /* 1/0; -1 on error */

/* Turn confirmation. A completed human turn does NOT auto-advance: the player can
 * keep undoing until they confirm. nardi_turn_is_complete returns 1 once no legal
 * moves remain; nardi_confirm_turn then advances to the next player (no-op if the
 * turn is not yet complete). Bot / whole-board moves confirm automatically. */
int nardi_turn_is_complete(NardiHandle* h);          /* 1/0; -1 on error */
NardiStatus nardi_confirm_turn(NardiHandle* h);

/* Sub-moves applied by the last move command (a bot/forced turn can be several),
 * in application order, so the UI can animate each separately. nardi_move_count
 * returns the count; nardi_get_move writes {fromRow,fromCol,toRow,toCol} into
 * out_move (a value of -1 means off-board: a bear-off has to=-1,-1; an undone
 * bear-off has from=-1,-1). */
int nardi_move_count(NardiHandle* h);                       /* >=0; -1 on error */
NardiStatus nardi_get_move(NardiHandle* h, int idx, int out_move[4]);

/* Confirmed-turn record of the current game, in play order (undone sub-moves
 * never appear). nardi_turn_record_count returns the number of turns;
 * nardi_turn_record_get writes turn `idx`'s dice (larger first) into out_dice and
 * its sub-moves into out_moves as {start, die_idx} pairs, start = row*12 + col
 * (0..23), die_idx 0/1 indexing out_dice; *out_n_moves gets the pair count
 * (0 = pass, at most NARDI_MAX_TURN_MOVES). */
#define NARDI_MAX_TURN_MOVES 4
int nardi_turn_record_count(NardiHandle* h);                /* >=0; -1 on error */
NardiStatus nardi_turn_record_get(NardiHandle* h, int idx, int out_dice[2],
                                  int out_moves[2 * NARDI_MAX_TURN_MOVES], int* out_n_moves);

/* --- Game record ---
 * The engine keeps the per-turn record of the current Game itself: every turn is
 * appended as it is confirmed (a bot or forced turn from nardi_advance, a pass, a
 * human turn at nardi_confirm_turn or at its game-ending sub-move), so shells never
 * record turns by hand. Undone sub-moves never appear. The record starts empty at
 * the position last set by nardi_reset / nardi_set_position / nardi_record_rebuild.
 *
 * nardi_record_turn reads turn `idx` (0 = oldest): the board before it (out_pre),
 * the mover (*out_side: 0 white, 1 black), the dice (larger first), the board after
 * it (out_post; == out_pre for a pass) and its sub-moves as {start, die_idx} pairs
 * (start = row*12 + col, die_idx indexes out_dice) with *out_n_moves the pair count
 * (0 = pass). Any out pointer may be NULL to skip that field.
 *
 * nardi_record_adr0002 serializes the record to the ADR-0002 turn JSON, canonical
 * form (no whitespace, keys "d" then "m"): [{"d":[6,5],"m":[[0,0],[6,1]]},...].
 * snprintf-style: returns the JSON length (excluding the NUL); writes it, NUL-
 * terminated, only when cap > length (so call with out=NULL, cap=0 to size the
 * buffer). -1 on error.
 *
 * nardi_record_rebuild replays ADR-0002 turns (any key order / whitespace) from the
 * opening position with `first_side` (the colour of turn 0, i.e. the first seat's
 * colour: 0 white, 1 black) to move, checking every roll and move is legal. On OK
 * the handle holds the rebuilt Game (board, side to move, record), as if it had
 * been played on it; on ERR it is back at the opening position with an empty
 * record and nardi_last_error says which turn failed. */
int nardi_record_count(NardiHandle* h);                    /* >=0; -1 on error */
NardiStatus nardi_record_turn(NardiHandle* h, int idx,
                              signed char* out_pre /* [NARDI_BOARD_CELLS] */, int* out_side,
                              int out_dice[2], signed char* out_post /* [NARDI_BOARD_CELLS] */,
                              int out_moves[2 * NARDI_MAX_TURN_MOVES], int* out_n_moves);
int nardi_record_adr0002(NardiHandle* h, char* out, int cap);
NardiStatus nardi_record_rebuild(NardiHandle* h, const char* adr0002_json, int first_side);

/* --- Analysis mode (board editor + learned-evaluator analysis) ---
 * These drive the sandbox "Analyze" screen, independent of the match loop.
 *
 * nardi_set_position drops in an arbitrary board (NARDI_BOARD_CELLS signed
 * bytes, row-major; +white / -black) with `side` to move (0 white, 1 black),
 * pre-roll. Static-position validity (15 per side unless borne off in an
 * endgame, one colour per point) is the caller's responsibility.
 *
 * nardi_evaluate_position writes the loaded value network's side-to-move value
 * for the current board into out_value.
 *
 * nardi_analyze_dice sets explicit dice {d1,d2} on the current position and
 * ranks the legal moves by a one-ply lookahead, returning the count (0 = forced
 * pass; -1 on error). nardi_analyzed_move reads ranked move `idx` (best first):
 * its resulting board into out_board and its lookahead value (side-to-move /
 * mover frame) into out_value. nardi_apply_analyzed_move plays ranked move
 * `idx`, switching sides and recording sub-moves (read via nardi_move_count /
 * nardi_get_move) so the move can be animated, like a bot turn.
 *
 * All require a model loaded via nardi_load_model first. */
NardiStatus nardi_set_position(NardiHandle* h, const signed char* board /* [NARDI_BOARD_CELLS] */, int side);
NardiStatus nardi_evaluate_position(NardiHandle* h, float* out_value);
/* Cheap: roll {d1,d2} and enumerate legal whole-turn options (no lookahead ranking,
 * no net evals, no model required). Leaves the handle ready for human play
 * (select/move_die, or option_board + apply_human_move). Returns the option count
 * (0 = forced pass; -1 on error). Use this on the live/interactive handle and run
 * nardi_analyze_dice on a separate handle when ranked suggestions are wanted. */
int nardi_set_dice(NardiHandle* h, int d1, int d2);               /* >=0 count; -1 on error */
int nardi_analyze_dice(NardiHandle* h, int d1, int d2);            /* >=0 count; -1 on error */
int nardi_analyzed_count(NardiHandle* h);                          /* >=0; -1 on error */
NardiStatus nardi_analyzed_move(NardiHandle* h, int idx,
                                signed char* out_board /* [NARDI_BOARD_CELLS] */, float* out_value);
NardiStatus nardi_apply_analyzed_move(NardiHandle* h, int idx);

/* --- Analyzer line ---
 * The analyzer's line of play on a handle: a start position, then turns played
 * by hand (nardi_human_select / nardi_human_move_die, or a whole end board via
 * nardi_line_play_board), confirmed or passed, and undone either a sub-move at a
 * time or, at a turn start, back across confirmed turns (each turn start is kept
 * as a snapshot and restored with set_position). An optional game-dice script
 * (the reviewed game's rolls and positions from the jump-in point) locks the dice
 * at each relative turn and lets the line follow the game.
 *
 * Use the line functions (not nardi_set_dice / nardi_confirm_turn) for dice,
 * confirm and pass, so the line's snapshots stay in step with the board. Sub-move
 * play and its animation log (nardi_move_count / nardi_get_move) are the normal
 * incremental API on the same handle.
 *
 * Evals are expected score in [-2, +2] pinned to the line's anchor side (the
 * frame fixed at nardi_line_start), whatever side is on move. They are computed on
 * a SEPARATE eval handle (its loaded network is the one displayed); the eval
 * handle's position is overwritten. A terminal position reports the exact result
 * (+/-1, +/-2 mars) instead of the network's estimate. */

/* nardi_line_set_dice: dice locked to the script but the script has run out. */
#define NARDI_LINE_SCRIPT_EXHAUSTED (-2)
/* nardi_line_undo / nardi_line_follow_game results. */
#define NARDI_LINE_NOTHING 0
#define NARDI_LINE_SUBMOVE 1  /* undo: one sub-move peeled back */
#define NARDI_LINE_TURN 2     /* undo: stepped back across a turn; follow: played the game's move */
#define NARDI_LINE_PASSED 3   /* follow: the game's turn here was a pass */

/* Start a fresh line at `board` with `side` to move (0 white, 1 black) and the
 * eval pinned to `anchor`. Clears snapshots, the turn log and any script. */
NardiStatus nardi_line_start(NardiHandle* h, const signed char* board /* [NARDI_BOARD_CELLS] */,
                             int side, int anchor);
/* Attach the game-dice script: `n_dice` rolls (dice[2*i], dice[2*i+1] = roll at
 * relative turn i) and `n_boards` game positions (boards[24*i..] = position at the
 * start of relative turn i, the first being the start position). Turns the dice
 * lock on when n_dice > 0. Call right after nardi_line_start. */
NardiStatus nardi_line_set_game_script(NardiHandle* h, const int* dice, int n_dice,
                                       const signed char* boards, int n_boards);
int nardi_line_has_game_dice(NardiHandle* h);              /* 1/0; -1 on error */
int nardi_line_use_game_dice(NardiHandle* h);              /* 1/0; -1 on error */
/* Lock / unlock the dice to the script (ERR without a script or after a move). */
NardiStatus nardi_line_set_use_game_dice(NardiHandle* h, int on);
/* Roll the current turn's dice: {d1,d2}, or the script's roll at this relative
 * turn while locked (d1/d2 ignored). Allowed until a sub-move is made this turn.
 * Returns the legal option count (0 = no legal move: pass), -1 on error (moved
 * already, terminal), NARDI_LINE_SCRIPT_EXHAUSTED when locked past the script. */
int nardi_line_set_dice(NardiHandle* h, int d1, int d2);
/* This turn's dice: the applied roll, or the roll restored by a turn undo. */
NardiStatus nardi_line_dice(NardiHandle* h, int out_dice[2]);
int nardi_line_dice_applied(NardiHandle* h);              /* 1/0; -1 on error */
int nardi_line_moved_this_turn(NardiHandle* h);           /* 1/0; -1 on error */
int nardi_line_can_confirm(NardiHandle* h);               /* moved and complete: 1/0 */
NardiStatus nardi_line_confirm(NardiHandle* h);           /* ERR unless can_confirm */
NardiStatus nardi_line_pass(NardiHandle* h);              /* ERR unless the roll has no move */
/* Play, as a whole confirmed turn, the legal option reaching `end` (sub-moves are
 * recorded for animation). ERR when no option reaches it or a move was made. */
NardiStatus nardi_line_play_board(NardiHandle* h, const signed char* end /* [NARDI_BOARD_CELLS] */);
/* Undo: a sub-move if one was made this turn, else back across the last turn.
 * Returns NARDI_LINE_SUBMOVE / NARDI_LINE_TURN / NARDI_LINE_NOTHING; -1 on error. */
int nardi_line_undo(NardiHandle* h);
int nardi_line_can_undo(NardiHandle* h);                  /* 1/0; -1 on error */
int nardi_line_side(NardiHandle* h);                      /* side to move 0/1; -1 on error */
int nardi_line_anchor(NardiHandle* h);                    /* eval frame 0/1; -1 on error */
int nardi_line_rel_turn(NardiHandle* h);                  /* turns since start; -1 on error */
/* The confirmed board is the game's position at this relative turn. */
int nardi_line_on_game_line(NardiHandle* h);              /* 1/0; -1 on error */
int nardi_line_can_follow_game(NardiHandle* h);           /* 1/0; -1 on error */
/* Play the game's own turn here (its roll and resulting position). Returns
 * NARDI_LINE_TURN or NARDI_LINE_PASSED; -1 on error (cannot follow). */
int nardi_line_follow_game(NardiHandle* h);
/* Eval of the current board (mid-turn included) in the anchor frame. */
NardiStatus nardi_line_eval(NardiHandle* h, NardiHandle* eval_h, float* out_value);
/* Eval, in the anchor frame, of legal option `idx` of the applied roll (the
 * position after that whole move, opponent to move): one value per child. */
NardiStatus nardi_line_child_eval(NardiHandle* h, NardiHandle* eval_h, int idx, float* out_value);
/* Turns played on the line (confirmed, passed or followed), oldest first; a turn
 * undo removes the last. Turn idx: board and side before, dice, board after, and
 * whether a checker moved (0 = pass). */
int nardi_line_turn_count(NardiHandle* h);                /* >=0; -1 on error */
NardiStatus nardi_line_turn_get(NardiHandle* h, int idx,
                                signed char* out_pre /* [NARDI_BOARD_CELLS] */, int* out_side,
                                int out_dice[2], signed char* out_post /* [NARDI_BOARD_CELLS] */,
                                int* out_moved);

/* --- Counterfactual rollout ("computer in your seat") ---
 * Replays a game with the handle's network (load vzg0) picking the reviewed
 * side's moves on the game's own dice, and reports how it would have ended. The
 * opponent keeps their real move while every position so far matched the game's;
 * after the first deviation the network plays that side too. Past the game's last
 * turn the dice come from splitmix64 seeded with "nardi", so a game always
 * reproduces the same line. Capped at 600 turns (finished = 0 if hit).
 *
 * Turns are fed as the game plays them and the rollout is closed at game end. A
 * step plays one rollout turn; when it needs a roll the game hasn't played yet it
 * parks (NARDI_CF_NEEDS_TURN) until the next feed or close. Nothing here runs a
 * thread: the shell runs the steps on its own background thread, and since the
 * handle is not thread-safe, it serializes feed / close / cancel with them. The
 * rollout uses the handle's position (overwritten), so give it its own handle. */
#define NARDI_CF_NEEDS_TURN 0   /* parked: waiting for the game's next turn */
#define NARDI_CF_STEPPED 1      /* played one rollout turn */
#define NARDI_CF_DONE 2         /* finished (or cancelled / empty: no outcome) */

/* Reset to an empty rollout for `review_side` (0 white, 1 black). */
NardiStatus nardi_cf_start(NardiHandle* h, int review_side);
/* Hand the rollout the turn the game just played: board and side before it, its
 * roll, and the board after it (= pre for a pass). ERR after close / cancel. */
NardiStatus nardi_cf_feed(NardiHandle* h, const signed char* pre /* [NARDI_BOARD_CELLS] */, int side,
                          int d1, int d2, const signed char* post /* [NARDI_BOARD_CELLS] */);
/* The game is over: no more turns. The rollout plays out its own tail. */
NardiStatus nardi_cf_close(NardiHandle* h);
/* The game was abandoned: the next step finishes with no outcome. Ignored once
 * closed (that work is finite and its answer may still be wanted). */
NardiStatus nardi_cf_cancel(NardiHandle* h);
int nardi_cf_step(NardiHandle* h);        /* NARDI_CF_*; -1 on error */
int nardi_cf_run(NardiHandle* h);         /* steps until NEEDS_TURN or DONE; -1 on error */
int nardi_cf_done(NardiHandle* h);        /* 1/0; -1 on error */
int nardi_cf_turn_count(NardiHandle* h);  /* turns fed; -1 on error */
int nardi_cf_turns_played(NardiHandle* h); /* rollout turns played so far, passes included; -1 on error */
/* Rough 0..1 completion (how far the rollout's leader has borne off); 1 when done. */
NardiStatus nardi_cf_progress(NardiHandle* h, float* out);
/* Outcome: out[0] reviewed side won, out[1] mars, out[2] reached a terminal
 * position. Returns 1 with out written; 0 when there is none (not done yet,
 * cancelled, or no turns were fed); -1 on error. */
int nardi_cf_result(NardiHandle* h, int out[3]);

/* --- Game review ---
 * A post-game review of one Game from the reviewed side's view, kept on a handle.
 * The handle's own loaded network ranks the moves (the selection net, vzg0 in the
 * apps: blunders); a SEPARATE eval handle's network gives the graph evals (the
 * display net, res2). Both handles' positions are overwritten.
 *
 * Points: 0 is the start (the board before turn 0), i >= 1 the position after
 * turn i-1, so a review of n turns has n + 1 points. Once the turns are in, every
 * point's board, side to move, mover, dice, caption and pip counts can be read;
 * evals and blunders need the review computed, step by step (nardi_review_step)
 * or in one blocking call (nardi_review_compute).
 *
 * Evals are expected score in [-2, +2] in the reviewed side's frame (the side-to-
 * move value pinned with the sign convention; a terminal position reports the
 * exact +/-1, +/-2 mars). A blunder is best - played (>= 0) by one-ply lookahead,
 * with the best and played values, for each of the reviewed side's turns that
 * had more than one legal option. The biggest blunder is the point with the
 * largest blunder (first on ties).
 *
 * Threading: nardi_review_cancel and nardi_review_progress may be called from any
 * thread while a compute runs on another; everything else follows the handle
 * rule. A cancel stays in force until the next begin: the review is left not
 * ready and must be rebuilt to compute again. */

/* nardi_review_values flags. */
#define NARDI_REVIEW_HAS_EVAL 1
#define NARDI_REVIEW_HAS_BLUNDER 2 /* blunder, best and played are set */

/* Start an empty review of `review_side` (0 white, 1 black); clears any cancel. */
NardiStatus nardi_review_begin(NardiHandle* h, int review_side);
/* Append the next turn: the board before it, the mover (0/1), the dice (larger
 * first), the board after it and whether a checker moved (0 = pass). */
NardiStatus nardi_review_add_turn(NardiHandle* h, const signed char* pre /* [NARDI_BOARD_CELLS] */,
                                  int side, int d1, int d2,
                                  const signed char* post /* [NARDI_BOARD_CELLS] */, int moved);
/* Begin a review of `review_side` with every turn of `record_h`'s game record
 * (copied: record_h may be destroyed afterwards). */
NardiStatus nardi_review_from_record(NardiHandle* h, NardiHandle* record_h, int review_side);
int nardi_review_point_count(NardiHandle* h);              /* >=0; -1 on error */
/* Compute the next point. Returns the points still to compute (0 = done or
 * cancelled); -1 on error (no turns, no eval handle). */
int nardi_review_step(NardiHandle* h, NardiHandle* eval_h);
/* Compute every remaining point: 1 done, 0 cancelled, -1 on error. */
int nardi_review_compute(NardiHandle* h, NardiHandle* eval_h);
void nardi_review_cancel(NardiHandle* h);                  /* any thread */
float nardi_review_progress(NardiHandle* h);               /* 0..1, any thread; -1 on error */
int nardi_review_ready(NardiHandle* h);                    /* 1/0; -1 on error */
/* Point `idx`: board, side to move (0/1), mover (-1 for the start), dice ({0,0}
 * for the start) and whether a checker moved (1 for the start). Any out may be NULL. */
NardiStatus nardi_review_point(NardiHandle* h, int idx, signed char* out_board /* [NARDI_BOARD_CELLS] */,
                               int* out_side, int* out_mover, int out_dice[2], int* out_moved);
/* Point `idx`'s computed values: *out_flags gets NARDI_REVIEW_HAS_* bits (no eval
 * without a model on the eval handle; no blunder for a start, pass, forced or
 * opponent turn). ERR until the point is computed. Any out may be NULL. */
NardiStatus nardi_review_values(NardiHandle* h, int idx, int* out_flags, float* out_eval,
                                float* out_blunder, float* out_best, float* out_played);
/* The biggest blunder's point (>0) with its delta, 0 when no turn lost anything;
 * -1 on error (the review is not ready). out_delta may be NULL. */
int nardi_review_biggest_blunder(NardiHandle* h, float* out_delta);
/* Pip counts at point `idx`: out_pips[0] white, [1] black. */
NardiStatus nardi_review_pips(NardiHandle* h, int idx, int out_pips[2]);
/* Point `idx`'s caption, UTF-8: "Start", "pass", or the move text (see
 * nardi_move_caption). snprintf-style like nardi_record_adr0002. -1 on error. */
int nardi_review_caption(NardiHandle* h, int idx, char* out, int cap);
/* The game's rolls from point `idx` on (turn k's roll leads out of point k), as
 * {d1,d2} pairs into out_dice[2*k..]: returns the roll count and writes at most
 * `cap` rolls (out may be NULL with cap 0 to size it). -1 on error. */
int nardi_review_dice_from(NardiHandle* h, int idx, int* out_dice, int cap);
/* The game's positions from point `idx` on, aligned with nardi_review_dice_from
 * (roll k leads from board k to board k+1), packed NARDI_BOARD_CELLS each: returns
 * the board count and writes at most `cap` boards. -1 on error. */
int nardi_review_boards_from(NardiHandle* h, int idx, signed char* out_boards, int cap);

/* Move caption (no handle): one turn's checker moves as UTF-8 text in point
 * numbers 1..24 along the mover's path (head = 1), e.g. "1,12 → 5,18", "24 → off",
 * "—" when nothing moved; `mover` 0 white / 1 black. snprintf-style; -1 on a null
 * board. */
int nardi_move_caption(const signed char* pre /* [NARDI_BOARD_CELLS] */,
                       const signed char* post /* [NARDI_BOARD_CELLS] */, int mover, char* out, int cap);

/* Most recent error message for this handle (never NULL; "" if none). */
const char* nardi_last_error(NardiHandle* h);

/* The engine's version, NARDI_ENGINE_VERSION in shared/version.xcconfig, compiled
 * in by each build (-DNARDI_ENGINE_VERSION=1.0.0); "unknown" for a build that did
 * not pass it. A static string (never NULL, never freed), so a shell or a future
 * game-server handshake (ADR-0003) can ask the engine itself. */
const char* nardi_engine_version(void);

#ifdef __cplusplus
} /* extern "C" */
#endif

#endif /* NARDI_C_API_H */
