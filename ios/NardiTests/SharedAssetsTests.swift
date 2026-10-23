import UIKit
import XCTest

/// Checks the built Nardi.app against the repo's shared asset location (`shared/`),
/// which the Android build reads too: the app reports the shared app and engine
/// versions, and bundles the shared models and art (byte for byte, except PNGs,
/// which Xcode recompresses at build time and are compared as decoded images).
final class SharedAssetsTests: XCTestCase {
    /// Repo root, from this file's path (ios/NardiTests/SharedAssetsTests.swift).
    private let repo = URL(fileURLWithPath: #filePath)
        .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
    private var shared: URL { repo.appendingPathComponent("shared") }

    /// The scheme builds Nardi.app for testing into the same products directory.
    private func app() throws -> Bundle {
        let url = Bundle(for: Self.self).bundleURL
            .deletingLastPathComponent().appendingPathComponent("Nardi.app")
        return try XCTUnwrap(Bundle(url: url), "no Nardi.app at \(url.path)")
    }

    /// `KEY = value` lines of shared/version.xcconfig.
    private func versionFile() throws -> [String: String] {
        let text = try String(contentsOf: shared.appendingPathComponent("version.xcconfig"), encoding: .utf8)
        var out: [String: String] = [:]
        for line in text.split(separator: "\n") where !line.hasPrefix("//") {
            let kv = line.split(separator: "=", maxSplits: 1)
            guard kv.count == 2 else { continue }
            out[kv[0].trimmingCharacters(in: .whitespaces)] = kv[1].trimmingCharacters(in: .whitespaces)
        }
        return out
    }

    private let semver = #/^\d+\.\d+\.\d+$/#

    func testAppReportsSharedAppVersion() throws {
        let v = try XCTUnwrap(try versionFile()["NARDI_APP_VERSION"])
        XCTAssertNotNil(v.wholeMatch(of: semver), "app version \(v) is not semver")
        XCTAssertEqual(try app().infoDictionary?["CFBundleShortVersionString"] as? String, v)
    }

    func testAppReportsSharedEngineVersion() throws {
        let v = try XCTUnwrap(try versionFile()["NARDI_ENGINE_VERSION"])
        XCTAssertNotNil(v.wholeMatch(of: semver), "engine version \(v) is not semver")
        XCTAssertEqual(try app().infoDictionary?["NardiEngineVersion"] as? String, v)
    }

    func testAppBundlesSharedModelsAndArt() throws {
        let bundle = try app()
        let files = ["models/mlp.nardiw", "models/vzg0.nardiw", "models/res2.nardiw",
                     "images/BoardImg.jpg", "images/WhitePiece.png", "images/BlackPiece.png"]
        for f in files {
            let src = shared.appendingPathComponent(f)
            let name = src.lastPathComponent
            let bundled = try XCTUnwrap(bundle.url(forResource: name, withExtension: nil), "\(name) not bundled")
            if src.pathExtension == "png" {
                let a = try XCTUnwrap(UIImage(contentsOfFile: bundled.path), "\(name) does not decode")
                let b = try XCTUnwrap(UIImage(contentsOfFile: src.path))
                XCTAssertEqual(a.size, b.size, "\(name) differs from shared/\(f)")
            } else {
                XCTAssertEqual(try Data(contentsOf: bundled), try Data(contentsOf: src), "\(name) differs from shared/\(f)")
            }
        }
    }

    func testNothingDuplicatedUnderIOS() throws {
        let res = repo.appendingPathComponent("ios/Nardi/Resources")
        let names = try FileManager.default.contentsOfDirectory(atPath: res.path)
        XCTAssertEqual(names.filter { $0.hasSuffix(".nardiw") }, [])
    }
}
