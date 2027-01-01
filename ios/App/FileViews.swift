import AVKit
import LockdownCore
import SwiftUI

func sizeOf(_ n: Int64) -> String {
    if n < 1024 { return tr("size_b", String(n)) }
    if n < 1 << 20 { return tr("size_kb", String(n / 1024)) }
    let mb = Double(n) / 1_048_576
    return tr("size_mb", mb.formatted(.number.precision(.fractionLength(0...1)).locale(appLocale)))
}

/// Shows what will be sent. Nothing leaves before the button.
struct AttachView: View {
    @Environment(AppModel.self) private var m
    @Environment(\.dismiss) private var dismiss
    let what: Attachment, chat: String
    @State private var p: Picked?
    @State private var problem: String?
    @State private var sent = false

    var body: some View {
        let room = chat == Engine.roomChat, most = m.state.maxFile
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    if let problem { Text(problem).font(.text).foregroundStyle(Color(.danger)) } else if let p {
                        if let t = p.thumb {
                            Image(uiImage: t).resizable().scaledToFit().frame(maxWidth: .infinity, maxHeight: 420).clipShape(.rect(cornerRadius: 16)).overlay { if p.isVideo { PlayMark() } }.accessibilityLabel(tr(p.isVideo ? "video" : "photo"))
                        } else { Label { Text(verbatim: "\u{2068}\(p.name)\u{2069}").font(.strong) } icon: { Image(systemName: "doc") } }
                        Text(p.isVideo ? tr("video_about", minutes(p.ms), sizeOf(p.about)) : sizeOf(p.size)).font(.text)
                        Text(tr(p.thumb != nil || p.isVideo ? "no_place" : "as_is")).font(.second).foregroundStyle(Color(.inkSoft))
                        if room { Text(tr("room_file")).font(.second).foregroundStyle(Tint.warnText).padding(16).frame(maxWidth: .infinity, alignment: .leading).background(Tint.warnBg, in: .rect(cornerRadius: 12)) }
                        if m.state.beside.contains(chat) && !m.state.online.contains(chat) { Text(tr("file_straight")).font(.second).foregroundStyle(Color(.inkSoft)) } else if m.state.phase != .online { Text(tr("file_waits")).font(.second).foregroundStyle(Color(.inkSoft)) }
                        Button(room ? tr("send") : tr("send_to", m.state.names[chat] ?? tr("unknown_person"))) { sent = true; m.node.sendFile(chat, p); dismiss() }.buttonStyle(PrimaryButton()).accessibilityIdentifier("sendFile")
                    } else { HStack(spacing: 12) { ProgressView(); Text(tr("preparing")).font(.text) } }
                }.padding(20).frame(maxWidth: .infinity, alignment: .leading)
            }
            .background(Color(.bg)).foregroundStyle(Color(.ink)).navigationTitle(tr("preview")).navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button(tr("cancel")) { dismiss() } } }
        }
        .task {
            do { p = try await Media.prepare(what, max: most) }
            catch Media.Problem.tooBig(let n) { problem = tr("too_big", sizeOf(n), sizeOf(most)) }
            catch Media.Problem.tooLong(let ms) { problem = tr("video_long", minutes(ms), sizeOf(most)) }
            catch { if !(error is CancellationError) { fault("file.prepare", error) }; problem = tr("cannot_open") }
        }
        .onDisappear { if !sent, let p { try? FileManager.default.removeItem(at: p.url) } }
    }
}

private struct PlayMark: View {
    var body: some View { Image(systemName: "play.fill").foregroundStyle(.white).frame(width: 56, height: 56).background(.black.opacity(0.55), in: .circle).accessibilityHidden(true) }
}

/// A picture, video or file inside a conversation.
struct FileCard: View {
    @Environment(AppModel.self) private var m
    let x: Message, n: FileNote
    @State private var picture: UIImage?

    var body: some View {
        let p = m.state.transfers[n.blob], here = Transfers.has(Node.dir, n)
        let moving = p?.state == .moving || p?.state == .packing, out = x.key.hasPrefix(Store.out)
        VStack(alignment: .leading, spacing: 6) {
            Button { m.path.append(.file(x.key)) } label: { face(here && !moving) }.buttonStyle(.plain).disabled(!here || out).accessibilityIdentifier("file")
            if moving, let p { progress(p) } else {
                if let w = word(p, out) { Text(w).font(.label).foregroundStyle(Color(.inkSoft)) }
                if out { Button(tr("cancel")) { m.node.stopFile(x.key) }.font(.strong).frame(minHeight: 44) }
                else if !here && p?.state != .waiting { Button(p == nil ? tr("download", sizeOf(n.size)) : tr("again")) { m.node.fetchFile(x.key) }.buttonStyle(QuietButton()) }
            }
        }
        .frame(width: 240)
        .task(id: here) {
            if picture == nil { picture = Media.small(n.thumb) }
            if here && n.isPicture, let full = await Media.load(n, 800) { picture = full }
        }
    }

