// 1:1 JNI mirror of nardi_c_api.h for com.haykg.nardi.engine.NardiNative.
//
// Rules (ADR-0004): no game logic here. Each function forwards to exactly one C
// API call and returns its result unchanged. The only work done is marshalling:
// the handle travels as a jlong, and C out-parameters are written into the
// caller's Java arrays (a too-short array raises ArrayIndexOutOfBoundsException
// in Java rather than overrunning memory). Errors stay C-style: status codes and
// nardi_last_error(); the Kotlin wrapper decides what to throw.

#include <jni.h>

#include <vector>

#include "nardi_c_api.h"

namespace
{

NardiHandle* H(jlong h)
{
    return reinterpret_cast<NardiHandle*>(h);
}

} // namespace

#define NARDI_JNI(ret, name) extern "C" JNIEXPORT ret JNICALL Java_com_haykg_nardi_engine_NardiNative_##name

// --- Lifecycle -------------------------------------------------------------------

NARDI_JNI(jlong, create)(JNIEnv*, jobject)
{
    return reinterpret_cast<jlong>(nardi_create());
}

NARDI_JNI(void, destroy)(JNIEnv*, jobject, jlong h)
{
    nardi_destroy(H(h));
}

NARDI_JNI(jint, reset)(JNIEnv*, jobject, jlong h)
{
    return nardi_reset(H(h));
}

// --- Configuration ---------------------------------------------------------------

NARDI_JNI(jint, loadModel)(JNIEnv* env, jobject, jlong h, jstring path)
{
    const char* p = path ? env->GetStringUTFChars(path, nullptr) : nullptr;
    const jint rc = nardi_load_model(H(h), p);
    if(p)
        env->ReleaseStringUTFChars(path, p);
    return rc;
}

NARDI_JNI(jint, configurePlayers)(JNIEnv*, jobject, jlong h, jint white, jint black)
{
    return nardi_configure_players(H(h), static_cast<NardiStrategy>(white), static_cast<NardiStrategy>(black));
}

NARDI_JNI(jint, setMctsParams)(JNIEnv*, jobject, jlong h, jint nSims, jfloat temperature, jint exploratory,
                               jfloat cUct, jfloat dirichletEps, jfloat dirichletAlpha, jint rolloutsPerLeaf)
{
    return nardi_set_mcts_params(H(h), nSims, temperature, exploratory, cUct, dirichletEps, dirichletAlpha,
                                 rolloutsPerLeaf);
}

// --- Orchestrator + queries ------------------------------------------------------

NARDI_JNI(jint, advance)(JNIEnv*, jobject, jlong h)
{
    return nardi_advance(H(h));
}

NARDI_JNI(jint, currentPlayer)(JNIEnv*, jobject, jlong h) { return nardi_current_player(H(h)); }
NARDI_JNI(jint, sign)(JNIEnv*, jobject, jlong h) { return nardi_sign(H(h)); }
NARDI_JNI(jint, isTerminal)(JNIEnv*, jobject, jlong h) { return nardi_is_terminal(H(h)); }
NARDI_JNI(jint, shouldContinue)(JNIEnv*, jobject, jlong h) { return nardi_should_continue(H(h)); }
NARDI_JNI(jint, winnerResult)(JNIEnv*, jobject, jlong h) { return nardi_winner_result(H(h)); }

NARDI_JNI(jint, dice)(JNIEnv* env, jobject, jlong h, jintArray out)
{
    int d[2] = {0, 0};
    const jint rc = nardi_dice(H(h), d);
    const jint v[2] = {d[0], d[1]};
    env->SetIntArrayRegion(out, 0, 2, v);
    return rc;
}

NARDI_JNI(jint, pipCounts)(JNIEnv* env, jobject, jlong h, jintArray out)
{
    int p[2] = {0, 0};
    const jint rc = nardi_pip_counts(H(h), p);
    const jint v[2] = {p[0], p[1]};
    env->SetIntArrayRegion(out, 0, 2, v);
    return rc;
}

NARDI_JNI(jint, board)(JNIEnv* env, jobject, jlong h, jbyteArray out)
{
    signed char b[NARDI_BOARD_CELLS] = {};
    const jint rc = nardi_board(H(h), b);
    env->SetByteArrayRegion(out, 0, NARDI_BOARD_CELLS, reinterpret_cast<const jbyte*>(b));
    return rc;
}

