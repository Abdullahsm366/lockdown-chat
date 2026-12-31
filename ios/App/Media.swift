import AVFoundation
import CoreTransferable
import ImageIO
import LockdownCore
import PhotosUI
import SwiftUI
import UniformTypeIdentifiers

/// Something chosen and not sent yet, as a copy of our own.
struct Picked {
    let url: URL, name: String, mime: String
    var ms = 0, w = 0, h = 0, thumb: UIImage?
    /// How the video will be made smaller, and about how large it will be.
    var preset: String?, about: Int64 = 0
    var isVideo: Bool { mime.hasPrefix("video/") }
    var size: Int64 { Transfers.size(url) ?? 0 }
}

struct Movie: Transferable {
    let url: URL
    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .movie) { r in
            let to = Media.fresh(r.file.pathExtension)
            try FileManager.default.copyItem(at: r.file, to: to)
            return Movie(url: to)
        }
    }
}

enum Attachment: Identifiable {
    case library(PhotosPickerItem), file(URL), photo(UIImage), film(URL)
    var id: String {
        switch self {
        case .library(let i): "l\(i.hashValue)"
        case .file(let u), .film(let u): u.path
        case .photo(let i): "p\(ObjectIdentifier(i).hashValue)"
        }
    }
}

enum Media {
    enum Problem: Error { case tooBig(Int64), tooLong(Int), unreadable }

    static func fresh(_ ext: String) -> URL {
        let dir = FileManager.default.temporaryDirectory.appending(path: "new", directoryHint: .isDirectory)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appending(path: UUID().uuidString + (ext.isEmpty ? "" : ".\(ext)"))
    }

    static func prepare(_ a: Attachment, max: Int64) async throws -> Picked {
        switch a {
        case .library(let item):
            if item.supportedContentTypes.contains(where: { $0.conforms(to: .movie) }) {
                guard let m = try await item.loadTransferable(type: Movie.self) else { throw Problem.unreadable }
                return try await film(m.url, max)
            }
            guard let d = try await item.loadTransferable(type: Data.self), let s = CGImageSourceCreateWithData(d as CFData, nil), let i = read(s, 1600) else { throw Problem.unreadable }
            return try photo(i)
        case .photo(let i):
            // Straight from the camera, so it is turned upright here
            let k = min(1, 1600 / Swift.max(i.size.width * i.scale, i.size.height * i.scale))
            return try photo(draw(i, CGSize(width: i.size.width * i.scale * k, height: i.size.height * i.scale * k)))
        case .film(let u): return try await film(u, max)
        case .file(let u):
            let open = u.startAccessingSecurityScopedResource()
            defer { if open { u.stopAccessingSecurityScopedResource() } }
            if let n = Transfers.size(u), n > max { throw Problem.tooBig(n) }
            let to = fresh("")
            try FileManager.default.copyItem(at: u, to: to)
            return Picked(url: to, name: u.lastPathComponent, mime: UTType(filenameExtension: u.pathExtension)?.preferredMIMEType ?? "application/octet-stream")
        }
    }

    // The original name often holds the date, so neither keeps it. Drawing the picture again leaves its hidden data behind.
    private static func photo(_ i: UIImage) throws -> Picked {
        let flat = draw(i, i.size), to = fresh("jpg")
        guard let d = flat.jpegData(compressionQuality: 0.82) else { throw Problem.unreadable }
        try d.write(to: to)
        return Picked(url: to, name: "photo.jpg", mime: "image/jpeg", w: Int(flat.size.width), h: Int(flat.size.height), thumb: flat)
    }

    private static func draw(_ i: UIImage, _ size: CGSize) -> UIImage {
        let f = UIGraphicsImageRendererFormat()
        f.scale = 1; f.opaque = true
        let s = CGSize(width: Swift.max(1, size.width.rounded(.down)), height: Swift.max(1, size.height.rounded(.down)))
        return UIGraphicsImageRenderer(size: s, format: f).image { c in
            UIColor.white.setFill(); c.fill(CGRect(origin: .zero, size: s))
            i.draw(in: CGRect(origin: .zero, size: s))
        }
    }

