import XCTest

final class WorkspaceTests: XCTestCase {
    @MainActor func testRealWorkspaceKeyboardAndBackgroundMusic() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        let music = app.buttons["Music"]
        XCTAssertTrue(music.waitForExistence(timeout: 45), app.debugDescription)
        let field = app.textFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 30), app.debugDescription)
        field.tap()
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 10), app.debugDescription)
        capture("credential-free-keyboard")
        // Do not enter real credentials or start authentication.
        music.tap()
        let play = app.buttons["Play Afterglow"]
        XCTAssertTrue(play.waitForExistence(timeout: 20), app.debugDescription)
        play.tap()
        let pause = app.buttons["Pause"]
        XCTAssertTrue(pause.waitForExistence(timeout: 15), app.debugDescription)
        let before = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH '0:01 / 0:12'")).firstMatch
        XCTAssertTrue(before.waitForExistence(timeout: 15), app.debugDescription)
        XCUIDevice.shared.press(.home)
        Thread.sleep(forTimeInterval: 2)
        app.activate()
        XCTAssertTrue(pause.waitForExistence(timeout: 6), app.debugDescription)
        let later = app.staticTexts.matching(NSPredicate(format: "label MATCHES %@", "0:0[3-9] / 0:12")).firstMatch
        XCTAssertTrue(later.waitForExistence(timeout: 3), app.debugDescription)
        pause.tap()
        XCTAssertTrue(app.buttons["Resume"].waitForExistence(timeout: 4))
        capture("real-workspace-player")
    }
    private func capture(_ name: String) {
        let a = XCTAttachment(screenshot: XCUIScreen.main.screenshot()); a.name = name
        a.lifetime = .keepAlways; add(a)
    }
}