// --- Human moves: whole-end-board style -------------------------------------------

NARDI_JNI(jint, legalMoveCount)(JNIEnv*, jobject, jlong h) { return nardi_legal_move_count(H(h)); }

NARDI_JNI(jint, optionBoard)(JNIEnv* env, jobject, jlong h, jint idx, jbyteArray out)
{
    signed char b[NARDI_BOARD_CELLS] = {};
    const jint rc = nardi_option_board(H(h), idx, b);
    env->SetByteArrayRegion(out, 0, NARDI_BOARD_CELLS, reinterpret_cast<const jbyte*>(b));
    return rc;
}

NARDI_JNI(jint, applyHumanMove)(JNIEnv*, jobject, jlong h, jint idx) { return nardi_apply_human_move(H(h), idx); }

// --- Human moves: incremental ----------------------------------------------------

NARDI_JNI(jint, humanSelect)(JNIEnv*, jobject, jlong h, jint row, jint col) { return nardi_human_select(H(h), row, col); }
NARDI_JNI(jint, humanMoveDie)(JNIEnv*, jobject, jlong h, jint dieIdx) { return nardi_human_move_die(H(h), dieIdx); }
NARDI_JNI(jint, humanUndo)(JNIEnv*, jobject, jlong h) { return nardi_human_undo(H(h)); }
NARDI_JNI(jint, canUseDie)(JNIEnv*, jobject, jlong h, jint dieIdx) { return nardi_can_use_die(H(h), dieIdx); }
NARDI_JNI(jint, startsMask)(JNIEnv*, jobject, jlong h, jint dieIdx) { return nardi_starts_mask(H(h), dieIdx); }
NARDI_JNI(jint, startSelected)(JNIEnv*, jobject, jlong h) { return nardi_start_selected(H(h)); }

NARDI_JNI(jint, selectedStart)(JNIEnv* env, jobject, jlong h, jintArray out)
{
    int rc2[2] = {-1, -1};
    const jint rc = nardi_selected_start(H(h), rc2);
    const jint v[2] = {rc2[0], rc2[1]};
    env->SetIntArrayRegion(out, 0, 2, v);
    return rc;
}

NARDI_JNI(jint, turnInProgress)(JNIEnv*, jobject, jlong h) { return nardi_turn_in_progress(H(h)); }
NARDI_JNI(jint, turnIsComplete)(JNIEnv*, jobject, jlong h) { return nardi_turn_is_complete(H(h)); }
NARDI_JNI(jint, confirmTurn)(JNIEnv*, jobject, jlong h) { return nardi_confirm_turn(H(h)); }

// --- Move log + turn record ------------------------------------------------------

NARDI_JNI(jint, moveCount)(JNIEnv*, jobject, jlong h) { return nardi_move_count(H(h)); }

NARDI_JNI(jint, getMove)(JNIEnv* env, jobject, jlong h, jint idx, jintArray out)
{
    int m[4] = {0, 0, 0, 0};
    const jint rc = nardi_get_move(H(h), idx, m);
    const jint v[4] = {m[0], m[1], m[2], m[3]};
    env->SetIntArrayRegion(out, 0, 4, v);
    return rc;
}

NARDI_JNI(jint, turnRecordCount)(JNIEnv*, jobject, jlong h) { return nardi_turn_record_count(H(h)); }

NARDI_JNI(jint, turnRecordGet)(JNIEnv* env, jobject, jlong h, jint idx, jintArray outDice, jintArray outMoves,
                               jintArray outNMoves)
{
    int dice[2] = {0, 0};
    int moves[2 * NARDI_MAX_TURN_MOVES] = {};
    int n = 0;
    const jint rc = nardi_turn_record_get(H(h), idx, dice, moves, &n);
    const jint d[2] = {dice[0], dice[1]};
    jint m[2 * NARDI_MAX_TURN_MOVES];
    for(int i = 0; i < 2 * NARDI_MAX_TURN_MOVES; ++i)
        m[i] = moves[i];
    const jint nv = n;
    env->SetIntArrayRegion(outDice, 0, 2, d);
    env->SetIntArrayRegion(outMoves, 0, 2 * NARDI_MAX_TURN_MOVES, m);
    env->SetIntArrayRegion(outNMoves, 0, 1, &nv);
    return rc;
}

// --- Game record -----------------------------------------------------------------

