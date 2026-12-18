import AVFoundation
import XCTest
@testable import BeyGram

final class TransportTests: XCTestCase {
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

    @MainActor private func waitFor(_ predicate: () -> Bool) async throws {
        let end = ProcessInfo.processInfo.systemUptime + 12
        while ProcessInfo.processInfo.systemUptime < end {
            if predicate() { return }
            try await Task.sleep(nanoseconds: 100_000_000)
        }
        XCTFail("Native media time did not advance")
    }
}
