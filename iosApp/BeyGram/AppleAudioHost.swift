import UIKit
import UniformTypeIdentifiers
import BeyGramKmp

/// User-picked local media remains a security-scoped URL; Kotlin receives only an opaque token.
final class AppleAudioHostBridge: NSObject, AppleAudioHost, UIDocumentPickerDelegate {
    private var pending: AppleMusicSelection?
    private var lastChoice: (String, URL)?
    override init() {
        super.init()
        AVAudioOutput.discardStaleInputs()
    }
    func supportsVoice() -> Bool {
        if #available(iOS 18.4, *) { return true }
        return false
    }
    func checkedFile(root: String, path: String, maxBytes: Int32, read: Bool) -> Data? {
        ScopedChatFile.read(root: root, path: path, cap: Int(maxBytes), readBody: read)
    }
    func makeOutput() -> AppleAudioOutput {
        AVAudioOutput { [weak self] key in
            guard let c = self?.lastChoice, c.0 == key else { return nil }
            return c.1
        }
    }
    func chooseAudio(callback: AppleMusicSelection) {
        guard pending == nil, let scene = UIApplication.shared.connectedScenes
                .compactMap({ $0 as? UIWindowScene }).first(where: { $0.activationState == .foregroundActive }),
              var presenter = scene.windows.first(where: { $0.isKeyWindow })?.rootViewController else { return }
        while let child = presenter.presentedViewController { presenter = child }
        let picker = UIDocumentPickerViewController(forOpeningContentTypes: [.audio], asCopy: false)
        picker.allowsMultipleSelection = false
        picker.delegate = self
        pending = callback
        presenter.present(picker, animated: true)
    }
    func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
        defer { pending = nil }
        guard let picked = urls.first, picked.isFileURL else { return }
        let token = UUID().uuidString
        lastChoice = (token, picked)
        pending?.selected(name: picked.lastPathComponent, token: token)
    }
    func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) { pending = nil }
}