NARDI_JNI(jint, recordCount)(JNIEnv*, jobject, jlong h) { return nardi_record_count(H(h)); }

NARDI_JNI(jint, recordTurn)(JNIEnv* env, jobject, jlong h, jint idx, jbyteArray outPre, jintArray outSide,
                            jintArray outDice, jbyteArray outPost, jintArray outMoves, jintArray outNMoves)
{
    signed char pre[NARDI_BOARD_CELLS] = {}, post[NARDI_BOARD_CELLS] = {};
    int side = 0, dice[2] = {0, 0}, moves[2 * NARDI_MAX_TURN_MOVES] = {}, n = 0;
    const jint rc = nardi_record_turn(H(h), idx, pre, &side, dice, post, moves, &n);
    const jint s = side, nv = n;
    const jint d[2] = {dice[0], dice[1]};
    jint m[2 * NARDI_MAX_TURN_MOVES];
    for(int i = 0; i < 2 * NARDI_MAX_TURN_MOVES; ++i)
        m[i] = moves[i];
    env->SetByteArrayRegion(outPre, 0, NARDI_BOARD_CELLS, reinterpret_cast<const jbyte*>(pre));
    env->SetIntArrayRegion(outSide, 0, 1, &s);
    env->SetIntArrayRegion(outDice, 0, 2, d);
    env->SetByteArrayRegion(outPost, 0, NARDI_BOARD_CELLS, reinterpret_cast<const jbyte*>(post));
    env->SetIntArrayRegion(outMoves, 0, 2 * NARDI_MAX_TURN_MOVES, m);
    env->SetIntArrayRegion(outNMoves, 0, 1, &nv);
    return rc;
}

// nardi_record_adr0002 sized then filled; null on error. (The JSON is ASCII.)
NARDI_JNI(jstring, recordAdr0002)(JNIEnv* env, jobject, jlong h)
{
    const int n = nardi_record_adr0002(H(h), nullptr, 0);
    if(n < 0)
        return nullptr;
    std::vector<char> buf(static_cast<size_t>(n) + 1);
    if(nardi_record_adr0002(H(h), buf.data(), n + 1) != n)
        return nullptr;
    return env->NewStringUTF(buf.data());
}

NARDI_JNI(jint, recordRebuild)(JNIEnv* env, jobject, jlong h, jstring json, jint firstSide)
{
    const char* j = json ? env->GetStringUTFChars(json, nullptr) : nullptr;
    const jint rc = nardi_record_rebuild(H(h), j, firstSide);
    if(j)
        env->ReleaseStringUTFChars(json, j);
    return rc;
}

// --- Analysis mode ---------------------------------------------------------------

NARDI_JNI(jint, setPosition)(JNIEnv* env, jobject, jlong h, jbyteArray board, jint side)
{
    signed char b[NARDI_BOARD_CELLS] = {};
    env->GetByteArrayRegion(board, 0, NARDI_BOARD_CELLS, reinterpret_cast<jbyte*>(b));
    if(env->ExceptionCheck())
        return NARDI_ERR;
    return nardi_set_position(H(h), b, side);
}

NARDI_JNI(jint, evaluatePosition)(JNIEnv* env, jobject, jlong h, jfloatArray out)
{
    float v = 0.0f;
    const jint rc = nardi_evaluate_position(H(h), &v);
    env->SetFloatArrayRegion(out, 0, 1, &v);
    return rc;
}

NARDI_JNI(jint, setDice)(JNIEnv*, jobject, jlong h, jint d1, jint d2) { return nardi_set_dice(H(h), d1, d2); }
NARDI_JNI(jint, analyzeDice)(JNIEnv*, jobject, jlong h, jint d1, jint d2) { return nardi_analyze_dice(H(h), d1, d2); }
NARDI_JNI(jint, analyzedCount)(JNIEnv*, jobject, jlong h) { return nardi_analyzed_count(H(h)); }

NARDI_JNI(jint, analyzedMove)(JNIEnv* env, jobject, jlong h, jint idx, jbyteArray outBoard, jfloatArray outValue)
{
    signed char b[NARDI_BOARD_CELLS] = {};
    float v = 0.0f;
    const jint rc = nardi_analyzed_move(H(h), idx, b, &v);
    env->SetByteArrayRegion(outBoard, 0, NARDI_BOARD_CELLS, reinterpret_cast<const jbyte*>(b));
    env->SetFloatArrayRegion(outValue, 0, 1, &v);
    return rc;
}