    /// The right way up, and no larger than needed.
    private static func read(_ s: CGImageSource, _ side: Int) -> UIImage? {
        let o: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceThumbnailMaxPixelSize: side, kCGImageSourceShouldCacheImmediately: true]
        return CGImageSourceCreateThumbnailAtIndex(s, 0, o as CFDictionary).map { UIImage(cgImage: $0) }
    }
    /// A picture of ours, opened in memory only.
    static func load(_ n: FileNote, _ side: Int) async -> UIImage? {
        await Task.detached {
            guard let d = Transfers.open(Node.dir, n), let s = CGImageSourceCreateWithData(d as CFData, nil), let p = CGImageSourceCopyPropertiesAtIndex(s, 0, nil) as? [CFString: Any],
                  let w = p[kCGImagePropertyPixelWidth] as? Int, let h = p[kCGImagePropertyPixelHeight] as? Int, (1...30_000).contains(w), (1...30_000).contains(h), w * h <= 64_000_000 else { return nil }
            return read(s, side)
        }.value
    }
    /// The small picture inside a message. It came from someone else, so one that would unpack into something huge is refused.
    static func small(_ b64: String) -> UIImage? {
        guard let d = Data(base64Encoded: b64), let s = CGImageSourceCreateWithData(d as CFData, nil), let p = CGImageSourceCopyPropertiesAtIndex(s, 0, nil) as? [CFString: Any],
              let w = p[kCGImagePropertyPixelWidth] as? Int, let h = p[kCGImagePropertyPixelHeight] as? Int, (1...512).contains(w), (1...512).contains(h) else { return nil }
        return read(s, 512)
    }
    /// A picture small enough to travel inside the message.
    static func thumb(_ i: UIImage) -> String {
        for (side, q) in [(200.0, 0.6), (160, 0.5), (120, 0.4), (80, 0.3)] {
            let k = min(1, side / Swift.max(i.size.width, i.size.height))
            if let t = draw(i, CGSize(width: i.size.width * k, height: i.size.height * k)).jpegData(compressionQuality: q)?.base64EncodedString(), t.utf8.count <= 8192 { return t }
        }
        return ""
    }

    private static func film(_ u: URL, _ max: Int64) async throws -> Picked {
        let a = AVURLAsset(url: u)
        guard let t = try await a.loadTracks(withMediaType: .video).first else { throw Problem.unreadable }
        let (size, turn) = try await t.load(.naturalSize, .preferredTransform), seconds = try await a.load(.duration).seconds
        guard seconds.isFinite, seconds > 0 else { throw Problem.unreadable }
        let real = size.applying(turn), g = AVAssetImageGenerator(asset: a)
        g.appliesPreferredTrackTransform = true; g.maximumSize = CGSize(width: 800, height: 800)
        var p = Picked(url: u, name: "video.mp4", mime: "video/mp4", ms: Int(seconds * 1000), w: Int(abs(real.width)), h: Int(abs(real.height)), thumb: (try? await g.image(at: .zero).image).map { UIImage(cgImage: $0) })
        for preset in [AVAssetExportPreset1280x720, AVAssetExportPreset960x540, AVAssetExportPreset640x480, AVAssetExportPresetLowQuality] {
            guard let e = AVAssetExportSession(asset: a, presetName: preset) else { continue }
            e.outputFileType = .mp4
            let n = (try? await e.estimatedOutputFileLengthInBytes) ?? 0
            if n > 0, n < max * 92 / 100 { p.preset = preset; p.about = n; return p }
        }
        try? FileManager.default.removeItem(at: u)
        throw Problem.tooLong(p.ms)
    }

    /// Makes a video smaller. Where it was filmed is left out.
    static func shrink(_ p: Picked, to: URL, progress: @escaping (Double) -> Void) async -> Bool {
        defer { try? FileManager.default.removeItem(at: p.url) }
        guard let preset = p.preset else { return false }
        return await Film.shrink(p.url, to: to, preset: preset, progress: progress)
    }

    /// A readable copy under its real name, only while the person hands it to another app.
    static func named(_ n: FileNote) async -> URL? {
        await Task.detached {
            let dir = FileManager.default.temporaryDirectory.appending(path: "share/\(n.blob)", directoryHint: .isDirectory), to = dir.appending(path: n.name)
            try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            guard let d = Transfers.open(Node.dir, n), (try? d.write(to: to, options: [.atomic, .completeFileProtectionUnlessOpen])) != nil else { return nil }
            return to
        }.value
    }
    /// Copies made for sending and sharing do not outlive the session.
    static func clean() { for d in ["new", "share"] { try? FileManager.default.removeItem(at: FileManager.default.temporaryDirectory.appending(path: d)) } }
}

