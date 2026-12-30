import CoreMedia
import Foundation
import VideoToolbox

/// Camera pictures to H.264 baseline, with the phone's own encoder. Use from one queue.
public final class VideoEncoder {
    public static let fps = 15
    private let out: (_ picture: Data, _ whole: Bool) -> Void
    private let lock = NSLock()
    private var session: VTCompressionSession?, width = 0, height = 0
    private var last = -1.0, setKbps = 0
    private var wantedKbps = 300, wantWhole = false

    /// - Parameter out: called on another thread.
    public init(_ out: @escaping (_ picture: Data, _ whole: Bool) -> Void) { self.out = out }
    deinit { close() }

    public var kbps: Int {
        get { lock.withLock { wantedKbps } }
        set { lock.withLock { wantedKbps = newValue } }
    }
    /// The next picture will decode by itself.
    public func whole() { lock.withLock { wantWhole = true } }

    public func encode(_ image: CVPixelBuffer, at time: CMTime) {
        let t = time.seconds
        // The camera gives more pictures than we send
        if last >= 0, t > last, t - last < 0.75 / Double(Self.fps) { return }
        last = t
        let w = CVPixelBufferGetWidth(image), h = CVPixelBufferGetHeight(image)
        if session == nil || w != width || h != height { open(w, h) }
        guard let session else { return }
        let (rate, key) = lock.withLock { let r = (wantedKbps, wantWhole); wantWhole = false; return r }
        if rate != setKbps { setRate(session, rate) }
        let options: CFDictionary? = key ? [kVTEncodeFrameOptionKey_ForceKeyFrame: true] as CFDictionary : nil
        let status = VTCompressionSessionEncodeFrame(session, imageBuffer: image, presentationTimeStamp: time, duration: .invalid, frameProperties: options, infoFlagsOut: nil) { [out] status, _, sample in
            guard status == noErr, let sample, let (picture, whole) = Self.annexB(sample) else { return }
            out(picture, whole)
        }
        // The system takes the encoder away in the background
        if status != noErr { close() }
    }

    public func close() {
        if let session { VTCompressionSessionInvalidate(session) }
        session = nil
    }

    private func open(_ w: Int, _ h: Int) {
        close()
        width = w; height = h; setKbps = 0
        var s: VTCompressionSession?
        guard VTCompressionSessionCreate(allocator: nil, width: Int32(w), height: Int32(h), codecType: kCMVideoCodecType_H264, encoderSpecification: nil, imageBufferAttributes: nil, compressedDataAllocator: nil, outputCallback: nil, refcon: nil, compressionSessionOut: &s) == noErr, let s else { return }
        func set(_ k: CFString, _ v: Any) { VTSessionSetProperty(s, key: k, value: v as CFTypeRef) }
        set(kVTCompressionPropertyKey_RealTime, true)
        set(kVTCompressionPropertyKey_ProfileLevel, kVTProfileLevel_H264_Baseline_AutoLevel)
        set(kVTCompressionPropertyKey_AllowFrameReordering, false)
        set(kVTCompressionPropertyKey_ExpectedFrameRate, Self.fps)
        set(kVTCompressionPropertyKey_MaxKeyFrameIntervalDuration, 10)
        session = s
    }