NARDI_JNI(jint, applyAnalyzedMove)(JNIEnv*, jobject, jlong h, jint idx) { return nardi_apply_analyzed_move(H(h), idx); }

// --- Analyzer line ---------------------------------------------------------------

NARDI_JNI(jint, lineStart)(JNIEnv* env, jobject, jlong h, jbyteArray board, jint side, jint anchor)
{
    signed char b[NARDI_BOARD_CELLS] = {};
    env->GetByteArrayRegion(board, 0, NARDI_BOARD_CELLS, reinterpret_cast<jbyte*>(b));
    if(env->ExceptionCheck())
        return NARDI_ERR;
    return nardi_line_start(H(h), b, side, anchor);
}

NARDI_JNI(jint, lineSetGameScript)(JNIEnv* env, jobject, jlong h, jintArray dice, jint nDice,
                                   jbyteArray boards, jint nBoards)
{
    if(nDice < 0 || nBoards < 0)
        return nardi_line_set_game_script(H(h), nullptr, nDice, nullptr, nBoards);   // reports the error
    std::vector<int> d(static_cast<size_t>(2 * nDice));
    std::vector<jint> dj(d.size());
    env->GetIntArrayRegion(dice, 0, static_cast<jsize>(dj.size()), dj.data());
    std::vector<signed char> b(static_cast<size_t>(nBoards) * NARDI_BOARD_CELLS);
    env->GetByteArrayRegion(boards, 0, static_cast<jsize>(b.size()), reinterpret_cast<jbyte*>(b.data()));
    if(env->ExceptionCheck())
        return NARDI_ERR;
    for(size_t i = 0; i < d.size(); ++i)
        d[i] = dj[i];
    return nardi_line_set_game_script(H(h), d.data(), nDice, b.data(), nBoards);
}

NARDI_JNI(jint, lineHasGameDice)(JNIEnv*, jobject, jlong h) { return nardi_line_has_game_dice(H(h)); }
NARDI_JNI(jint, lineUseGameDice)(JNIEnv*, jobject, jlong h) { return nardi_line_use_game_dice(H(h)); }
NARDI_JNI(jint, lineSetUseGameDice)(JNIEnv*, jobject, jlong h, jint on) { return nardi_line_set_use_game_dice(H(h), on); }
NARDI_JNI(jint, lineSetDice)(JNIEnv*, jobject, jlong h, jint d1, jint d2) { return nardi_line_set_dice(H(h), d1, d2); }

NARDI_JNI(jint, lineDice)(JNIEnv* env, jobject, jlong h, jintArray out)
{
    int d[2] = {0, 0};
    const jint rc = nardi_line_dice(H(h), d);
    const jint v[2] = {d[0], d[1]};
    env->SetIntArrayRegion(out, 0, 2, v);
    return rc;
}

NARDI_JNI(jint, lineDiceApplied)(JNIEnv*, jobject, jlong h) { return nardi_line_dice_applied(H(h)); }
NARDI_JNI(jint, lineMovedThisTurn)(JNIEnv*, jobject, jlong h) { return nardi_line_moved_this_turn(H(h)); }
NARDI_JNI(jint, lineCanConfirm)(JNIEnv*, jobject, jlong h) { return nardi_line_can_confirm(H(h)); }
NARDI_JNI(jint, lineConfirm)(JNIEnv*, jobject, jlong h) { return nardi_line_confirm(H(h)); }
NARDI_JNI(jint, linePass)(JNIEnv*, jobject, jlong h) { return nardi_line_pass(H(h)); }

NARDI_JNI(jint, linePlayBoard)(JNIEnv* env, jobject, jlong h, jbyteArray end)
{
    signed char b[NARDI_BOARD_CELLS] = {};
    env->GetByteArrayRegion(end, 0, NARDI_BOARD_CELLS, reinterpret_cast<jbyte*>(b));
    if(env->ExceptionCheck())
        return NARDI_ERR;
    return nardi_line_play_board(H(h), b);
}

