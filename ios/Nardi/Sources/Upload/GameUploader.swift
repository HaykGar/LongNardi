import Foundation
import Network

// MARK: - Input

/// One ADR-0002 turn: {"d":[die0,die1],"m":[[start,dieIdx],...]}, dice larger
/// first, a pass has no moves. The app uploads the engine's own serialization
/// (`FinishedGame.turnsJSON`); this type only reads rows queued by older builds and
/// builds games in tests.
struct RecordedTurn: Codable, Equatable, Sendable {
    /// One sub-move: `start` = row*12 + col (0..23), `dieIdx` indexes `dice`.
    /// Encodes as the pair [start, dieIdx].
    struct Move: Codable, Equatable, Sendable {
        let start: Int
        let dieIdx: Int

        init(start: Int, dieIdx: Int) {
            self.start = start
            self.dieIdx = dieIdx
        }

        init(from decoder: Decoder) throws {
            var c = try decoder.unkeyedContainer()
            start = try c.decode(Int.self)
            dieIdx = try c.decode(Int.self)
        }

        func encode(to encoder: Encoder) throws {
            var c = encoder.unkeyedContainer()
            try c.encode(start)
            try c.encode(dieIdx)
        }
    }

    let dice: [Int]
    let moves: [Move]

    private enum CodingKeys: String, CodingKey {
        case dice = "d"
        case moves = "m"
    }
}

enum BotLevel: Sendable { case easy, medium, hard }

/// Who sits in seat 2 (GLOSSARY: opponent kind).
enum OpponentKind: Sendable {
    case bot(BotLevel)
    case localHuman
}

/// A finished game as seen from seat 1 (the device's player; White in pass & play).
struct FinishedGame: Sendable {
    var id: UUID
    var opponent: OpponentKind
    var userFirst: Bool
    var seat1Won: Bool
    var mars: Bool
    var resigned: Bool
    var finishedAt: Date
    /// The Game's turns as the engine serializes them (`nardi_record_adr0002`):
    /// canonical ADR-0002 JSON, uploaded byte for byte.
    var turnsJSON: String
}

extension FinishedGame {
    /// A game from decoded turns, encoded in the canonical ADR-0002 form (the same
    /// bytes the engine emits; GoldenFixtureTests checks that on every fixture).
    init(id: UUID, opponent: OpponentKind, userFirst: Bool, seat1Won: Bool, mars: Bool,
         resigned: Bool, finishedAt: Date, turns: [RecordedTurn]) {
        self.init(id: id, opponent: opponent, userFirst: userFirst, seat1Won: seat1Won, mars: mars,
                  resigned: resigned, finishedAt: finishedAt, turnsJSON: RecordedTurn.canonicalJSON(turns))
    }
}

extension RecordedTurn {
    /// Canonical ADR-0002 JSON for `turns`: sorted keys ("d" before "m"), no spaces.
    static func canonicalJSON(_ turns: [RecordedTurn]) -> String {
        let enc = JSONEncoder()
        enc.outputFormatting = .sortedKeys
        return String(decoding: (try? enc.encode(turns)) ?? Data("[]".utf8), as: UTF8.self)
    }
}

// MARK: - Transport

enum InsertOutcome: Sendable {
    case inserted
    /// The row's id already exists (Postgres 23505 / HTTP 409): a previous
    /// attempt landed, so this counts as success.
    case duplicate
}

/// Where rows go. The real one is `SupabaseTransport`; tests use a fake.
/// Thrown by a transport when the server refuses a row for good (a 4xx other
/// than auth/timeout/rate-limit): retrying the same row can never succeed.
struct UploadRejected: Error, Equatable {
    let status: Int
}

protocol GameUploadTransport: Sendable {
    /// The anonymous install ID (auth uid) that owns seat 1.
    func installID() async throws -> String
    /// Insert one `games` row (JSON object). Throws on any failure to retry later.
    func insert(row: Data) async throws -> InsertOutcome
}

