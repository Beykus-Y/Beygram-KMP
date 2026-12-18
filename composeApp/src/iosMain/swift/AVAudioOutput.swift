import AVFoundation
import Foundation
import BeyGramKmp

/// Built into the Swift host alongside the Kotlin iosMain actual. All calls and notifications
/// run on main. Native transport time, not a UI clock, drives both playback surfaces.
final class AVAudioOutput: NSObject, AppleAudioOutput {
    private static weak var current: AVAudioOutput?
    private let picked: (String) -> URL?
    private var player: AVPlayer?
    private var observers: [NSObjectProtocol] = []
    private var file: URL?
    private var scopedURL: URL?
    private var requested = false
    private var waitingSince: TimeInterval?
    private var ended = false

    init(picked: @escaping (String) -> URL?) { self.picked = picked }
    private var session: AVAudioSession { .sharedInstance() }

    static var stagingDirectory: URL {
        FileManager.default.temporaryDirectory.appendingPathComponent("beygram-av-staging", isDirectory: true)
    }

    // Only the dedicated temporary subdirectory ever contains files written by this transport.
    static func discardStaleInputs() {
        let fm = FileManager.default
        guard let list = try? fm.contentsOfDirectory(at: stagingDirectory,
                        includingPropertiesForKeys: nil, options: [.skipsHiddenFiles]) else { return }
        for u in list where UUID(uuidString: u.deletingPathExtension().lastPathComponent) != nil
              && ["wav", "ogg"].contains(u.pathExtension) {
            try? fm.removeItem(at: u)
        }
    }

    func prepareBytes(data: Data, voice: Bool) -> Bool {
        closeAudio()
        guard !data.isEmpty, data.count <= 4 * 1024 * 1024,
              voice ? data.starts(with: Data("OggS".utf8)) : data.starts(with: Data("RIFF".utf8))
        else { return false }
        let url = Self.stagingDirectory.appendingPathComponent(UUID().uuidString)
                      .appendingPathExtension(voice ? "ogg" : "wav")
        do {
            try FileManager.default.createDirectory(at: Self.stagingDirectory, withIntermediateDirectories: true)
            try data.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            self.file = url
            return install(url)
        } catch { try? FileManager.default.removeItem(at: url); return false }
    }

    func preparePicked(token: String) -> Bool {
        closeAudio()
        guard let url = picked(token), url.isFileURL, url.startAccessingSecurityScopedResource()
        else { return false }
        scopedURL = url
        return install(url)
    }

    func prepareHttps(url: String) -> Bool {
        closeAudio()
        guard let c = URLComponents(string: url), c.scheme?.lowercased() == "https",
              let host = c.host, !host.isEmpty, c.user == nil, c.password == nil, let target = c.url
        else { return false }
        return install(target)
    }

    private func install(_ url: URL) -> Bool {
        let item = AVPlayerItem(url: url)
        let p = AVPlayer(playerItem: item)
        player = p
        let nc = NotificationCenter.default
        observers.append(nc.addObserver(forName: .AVPlayerItemDidPlayToEndTime,
            object: item, queue: .main) { [weak self] _ in
                guard let self else { return }
                self.ended = true; self.pauseAudio()
            })
        observers.append(nc.addObserver(forName: AVAudioSession.interruptionNotification,
            object: session, queue: .main) { [weak self] n in
                let t = (n.userInfo?[AVAudioSessionInterruptionTypeKey] as? NSNumber)?.uintValue
                if t == AVAudioSession.InterruptionType.began.rawValue { self?.pauseAudio() }
            })
        observers.append(nc.addObserver(forName: AVAudioSession.routeChangeNotification,
            object: session, queue: .main) { [weak self] n in
                let r = (n.userInfo?[AVAudioSessionRouteChangeReasonKey] as? NSNumber)?.uintValue
                if r == AVAudioSession.RouteChangeReason.oldDeviceUnavailable.rawValue { self?.pauseAudio() }
            })
        return true
    }

    func startAudio() -> Bool {
        guard let p = player, p.currentItem?.status != .failed else { return false }
        do {
            if let other = Self.current, other !== self { other.pauseAudio() }
            try session.setCategory(.playback, mode: .default)
            try session.setActive(true)
            Self.current = self
            if ended { p.seek(to: .zero); ended = false }
            waitingSince = ProcessInfo.processInfo.systemUptime
            requested = true
            p.play()
            return true
        } catch { pauseAudio(); return false }
    }

    func pauseAudio() {
        requested = false; waitingSince = nil
        player?.pause()
        if Self.current === self {
            Self.current = nil
            try? session.setActive(false, options: .notifyOthersOnDeactivation)
        }
    }
    private func ms(_ t: CMTime?) -> Int64 {
        guard let t, t.isNumeric else { return 0 }
        let seconds = t.seconds
        guard seconds.isFinite, seconds > 0 else { return 0 }
        return Int64(min(seconds, 9.0e12) * 1000)
    }
    func positionMs() -> Int64 { ms(player?.currentTime()) }
    func durationMs() -> Int64 { ms(player?.currentItem?.duration) }
    func isPlaying() -> Bool { player?.timeControlStatus == .playing && requested }
    func isWaiting() -> Bool {
        if isPlaying() { waitingSince = nil; return false }
        if requested && !ended && waitingSince == nil { waitingSince = ProcessInfo.processInfo.systemUptime }
        return requested && !ended && !hasFailed()
    }
    func hasFailed() -> Bool {
        player?.status == .failed || player?.currentItem?.status == .failed ||
            (requested && !isPlaying() && waitingSince.map { ProcessInfo.processInfo.systemUptime - $0 > 20 } == true)
    }
    func closeAudio() {
        pauseAudio()
        for o in observers { NotificationCenter.default.removeObserver(o) }
        observers.removeAll()
        player?.replaceCurrentItem(with: nil); player = nil
        scopedURL?.stopAccessingSecurityScopedResource(); scopedURL = nil
        if let file { try? FileManager.default.removeItem(at: file); self.file = nil }
        ended = false
    }
    deinit { closeAudio() }
}
