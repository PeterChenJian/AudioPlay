// ports/ios/StoryStore.swift v1.9.6 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-15T19:20:51+08:00
// updated: 2026-12-15T23:15:06+08:00
// desc: 复用同章传输，写完后及时释放文件句柄并隔离手动下载。

import Foundation
import AVFoundation
import UniformTypeIdentifiers

/// Drop redirects so that catalogue and download requests stay on the selected source.
private final class NoRedirect: NSObject, URLSessionTaskDelegate {
    /// Reject redirected requests.
    /// - Parameters:
    ///   - session: Ephemeral session.
    ///   - task: Original request.
    ///   - response: Redirect response.
    ///   - request: Proposed destination.
    ///   - completionHandler: Receives nil to stop redirection.
    /// - Returns: Void. Does not throw.
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

/// Stream only the playing chapter through a private file. All callbacks run on the main queue.
private final class ListeningStream: NSObject, AVAssetResourceLoaderDelegate, URLSessionDataDelegate, @unchecked Sendable {
    let source: URL
    let target: URL
    private let partial: URL
    var partialName: String { partial.lastPathComponent }
    private let file: FileHandle
    private var session: URLSession?
    private var requests = [AVAssetResourceLoadingRequest]()
    private var length: Int64 = 0
    private var written: Int64 = 0
    private var type = UTType.mp3.identifier
    private(set) var failed = false

    /// Start one transfer for both playback and reuse.
    /// - Parameters:
    ///   - url: Validated public source.
    ///   - fileURL: Final temporary chapter file.
    /// - Returns: A live stream.
    /// - Throws: File errors if temporary storage is unavailable.
    init(url: URL, fileURL: URL) throws {
        source = url
        target = fileURL
        partial = fileURL.appendingPathExtension(UUID().uuidString + ".part")
        try Data().write(to: partial)
        file = try FileHandle(forUpdating: partial)
        super.init()
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 15
        let transport = URLSession(configuration: config, delegate: self, delegateQueue: .main)
        session = transport
        transport.dataTask(with: url).resume()
    }

    /// Build a player asset that uses the shared transfer.
    /// - Returns: A private resource-loader asset. Does not throw.
    func asset() -> AVURLAsset {
        let asset = AVURLAsset(url: URL(string: "pplayer-audio://chapter/" + target.lastPathComponent)!)
        asset.resourceLoader.setDelegate(self, queue: .main)
        return asset
    }

    /// Cancel outstanding operations without ever removing a newer transfer or a manual file.
    /// - Returns: Void. Ignores already removed partial files.
    func cancel() {
        guard !failed else { return }
        failed = true
        session?.invalidateAndCancel()
        session = nil
        try? file.close()
        try? FileManager.default.removeItem(at: partial)
        for request in requests { request.finishLoading(with: URLError(.cancelled)) }
        requests.removeAll()
    }

    /// Fill pending byte ranges as data arrives, retaining unfinished requests.
    /// - Returns: Void. I/O failures cause fallback to native streaming.
    private func pump() {
        guard length > 0, !failed else { return }
        do {
            let reader = session == nil ? try FileHandle(forReadingFrom: target) : file
            defer { if reader !== file { try? reader.close() } }
            for request in requests {
                if let info = request.contentInformationRequest {
                    info.contentType = type
                    info.contentLength = length
                    info.isByteRangeAccessSupported = true
                }
                if let data = request.dataRequest {
                    let end = data.requestsAllDataToEndOfResource ? length : min(length, data.requestedOffset + Int64(data.requestedLength))
                    var offset = max(data.requestedOffset, data.currentOffset)
                    if offset > written + 1048576 { throw URLError(.resourceUnavailable) }
                    while offset < min(written, end) {
                        try reader.seek(toOffset: UInt64(offset))
                        let n = Int(min(65536, min(written, end) - offset))
                        guard let chunk = try reader.read(upToCount: n), !chunk.isEmpty else { throw URLError(.cannotOpenFile) }
                        data.respond(with: chunk)
                        offset += Int64(chunk.count)
                    }
                    if offset < end { continue }
                }
                request.finishLoading()
            }
            requests.removeAll { $0.isFinished || $0.isCancelled }
        } catch { cancel() }
    }