// MARK: - Row

/// The `games` row minus `seat1_user`, which is only known once signed in.
/// Queued on disk as JSON; `turns` is kept as the engine's ADR-0002 string
/// (`turnsJSON`). A row queued by an older build (a `turns` array) decodes too,
/// re-encoded in the canonical form.
struct GameRow: Codable, Sendable {
    var id: UUID
    var opponentKind: String
    var botModel: String?
    var userFirst: Bool
    var outcome: Int
    var resigned: Bool
    var appVersion: String
    var build: String
    var finishedAt: String
    var turnsJSON: String

    init(_ g: FinishedGame, appVersion: String, build: String) {
        id = g.id
        switch g.opponent {
        case .localHuman: opponentKind = "local_human"; botModel = nil
        case .bot(.easy): opponentKind = "bot_easy"; botModel = "heuristic"
        case .bot(.medium): opponentKind = "bot_medium"; botModel = "mlp"
        case .bot(.hard): opponentKind = "bot_hard"; botModel = "vzg0"
        }
        userFirst = g.userFirst
        outcome = (g.seat1Won ? 1 : -1) * (g.mars ? 2 : 1)
        resigned = g.resigned
        self.appVersion = appVersion
        self.build = build
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime]
        finishedAt = f.string(from: g.finishedAt)
        turnsJSON = g.turnsJSON
    }

    private enum CodingKeys: String, CodingKey {
        case id, opponentKind, botModel, userFirst, outcome, resigned, appVersion, build, finishedAt,
             turnsJSON, turns
    }

    /// Queued turns that are not a JSON array: never sent (they go out verbatim).
    struct BadTurns: Error {}

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(UUID.self, forKey: .id)
        opponentKind = try c.decode(String.self, forKey: .opponentKind)
        botModel = try c.decodeIfPresent(String.self, forKey: .botModel)
        userFirst = try c.decode(Bool.self, forKey: .userFirst)
        outcome = try c.decode(Int.self, forKey: .outcome)
        resigned = try c.decode(Bool.self, forKey: .resigned)
        appVersion = try c.decode(String.self, forKey: .appVersion)
        build = try c.decode(String.self, forKey: .build)
        finishedAt = try c.decode(String.self, forKey: .finishedAt)
        if let json = try c.decodeIfPresent(String.self, forKey: .turnsJSON) {
            guard (try? JSONSerialization.jsonObject(with: Data(json.utf8))) is [Any] else { throw BadTurns() }
            turnsJSON = json
        } else {
            turnsJSON = RecordedTurn.canonicalJSON(try c.decode([RecordedTurn].self, forKey: .turns))
        }
    }

    func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(id, forKey: .id)
        try c.encode(opponentKind, forKey: .opponentKind)
        try c.encodeIfPresent(botModel, forKey: .botModel)
        try c.encode(userFirst, forKey: .userFirst)
        try c.encode(outcome, forKey: .outcome)
        try c.encode(resigned, forKey: .resigned)
        try c.encode(appVersion, forKey: .appVersion)
        try c.encode(build, forKey: .build)
        try c.encode(finishedAt, forKey: .finishedAt)
        try c.encode(turnsJSON, forKey: .turnsJSON)
    }

    /// The JSON object sent to `games`, with seat 1 filled in and seat 2 null.
    /// `platform` is included only when non-nil: the column exists only once the
    /// `games_platform` migration is applied (see the runbook). `turns` goes last,
    /// as the engine's ADR-0002 bytes unchanged (JSONEncoder can't embed raw JSON,
    /// so they are appended to the encoded object).
    func payload(seat1User: String, platform: String? = nil) throws -> Data {
        var data = try JSONEncoder().encode(Payload(row: self, seat1User: seat1User, platform: platform))
        guard data.last == UInt8(ascii: "}") else { throw BadTurns() }
        data.removeLast()
        data.append(contentsOf: Array(",\"turns\":".utf8) + Array(turnsJSON.utf8) + Array("}".utf8))
        return data
    }

    private struct Payload: Encodable {
        let row: GameRow
        let seat1User: String
        let platform: String?
        enum K: String, CodingKey {
            case id, seat1_user, seat2_user, opponent_kind, bot_model, user_first,
                 outcome, resigned, app_version, build, finished_at, platform
        }
        func encode(to encoder: Encoder) throws {
            var c = encoder.container(keyedBy: K.self)
            try c.encode(row.id.uuidString.lowercased(), forKey: .id)
            try c.encode(seat1User, forKey: .seat1_user)
            try c.encodeNil(forKey: .seat2_user)
            try c.encode(row.opponentKind, forKey: .opponent_kind)
            if let m = row.botModel { try c.encode(m, forKey: .bot_model) } else { try c.encodeNil(forKey: .bot_model) }
            try c.encode(row.userFirst, forKey: .user_first)
            try c.encode(row.outcome, forKey: .outcome)
            try c.encode(row.resigned, forKey: .resigned)
            try c.encode(row.appVersion, forKey: .app_version)
            try c.encode(row.build, forKey: .build)
            try c.encodeIfPresent(platform, forKey: .platform)
            try c.encode(row.finishedAt, forKey: .finished_at)
        }
    }
}