NARDI_JNI(jint, lineUndo)(JNIEnv*, jobject, jlong h) { return nardi_line_undo(H(h)); }
NARDI_JNI(jint, lineCanUndo)(JNIEnv*, jobject, jlong h) { return nardi_line_can_undo(H(h)); }
NARDI_JNI(jint, lineSide)(JNIEnv*, jobject, jlong h) { return nardi_line_side(H(h)); }
NARDI_JNI(jint, lineAnchor)(JNIEnv*, jobject, jlong h) { return nardi_line_anchor(H(h)); }
NARDI_JNI(jint, lineRelTurn)(JNIEnv*, jobject, jlong h) { return nardi_line_rel_turn(H(h)); }
NARDI_JNI(jint, lineOnGameLine)(JNIEnv*, jobject, jlong h) { return nardi_line_on_game_line(H(h)); }
NARDI_JNI(jint, lineCanFollowGame)(JNIEnv*, jobject, jlong h) { return nardi_line_can_follow_game(H(h)); }
NARDI_JNI(jint, lineFollowGame)(JNIEnv*, jobject, jlong h) { return nardi_line_follow_game(H(h)); }

NARDI_JNI(jint, lineEval)(JNIEnv* env, jobject, jlong h, jlong evalH, jfloatArray out)
{
    float v = 0.0f;
    const jint rc = nardi_line_eval(H(h), H(evalH), &v);
    env->SetFloatArrayRegion(out, 0, 1, &v);
    return rc;
}

NARDI_JNI(jint, lineChildEval)(JNIEnv* env, jobject, jlong h, jlong evalH, jint idx, jfloatArray out)
{
    float v = 0.0f;
    const jint rc = nardi_line_child_eval(H(h), H(evalH), idx, &v);
    env->SetFloatArrayRegion(out, 0, 1, &v);
    return rc;
}

NARDI_JNI(jint, lineTurnCount)(JNIEnv*, jobject, jlong h) { return nardi_line_turn_count(H(h)); }

NARDI_JNI(jint, lineTurnGet)(JNIEnv* env, jobject, jlong h, jint idx, jbyteArray outPre, jintArray outSide,
                             jintArray outDice, jbyteArray outPost, jintArray outMoved)
{
    signed char pre[NARDI_BOARD_CELLS] = {}, post[NARDI_BOARD_CELLS] = {};
    int side = 0, dice[2] = {0, 0}, moved = 0;
    const jint rc = nardi_line_turn_get(H(h), idx, pre, &side, dice, post, &moved);
    const jint s = side, m = moved;
    const jint d[2] = {dice[0], dice[1]};
    env->SetByteArrayRegion(outPre, 0, NARDI_BOARD_CELLS, reinterpret_cast<const jbyte*>(pre));
    env->SetIntArrayRegion(outSide, 0, 1, &s);
    env->SetIntArrayRegion(outDice, 0, 2, d);
    env->SetByteArrayRegion(outPost, 0, NARDI_BOARD_CELLS, reinterpret_cast<const jbyte*>(post));
    env->SetIntArrayRegion(outMoved, 0, 1, &m);
    return rc;
}

// --- Counterfactual rollout ----------------------------------------------------------

NARDI_JNI(jint, cfStart)(JNIEnv*, jobject, jlong h, jint reviewSide) { return nardi_cf_start(H(h), reviewSide); }

NARDI_JNI(jint, cfFeed)(JNIEnv* env, jobject, jlong h, jbyteArray pre, jint side, jint d1, jint d2, jbyteArray post)
{
    signed char a[NARDI_BOARD_CELLS] = {}, b[NARDI_BOARD_CELLS] = {};
    env->GetByteArrayRegion(pre, 0, NARDI_BOARD_CELLS, reinterpret_cast<jbyte*>(a));
    env->GetByteArrayRegion(post, 0, NARDI_BOARD_CELLS, reinterpret_cast<jbyte*>(b));
    if(env->ExceptionCheck())
        return NARDI_ERR;
    return nardi_cf_feed(H(h), a, side, d1, d2, b);
}

NARDI_JNI(jint, cfClose)(JNIEnv*, jobject, jlong h) { return nardi_cf_close(H(h)); }
NARDI_JNI(jint, cfCancel)(JNIEnv*, jobject, jlong h) { return nardi_cf_cancel(H(h)); }
NARDI_JNI(jint, cfStep)(JNIEnv*, jobject, jlong h) { return nardi_cf_step(H(h)); }
NARDI_JNI(jint, cfRun)(JNIEnv*, jobject, jlong h) { return nardi_cf_run(H(h)); }
NARDI_JNI(jint, cfDone)(JNIEnv*, jobject, jlong h) { return nardi_cf_done(H(h)); }
NARDI_JNI(jint, cfTurnCount)(JNIEnv*, jobject, jlong h) { return nardi_cf_turn_count(H(h)); }
NARDI_JNI(jint, cfTurnsPlayed)(JNIEnv*, jobject, jlong h) { return nardi_cf_turns_played(H(h)); }