    @ViewBuilder private func face(_ ready: Bool) -> some View {
        if let i = picture {
            let shape = n.w > 0 && n.h > 0 ? Double(n.w) / Double(n.h) : i.size.width / i.size.height
            Color.clear.aspectRatio(min(max(shape, 0.6), 1.9), contentMode: .fit)
                .overlay { Image(uiImage: i).resizable().scaledToFill() }
                .clipShape(.rect(cornerRadius: 12))
                .overlay { if n.isVideo && ready { PlayMark() } }
                .overlay(alignment: .bottomTrailing) { if n.isVideo && n.ms > 0 { Text(verbatim: minutes(n.ms)).font(.small).foregroundStyle(.white).padding(.horizontal, 6).background(.black.opacity(0.55), in: .rect(cornerRadius: 8)).padding(8) } }
                .contentShape(.rect).accessibilityLabel(tr(n.isVideo ? "video" : "photo"))
        } else {
            HStack(spacing: 10) {
                Image(systemName: n.isVideo ? "film" : n.isPicture ? "photo" : "doc").font(.title2).foregroundStyle(Color(.accent))
                VStack(alignment: .leading) { Text(verbatim: "\u{2068}\(n.name)\u{2069}").font(.strong).lineLimit(2).truncationMode(.middle); Text(sizeOf(n.size)).font(.small).foregroundStyle(Color(.inkSoft)) }
            }.frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, 4).contentShape(.rect)
        }
    }

    private func progress(_ p: Transfers.Progress) -> some View {
        HStack {
            VStack(alignment: .leading, spacing: 4) {
                ProgressView(value: min(Double(p.done) / Double(max(p.size, 1)), 1)).tint(Color(.accent))
                Text(p.state == .packing ? tr("packing") : tr("moved", sizeOf(p.done), sizeOf(p.size))).font(.small).foregroundStyle(Color(.inkSoft))
            }
            Button { m.node.stopFile(x.key) } label: { Image(systemName: "xmark").frame(width: 44, height: 44) }.buttonStyle(.plain).accessibilityLabel(tr("cancel"))
        }
    }

    private func word(_ p: Transfers.Progress?, _ out: Bool) -> String? {
        switch p?.state {
        case .waiting: p!.done > 0 ? tr("stopped_at", sizeOf(p!.done), sizeOf(p!.size)) : tr(out ? "file_turn" : n.onPhone ? "file_there" : "file_later")
        case .limit: tr("day_limit")
        case .tooBig: tr("too_big_here")
        case .gone: tr(n.onPhone ? "file_not_there" : "file_gone")
        case .failed: tr(out ? "cannot_open" : "file_failed")
        default: nil
        }
    }
}

struct FileView: View {
    @Environment(AppModel.self) private var m
    let key: String
    @State private var n: FileNote?
    @State private var picture: UIImage?
    @State private var player: AVPlayer?
    @State private var film: MemoryFilm?
    @State private var share: URL?
    @State private var sharing = false
    @State private var zoom = 1.0
    @State private var base = 1.0
    @State private var at = CGSize.zero
    @State private var from = CGSize.zero

    var body: some View {
        SubPage(title: n.map { "\u{2068}\($0.name)\u{2069}" } ?? "") {
            if let n {
                if let picture {
                    Image(uiImage: picture).resizable().scaledToFit().scaleEffect(zoom).offset(at).frame(maxWidth: .infinity).clipShape(.rect(cornerRadius: 12)).accessibilityLabel(tr("photo")).accessibilityIdentifier("picture")
                        .gesture(MagnifyGesture().onChanged { zoom = min(max(base * $0.magnification, 1), 6) }.onEnded { _ in base = zoom; if zoom == 1 { at = .zero; from = .zero } })
                        .simultaneousGesture(DragGesture().onChanged { g in if zoom > 1 { at = CGSize(width: from.width + g.translation.width, height: from.height + g.translation.height) } }.onEnded { _ in from = at }, isEnabled: zoom > 1)
                } else if let player { VideoPlayer(player: player).aspectRatio(n.w > 0 && n.h > 0 ? min(max(Double(n.w) / Double(n.h), 0.5), 2.4) : 1.6, contentMode: .fit).clipShape(.rect(cornerRadius: 12)) }
                Text(sizeOf(n.size)).font(.text).foregroundStyle(Color(.inkSoft))
                Button(tr("save_open")) { Task { share = await Media.named(n); sharing = share != nil } }.buttonStyle(PrimaryButton())
            }
        }
        .task {
            let key = key
            guard let note = await m.node.read({ $0.message(key)?.file }, fallback: nil) else { return }
            n = note
            if note.isPicture { picture = await Media.load(note, 2400) } else if note.isVideo {
                guard let d = await Task.detached(operation: { Transfers.open(Node.dir, note) }).value else { return }
                try? AVAudioSession.sharedInstance().setCategory(.playback)
                let f = MemoryFilm(d, note.mime)
                film = f; player = AVPlayer(playerItem: AVPlayerItem(asset: f.asset))
            }
        }
        .sheet(isPresented: $sharing, onDismiss: { if let share { try? FileManager.default.removeItem(at: share.deletingLastPathComponent()) }; share = nil }) { if let share { Share(url: share) } }
        .onDisappear { player?.pause() }
    }
}
