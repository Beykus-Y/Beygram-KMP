import SwiftUI
import BeyGramKmp

/// Hold one native TDLib client for this app window, not per SwiftUI body pass.
@MainActor
final class AppSession: ObservableObject {
    let gateway: Telegram?
    let simulatorFixture: Bool
    private let audio = AppleAudioHostBridge()
    init(fileManager: FileManager = .default) {
        AppleAudioKt.installAppleAudio(host: audio)
        #if BEYGRAM_UI_TEST_FIXTURE && DEBUG && targetEnvironment(simulator)
        if ProcessInfo.processInfo.arguments.contains("--beygram-ui-test-fixture") {
            simulatorFixture = true
            gateway = SimulatorWorkspaceFixtureKt.createBeyGramSimulatorWorkspaceFixture(
                backgroundTone: ProcessInfo.processInfo.arguments.contains("--beygram-ui-test-background-tone"))
            return
        }
        #endif
        simulatorFixture = false
        do {
            let support = try fileManager.url(for: .applicationSupportDirectory, in: .userDomainMask,
                                              appropriateFor: nil, create: true)
            var directory = support.appendingPathComponent("BeyGram-KMP/tdlib", isDirectory: true)
            try fileManager.createDirectory(at: directory, withIntermediateDirectories: true,
                                            attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
            var attributes = URLResourceValues()
            attributes.isExcludedFromBackup = true
            try directory.setResourceValues(attributes)
            gateway = IosKt.createBeyGramGateway(databaseDirectory: directory.path)
        } catch {
            // Never fall back to shared, public, temporary or another account's data directory.
            gateway = nil
        }
    }

    deinit {
        guard let gateway else { return }
        // Graceful TDLib shutdown when the actual host disappears, not on lock, interruption or redraw.
        Task { try? await gateway.shutdown() }
    }
}

struct WorkspaceController: UIViewControllerRepresentable {
    let gateway: Telegram
    let simulatorFixture: Bool
    func makeUIViewController(context: Context) -> UIViewController {
        #if BEYGRAM_UI_TEST_FIXTURE && DEBUG && targetEnvironment(simulator)
        if simulatorFixture {
            return SimulatorWorkspaceFixtureKt.BeyGramSimulatorFixtureViewController(gateway: gateway)
        }
        #endif
        return IosKt.BeyGramViewController(gateway: gateway)
    }
    func updateUIViewController(_ controller: UIViewController, context: Context) {}
}

@main
struct BeyGramApp: App {
    @StateObject private var session = AppSession()
    var body: some Scene {
        WindowGroup {
            if let gateway = session.gateway {
                // SwiftUI lays the view out in its safe container; Compose handles keyboard avoidance.
                // Do not resize from both SwiftUI and Compose when the software keyboard appears.
                WorkspaceController(gateway: gateway, simulatorFixture: session.simulatorFixture)
                    .ignoresSafeArea(.keyboard)
            } else {
                VStack(spacing: 12) {
                    Image(systemName: "folder.badge.questionmark")
                    Text("BeyGram could not open its private storage.")
                    Text("Close and reopen the app to try again.").font(.footnote)
                }.padding().accessibilityElement(children: .combine)
            }
        }
    }
}