NARDI_JNI(jint, cfProgress)(JNIEnv* env, jobject, jlong h, jfloatArray out)
{
    float v = 0.0f;
    const jint rc = nardi_cf_progress(H(h), &v);
    env->SetFloatArrayRegion(out, 0, 1, &v);
    return rc;
}

NARDI_JNI(jint, cfResult)(JNIEnv* env, jobject, jlong h, jintArray out)
{
    int o[3] = {0, 0, 0};
    const jint rc = nardi_cf_result(H(h), o);
    const jint v[3] = {o[0], o[1], o[2]};
    env->SetIntArrayRegion(out, 0, 3, v);
    return rc;
}

// --- Game review -----------------------------------------------------------------

namespace
{

// A C-API string sized then filled through `fill(out, cap)`; null on error. The
// captions are UTF-8 with BMP-only symbols, which NewStringUTF reads unchanged.
template<typename Fill>
jstring sized_string(JNIEnv* env, Fill fill)
{
    const int n = fill(nullptr, 0);
    if(n < 0)
        return nullptr;
    std::vector<char> buf(static_cast<size_t>(n) + 1);
    if(fill(buf.data(), n + 1) != n)
        return nullptr;
    return env->NewStringUTF(buf.data());
}

} // namespace

NARDI_JNI(jint, reviewBegin)(JNIEnv*, jobject, jlong h, jint side) { return nardi_review_begin(H(h), side); }

NARDI_JNI(jint, reviewAddTurn)(JNIEnv* env, jobject, jlong h, jbyteArray pre, jint side, jint d1, jint d2,
                               jbyteArray post, jint moved)
{
    signed char a[NARDI_BOARD_CELLS] = {}, b[NARDI_BOARD_CELLS] = {};
    env->GetByteArrayRegion(pre, 0, NARDI_BOARD_CELLS, reinterpret_cast<jbyte*>(a));
    env->GetByteArrayRegion(post, 0, NARDI_BOARD_CELLS, reinterpret_cast<jbyte*>(b));
    if(env->ExceptionCheck())
        return NARDI_ERR;
    return nardi_review_add_turn(H(h), a, side, d1, d2, b, moved);
}

NARDI_JNI(jint, reviewFromRecord)(JNIEnv*, jobject, jlong h, jlong recordH, jint side)
{
    return nardi_review_from_record(H(h), H(recordH), side);
}

NARDI_JNI(jint, reviewPointCount)(JNIEnv*, jobject, jlong h) { return nardi_review_point_count(H(h)); }
NARDI_JNI(jint, reviewStep)(JNIEnv*, jobject, jlong h, jlong evalH) { return nardi_review_step(H(h), H(evalH)); }
NARDI_JNI(jint, reviewCompute)(JNIEnv*, jobject, jlong h, jlong evalH) { return nardi_review_compute(H(h), H(evalH)); }
NARDI_JNI(void, reviewCancel)(JNIEnv*, jobject, jlong h) { nardi_review_cancel(H(h)); }
NARDI_JNI(jfloat, reviewProgress)(JNIEnv*, jobject, jlong h) { return nardi_review_progress(H(h)); }
NARDI_JNI(jint, reviewReady)(JNIEnv*, jobject, jlong h) { return nardi_review_ready(H(h)); }

NARDI_JNI(jint, reviewPoint)(JNIEnv* env, jobject, jlong h, jint idx, jbyteArray outBoard, jintArray outSide,
                             jintArray outMover, jintArray outDice, jintArray outMoved)
{
    signed char b[NARDI_BOARD_CELLS] = {};
    int side = 0, mover = 0, dice[2] = {0, 0}, moved = 0;
    const jint rc = nardi_review_point(H(h), idx, b, &side, &mover, dice, &moved);
    const jint s = side, mv = mover, m = moved;
    const jint d[2] = {dice[0], dice[1]};
    env->SetByteArrayRegion(outBoard, 0, NARDI_BOARD_CELLS, reinterpret_cast<const jbyte*>(b));
    env->SetIntArrayRegion(outSide, 0, 1, &s);
    env->SetIntArrayRegion(outMover, 0, 1, &mv);
    env->SetIntArrayRegion(outDice, 0, 2, d);
    env->SetIntArrayRegion(outMoved, 0, 1, &m);
    return rc;
}