/// Plays a video from memory, so that it never lies readable on the phone.
final class MemoryFilm: NSObject, AVAssetResourceLoaderDelegate {
    private let data: Data, type: String
    let asset: AVURLAsset
    init(_ d: Data, _ mime: String) {
        data = d; type = (UTType(mimeType: mime) ?? .mpeg4Movie).identifier
        asset = AVURLAsset(url: URL(string: "lockdown-film://film")!)
        super.init()
        asset.resourceLoader.setDelegate(self, queue: DispatchQueue(label: "film"))
    }
    func resourceLoader(_ l: AVAssetResourceLoader, shouldWaitForLoadingOfRequestedResource r: AVAssetResourceLoadingRequest) -> Bool {
        if let i = r.contentInformationRequest { i.contentType = type; i.contentLength = Int64(data.count); i.isByteRangeAccessSupported = true }
        if let q = r.dataRequest {
            let from = Int(q.requestedOffset), to = q.requestsAllDataToEndOfResource ? data.count : min(data.count, from + q.requestedLength)
            guard from >= 0, from < to else { r.finishLoading(with: URLError(.badServerResponse)); return true }
            q.respond(with: data.subdata(in: data.startIndex + from..<data.startIndex + to))
        }
        r.finishLoading()
        return true
    }
}

/// The system's own sheet for handing a file to another app.
struct Share: UIViewControllerRepresentable {
    let url: URL
    func makeUIViewController(context: Context) -> UIActivityViewController { UIActivityViewController(activityItems: [url], applicationActivities: nil) }
    func updateUIViewController(_ c: UIActivityViewController, context: Context) {}
}

struct Camera: UIViewControllerRepresentable {
    let video: Bool
    let done: (Attachment?) -> Void
    static var exists: Bool { UIImagePickerController.isSourceTypeAvailable(.camera) }

    func makeUIViewController(context: Context) -> UIImagePickerController {
        let c = UIImagePickerController()
        c.sourceType = .camera
        c.mediaTypes = [video ? UTType.movie.identifier : UTType.image.identifier]
        c.videoQuality = .typeHigh
        c.delegate = context.coordinator
        return c
    }
    func updateUIViewController(_ c: UIImagePickerController, context: Context) {}
    func makeCoordinator() -> Delegate { Delegate(done) }

    final class Delegate: NSObject, UIImagePickerControllerDelegate, UINavigationControllerDelegate {
        let done: (Attachment?) -> Void
        init(_ d: @escaping (Attachment?) -> Void) { done = d }
        func imagePickerControllerDidCancel(_ picker: UIImagePickerController) { done(nil) }
        func imagePickerController(_ picker: UIImagePickerController, didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]) {
            if let u = info[.mediaURL] as? URL {
                // The system removes its own copy soon
                let to = Media.fresh("mov")
                done((try? FileManager.default.copyItem(at: u, to: to)) != nil ? .film(to) : nil)
            } else { done((info[.originalImage] as? UIImage).map(Attachment.photo)) }
        }
    }
}
