import Foundation
#if canImport(NardiC)
import NardiC   // the Swift C-API harness (DecisionEngine/tests/native/swift); the app uses the bridging header
#endif

/// One completed turn, as the review consumes it. `moved` is false for a pass
/// (no legal move). `preSide` is who moved this turn (true = Black); the position
/// after it (postBoard) has `!preSide` to move.
struct ReviewTurn {
    let preBoard: [Int8]
    let preSide: Bool
    let dice: (Int, Int)
    let postBoard: [Int8]
    let moved: Bool
}

/// One turn of the engine's game record, as `nardi_record_turn` reports it.
struct RecordTurn: Equatable {
    let preBoard: [Int8]
    let blackMoved: Bool
    let dice: [Int]       // larger first
    let moves: [[Int]]    // [start, dieIdx] pairs (ADR-0002); empty = pass
    let postBoard: [Int8]

    var reviewTurn: ReviewTurn {
        ReviewTurn(preBoard: preBoard, preSide: blackMoved, dice: (dice[0], dice[1]),
                   postBoard: postBoard, moved: !moves.isEmpty)
    }
}

/// Thin wrapper over the engine's game record on a handle (ADR-0004). The engine
/// appends every turn as it is confirmed; Swift only reads it, serializes it and
/// rebuilds it. No logic here beyond marshalling.
enum GameRecord {
    static func count(_ h: OpaquePointer) -> Int { max(0, Int(nardi_record_count(h))) }

    static func turn(_ h: OpaquePointer, _ i: Int) -> RecordTurn? {
        var pre = [Int8](repeating: 0, count: Int(NARDI_BOARD_CELLS))
        var post = pre
        var side: Int32 = 0, n: Int32 = 0
        var d = [Int32](repeating: 0, count: 2)
        var m = [Int32](repeating: 0, count: 2 * Int(NARDI_MAX_TURN_MOVES))
        guard nardi_record_turn(h, Int32(i), &pre, &side, &d, &post, &m, &n) == NARDI_OK else { return nil }
        return RecordTurn(preBoard: pre, blackMoved: side == 1, dice: d.map(Int.init),
                          moves: (0..<Int(n)).map { [Int(m[2 * $0]), Int(m[2 * $0 + 1])] },
                          postBoard: post)
    }

    /// Every turn, oldest first; nil if any turn can't be read.
    static func turns(_ h: OpaquePointer) -> [RecordTurn]? {
        var out: [RecordTurn] = []
        for i in 0..<count(h) {
            guard let t = turn(h, i) else { return nil }
            out.append(t)
        }
        return out
    }

    /// The record as canonical ADR-0002 JSON (what the uploader sends).
    static func adr0002(_ h: OpaquePointer) -> String? {
        let n = nardi_record_adr0002(h, nil, 0)
        guard n >= 0 else { return nil }
        var buf = [CChar](repeating: 0, count: Int(n) + 1)
        guard nardi_record_adr0002(h, &buf, n + 1) == n else { return nil }
        return String(cString: buf)
    }

    /// Replay ADR-0002 turns from the opening on `h`; false (handle at the opening)
    /// if a turn is malformed or illegal.
    static func rebuild(_ h: OpaquePointer, adr0002: String, firstSideBlack: Bool) -> Bool {
        nardi_record_rebuild(h, adr0002, firstSideBlack ? 1 : 0) == NARDI_OK
    }
}