// outValues = {eval, blunder, best, played}.
NARDI_JNI(jint, reviewValues)(JNIEnv* env, jobject, jlong h, jint idx, jintArray outFlags, jfloatArray outValues)
{
    int flags = 0;
    float v[4] = {0, 0, 0, 0};
    const jint rc = nardi_review_values(H(h), idx, &flags, &v[0], &v[1], &v[2], &v[3]);
    const jint f = flags;
    env->SetIntArrayRegion(outFlags, 0, 1, &f);
    env->SetFloatArrayRegion(outValues, 0, 4, v);
    return rc;
}

NARDI_JNI(jint, reviewBiggestBlunder)(JNIEnv* env, jobject, jlong h, jfloatArray outDelta)
{
    float d = 0.0f;
    const jint rc = nardi_review_biggest_blunder(H(h), &d);
    env->SetFloatArrayRegion(outDelta, 0, 1, &d);
    return rc;
}

NARDI_JNI(jint, reviewPips)(JNIEnv* env, jobject, jlong h, jint idx, jintArray out)
{
    int p[2] = {0, 0};
    const jint rc = nardi_review_pips(H(h), idx, p);
    const jint v[2] = {p[0], p[1]};
    env->SetIntArrayRegion(out, 0, 2, v);
    return rc;
}

NARDI_JNI(jstring, reviewCaption)(JNIEnv* env, jobject, jlong h, jint idx)
{
    return sized_string(env, [&](char* out, int cap) { return nardi_review_caption(H(h), idx, out, cap); });
}

// outDice may be null with cap 0 (size query); else it holds at least 2 * cap ints.
NARDI_JNI(jint, reviewDiceFrom)(JNIEnv* env, jobject, jlong h, jint idx, jintArray outDice, jint cap)
{
    if(outDice == nullptr || cap <= 0)
        return nardi_review_dice_from(H(h), idx, nullptr, 0);
    std::vector<int> d(static_cast<size_t>(2 * cap));
    const jint n = nardi_review_dice_from(H(h), idx, d.data(), cap);
    std::vector<jint> dj(d.begin(), d.end());
    env->SetIntArrayRegion(outDice, 0, static_cast<jsize>(dj.size()), dj.data());
    return n;
}

// outBoards may be null with cap 0 (size query); else it holds cap boards.
NARDI_JNI(jint, reviewBoardsFrom)(JNIEnv* env, jobject, jlong h, jint idx, jbyteArray outBoards, jint cap)
{
    if(outBoards == nullptr || cap <= 0)
        return nardi_review_boards_from(H(h), idx, nullptr, 0);
    std::vector<signed char> b(static_cast<size_t>(cap) * NARDI_BOARD_CELLS);
    const jint n = nardi_review_boards_from(H(h), idx, b.data(), cap);
    env->SetByteArrayRegion(outBoards, 0, static_cast<jsize>(b.size()), reinterpret_cast<const jbyte*>(b.data()));
    return n;
}

NARDI_JNI(jstring, moveCaption)(JNIEnv* env, jobject, jbyteArray pre, jbyteArray post, jint mover)
{
    signed char a[NARDI_BOARD_CELLS] = {}, b[NARDI_BOARD_CELLS] = {};
    env->GetByteArrayRegion(pre, 0, NARDI_BOARD_CELLS, reinterpret_cast<jbyte*>(a));
    env->GetByteArrayRegion(post, 0, NARDI_BOARD_CELLS, reinterpret_cast<jbyte*>(b));
    if(env->ExceptionCheck())
        return nullptr;
    return sized_string(env, [&](char* out, int cap) { return nardi_move_caption(a, b, mover, out, cap); });
}

// --- Errors ----------------------------------------------------------------------

NARDI_JNI(jstring, lastError)(JNIEnv* env, jobject, jlong h)
{
    return env->NewStringUTF(nardi_last_error(H(h)));
}

NARDI_JNI(jstring, engineVersion)(JNIEnv* env, jobject)
{
    return env->NewStringUTF(nardi_engine_version());
}
