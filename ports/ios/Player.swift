// ports/ios/Player.swift v1.9.6 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-15T19:20:51+08:00
// updated: 2026-12-15T23:15:06+08:00
// desc: 加载可复用的章节音源，资源加载器失败时退回原生播放。

import UIKit
import WebKit
import AVFoundation
import MediaPlayer
import WidgetKit
import UniformTypeIdentifiers
import CryptoKit

@main
final class AppDelegate: UIResponder, UIApplicationDelegate {
    var window: UIWindow?
    let controller = PlayerViewController()

    /// Installs the player before the system delivers widget links.
    /// - Parameters:
    ///   - application: Launching application.
    ///   - options: System launch context.
    /// - Returns: True when the root controller is installed. Does not throw.
    func application(_ application: UIApplication, didFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey: Any]?) -> Bool {
        let window = UIWindow(frame: UIScreen.main.bounds)
        window.rootViewController = controller
        window.makeKeyAndVisible()
        self.window = window
        return true
    }

    /// Routes a widget command, including after a cold launch.
    /// - Parameters:
    ///   - app: Running player.
    ///   - url: Registered widget URL.
    ///   - options: System routing options.
    /// - Returns: Whether a known command was accepted. Does not throw.
    func application(_ app: UIApplication, open url: URL, options: [UIApplication.OpenURLOptionsKey: Any] = [:]) -> Bool {
        guard url.scheme == "pplayer", let key = url.host,
              ["previous", "rewind", "toggle", "forward", "next"].contains(key) else { return false }
        controller.send(key)
        return true
    }
}

final class PlayerViewController: UIViewController, WKScriptMessageHandlerWithReply, UIDocumentPickerDelegate, WKNavigationDelegate {
    typealias Reply = (Any?, String?) -> Void
    private var browser: WKWebView!
    private let player = AVPlayer()
    private var pickerReply: Reply?
    private var ready = false
    private var queued: String?
    private var generation = -1
    private var observer: Any?
    private var completion: NSObjectProtocol?
    private var titleText = ""
    private let library = URL.applicationSupportDirectory.appendingPathComponent("Tracks")
    private let stories = StoryStore()
    private var analysis: LocalSpectrum?
    private var wantsSpectrum = false
    private var previousWidget = ""
    private var coverTask: Task<Void, Never>?
    private var transportStatus: NSKeyValueObservation?
    private var itemStatus: NSKeyValueObservation?

