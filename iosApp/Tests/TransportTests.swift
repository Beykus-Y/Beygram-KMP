import AVFoundation
import XCTest
@testable import BeyGram

final class TransportTests: XCTestCase {
    func testHostAllowsComposeFrameScheduling() {
        XCTAssertEqual(Bundle.main.bundleIdentifier, "com.beykus.beygram.kmp.ios")
        XCTAssertEqual(Bundle.main.object(forInfoDictionaryKey: "CADisableMinimumFrameDurationOnPhone") as? Bool, true)
    }

    @MainActor func testGeneratedVoicePlaysNativeTimePausesResumesAndCleansUp() async throws {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "afterglow-voice.ogg", withExtension: "b64"))
        let data = try XCTUnwrap(Data(base64Encoded: Data(contentsOf: url), options: .ignoreUnknownCharacters))
        let deck = AVAudioOutput(picked: { _ in nil })
        defer { deck.closeAudio() }
        XCTAssertFalse(deck.preparePicked(token: "not-a-file-grant"))
        XCTAssertFalse(deck.prepareHttps(url: "file:///test"))
        XCTAssertFalse(deck.prepareBytes(data: Data("invalid".utf8), voice: true))
        XCTAssertTrue(deck.prepareBytes(data: data, voice: true))
        XCTAssertTrue(deck.startAudio())
        try await waitFor { !deck.hasFailed() && deck.positionMs() > 350 }
        XCTAssertEqual(AVAudioSession.sharedInstance().category, .playback)
        XCTAssertGreaterThan(deck.durationMs(), 4800)
        deck.pauseAudio()
        let t = deck.positionMs()
        try await Task.sleep(nanoseconds: 300_000_000)
        XCTAssertLessThan(abs(deck.positionMs() - t), 80)
        XCTAssertTrue(deck.startAudio())
        try await waitFor { deck.positionMs() > t + 250 }
        deck.closeAudio()
        XCTAssertEqual(deck.positionMs(), 0)
        XCTAssertFalse(deck.isPlaying())
    }

    func testMediaReadIsBoundToCurrentAccountAndSizeLimit() throws {
        let fm = FileManager.default
        let base = fm.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let account = base.appendingPathComponent("account")
        try fm.createDirectory(at: account, withIntermediateDirectories: true)
        defer { try? fm.removeItem(at: base) }
        let own = account.appendingPathComponent("voice.ogg")
        let foreign = base.appendingPathComponent("other.ogg")
        let alias = account.appendingPathComponent("link")
        try Data([1, 2, 3]).write(to: own)
        try Data([4, 5, 6]).write(to: foreign)
        try fm.createSymbolicLink(at: alias, withDestinationURL: foreign)
        XCTAssertEqual(ScopedChatFile.read(root: account.path, path: own.path, cap: 3, readBody: true), Data([1,2,3]))
        XCTAssertEqual(ScopedChatFile.read(root: account.path, path: own.path, cap: 3, readBody: false), Data())
        XCTAssertNil(ScopedChatFile.read(root: account.path, path: own.path, cap: 2, readBody: true))
        XCTAssertNil(ScopedChatFile.read(root: account.path, path: foreign.path, cap: 3, readBody: true))
        XCTAssertNil(ScopedChatFile.read(root: account.path, path: alias.path, cap: 3, readBody: true))
        XCTAssertNil(ScopedChatFile.read(root: account.path, path: account.path, cap: 3, readBody: true))
    }
    @MainActor private func waitFor(_ predicate: () -> Bool) async throws {
        let end = ProcessInfo.processInfo.systemUptime + 12
        while ProcessInfo.processInfo.systemUptime < end {
            if predicate() { return }
            try await Task.sleep(nanoseconds: 100_000_000)
        }
        XCTFail("Native media time did not advance")
    }
}
