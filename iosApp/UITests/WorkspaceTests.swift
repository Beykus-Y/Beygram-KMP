import XCTest

/// The fresh host test is intentionally unauthenticated. The other tests use the explicitly
/// opted-in, offline Debug simulator gateway, but render the real shared workspace and player.
final class WorkspaceTests: XCTestCase {
    @MainActor func testFreshNativeWorkspaceShowsCredentialFieldsAndKeyboardWithoutLogin() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch() // No fixture argument: the production app-private TDLib host must be used.
        defer { app.terminate() }

        let id = app.textFields.matching(fieldPredicate("loginField", "Telegram API ID")).firstMatch
        let hash = app.secureTextFields.matching(fieldPredicate("loginHashField", "Хэш API Telegram")).firstMatch
        let plainHash = app.textFields.matching(fieldPredicate("loginHashField", "Хэш API Telegram")).firstMatch
        let idLabel = app.staticTexts["Telegram API ID"]
        let hashLabel = app.staticTexts["Хэш API Telegram"]
        // Compose accessibility versions can export either a field identifier/label or a separate
        // visible label. Require the exact login semantics before using positional input fallback.
        XCTAssertTrue(waitFor(timeout: 45) { id.exists || idLabel.exists }, app.debugDescription)
        XCTAssertTrue(waitFor(timeout: 15) { hash.exists || plainHash.exists || hashLabel.exists }, app.debugDescription)
        let idField = id.exists ? id : app.textFields.firstMatch
        let hashField: XCUIElement = hash.exists ? hash : plainHash.exists ? plainHash :
            app.secureTextFields.firstMatch.exists ? app.secureTextFields.firstMatch : app.textFields.element(boundBy: 1)
        XCTAssertTrue(idField.exists && hashField.exists, app.debugDescription)
        XCTAssertNotEqual(idField, hashField, "API ID and hash must be separate input elements")
        let submit = button(app, "loginSubmit", fallback: "Продолжить")
        XCTAssertTrue(submit.waitForExistence(timeout: 10), app.debugDescription)
        XCTAssertFalse(submit.isEnabled, "Empty credentials must not permit submission")
        XCTAssertFalse(button(app, "musicNavButton", fallback: "Музыка").exists)

