// ports/ios/StoryStore.swift v1.9.0 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-15T19:20:51+08:00
// updated: 2026-12-15T19:20:51+08:00
// desc: 限制网络请求范围，在 iOS 私有目录管理手动单章缓存。

import Foundation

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

@MainActor
final class StoryStore {
    private var enabled = false
    private var session = URLSession(configuration: .ephemeral, delegate: NoRedirect(), delegateQueue: nil)
    private let directory = URL.applicationSupportDirectory.appendingPathComponent("Chapters")
    private var download: Task<Void, Never>?
    private var downloadID = UUID()
    private var cooldown = Date.distantPast

    /// Validate public media URLs and return a local copy first when present.
    /// - Parameters:
    ///   - chapter: Numeric book and episode key.
    ///   - remote: Optional resolved public source.
    /// - Returns: A private file or approved HTTPS source.
    /// - Throws: URLError for disabled access or untrusted sources.
    func audio(_ chapter: String, remote: String?) throws -> URL {
        guard enabled, chapter.range(of: #"^[1-9]\d{0,9}-[1-9]\d{0,9}$"#, options: .regularExpression) != nil else { throw URLError(.badURL) }
        let file = directory.appendingPathComponent(chapter + ".mp3")
        if FileManager.default.fileExists(atPath: file.path) { return file }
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
                    download?.cancel()
                    session.invalidateAndCancel()
                    session = URLSession(configuration: .ephemeral, delegate: NoRedirect(), delegateQueue: nil)
                }
            case "cached":
                let names = try fm.contentsOfDirectory(atPath: directory.path)
                reply(names.filter { $0.hasSuffix(".mp3") }.map { String($0.dropLast(4)) }, nil)
                return
            case "clear":
                guard let book = a["book"] as? String, book.range(of: #"^\d+$"#, options: .regularExpression) != nil else { throw URLError(.badURL) }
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