    /// Queue a read. Parameters are the asset loader and requested range.
    /// - Parameters:
    ///   - resourceLoader: Asset loader.
    ///   - loadingRequest: Pending range.
    /// - Returns: Whether the request was accepted. Does not throw.
    func resourceLoader(_ resourceLoader: AVAssetResourceLoader, shouldWaitForLoadingOfRequestedResource loadingRequest: AVAssetResourceLoadingRequest) -> Bool {
        guard !failed else { return false }
        requests.append(loadingRequest)
        pump()
        return true
    }

    /// Remove cancelled reads.
    /// - Parameters:
    ///   - resourceLoader: Asset loader.
    ///   - loadingRequest: Cancelled range.
    /// - Returns: Void. Does not throw.
    func resourceLoader(_ resourceLoader: AVAssetResourceLoader, didCancel loadingRequest: AVAssetResourceLoadingRequest) {
        requests.removeAll { $0 === loadingRequest }
    }

    /// Reject redirects outside the validated URL.
    /// - Parameters:
    ///   - session: Ephemeral session.
    ///   - task: Transfer.
    ///   - response: Redirect response.
    ///   - request: Proposed target.
    ///   - completionHandler: Receives nil.
    /// - Returns: Void. Does not throw.
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }

    /// Validate the complete-length response before exposing it to AVPlayer.
    /// - Parameters:
    ///   - session: Ephemeral session.
    ///   - dataTask: Transfer.
    ///   - response: Audio headers.
    ///   - completionHandler: Receives the transfer disposition.
    /// - Returns: Void. Does not throw.
    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse, completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        length = response.expectedContentLength
        let mime = response.mimeType ?? ""
        guard !failed, (response as? HTTPURLResponse)?.statusCode == 200,
              length >= 12, length <= 268435456, !mime.hasPrefix("text/"), !mime.contains("json") else {
            completionHandler(.cancel)
            cancel()
            return
        }
        if mime.hasPrefix("audio/"), let audio = UTType(mimeType: mime) { type = audio.identifier }
        completionHandler(.allow)
        pump()
    }

    /// Make only written bytes readable.
    /// - Parameters:
    ///   - session: Ephemeral session.
    ///   - dataTask: Transfer.
    ///   - data: New chunk.
    /// - Returns: Void. Cancels on disk error.
    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard !failed, written + Int64(data.count) <= length else { cancel(); return }
        do {
            try file.seek(toOffset: UInt64(written))
            try file.write(contentsOf: data)
            written += Int64(data.count)
            pump()
        } catch { cancel() }
    }

    /// Publish only complete files using an atomic rename.
    /// - Parameters:
    ///   - session: Ephemeral session.
    ///   - task: Transfer.
    ///   - error: Network error, if any.
    /// - Returns: Void. Removes failed downloads.
    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        guard !failed, error == nil, written == length, length > 0 else { cancel(); return }
        session.finishTasksAndInvalidate()
        self.session = nil
        do {
            try file.close()
            try FileManager.default.moveItem(at: partial, to: target)
        }
        catch { cancel() }
    }
}

@MainActor
final class StoryStore {
    private var enabled = false
    private var session = URLSession(configuration: .ephemeral, delegate: NoRedirect(), delegateQueue: nil)
    private let directory = URL.applicationSupportDirectory.appendingPathComponent("Chapters")
    private var download: Task<Void, Never>?
    private var downloadID = UUID()
    private var cooldown = Date.distantPast
    private let temporary = URL.cachesDirectory.appendingPathComponent("Listening")
    private var streams: [String: ListeningStream] = [:]