// MARK: - Uploader

/// Uploads finished games to the cloud history, in the background, at most once
/// each. Hand it a finished game; it builds the row, persists it to a pending
/// queue on disk (one atomically-written file per game), and sends it through
/// the injected transport off the main thread. Pending games are retried on
/// launch and whenever the network comes back. A duplicate-id response counts
/// as delivered. Never shows UI and never throws to callers.
///
/// Opt-out is decided at queue time: a game finished while `sharingEnabled()`
/// is false is never written, so it can't upload after opting back in.
///
/// `sendPlatform` gates the `platform` column (GLOSSARY: Platform). It is off by
/// default so inserts keep working against a database without that column; it
/// is read at send time, so games queued before it was turned on carry it too.
actor GameUploader {
    /// This app's value for the `games.platform` column.
    static let platform = "ios"

    private let directory: URL
    private let transport: GameUploadTransport?
    private let appVersion: String
    private let build: String
    private let sendPlatform: Bool
    private let sharingEnabled: @Sendable () -> Bool
    private var lastDrain: Task<Void, Never>?
    private let background = BackgroundWork()
    private var monitor: NetworkMonitor?

    init(directory: URL, transport: GameUploadTransport?, appVersion: String, build: String,
         sendPlatform: Bool = false,
         sharingEnabled: @escaping @Sendable () -> Bool = { true }) {
        self.directory = directory
        self.transport = transport
        self.appVersion = appVersion
        self.build = build
        self.sendPlatform = sendPlatform
        self.sharingEnabled = sharingEnabled
    }

    /// Default on-device queue: Application Support/GameUploads.
    static var defaultDirectory: URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        return base.appendingPathComponent("GameUploads", isDirectory: true)
    }

    /// Fire-and-forget entry point for the game layer: checks opt-out now (queue
    /// time), then does all disk and network work on a background task.
    nonisolated func submitInBackground(_ game: FinishedGame) {
        guard sharingEnabled() else { return }
        background.add(Task.detached(priority: .utility) { [self] in
            await self.enqueue(game)
        })
    }

    /// Queue `game` (unless sharing is off) and try to send everything pending.
    func submit(_ game: FinishedGame) async {
        guard sharingEnabled() else { return }
        await enqueue(game)
    }

    /// Try to send every pending game (on launch, on network return).
    func retryPending() async {
        await drain()
    }

    /// Start retrying: once now, and whenever a network path becomes available.
    func start() {
        background.add(Task.detached(priority: .utility) { [self] in await self.retryPending() })
        guard monitor == nil else { return }
        monitor = NetworkMonitor { [weak self] in
            guard let self else { return }
            Task.detached(priority: .utility) { await self.retryPending() }
        }
    }

    /// Wait for in-flight background submissions and sends (tests).
    func waitUntilIdle() async {
        await background.waitAll()
        await lastDrain?.value
    }

    // MARK: Internals

    private func enqueue(_ game: FinishedGame) async {
        let row = GameRow(game, appVersion: appVersion, build: build)
        do {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            let file = directory.appendingPathComponent("\(game.id.uuidString).json")
            try JSONEncoder().encode(row).write(to: file, options: .atomic)
        } catch {
            return   // can't persist: drop silently; play is never affected
        }
        await drain()
    }

    /// Serialised: each drain waits for the previous one, so rows are never sent
    /// twice concurrently.
    private func drain() async {
        let prev = lastDrain
        let task = Task { [self] in
            await prev?.value
            await self.drainOnce()
        }
        lastDrain = task
        await task.value
    }

    private func drainOnce() async {
        guard let transport else { return }   // unconfigured: keep everything queued
        let files = (try? FileManager.default.contentsOfDirectory(
            at: directory, includingPropertiesForKeys: nil))?
            .filter { $0.pathExtension == "json" }
            .sorted { $0.lastPathComponent < $1.lastPathComponent } ?? []
        guard !files.isEmpty else { return }
        guard let uid = try? await transport.installID() else { return }
        for file in files {
            guard let data = try? Data(contentsOf: file),
                  let row = try? JSONDecoder().decode(GameRow.self, from: data) else {
                setAside(file)   // unreadable (e.g. older/newer format): keep, don't send
                continue
            }
            do {
                _ = try await transport.insert(
                    row: row.payload(seat1User: uid, platform: sendPlatform ? Self.platform : nil))
                try? FileManager.default.removeItem(at: file)   // inserted or duplicate
            } catch is UploadRejected {
                setAside(file)   // permanent refusal: don't block the games behind it
            } catch {
                return   // offline / server error: leave queued for the next retry
            }
        }
    }
}

