import AVFAudio
import Foundation

/// A recorded voice message: Opus packets one after another, each preceded by its size in two bytes.
public enum VoiceClip {
    public static let maxMs = 30_000
    /// The protocol's limit.
    public static let maxBytes = 65_536

    public static func pack(_ packets: [Data]) -> Data { packets.reduce(into: Data()) { $0.append(Bytes.u16($1.count)); $0.append($1) } }

    /// Nil if damaged.
    static func unpack(_ b: Data) -> [Data]? {
        let u = [UInt8](b)
        var all: [Data] = [], i = 0
        while i < u.count {
            guard i + 2 <= u.count else { return nil }
            let n = Int(u[i]) << 8 | Int(u[i + 1])
            i += 2
            guard n > 0, i + n <= u.count else { return nil }
            all.append(Data(u[i..<i + n])); i += n
        }
        return all.isEmpty ? nil : all
    }

    /// The sound as a WAV file, for the system's player. Nil if nothing in it can be played.
    public static func wav(_ clip: Data) -> Data? {
        guard let packets = unpack(clip), let d = OpusDecoder() else { return nil }
        // A row of tiny packets must not unpack into hours
        var pcm = Data()
        for p in packets.prefix(2 * maxMs / 20) { pcm += d.decode(p) }
        return pcm.isEmpty ? nil : wave(pcm, rate: Int(OpusFormat.rate))
    }

    /// Puts the head of a WAV file before plain samples of one channel and 16 bits.
    public static func wave(_ pcm: Data, rate: Int) -> Data {
        var h = Data()
        func word(_ t: String) { h.append(t.data) }
        func number(_ v: Int, _ n: Int) { for i in 0..<n { h.append(UInt8(truncatingIfNeeded: v >> (8 * i))) } }
        word("RIFF"); number(36 + pcm.count, 4); word("WAVEfmt "); number(16, 4)
        // Plain samples, one channel, 16 bits
        number(1, 2); number(1, 2); number(rate, 4); number(rate * 2, 4); number(2, 2); number(16, 2)
        word("data"); number(pcm.count, 4)
        h.append(pcm)
        return h
    }
}

public enum OpusFormat {
    public static let rate = 48_000.0
    /// 20 ms
    public static let frame = 960
    /// Mono, 16 bits.
    public static let pcm = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: rate, channels: 1, interleaved: true)!
    static let opus: AVAudioFormat? = {
        var d = AudioStreamBasicDescription(mSampleRate: rate, mFormatID: kAudioFormatOpus, mFormatFlags: 0, mBytesPerPacket: 0, mFramesPerPacket: UInt32(frame), mBytesPerFrame: 0, mChannelsPerFrame: 1, mBitsPerChannel: 0, mReserved: 0)
        return AVAudioFormat(streamDescription: &d)
    }()
}

/// The system's own Opus encoder.
public final class OpusEncoder {
    private let c: AVAudioConverter
    public init?(bitrate: Int = 16_000) {
        guard let o = OpusFormat.opus, let c = AVAudioConverter(from: OpusFormat.pcm, to: o) else { return nil }
        c.bitRate = bitrate
        self.c = c
    }

    /// - Parameter samples: any number of samples. Packets come out as they fill.
    public func encode(_ samples: [Int16]) -> [Data] {
        guard !samples.isEmpty, let b = AVAudioPCMBuffer(pcmFormat: OpusFormat.pcm, frameCapacity: AVAudioFrameCount(samples.count)) else { return [] }
        b.frameLength = b.frameCapacity
        samples.withUnsafeBufferPointer { b.int16ChannelData![0].update(from: $0.baseAddress!, count: samples.count) }
        var given = false, all: [Data] = []
        while true {
            let out = AVAudioCompressedBuffer(format: c.outputFormat, packetCapacity: 8, maximumPacketSize: max(c.maximumOutputPacketSize, 1500))
            var error: NSError?
            let s = c.convert(to: out, error: &error) { _, status in
                if given { status.pointee = .noDataNow; return nil }
                given = true; status.pointee = .haveData
                return b
            }
            if let d = out.packetDescriptions, out.packetCount > 0 {
                for i in 0..<Int(out.packetCount) { all.append(Data(bytes: out.data + Int(d[i].mStartOffset), count: Int(d[i].mDataByteSize))) }
            }
            if s != .haveData || out.packetCount == 0 { return all }
        }
    }
}

/// The system's own Opus decoder.
public final class OpusDecoder {
    private let c: AVAudioConverter
    public init?() {
        guard let o = OpusFormat.opus, let c = AVAudioConverter(from: o, to: OpusFormat.pcm) else { return nil }
        self.c = c
    }

    /// Samples of 16 bits in little-endian order. Empty for a damaged packet.
    public func decode(_ packet: Data) -> Data {
        guard packet.count <= 4000 else { return Data() }
        return OpusPacket.split(packet).reduce(into: Data()) { $0.append(one($1)) }
    }

    private func one(_ packet: Data) -> Data {
        guard !packet.isEmpty, let out = AVAudioPCMBuffer(pcmFormat: OpusFormat.pcm, frameCapacity: AVAudioFrameCount(OpusFormat.frame * 6)) else { return Data() }
        let b = AVAudioCompressedBuffer(format: c.inputFormat, packetCapacity: 1, maximumPacketSize: packet.count)
        packet.withUnsafeBytes { b.data.copyMemory(from: $0.baseAddress!, byteCount: packet.count) }
        b.byteLength = UInt32(packet.count); b.packetCount = 1
        b.packetDescriptions?[0] = AudioStreamPacketDescription(mStartOffset: 0, mVariableFramesInPacket: 0, mDataByteSize: UInt32(packet.count))
        var given = false, error: NSError?
        c.convert(to: out, error: &error) { _, status in
            if given { status.pointee = .noDataNow; return nil }
            given = true; status.pointee = .haveData
            return b
        }
        guard error == nil, out.frameLength > 0 else { return Data() }
        return Data(bytes: out.int16ChannelData![0], count: Int(out.frameLength) * 2)
    }
}
