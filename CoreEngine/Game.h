#pragma once

#include "Auxilaries.h"
#include "Board.h"

#include <array>
#include <memory>
#include <stack>
#include <algorithm>
#include <ranges>
#include <unordered_set>
#include <unordered_map>
#include <random>
#include <vector>

/*
Undo Mock via stack

Add Command for displaying all the legal move seqs and how they end...

During endgame, if it's a valid start just check if there's a forced move from here, will streamline play

more than 1 block at a time?????

endgame testing: include case of starting endgame mid-turn, and also in forced checking

Logging services... log everything in files instead of cout

undo move feature
*/

namespace Nardi
{

class ReaderWriter;

class Game
{
    public:
        // construction and initialization:
        Game(int seed);
        Game();
        Game(const Game& other);
        void AttachReaderWriter(ReaderWriter* r);
        void AttachReaderWriter(std::shared_ptr<ReaderWriter> r);

        // public member structs
        struct Snapshot
        {
            Snapshot(bool p, const BoardConfig& b, DieType d, std::array<int, 2> d_u = {0, 0});

            Snapshot(bool p, DieType d, Board::Features feat);

            Board::Features ToFeatures() {
                Board helper;
                return helper.ExtractFeatures(board, player_idx);
            }
            BoardConfig board;
            DieType dice;
            std::array<int, 2> dice_used;
            bool player_idx;
        };
       
        struct MoveData
        {
            Coord from;
            Coord to;
            bool die_idx;
        };

        using RemoveData = StartAndDice;
        using EventData = std::variant<std::monostate, MoveData, RemoveData, DieType>;

        // One applied sub-move, recorded for headless animation (no view attached).
        // `from`/`to` out-of-bounds means off-board: to invalid => borne off,
        // from invalid => returned from off (undo of a bear-off).
        struct LoggedMove
        {
            Coord from;
            Coord to;
        };

        enum class EventCode {
            DICE_ROLL,
            MOVE,
            REMOVE,
            REPLACE,
            TURN_SWITCH,
            GAME_OVER,
            QUIT
        };

        struct Event {
            EventCode code;
            EventData data;
            Snapshot  snapshot;
        };

        // Gameplay
        status_codes RollDice();
        status_codes SimDice(DieType to_set);
        status_codes OnRoll();
        // Recompute legal moves + per-die start sets for the current position/dice
        // (the work OnRoll does, minus rolling/events). Lets analysis set dice and
        // get the start highlights without going through the match loop.
        status_codes RefreshForced();

        status_codes TryStart(const Coord& s);
        status_codes TryFinishMove(const Coord& start, const Coord& end);   // No Removals
        status_codes TryFinishMove(const Coord& start, bool dice);          // Removals and regular moves

        // Every way the checker at `start` can legally travel this turn, by one die or by
        // chaining several: where it ends up (an out-of-bounds Coord = borne off) and the
        // dice played, in order. A point appears once per route to it. Empty if it cannot
        // move. Plays on copies: no state or events.
        struct Route
        {
            Coord dest;
            std::vector<bool> dice;
        };
        std::vector<Route> RoutesFrom(const Coord& start) const;

        bool AutoPlayTurn(const BoardConfig& key); // currently unused, useful later though

        void SwitchPlayer();
        
        // Undoing
        status_codes UndoCurrentTurn(); // fixme rename `
        bool UndoLast();

        // State Checks
        bool TurnInProgress() const;

        bool GameIsOver() const;
        bool IsMars() const;

        bool CanUseDice(bool idx);

        // Getters
        const Board& GetBoardRef() const;
        const BoardConfig& GetBoardData() const;
        const std::unordered_map<BoardConfig, MoveSequence, BoardConfigHash>& GetBoards2Seqs() const;
        const std::array<std::unordered_set<Coord, CoordHash>, 2>& GetStarts() const;

        int GetDice(bool idx) const;
        int GetTurnNumber(bool player) const;
        int GetTotalTurnNumber() const;
        const ReaderWriter* GetConstRW() const;

        Snapshot GetSnapshot() const;

        // Per-sub-move recording, for animating moves headlessly (no ReaderWriter).
        // Enable around a real move; the log then holds that move's sub-moves in
        // application order (e.g. a checker played with both dice logs two hops).
        void StartRecording();   // clear + enable
        void StopRecording();    // disable (keeps the log for reading)
        const std::vector<LoggedMove>& MoveLog() const;

        // Confirmed turns of this game, in play order: the board before and after,
        // the mover, the dice (larger first) and the start-and-die sub-moves actually
        // played. A pass has no moves (post == pre); moves undone within a turn never
        // appear. Starts empty at the position last set (reset / withBoard).
        // Separate from the animation MoveLog.
        struct RecordedTurn
        {
            DieType dice;
            MoveSequence moves;
            BoardConfig pre{};
            BoardConfig post{};
            bool side = false;   // the mover: false = white, true = black
        };
        const std::vector<RecordedTurn>& TurnRecord() const;