extension GameUploader {
    /// Moves a queued file into `Rejected/` so it is never retried but not lost.
    nonisolated func setAside(_ file: URL) {
        let fm = FileManager.default
        let rejected = file.deletingLastPathComponent().appendingPathComponent("Rejected", isDirectory: true)
        try? fm.createDirectory(at: rejected, withIntermediateDirectories: true)
        let dest = rejected.appendingPathComponent(file.lastPathComponent)
        try? fm.removeItem(at: dest)
        if (try? fm.moveItem(at: file, to: dest)) == nil { try? fm.removeItem(at: file) }
    }
}

/// Tracks detached background tasks so tests can wait for them.
private final class BackgroundWork: @unchecked Sendable {
    private let lock = NSLock()
    private var tasks: [Task<Void, Never>] = []
    func add(_ t: Task<Void, Never>) { lock.withLock { tasks.append(t) } }
    func waitAll() async {
        while let t = lock.withLock({ tasks.isEmpty ? nil : tasks.removeFirst() }) {
            await t.value
        }
    }
}

/// Calls `onAvailable` each time the device gains a usable network path.
private final class NetworkMonitor: @unchecked Sendable {
    private let monitor = NWPathMonitor()
    private var wasSatisfied = true   // the launch retry covers the initial state
    init(onAvailable: @escaping @Sendable () -> Void) {
        monitor.pathUpdateHandler = { [weak self] path in
            guard let self else { return }
            let ok = path.status == .satisfied
            if ok && !self.wasSatisfied { onAvailable() }
            self.wasSatisfied = ok
        }
        monitor.start(queue: DispatchQueue(label: "nardi.uploader.network", qos: .utility))
    }
    deinit { monitor.cancel() }
}
