import XCTest

/// The tutorial's steps, text and board position are shared data
/// (`shared/tutorial/tutorial.json`, read by the Android build too). These pin the
/// content the iOS tutorial showed when it was hard-coded, so moving it to data
/// cannot change what the player sees.
final class TutorialContentTests: XCTestCase {
    private let repo = URL(fileURLWithPath: #filePath)
        .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
    private var sharedFile: URL { repo.appendingPathComponent("shared/tutorial/tutorial.json") }

    private func app() throws -> Bundle {
        let url = Bundle(for: Self.self).bundleURL
            .deletingLastPathComponent().appendingPathComponent("Nardi.app")
        return try XCTUnwrap(Bundle(url: url), "no Nardi.app at \(url.path)")
    }

    func testQuickTourStepsInOrder() throws {
        let tour = try TutorialContent.load(from: sharedFile).quickTour
        XCTAssertEqual(tour.steps.map(\.target), [.board, .board, .dice, .confirm, .undo, .replay, .settings, .resign])
        XCTAssertEqual(tour.steps.map(\.title),
                       ["Tap to move", "Drag to move", "Your dice", "Confirm your turn", "Undo", "Replay", "Settings", "Resign"])
        XCTAssertEqual(tour.steps[3].body,
                       "Once your turn is complete, the green ✓ appears — tap it to lock in your move.")
        XCTAssertEqual(tour.title, "Quick Tour")
    }

    func testStepsForOtherPlatformsAreLeftOut() throws {
        let file = FileManager.default.temporaryDirectory.appendingPathComponent("tutorial-\(UUID()).json")
        defer { try? FileManager.default.removeItem(at: file) }
        let json = try String(contentsOf: sharedFile, encoding: .utf8)
            .replacingOccurrences(of: "\"platforms\": [\"ios\"]", with: "\"platforms\": [\"android\"]")
        try json.write(to: file, atomically: true, encoding: .utf8)
        let titles = try TutorialContent.load(from: file).quickTour.steps.map(\.title)
        XCTAssertEqual(titles.count, 7)
        XCTAssertFalse(titles.contains("Drag to move"))
    }

    func testQuickTourPositionIsTheOriginalSpreadPosition() throws {
        let pos = try TutorialContent.load(from: sharedFile).quickTour.position
        var expected = [Int8](repeating: 0, count: 24)
        expected[0] = 6; expected[3] = 2; expected[6] = 2; expected[9] = 2; expected[11] = 3
        expected[12] = -6; expected[15] = -2; expected[18] = -2; expected[21] = -2; expected[23] = -3
        XCTAssertEqual(pos.board, expected)
        XCTAssertEqual(pos.sideToMove, .black)
    }

    func testPositionHasFifteenCheckersPerSide() throws {
        let board = try TutorialContent.load(from: sharedFile).quickTour.position.board
        XCTAssertEqual(board.count, 24)
        XCTAssertEqual(board.filter { $0 > 0 }.reduce(0) { $0 + Int($1) }, 15)
        XCTAssertEqual(board.filter { $0 < 0 }.reduce(0) { $0 - Int($1) }, 15)
    }

    func testChooserText() throws {
        let c = try TutorialContent.load(from: sharedFile).chooser
        XCTAssertEqual(c.title, "How to play")
        XCTAssertEqual(c.quickTour.title, "I know the rules")
        XCTAssertEqual(c.fullLesson.title, "New to Nardi")
        XCTAssertEqual(c.fullLesson.badge, "COMING SOON")
        XCTAssertEqual(c.back, "Back to Home")
    }

    func testQuickTourControlLabels() throws {
        let l = try TutorialContent.load(from: sharedFile).quickTour.labels
        XCTAssertEqual(l.skip, "‹ Skip tour")
        XCTAssertEqual(l.back, "Back")
        XCTAssertEqual(l.next, "Next ›")
        XCTAssertEqual(l.startPlaying, "Start playing")
        XCTAssertEqual(l.restart, "Restart tour")
        XCTAssertEqual(l.animationSpeed, "Animation speed")
        XCTAssertEqual(l.quit, "Quit tutorial")
        XCTAssertEqual(l.resignHeading, "Offer to resign")
        XCTAssertEqual(l.resignSingle, "Single (oin)")
        XCTAssertEqual(l.resignMars, "Mars (double)")
    }

    func testMalformedContentIsRejected() throws {
        let bad = FileManager.default.temporaryDirectory.appendingPathComponent("tutorial-bad-\(UUID()).json")
        defer { try? FileManager.default.removeItem(at: bad) }
        var json = try String(contentsOf: sharedFile, encoding: .utf8)
        json = json.replacingOccurrences(of: "\"target\": \"dice\"", with: "\"target\": \"banana\"")
        try json.write(to: bad, atomically: true, encoding: .utf8)
        XCTAssertThrowsError(try TutorialContent.load(from: bad))
    }

    func testPositionWithoutFifteenCheckersEachIsRejected() throws {
        let bad = FileManager.default.temporaryDirectory.appendingPathComponent("tutorial-bad-\(UUID()).json")
        defer { try? FileManager.default.removeItem(at: bad) }
        var json = try String(contentsOf: sharedFile, encoding: .utf8)
        json = json.replacingOccurrences(of: "\"board\": [6,", with: "\"board\": [5,")
        try json.write(to: bad, atomically: true, encoding: .utf8)
        XCTAssertThrowsError(try TutorialContent.load(from: bad))
    }

    func testAppBundlesTheSharedTutorial() throws {
        let bundle = try app()
        let bundled = try XCTUnwrap(bundle.url(forResource: "tutorial", withExtension: "json"), "tutorial.json not bundled")
        XCTAssertEqual(try Data(contentsOf: bundled), try Data(contentsOf: sharedFile))
        XCTAssertEqual(try TutorialContent.load(in: bundle).quickTour.steps.count, 8)
    }
}