        XCTAssertTrue(waitHittable(idField, timeout: 10), app.debugDescription)
        idField.tap()
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 10), app.debugDescription)
        capture("credential-free-keyboard")
        XCTAssertTrue(waitHittable(hashField, timeout: 10), app.debugDescription)
        hashField.tap()
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 10), app.debugDescription)
        XCTAssertFalse(submit.isEnabled)
        // No API key, hash, credentials, or authentication action is entered.
    }

    @MainActor func testReadyWorkspaceKeyboardAndBackgroundMusic() throws {
        continueAfterFailure = false
        let app = try launchReadyWorkspace()
        defer { app.terminate() }
        let chat = app.buttons.matching(NSPredicate(format: "identifier == %@ OR label CONTAINS %@",
            "chatListRow-9001", "Offline workspace fixture")).firstMatch
        XCTAssertTrue(waitHittable(chat, timeout: 15), app.debugDescription)
        chat.tap()
        let message = app.descendants(matching: .any).matching(
            NSPredicate(format: "label CONTAINS %@", "Offline fixture message")
        ).firstMatch
        XCTAssertTrue(message.waitForExistence(timeout: 15), app.debugDescription)

        let field = app.textViews.matching(fieldPredicate("composerField", "Сообщение")).firstMatch
        let textField = app.textFields.matching(fieldPredicate("composerField", "Сообщение")).firstMatch
        XCTAssertTrue(waitFor(timeout: 10) {
            field.exists || textField.exists || app.textViews.firstMatch.exists || app.textFields.firstMatch.exists
        }, app.debugDescription)
        let composer: XCUIElement = field.exists ? field : textField.exists ? textField :
            app.textViews.firstMatch.exists ? app.textViews.firstMatch : app.textFields.firstMatch
        XCTAssertTrue(composer.isEnabled && composer.isHittable, app.debugDescription)
        composer.tap()
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 10), app.debugDescription)
        capture("ready-workspace-keyboard")
        let back = button(app, "chatBackButton", fallback: "Назад")
        XCTAssertTrue(waitHittable(back, timeout: 10), app.debugDescription)
        back.tap() // In a compact workspace the music dock belongs to the chat-list branch.
        XCTAssertTrue(waitHittable(chat, timeout: 10), app.debugDescription)

        let clock = try startOriginalDemo(in: app)
        let before = try XCTUnwrap(clockSeconds(clock), clock.label)
        XCTAssertLessThan(before, 10, "The generated demo should still have time left")
        XCUIDevice.shared.press(.home)
        // A measured background dwell, not a readiness sleep. Audio should keep
        // the application running and the native clock should advance.
        Thread.sleep(forTimeInterval: 1.5)
        XCTAssertEqual(app.state, .runningBackground, "Playback did not keep the app running in background")
        app.activate()
        XCTAssertTrue(waitFor(timeout: 8) { (self.clockSeconds(clock) ?? -1) > before },
                      "native music clock did not advance after Home/reactivate")
        let pause = button(app, "miniPlayPause", fallback: "Пауза")
        XCTAssertTrue(waitPlaybackLabel(pause, label: "Пауза", timeout: 6), app.debugDescription)
        capture("real-workspace-background-player")
        closeDemo(in: app, clock: clock)
    }

    @MainActor func testReadyWorkspaceNativePlayerPauseFreezeResumeAndClose() throws {
        continueAfterFailure = false
        let app = try launchReadyWorkspace()
        defer { app.terminate() }
        let clock = try startOriginalDemo(in: app)
        let initial = try XCTUnwrap(clockSeconds(clock), clock.label)
        XCTAssertTrue(waitFor(timeout: 5) { (self.clockSeconds(clock) ?? -1) > initial },
                      "native playback clock failed to advance before pause")
        let pause = button(app, "miniPlayPause", fallback: "Пауза")
        XCTAssertTrue(waitPlaybackLabel(pause, label: "Пауза", timeout: 6), app.debugDescription)
        pause.tap()

        let resume = button(app, "miniPlayPause", fallback: "Воспроизвести")
        XCTAssertTrue(waitPlaybackLabel(resume, label: "Воспроизвести", timeout: 4), app.debugDescription)
        let pausedAt = try XCTUnwrap(clockSeconds(clock), clock.label)
        // Check a plateau over more than a full displayed second, not equality
        // at the instant Pause returns. The test samples the actual player UI.
        Thread.sleep(forTimeInterval: 1.5)
        XCTAssertEqual(clockSeconds(clock), pausedAt, "native clock advanced while paused")
        XCTAssertTrue(resume.isEnabled, app.debugDescription)
        resume.tap()
        XCTAssertTrue(waitFor(timeout: 5) { (self.clockSeconds(clock) ?? -1) > pausedAt },
                      "native clock failed to advance after resume")
        capture("real-workspace-player")
        closeDemo(in: app, clock: clock)
    }

    @MainActor private func launchReadyWorkspace() throws -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["--beygram-ui-test-fixture"]
        app.launch()
        let marker = app.buttons.matching(NSPredicate(format: "identifier == %@ OR label CONTAINS %@",
            "chatListRow-9001", "Offline workspace fixture")).firstMatch
        XCTAssertTrue(marker.waitForExistence(timeout: 30), app.debugDescription)
        XCTAssertFalse(app.textFields["loginField"].exists, "Fixture must open the real Ready workspace")
        return app
    }

    @MainActor private func startOriginalDemo(in app: XCUIApplication) throws -> XCUIElement {
        let music = button(app, "musicNavButton", fallback: "Музыка")
        XCTAssertTrue(waitHittable(music, timeout: 20), app.debugDescription)
        music.tap()
        // afterglowWav() is a repository-generated original PCM chime, with no network/catalogue dependency.
        let play = button(app, "musicPlayAfterglow", fallback: "Afterglow")
        XCTAssertTrue(waitHittable(play, timeout: 20), app.debugDescription)
        play.tap()
        let back = button(app, "musicBackToChats", fallback: "Назад к BeyGram")
        XCTAssertTrue(waitHittable(back, timeout: 10), app.debugDescription)
        back.tap()
        let pause = button(app, "miniPlayPause", fallback: "Пауза")
        XCTAssertTrue(waitPlaybackLabel(pause, label: "Пауза", timeout: 20), app.debugDescription)
        let clock = clockElement(app)
        XCTAssertTrue(clock.waitForExistence(timeout: 15), app.debugDescription)
        XCTAssertNotNil(clockSeconds(clock), clock.label)
        return clock
    }

    @MainActor private func closeDemo(in app: XCUIApplication, clock: XCUIElement) {
        let close = button(app, "miniClose", fallback: "Закрыть")
        XCTAssertTrue(waitHittable(close, timeout: 4), app.debugDescription)
        close.tap()
        XCTAssertTrue(waitFor(timeout: 3) { !clock.exists }, "player clock remained after Close")
    }

    private func fieldPredicate(_ identifier: String, _ label: String) -> NSPredicate {
        NSPredicate(format: "identifier == %@ OR label == %@", identifier, label)
    }

    private func button(_ app: XCUIApplication, _ identifier: String, fallback label: String) -> XCUIElement {
        // A dynamic query survives composition and state changes; do not choose a fallback
        // eagerly while the element is still absent.
        app.buttons.matching(fieldPredicate(identifier, label)).firstMatch
    }

    private func clockElement(_ app: XCUIApplication) -> XCUIElement {
        app.staticTexts.matching(NSPredicate(format: "identifier == %@ OR label CONTAINS %@",
            "musicClock", " / 0:12")).firstMatch
    }

    private func clockSeconds(_ clock: XCUIElement) -> Int? {
        guard clock.exists,
              let prefix = clock.label.split(separator: "/").first else { return nil }
        let parts = prefix.trimmingCharacters(in: .whitespacesAndNewlines).split(separator: ":")
        guard parts.count == 2, let minutes = Int(parts[0]), let seconds = Int(parts[1]),
              minutes >= 0, (0..<60).contains(seconds), clock.label.contains(" / 0:12") else { return nil }
        return minutes * 60 + seconds
    }

    private func waitFor(timeout: TimeInterval, _ predicate: @escaping () -> Bool) -> Bool {
        let expectation = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in predicate() }, object: nil)
        return XCTWaiter().wait(for: [expectation], timeout: timeout) == .completed
    }

    private func waitHittable(_ element: XCUIElement, timeout: TimeInterval) -> Bool {
        waitFor(timeout: timeout) { element.exists && element.isEnabled && element.isHittable }
    }

    private func waitPlaybackLabel(_ element: XCUIElement, label: String, timeout: TimeInterval) -> Bool {
        waitFor(timeout: timeout) { element.exists && element.isEnabled && element.isHittable && element.label.contains(label) }
    }

    private func capture(_ name: String) {
        let a = XCTAttachment(screenshot: XCUIScreen.main.screenshot()); a.name = name
        a.lifetime = .keepAlways; add(a)
    }
}