    /// Selects the interface by device family before loading playback controls.
    /// - Returns: Void. Does not throw. Missing bundle resources are build errors.
    override func viewDidLoad() {
        super.viewDidLoad()
        let config = WKWebViewConfiguration()
        let family = UIDevice.current.userInterfaceIdiom == .phone ? "phone" : "tablet"
        config.userContentController.addUserScript(WKUserScript(
            source: "window.pplayerDevice = '\(family)'", injectionTime: .atDocumentStart, forMainFrameOnly: true))
        config.userContentController.addScriptMessageHandler(self, contentWorld: .page, name: "player")
        browser = WKWebView(frame: view.bounds, configuration: config)
        browser.navigationDelegate = self
        browser.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        browser.scrollView.contentInsetAdjustmentBehavior = .never
        browser.isOpaque = false
        view.backgroundColor = .black
        view.addSubview(browser)
        let web = Bundle.main.resourceURL!.appendingPathComponent("web")
        browser.loadFileURL(web.appendingPathComponent("index.html"), allowingReadAccessTo: web)
        try? FileManager.default.createDirectory(at: library, withIntermediateDirectories: true)
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .default)
        let center = MPRemoteCommandCenter.shared()
        center.skipForwardCommand.preferredIntervals = [5]
        center.skipBackwardCommand.preferredIntervals = [5]
        let controls: [(MPRemoteCommand, String)] = [
            (center.playCommand, "play"), (center.pauseCommand, "pause"),
            (center.nextTrackCommand, "next"), (center.previousTrackCommand, "previous"),
            (center.skipForwardCommand, "forward"), (center.skipBackwardCommand, "rewind")
        ]
        for (command, key) in controls {
            command.addTarget { [weak self] _ in
                DispatchQueue.main.async { self?.send(key) }
                return .success
            }
        }
        transportStatus = player.observe(\.timeControlStatus, options: [.new]) { [weak self] _, _ in
            DispatchQueue.main.async { self?.tick() }
        }
        observer = player.addPeriodicTimeObserver(forInterval: CMTime(seconds: 0.1, preferredTimescale: 600), queue: .main) { [weak self] _ in
            self?.tick()
        }
    }

    /// Keep top-level navigation inside the application bundle.
    /// - Parameters:
    ///   - webView: Bundled player.
    ///   - navigationAction: Proposed document.
    ///   - decisionHandler: Receives allow or cancel.
    /// - Returns: Void. Does not throw.
    func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction, decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        decisionHandler(navigationAction.request.url?.isFileURL == true ? .allow : .cancel)
    }

    /// Deliver JSON as a WebKit argument, never as executable text.
    /// - Parameter payload: Native event.
    /// - Returns: Void. Does not throw.
    private func emit(_ payload: [String: Any]) {
        browser.callAsyncJavaScript("window.nativeEvent?.(payload)", arguments: ["payload": payload], in: nil, in: .page, completionHandler: nil)
    }

    /// Dispatch transport actions or hold the last command until restoration finishes.
    /// - Parameter key: Widget or system control action.
    /// - Returns: Void. Does not throw.
    func send(_ key: String) {
        guard ready else { queued = key; return }
        if key == "play" || key == "pause" || key == "toggle" {
            let play = key == "play" || (key == "toggle" && player.timeControlStatus == .paused)
            if !play {
                if player.currentItem == nil || player.timeControlStatus == .waitingToPlayAtSpecifiedRate {
                    emit(["command": "pause"])
                } else { player.pause(); tick() }
                return
            }
            if player.currentItem != nil { begin(); return }
        }
        emit(["command": key])
    }

    /// Start native playback after an explicit command.
    /// - Returns: Void. Reports audio-session failures to the player.
    private func begin() {
        do {
            try AVAudioSession.sharedInstance().setActive(true)
            player.play()
        } catch { emit(["gen": generation, "error": true]) }
    }

    /// Publish current time and lock-screen metadata, plus local frequency samples when visible.
    /// - Returns: Void. Does not throw.
    private func tick() {
        guard let item = player.currentItem, generation >= 0 else { return }
        let length = item.duration.seconds
        let now = player.currentTime().seconds
        guard now.isFinite else {
            if player.timeControlStatus == .waitingToPlayAtSpecifiedRate {
                emit(["gen": generation, "playing": false, "wanted": true])
            }
            return
        }
        let active = player.timeControlStatus == .playing
        emit(["gen": generation, "duration": length.isFinite ? length : 0, "position": now, "playing": active, "wanted": player.timeControlStatus != .paused])
        if active && wantsSpectrum && UIApplication.shared.applicationState == .active, let bands = analysis?.bands(at: now) {
            emit(["gen": generation, "levels": bands])
        }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = [
            MPMediaItemPropertyTitle: titleText, MPMediaItemPropertyPlaybackDuration: length.isFinite ? length : 0,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: now, MPNowPlayingInfoPropertyPlaybackRate: player.rate
        ]
    }

    /// Prepare a selected local track, cached chapter or authorized public stream.
    /// - Parameter a: Selection, generation, position and autoplay intent.
    /// - Returns: Void.
    /// - Throws: Invalid identifiers, unavailable files or restricted URLs.
    private func load(_ a: [String: Any]) throws {
        let url: URL
        if let n = a["demo"] as? String, ["one", "two", "three"].contains(n) {
            url = Bundle.main.resourceURL!.appendingPathComponent("web/track_" + n + ".wav")
        } else if let chapter = a["chapter"] as? String {
            url = try stories.audio(chapter, remote: a["url"] as? String, playback: true)
        } else {
            guard let id = a["id"] as? String, id.range(of: #"^[a-f0-9]{64}\.[A-Za-z0-9]+$"#, options: .regularExpression) != nil else { throw URLError(.badURL) }
            url = library.appendingPathComponent(id)
        }
        generation = a["gen"] as? Int ?? 0
        titleText = a["title"] as? String ?? "PPlayer"
        let current = generation
        let asset: AVURLAsset? = (a["chapter"] as? String).flatMap {
            a["direct"] as? Bool == true ? nil : stories.playbackAsset($0, url: url)
        }
        let item = asset.map { AVPlayerItem(asset: $0) } ?? AVPlayerItem(url: url)
        coverTask?.cancel()
        let shared = UserDefaults(suiteName: Shared.group)
        shared?.removeObject(forKey: "cover")
        WidgetCenter.shared.reloadTimelines(ofKind: Shared.kind)
        if url.isFileURL {
            coverTask = Task {
                guard let entries = try? await item.asset.load(.commonMetadata),
                      let picture = entries.first(where: { $0.commonKey == .commonKeyArtwork }),
                      let data = try? await picture.load(.dataValue), !Task.isCancelled,
                      data.count < 8_388_608, let image = UIImage(data: data),
                      let small = await image.byPreparingThumbnail(ofSize: CGSize(width: 192, height: 192)),
                      !Task.isCancelled, self.generation == current else { return }
                shared?.set(small.jpegData(compressionQuality: 0.85), forKey: "cover")
                WidgetCenter.shared.reloadTimelines(ofKind: Shared.kind)
            }
        }
        analysis = url.isFileURL ? LocalSpectrum(url: url) : nil
        if let completion { NotificationCenter.default.removeObserver(completion) }
        completion = NotificationCenter.default.addObserver(forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main) { [weak self] _ in
            self?.emit(["gen": current, "ended": true])
        }
        itemStatus = item.observe(\.status, options: [.new]) { [weak self] item, _ in
            if item.status == .failed {
                DispatchQueue.main.async {
                    guard let self, self.generation == current, self.player.currentItem === item else { return }
                    if asset != nil {
                        var direct = a
                        direct["direct"] = true
                        let position = self.player.currentTime().seconds
                        if position.isFinite && position > 0 { direct["at"] = position }
                        if (try? self.load(direct)) != nil { return }
                    }
                    self.emit(["gen": current, "error": true])
                }
            }
        }
        player.defaultRate = (a["speed"] as? NSNumber)?.floatValue ?? 1
        player.replaceCurrentItem(with: item)
        let at = a["at"] as? Double ?? 0
        if at > 0 { player.seek(to: CMTime(seconds: at, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero) }
        if a["autoplay"] as? Bool == true { begin() }
    }

    /// Bridge only the application's explicit host operations.
    /// - Parameters:
    ///   - userContentController: Player message channel.
    ///   - message: Action and JSON arguments.
    ///   - replyHandler: Receives one result or public error.
    /// - Returns: Void. Failures are delivered through replyHandler.
    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage, replyHandler: @escaping Reply) {
        guard message.frameInfo.isMainFrame, let body = message.body as? [String: Any],
              let key = body["action"] as? String else { replyHandler(nil, "invalid action"); return }
        let a = body["data"] as? [String: Any] ?? [:]
        do {
            switch key {
            case "ready":
                ready = true
                if let queued { self.queued = nil; send(queued) }
            case "play": begin()
            case "speed":
                player.defaultRate = (a["speed"] as? NSNumber)?.floatValue ?? 1
                if player.timeControlStatus != .paused { player.rate = player.defaultRate }
            case "stop":
                generation = -1
                coverTask?.cancel()
                itemStatus = nil
                player.pause()
                player.replaceCurrentItem(with: nil)
                analysis = nil
                MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
            case "pause": player.pause(); tick()
            case "load": try load(a)
            case "seek":
                let to = CMTime(seconds: a["position"] as? Double ?? 0, preferredTimescale: 600)
                player.seek(to: to, toleranceBefore: .zero, toleranceAfter: .zero)
            case "status":
                wantsSpectrum = a["eq"] as? Bool == true
                let name = a["title"] as? String ?? "PPlayer"
                let playing = a["playing"] as? Bool ?? false
                let loading = a["loading"] as? Bool == true
                let widgetState = name + String(playing) + String(loading)
                if previousWidget != widgetState {
                    previousWidget = widgetState
                    let defaults = UserDefaults(suiteName: Shared.group)
                    defaults?.set(name, forKey: "track")
                    defaults?.set(playing, forKey: "playing")
                    defaults?.set(loading, forKey: "loading")
                    if let labels = a["labels"] as? [String] { defaults?.set(labels, forKey: "labels") }
                    WidgetCenter.shared.reloadTimelines(ofKind: Shared.kind)
                }
            case "widget":
                let sheet = UIAlertController(title: "PPlayer", message: a["hint"] as? String, preferredStyle: .alert)
                sheet.addAction(UIAlertAction(title: "OK", style: .default))
                present(sheet, animated: true)
            case "pick":
                guard pickerReply == nil else { throw URLError(.cancelled) }
                let folder = a["folder"] as? Bool == true
                let picker = UIDocumentPickerViewController(forOpeningContentTypes: folder ? [.folder] : [.audio], asCopy: false)
                picker.allowsMultipleSelection = true
                picker.delegate = self
                pickerReply = replyHandler
                present(picker, animated: true)
                return
            default:
                stories.request(key, a: a, reply: replyHandler)
                return
            }
            replyHandler(true, nil)
        } catch { replyHandler(nil, "online_unavailable") }
    }

    /// Finish an abandoned file selection.
    /// - Parameter controller: Cancelled document picker.
    /// - Returns: Void. Does not throw.
    func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) {
        pickerReply?([], nil)
        pickerReply = nil
    }

    /// Copy selected files into the sandbox to preserve access on restart.
    /// - Parameters:
    ///   - controller: Completed document picker.
    ///   - urls: User-authorized files and directories.
    /// - Returns: Void. Skips unreadable and unsupported entries.
    func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
        let directory = library
        Task {
            let result = await Task.detached(priority: .userInitiated) {
                var files: [[String: String]] = []
                let fm = FileManager.default
                for url in urls {
                    let access = url.startAccessingSecurityScopedResource()
                    defer { if access { url.stopAccessingSecurityScopedResource() } }
                    let entries = url.hasDirectoryPath ? fm.enumerator(at: url, includingPropertiesForKeys: [.isRegularFileKey], options: [.skipsHiddenFiles, .skipsPackageDescendants])?.allObjects as? [URL] ?? [] : [url]
                    for file in entries {
                        let ext = file.pathExtension.lowercased()
                        guard ["mp3","m4a","aac","flac","wav","aiff","m4b","mp4","caf"].contains(ext),
                              let values = try? file.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey]),
                              values.isRegularFile == true, values.isSymbolicLink != true else { continue }
                        let id = SHA256.hash(data: Data(file.absoluteString.utf8)).map { String(format: "%02x", $0) }.joined() + "." + ext
                        let dest = directory.appendingPathComponent(id)
                        if !fm.fileExists(atPath: dest.path) {
                            do { try fm.copyItem(at: file, to: dest) } catch { continue }
                        }
                        files.append(["id": id, "title": file.deletingPathExtension().lastPathComponent, "ext": ext])
                    }
                }
                return files
            }.value
            pickerReply?(result, nil)
            pickerReply = nil
        }
    }
}