    /// Keep a single temporary chapter for a book. A nil chapter clears that book.
    /// - Parameters:
    ///   - book: Numeric book identifier.
    ///   - chapter: Selected chapter key or nil.
    /// - Returns: True for a complete copy or an active transfer of this chapter.
    /// - Throws: URLError for invalid identifiers.
    private func select(_ book: String, chapter: String?) throws -> Bool {
        guard book.range(of: #"^[1-9]\d{0,9}$"#, options: .regularExpression) != nil else { throw URLError(.badURL) }
        let fm = FileManager.default
        let name = chapter.map { $0 + ".mp3" }
        if let old = streams[book], old.target.lastPathComponent != name || old.failed {
            old.cancel()
            streams[book] = nil
        }
        try? fm.createDirectory(at: temporary, withIntermediateDirectories: true)
        let names = (try? fm.contentsOfDirectory(atPath: temporary.path)) ?? []
        for entry in names where entry.hasPrefix(book + "-") && entry != name && entry != streams[book]?.partialName {
            try? fm.removeItem(at: temporary.appendingPathComponent(entry))
        }
        return name.map { names.contains($0) || streams[book]?.target.lastPathComponent == $0 } ?? false
    }

    /// Use a single transfer instead of downloading again while audio plays.
    /// - Parameters:
    ///   - chapter: Validated episode key.
    ///   - url: Resolved public address or local file.
    /// - Returns: A streaming asset or nil to let AVPlayer handle the URL directly. Does not throw.
    func playbackAsset(_ chapter: String, url: URL) -> AVURLAsset? {
        guard enabled, !url.isFileURL, let book = chapter.split(separator: "-").first.map(String.init) else { return nil }
        if let old = streams[book], old.source == url && !old.failed { return old.asset() }
        streams.removeValue(forKey: book)?.cancel()
        let target = temporary.appendingPathComponent(chapter + ".mp3")
        guard let stream = try? ListeningStream(url: url, fileURL: target) else { return nil }
        streams[book] = stream
        return stream.asset()
    }

    /// Validate public media URLs and return a local copy first when present.
    /// - Parameters:
    ///   - chapter: Numeric book and episode key.
    ///   - remote: Optional resolved public source.
    ///   - playback: Whether temporary playback copies are allowed.
    /// - Returns: A private file or approved HTTPS source.
    /// - Throws: URLError for disabled access or untrusted sources.
    func audio(_ chapter: String, remote: String?, playback: Bool = false) throws -> URL {
        guard enabled, chapter.range(of: #"^[1-9]\d{0,9}-[1-9]\d{0,9}$"#, options: .regularExpression) != nil else { throw URLError(.badURL) }
        let file = directory.appendingPathComponent(chapter + ".mp3")
        if FileManager.default.fileExists(atPath: file.path) { return file }
        if playback {
            let recent = temporary.appendingPathComponent(chapter + ".mp3")
            if FileManager.default.fileExists(atPath: recent.path) { return recent }
            let book = String(chapter.prefix { $0 != "-" })
            if let stream = streams[book], stream.target == recent, !stream.failed { return stream.source }
        }
        guard let remote, let url = URL(string: remote), url.scheme == "https",
              url.user == nil, url.password == nil, url.port == nil,
              let host = url.host?.lowercased(),
              ["ting55.com","xmcdn.com","wting.info"].contains(where: { host == $0 || host.hasSuffix("." + $0) }) else { throw URLError(.badURL) }
        return url
    }

    /// Read public metadata for the shared catalogue parser.
    /// - Parameter a: Same-site path and optional free chapter context.
    /// - Returns: Bounded HTML or JSON.
    /// - Throws: URLError on invalid URLs, blocked access, excessive response size or transport failure.
    private func page(_ a: [String: Any]) async throws -> String {
        guard enabled, let path = a["path"] as? String,
              path.range(of: #"^/(?:search/[^/?#]+|tuijian|category/\d+|paihang/\d+|book/\d+(?:-\d+)?)?(?:/page/\d+)?$"#, options: .regularExpression) != nil,
              !path.contains(".."), !path.contains("\\") else { throw URLError(.badURL) }
        let base = "https://ting55.com"
        let free = a["free"] as? [String: String]
        guard let target = URL(string: base + (free == nil ? path : "/nlinka")), target.host == "ting55.com" else { throw URLError(.badURL) }
        var request = URLRequest(url: target, timeoutInterval: 18)
        if let free {
            guard path.range(of: #"^/book/\d+-\d+$"#, options: .regularExpression) != nil else { throw URLError(.badURL) }
            let ids = path.dropFirst(6).split(separator: "-")
            request.httpMethod = "POST"
            request.httpBody = Data("bookId=\(ids[0])&isPay=0&page=\(ids[1])".utf8)
            request.allHTTPHeaderFields = ["Content-Type":"application/x-www-form-urlencoded","Referer":base+path,"Origin":base,"X-Requested-With":"XMLHttpRequest","xt":free["xt"] ?? "","l":free["l"] ?? ""]
        }
        let (bytes, response) = try await session.bytes(for: request)
        if (response as? HTTPURLResponse)?.statusCode == 429 { cooldown = Date().addingTimeInterval(60) }
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
        var data = Data()
        for try await byte in bytes {
            guard data.count < 3_000_000 else { throw URLError(.dataLengthExceedsMaximum) }
            data.append(byte)
        }
        return String(decoding: data, as: UTF8.self)
    }

    /// Manage consent and one cancellable chapter download.
    /// - Parameters:
    ///   - key: Catalogue or storage operation.
    ///   - a: Validated action arguments.
    ///   - reply: Completes the WebKit promise.
    /// - Returns: Void. Errors are reported through the callback.
    func request(_ key: String, a: [String: Any], reply: @escaping PlayerViewController.Reply) {
        let fm = FileManager.default
        do {
            try fm.createDirectory(at: directory, withIntermediateDirectories: true)
            switch key {
            case "online":
                enabled = a["enabled"] as? Bool == true
                if !enabled {
                    for stream in streams.values { stream.cancel() }
                    streams.removeAll()
                    try? fm.removeItem(at: temporary)
                    download?.cancel()
                    session.invalidateAndCancel()
                    session = URLSession(configuration: .ephemeral, delegate: NoRedirect(), delegateQueue: nil)
                }
            case "listening":
                guard enabled, let chapter = a["chapter"] as? String,
                      chapter.range(of: #"^[1-9]\d{0,9}-[1-9]\d{0,9}$"#, options: .regularExpression) != nil else { throw URLError(.badURL) }
                let book = String(chapter.prefix { $0 != "-" })
                reply(try select(book, chapter: chapter), nil)
                return
            case "forgetListening":
                guard let book = a["book"] as? String else { throw URLError(.badURL) }
                _ = try select(book, chapter: nil)
            case "cached":
                let names = try fm.contentsOfDirectory(atPath: directory.path)
                reply(names.filter { $0.hasSuffix(".mp3") }.map { String($0.dropLast(4)) }, nil)
                return
            case "clear":
                guard let book = a["book"] as? String, book.range(of: #"^\d+$"#, options: .regularExpression) != nil else { throw URLError(.badURL) }
                _ = try select(book, chapter: nil)
                for file in try fm.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil) where file.lastPathComponent.hasPrefix(book + "-") {
                    try fm.removeItem(at: file)
                }
            case "page":
                guard Date() >= cooldown else { reply(nil,"online_cache_cooldown"); return }
                Task {
                    do { let text = try await page(a); reply(text,nil) }
                    catch { reply(nil, "online_unavailable") }
                }
                return
            case "cache":
                guard let chapter = a["chapter"] as? String, download == nil else { throw URLError(.badURL) }
                let url = try audio(chapter, remote: a["url"] as? String)
                if url.isFileURL { reply(true,nil); return }
                let id = UUID()
                downloadID = id
                download = Task {
                    defer { if downloadID == id { download = nil } }
                    do {
                        let (temp, response) = try await session.download(from: url)
                        try Task.checkCancellation()
                        let size = try temp.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
                        guard enabled, downloadID == id, (response as? HTTPURLResponse)?.statusCode == 200,
                              size > 0, size <= 268435456, response.mimeType?.hasPrefix("text/") != true else { throw URLError(.badServerResponse) }
                        try fm.moveItem(at: temp, to: directory.appendingPathComponent(chapter + ".mp3"))
                        reply(true,nil)
                    } catch { reply(nil, "online_cache_failed") }
                }
                return
            case "cancel": download?.cancel(); download = nil; downloadID = UUID()
            default: throw URLError(.unsupportedURL)
            }
            reply(true,nil)
        } catch { reply(nil,"online_unavailable") }
    }
}
