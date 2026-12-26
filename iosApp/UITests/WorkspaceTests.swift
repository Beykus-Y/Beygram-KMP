import XCTest

/// Locale-independent lookup: Compose Multiplatform exposes Modifier.testTag as
/// accessibilityIdentifier on iOS (XCUIElement identifier). Falls back to the current Russian
/// label for builds where the identifier is not exported. (needs Xcode check on macOS.)
final class WorkspaceTests: XCTestCase {
    @MainActor func testRealWorkspaceKeyboardAndBackgroundMusic() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        let music = button(app, "musicNavButton", fallback: "Музыка")
        XCTAssertTrue(music.waitForExistence(timeout: 45), app.debugDescription)
        let field = app.textFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 30), app.debugDescription)
        field.tap()
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 10), app.debugDescription)
        capture("credential-free-keyboard")
        // Do not enter real credentials or start authentication.
        music.tap()
        let play = button(app, "musicPlayAfterglow", fallback: "Afterglow")
        XCTAssertTrue(play.waitForExistence(timeout: 20), app.debugDescription)
        play.tap()
        let back = button(app, "musicBackToChats", fallback: "Назад к BeyGram")
        XCTAssertTrue(back.waitForExistence(timeout: 10), app.debugDescription)
        back.tap()
        let pause = button(app, "miniPlayPause", fallback: "Пауза")
        XCTAssertTrue(pause.waitForExistence(timeout: 20), app.debugDescription)
        let clock = clockElement(app)
        XCTAssertTrue(clock.waitForExistence(timeout: 15), app.debugDescription)
        XCTAssertTrue(clock.label.hasPrefix("0:0"), clock.label)
        XCUIDevice.shared.press(.home)
        app.activate()
        XCTAssertTrue(pause.waitForExistence(timeout: 6), app.debugDescription)
        let before = clock.label
        let advanced = XCTNSPredicateExpectation(
            predicate: NSPredicate(format: "label != %@", before), object: clock
        )
        XCTAssertEqual(XCTWaiter().wait(for: [advanced], timeout: 8), .completed, "music clock did not advance")
        pause.tap()
        let beforePause = clock.label
        let paused = XCTNSPredicateExpectation(
            predicate: NSPredicate(format: "label == %@", beforePause), object: clock
        )
        XCTAssertEqual(XCTWaiter().wait(for: [paused], timeout: 4), .completed)
        let resume = button(app, "miniPlayPause", fallback: "Воспроизвести")
        XCTAssertTrue(resume.waitForExistence(timeout: 4), app.debugDescription)
        capture("real-workspace-player")
        let close = button(app, "miniClose", fallback: "Закрыть")
        if close.exists { close.tap() }
        XCTAssertFalse(clock.waitForExistence(timeout: 3))
    }

    private func button(_ app: XCUIApplication, _ identifier: String, fallback label: String) -> XCUIElement {
        let byId = app.buttons[identifier]
        return byId.exists ? byId : app.buttons[label]
    }

    private func clockElement(_ app: XCUIApplication) -> XCUIElement {
        let byId = app.staticTexts["musicClock"]
        if byId.exists { return byId }
        return app.staticTexts.matching(NSPredicate(format: "label CONTAINS ' / 0:12'")).firstMatch
    }

    private func capture(_ name: String) {
        let a = XCTAttachment(screenshot: XCUIScreen.main.screenshot()); a.name = name
        a.lifetime = .keepAlways; add(a)
    }
}
