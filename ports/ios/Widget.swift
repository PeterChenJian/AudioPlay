// ports/ios/Widget.swift v1.9.5 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-15T19:20:51+08:00
// updated: 2026-12-15T22:52:14+08:00
// desc: 在系统静态快照中以沙漏表示加载，保留中央按钮的取消链接。

import SwiftUI
import WidgetKit
import UIKit

struct Snapshot: TimelineEntry {
    let date = Date()
    let track: String
    let playing: Bool
    let loading: Bool
    let labels: [String]
    var cover: Data? = nil
}

struct Provider: TimelineProvider {
    /// Build a privacy-safe placeholder for the widget gallery.
    /// - Parameter context: Gallery context.
    /// - Returns: Sample entry. Does not throw.
    func placeholder(in context: Context) -> Snapshot {
        Snapshot(track: "PPlayer", playing: false, loading: false, labels: [])
    }

    /// Read the last published state through the shared app group.
    /// - Parameters:
    ///   - context: Widget environment.
    ///   - completion: Receives the current entry.
    /// - Returns: Void. Does not throw.
    func getSnapshot(in context: Context, completion: @escaping (Snapshot) -> Void) {
        let group = UserDefaults(suiteName: Shared.group)
        completion(Snapshot(track: group?.string(forKey: "track") ?? "PPlayer",
                            playing: group?.bool(forKey: "playing") ?? false,
                            loading: group?.bool(forKey: "loading") ?? false,
                            labels: group?.stringArray(forKey: "labels") ?? [], cover: group?.data(forKey: "cover")))
    }

    /// Refresh only on playback state changes.
    /// - Parameters:
    ///   - context: Widget environment.
    ///   - completion: Receives a single-entry timeline.
    /// - Returns: Void. Does not throw.
    func getTimeline(in context: Context, completion: @escaping (Timeline<Snapshot>) -> Void) {
        getSnapshot(in: context) { completion(Timeline(entries: [$0], policy: .never)) }
    }
}

struct MiniPlayer: View {
    let entry: Snapshot
    private let actions = ["previous","rewind","toggle","forward","next"]
    var body: some View {
        let icons = ["backward.end.fill","gobackward.5",entry.loading ? "hourglass.circle" : (entry.playing ? "pause.circle" : "play.circle"),"goforward.5","forward.end.fill"]
        HStack(spacing: 6) {
            if let data = entry.cover, let image = UIImage(data: data) {
                Image(uiImage: image).resizable().scaledToFill().frame(width: 56, height: 56)
                    .clipShape(RoundedRectangle(cornerRadius: 9))
            } else {
                Image("Record").resizable().scaledToFit().frame(width: 56)
            }
            VStack(spacing: 12) {
                Text(entry.track).font(.headline).lineLimit(1)
                HStack(spacing: 0) {
                    ForEach(0..<5, id: \.self) { i in
                        Link(destination: URL(string: "pplayer://" + actions[i])!) {
                            Image(systemName: icons[i]).font(.system(size: i == 2 ? 28 : 18))
                                .frame(maxWidth: .infinity, minHeight: 36)
                                .accessibilityLabel(entry.labels.count == 5 ? entry.labels[i] : actions[i])
                        }
                    }
                }
            }
        }
        .foregroundStyle(.white)
        .containerBackground(for: .widget) { Color(red: 0.06, green: 0.08, blue: 0.1) }
    }
}

@main
struct PlayerWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: Shared.kind, provider: Provider()) { MiniPlayer(entry: $0) }
            .configurationDisplayName("PPlayer")
            .supportedFamilies([.systemMedium])
    }
}