    private func setRate(_ s: VTCompressionSession, _ kbps: Int) {
        setKbps = kbps
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_AverageBitRate, value: kbps * 1000 as CFNumber)
        // No second may carry more than one and a half times the rate
        let most: [Int] = [kbps * 1000 / 8 * 3 / 2, 1]
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_DataRateLimits, value: most as CFArray)
    }

    /// The system measures each unit, and calls carry start codes. A whole picture also carries its settings.
    private static func annexB(_ sample: CMSampleBuffer) -> (Data, Bool)? {
        guard let block = CMSampleBufferGetDataBuffer(sample) else { return nil }
        let size = CMBlockBufferGetDataLength(block)
        guard size > 0 else { return nil }
        var raw = [UInt8](repeating: 0, count: size)
        guard CMBlockBufferCopyDataBytes(block, atOffset: 0, dataLength: size, destination: &raw) == noErr else { return nil }
        let notes = (CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: false) as? [[CFString: Any]])?.first
        let whole = !((notes?[kCMSampleAttachmentKey_NotSync] as? Bool) ?? false)
        var out = Data()
        if whole, let format = CMSampleBufferGetFormatDescription(sample) {
            for i in 0..<2 {
                var p: UnsafePointer<UInt8>?, n = 0
                guard CMVideoFormatDescriptionGetH264ParameterSetAtIndex(format, parameterSetIndex: i, parameterSetPointerOut: &p, parameterSetSizeOut: &n, parameterSetCountOut: nil, nalUnitHeaderLengthOut: nil) == noErr, let p else { return nil }
                out.append(H264.code); out.append(p, count: n)
            }
        }
        var i = 0
        while i + 4 <= size {
            let n = raw[i..<i + 4].reduce(0) { $0 << 8 | Int($1) }
            i += 4
            guard n > 0, i + n <= size else { return nil }
            out.append(H264.code); out.append(contentsOf: raw[i..<i + n])
            i += n
        }
        return (out, whole)
    }
}

/// Turns pictures that arrived into what the system can show.
public struct VideoReader {
    private var sps: Data?, pps: Data?, format: CMVideoFormatDescription?
    public init() {}
    public var size: CGSize? { format.map { let d = CMVideoFormatDescriptionGetDimensions($0); return CGSize(width: Int(d.width), height: Int(d.height)) } }

    /// Nil if it cannot be shown.
    public mutating func sample(_ picture: Data) -> CMSampleBuffer? {
        var body = Data()
        let before = [sps, pps]
        for u in H264.units(picture) {
            switch H264.type(u) {
            case 7: sps = u
            case 8: pps = u
            case 1...5: body.append(Bytes.u32(Int64(u.count))); body.append(u)
            default: break
            }
        }
        if before != [sps, pps] || format == nil { format = make() }
        guard let format, !body.isEmpty else { return nil }
        var block: CMBlockBuffer?
        let size = body.count
        guard CMBlockBufferCreateWithMemoryBlock(allocator: nil, memoryBlock: nil, blockLength: size, blockAllocator: nil, customBlockSource: nil, offsetToData: 0, dataLength: size, flags: 0, blockBufferOut: &block) == noErr, let block,
              body.withUnsafeBytes({ CMBlockBufferReplaceDataBytes(with: $0.baseAddress!, blockBuffer: block, offsetIntoDestination: 0, dataLength: size) }) == noErr else { return nil }
        var sample: CMSampleBuffer?, sizes = [size]
        guard CMSampleBufferCreateReady(allocator: nil, dataBuffer: block, formatDescription: format, sampleCount: 1, sampleTimingEntryCount: 0, sampleTimingArray: nil, sampleSizeEntryCount: 1, sampleSizeArray: &sizes, sampleBufferOut: &sample) == noErr, let sample else { return nil }
        // Live pictures have no timetable
        if let all = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: true), CFArrayGetCount(all) > 0 {
            let first = unsafeBitCast(CFArrayGetValueAtIndex(all, 0), to: CFMutableDictionary.self)
            CFDictionarySetValue(first, Unmanaged.passUnretained(kCMSampleAttachmentKey_DisplayImmediately).toOpaque(), Unmanaged.passUnretained(kCFBooleanTrue).toOpaque())
        }
        return sample
    }

    private func make() -> CMVideoFormatDescription? {
        guard let sps, let pps else { return nil }
        let a = [UInt8](sps), b = [UInt8](pps)
        var f: CMVideoFormatDescription?
        a.withUnsafeBufferPointer { x in
            b.withUnsafeBufferPointer { y in
                let sets = [x.baseAddress!, y.baseAddress!], sizes = [x.count, y.count]
                _ = CMVideoFormatDescriptionCreateFromH264ParameterSets(allocator: nil, parameterSetCount: 2, parameterSetPointers: sets, parameterSetSizes: sizes, nalUnitHeaderLength: 4, formatDescriptionOut: &f)
            }
        }
        return f
    }
}
