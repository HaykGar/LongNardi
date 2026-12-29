import Foundation

/// The tutorial's text, steps and board position, decoded from the shared data file
/// `shared/tutorial/tutorial.json` (the Android build renders the same file). The
/// views only lay it out; nothing a player reads in the tutorial lives in Swift.
struct TutorialContent: Decodable, Equatable {
    let chooser: Chooser
    var quickTour: QuickTour

    struct Chooser: Decodable, Equatable {
        let title: String
        let intro: String
        let back: String
        let quickTour: Card
        let fullLesson: Card
    }

    struct Card: Decodable, Equatable {
        let title: String
        let subtitle: String
        var badge: String? = nil
    }

    struct QuickTour: Decodable, Equatable {
        let title: String
        let stepLabel: String          // "FAST TOUR" in "FAST TOUR · 1 / 7"
        let restartNotice: String      // shown when the tutorial game ends and resets
        let labels: Labels
        let position: Position
        var steps: [Step]              // once loaded: only the ones for this app
    }

    /// The tour's own controls and its illustrative settings/resign menus.
    struct Labels: Decodable, Equatable {
        let skip: String
        let back: String
        let next: String
        let startPlaying: String
        let restart: String
        let animationSpeed: String
        let quit: String
        let resignHeading: String
        let resignSingle: String
        let resignMars: String
    }

    /// The control a quick-tour step rings with the coach-mark glow.
    enum Target: String, Decodable, Equatable {
        case board, dice, confirm, undo, replay, settings, resign
    }

    /// The apps a step can be limited to, for a control only one of them has.
    enum Platform: String, Decodable, Equatable { case ios, android }

    struct Step: Decodable, Equatable {
        let target: Target
        var platforms: [Platform]? = nil   // absent = every app
        let title: String
        let body: String
    }

    enum Side: String, Decodable, Equatable { case white, black }

    /// A board in the engine's cell order (`nardi_set_position`: 2 rows x 12,
    /// row-major): 24 signed counts, positive for white, negative for black.
    struct Position: Decodable, Equatable {
        let board: [Int8]
        let sideToMove: Side
    }

    struct Invalid: Error, CustomStringConvertible {
        let description: String
    }

    static let resourceName = "tutorial"

    static func load(from url: URL) throws -> TutorialContent {
        var content = try JSONDecoder().decode(TutorialContent.self, from: Data(contentsOf: url))
        content.quickTour.steps.removeAll { $0.platforms?.contains(.ios) == false }
        try content.validate()
        return content
    }

    /// The copy bundled into the app (`tutorial.json`).
    static func load(in bundle: Bundle) throws -> TutorialContent {
        guard let url = bundle.url(forResource: resourceName, withExtension: "json") else {
            throw Invalid(description: "\(resourceName).json is not bundled")
        }
        return try load(from: url)
    }

    private func validate() throws {
        let board = quickTour.position.board
        guard board.count == 24 else { throw Invalid(description: "board has \(board.count) cells, not 24") }
        let white = board.filter { $0 > 0 }.reduce(0) { $0 + Int($1) }
        let black = board.filter { $0 < 0 }.reduce(0) { $0 - Int($1) }
        guard white == 15, black == 15 else {
            throw Invalid(description: "board has \(white) white and \(black) black checkers, not 15 each")
        }
        guard !quickTour.steps.isEmpty else { throw Invalid(description: "quick tour has no steps") }
    }
}