        // Friend class for testing
        friend class ScenarioBuilder;

    private:        
        // Exception Monitors

        class PreventionMonitor
        {
            public:
                PreventionMonitor(Game& g);

                bool Illegal(const Coord& start, bool dice_idx);
            private:
                Game& _g;
     
                bool TurnCompletable();
                bool CheckNeeded();
        };

        class BadBlockMonitor
        {
            public:
                BadBlockMonitor(Game& g);

                bool Illegal(const Coord& start, bool dice_idx);
                bool Illegal(const Coord& start, const Coord& end);

            private:
                Game& _g;                
                bool _blockedAll;

                unsigned _blockLength;
                Coord _blockStart;

                bool PreConditions();
                bool CheckMockedState();
                bool IsFixable();
                bool BlockingAll();
        };

        // Pre-computing legal moves

        struct LegalSeqComputer
        {
            public:
                LegalSeqComputer(Game& g);
                LegalSeqComputer(Game& g, const LegalSeqComputer& other);
                void ComputeAllLegalMoves();

                int MaxLen() const;
                const std::unordered_map<BoardConfig, MoveSequence, BoardConfigHash>& BrdsToSeqs() const;
                std::unordered_map<BoardConfig, MoveSequence, BoardConfigHash>& BrdsToSeqs();
            
            private:
                Game& _g;
                bool _maxDice;
                std::array<bool, 2> _dieIdxs;
                std::unordered_set<BoardConfig, BoardConfigHash> _encountered;

                int _maxLen;
                std::unordered_map<BoardConfig, MoveSequence, BoardConfigHash> _brdsToSeqs; // possible board configs map to move sequence that form them

                void dfs(std::vector<StartAndDice>& seq);
                bool FirstMoveException();
        };

        // Arbiter, tying these together
        class Arbiter
        {
            public:
                Arbiter(Game& gm);

                status_codes CheckForcedMoves();

                // Legality Checks and helpers
                status_codes BoardAndBlockLegal(const Coord& start, bool dice_idx);
                status_codes BoardAndBlockLegalEnd(const Coord& start, bool dice_idx);

                status_codes CanStartFrom(const Coord& start);
                std::pair<status_codes, Coord> CanMoveByDice(const Coord& start, bool dice_idx);
                std::pair<status_codes, std::array<int, 2>> LegalMove(const Coord& start, const Coord& end);
                std::pair<status_codes, Coord> LegalMove_2step(const Coord& start);

                bool DiceRemovesFrom(const Coord& start, bool d_idx);

                bool CanUseDice(bool idx, int n_times = 1) const;

                // Updates and Actions
                // status_codes OnRoll();

            private:
                Game& _g;

                PreventionMonitor   _prevMonitor;
                BadBlockMonitor     _blockMonitor;

                std::pair<status_codes, Coord> CanFinishByDice(const Coord& start, bool dice_idx);
        };

        struct TurnData
        {
            TurnData(MoveSequence& mv, DieType d) : _moves(mv), _dice(d) {}
            MoveSequence _moves;
            DieType _dice;
        };

        Board board;
        // std::stack<std::variant< StartAndDice, std::pair<Coord, Coord> > > mock_hist;    implement and use me `
        std::vector<StartAndDice> mvs_this_turn;
        std::stack<TurnData> history;

        std::mt19937 rng;                           // Mersenne Twister engine
        std::uniform_int_distribution<int> dist;    // uniform distribution for dice

        DieType dice; 
        std::array<int, 2> times_dice_used;
        std::array<int, 2> turn_number;

        mutable bool emitted_game_over;
        bool doubles_rolled;
        bool first_move_exception;
        bool maxdice_exception;   // can only play one or the other not both

        ReaderWriter* rw;
        Arbiter arbiter;
        LegalSeqComputer legal_turns;
        std::array<std::unordered_set<Coord, CoordHash>, 2> starts;

        mutable std::vector<LoggedMove> _move_log;  // appended by EmitEvent when recording
        bool _recording = false;

        std::vector<RecordedTurn> _turn_record;      // appended on SwitchPlayer
        BoardConfig _turn_start{};                   // board at the start of the turn being played


        // Getters
        Coord PlayerHead() const;

        // Dice Actions
        void SetDice(int d1, int d2);
        void UseDice(bool idx, int n = 1);

        // Updates
        void IncrementTurnNumber();
        void EmitEvent(const Event& e) const;
        
        // Moving
        status_codes MakeMove(const Coord& start, bool dice_idx);

        // Mocking
        bool MockMove(const Coord& start, const Coord& end);
        bool MockMove(const Coord& start, bool dice_idx);
    
        bool UndoMove(const Coord& start, const Coord& end);
        bool UndoMove(const Coord& start, bool dice_idx);
        bool UndoMove(const StartAndDice& sd);
        
};


}   // namespace Nardi
