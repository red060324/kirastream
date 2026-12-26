package io.github.red060324.kirastream.desktop.macos

import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure local synthetic media generator for `[L2-MACOS]` playback, subtitle, format, and benchmark tests.
 * Zero external network calls and zero committed binary blobs.
 */
object SyntheticMediaFixtures {

    enum class VideoPattern {
        RGB_COLOR_BARS,
        SOLID_BLUE,
        SOLID_GREEN,
        MOVING_1080P_BAR,
    }

    /**
     * Generates a standards-compliant H.264 `.mp4` using macOS built-in `AVFoundation` (`AVAssetWriter`).
     */
    fun generateMp4(
        output: Path,
        width: Int,
        height: Int,
        frameCount: Int,
        fps: Int = 30,
        pattern: VideoPattern = VideoPattern.RGB_COLOR_BARS,
    ) {
        Files.createDirectories(output.parent)
        Files.deleteIfExists(output)
        val patternArg = when (pattern) {
            VideoPattern.RGB_COLOR_BARS -> "bars"
            VideoPattern.SOLID_BLUE -> "blue"
            VideoPattern.SOLID_GREEN -> "green"
            VideoPattern.MOVING_1080P_BAR -> "moving"
        }
        val script = Files.createTempFile("kira-gen-mp4-", ".swift")
        try {
            Files.writeString(
                script,
                """
                import AVFoundation
                import CoreVideo
                import Foundation

                let args = CommandLine.arguments
                let outUrl = URL(fileURLWithPath: args[1])
                let width = Int(args[2])!
                let height = Int(args[3])!
                let frameCount = Int(args[4])!
                let fps = Int32(args[5])!
                let mode = args[6]

                let writer = try AVAssetWriter(outputURL: outUrl, fileType: .mp4)
                let videoSettings: [String: Any] = [
                    AVVideoCodecKey: AVVideoCodecType.h264,
                    AVVideoWidthKey: width,
                    AVVideoHeightKey: height,
                    AVVideoCompressionPropertiesKey: [
                        AVVideoAverageBitRateKey: max(2_000_000, width * height * 4),
                        AVVideoProfileLevelKey: AVVideoProfileLevelH264HighAutoLevel,
                    ],
                ]
                let input = AVAssetWriterInput(mediaType: .video, outputSettings: videoSettings)
                input.expectsMediaDataInRealTime = false
                let adaptor = AVAssetWriterInputPixelBufferAdaptor(
                    assetWriterInput: input,
                    sourcePixelBufferAttributes: [
                        kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA,
                        kCVPixelBufferWidthKey as String: width,
                        kCVPixelBufferHeightKey as String: height,
                    ]
                )
                writer.add(input)
                writer.startWriting()
                writer.startSession(atSourceTime: .zero)

                let third = width / 3
                let twoThirds = (width * 2) / 3

                for idx in 0..<frameCount {
                    while !input.isReadyForMoreMediaData {
                        Thread.sleep(forTimeInterval: 0.002)
                    }
                    var pbOpt: CVPixelBuffer?
                    CVPixelBufferPoolCreatePixelBuffer(nil, adaptor.pixelBufferPool!, &pbOpt)
                    let pb = pbOpt!
                    CVPixelBufferLockBaseAddress(pb, [])
                    let base = CVPixelBufferGetBaseAddress(pb)!.assumingMemoryBound(to: UInt8.self)
                    let bpr = CVPixelBufferGetBytesPerRow(pb)
                    let barX = (idx * 16) % max(1, width - 64)
                    for y in 0..<height {
                        let row = base + y * bpr
                        if mode == "bars" {
                            for x in 0..<width {
                                let o = x * 4
                                if x < third {
                                    // Pure Red in BGRA -> B=0, G=0, R=255, A=255
                                    row[o] = 0; row[o + 1] = 0; row[o + 2] = 255; row[o + 3] = 255
                                } else if x < twoThirds {
                                    // Pure Green in BGRA
                                    row[o] = 0; row[o + 1] = 255; row[o + 2] = 0; row[o + 3] = 255
                                } else {
                                    // Pure Blue in BGRA
                                    row[o] = 255; row[o + 1] = 0; row[o + 2] = 0; row[o + 3] = 255
                                }
                            }
                        } else if mode == "blue" {
                            for x in 0..<width {
                                let o = x * 4
                                row[o] = 240; row[o + 1] = 40; row[o + 2] = 20; row[o + 3] = 255
                            }
                        } else if mode == "green" {
                            for x in 0..<width {
                                let o = x * 4
                                row[o] = 30; row[o + 1] = 235; row[o + 2] = 30; row[o + 3] = 255
                            }
                        } else {
                            // moving 1080p bar
                            for x in 0..<width {
                                let o = x * 4
                                if x >= barX && x < barX + 64 {
                                    row[o] = 255; row[o + 1] = 255; row[o + 2] = 255; row[o + 3] = 255
                                } else {
                                    row[o] = UInt8((x + idx * 3) & 0xFF)
                                    row[o + 1] = UInt8((y + idx * 2) & 0xFF)
                                    row[o + 2] = 180
                                    row[o + 3] = 255
                                }
                            }
                        }
                    }
                    CVPixelBufferUnlockBaseAddress(pb, [])
                    let pts = CMTime(value: CMTimeValue(idx), timescale: fps)
                    adaptor.append(pb, withPresentationTime: pts)
                }

                input.markAsFinished()
                let sem = DispatchSemaphore(value: 0)
                writer.finishWriting { sem.signal() }
                sem.wait()
                if writer.status != .completed {
                    fputs("AVAssetWriter failed: \(String(describing: writer.error))\n", stderr)
                    exit(1)
                }
                """.trimIndent(),
            )
            val proc = ProcessBuilder(
                "swift",
                script.toAbsolutePath().toString(),
                output.toAbsolutePath().toString(),
                width.toString(),
                height.toString(),
                frameCount.toString(),
                fps.toString(),
                patternArg,
            ).redirectErrorStream(true).start()
            val out = proc.inputStream.bufferedReader().readText()
            val exit = proc.waitFor()
            check(exit == 0) { "Failed to synthesize MP4 (exit=$exit): $out" }
        } finally {
            Files.deleteIfExists(script)
        }
    }

    /**
     * Generates a valid Matroska (`.mkv`) container with:
     * - Track 1: `V_MJPEG` colored video frames
     * - Track 2: `S_TEXT/ASS` embedded soft subtitle track (decoded & composited by libmpv + libass)
     */
    fun generateMkvWithAssSubtitle(
        output: Path,
        width: Int = 640,
        height: Int = 360,
        frameCount: Int = 24,
        fps: Int = 12,
    ) {
        Files.createDirectories(output.parent)
        val jpegFrame = run {
            val img = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
            val g = img.createGraphics()
            g.color = Color(220, 40, 40)
            g.fillRect(0, 0, width / 2, height)
            g.color = Color(40, 40, 220)
            g.fillRect(width / 2, 0, width - width / 2, height)
            g.dispose()
            val baos = ByteArrayOutputStream()
            ImageIO.write(img, "jpg", baos)
            baos.toByteArray()
        }

        val assHeader = """
            [Script Info]
            ScriptType: v4.00+
            PlayResX: $width
            PlayResY: $height

            [V4+ Styles]
            Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
            Style: Default,Helvetica,28,&H00FFFFFF,&H000000FF,&H00000000,&H64000000,0,0,0,0,100,100,0,0,1,2,0,2,10,10,16,1

            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val assDialogue = "0,0,Default,,0,0,0,,KiraStream ASS Subtitle".toByteArray(Charsets.UTF_8)

        val ebmlHeader = ebmlElement(
            0x1A45DFA3,
            ebmlUint(0x4286, 1) +
                ebmlUint(0x42F7, 1) +
                ebmlUint(0x42F2, 4) +
                ebmlUint(0x42F3, 8) +
                ebmlString(0x4282, "matroska") +
                ebmlUint(0x4287, 4) +
                ebmlUint(0x4285, 2),
        )

        val durationMs = (frameCount * 1000L / fps).toDouble()
        val info = ebmlElement(
            0x1549A966,
            ebmlUint(0x2AD7B1, 1_000_000L) + // TimestampScale = 1ms
                ebmlFloat64(0x4489, durationMs) +
                ebmlString(0x4D80, "KiraSyntheticMuxer"),
        )

        val videoTrack = ebmlElement(
            0xAE,
            ebmlUint(0xD7, 1) + // TrackNumber = 1
                ebmlUint(0x73C5, 101) + // TrackUID
                ebmlUint(0x83, 1) + // TrackType = video
                ebmlString(0x86, "V_MJPEG") +
                ebmlElement(
                    0xE0,
                    ebmlUint(0xB0, width.toLong()) + ebmlUint(0xBA, height.toLong()),
                ),
        )
        val assTrack = ebmlElement(
            0xAE,
            ebmlUint(0xD7, 2) + // TrackNumber = 2
                ebmlUint(0x73C5, 202) + // TrackUID
                ebmlUint(0x83, 0x11) + // TrackType = subtitle
                ebmlString(0x86, "S_TEXT/ASS") +
                ebmlBinary(0x63A2, assHeader), // CodecPrivate
        )
        val tracks = ebmlElement(0x1654AE6B, videoTrack + assTrack)

        val clusterBody = ByteArrayOutputStream()
        clusterBody.write(ebmlUint(0xE7, 0L)) // Cluster Timestamp = 0

        // Subtitle BlockGroup at t=0, duration=durationMs
        val subBlock = mkvBlockPayload(trackNum = 2, relTs = 0, flags = 0x00, data = assDialogue)
        val subGroup = ebmlElement(
            0xA0,
            ebmlBinary(0xA1, subBlock) + ebmlUint(0x9B, durationMs.toLong()),
        )
        clusterBody.write(subGroup)

        val frameIntervalMs = (1000 / fps)
        for (i in 0 until frameCount) {
            val sb = mkvBlockPayload(trackNum = 1, relTs = i * frameIntervalMs, flags = 0x80, data = jpegFrame)
            clusterBody.write(ebmlBinary(0xA3, sb)) // SimpleBlock
        }

        val cluster = ebmlElement(0x1F43B675, clusterBody.toByteArray())
        val segment = ebmlElement(0x18538067, info + tracks + cluster)

        val out = ByteArrayOutputStream()
        out.write(ebmlHeader)
        out.write(segment)
        Files.write(output, out.toByteArray())
    }

    /**
     * Generates a valid 44.1kHz 16-bit mono PCM `.wav` sine wave.
     */
    fun generateWav(output: Path, durationSec: Double = 2.0, freqHz: Double = 440.0) {
        Files.createDirectories(output.parent)
        val sampleRate = 44100
        val numSamples = (sampleRate * durationSec).roundToInt()
        val dataBytes = numSamples * 2
        val buf = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(Charsets.US_ASCII))
        buf.putInt(36 + dataBytes)
        buf.put("WAVE".toByteArray(Charsets.US_ASCII))
        buf.put("fmt ".toByteArray(Charsets.US_ASCII))
        buf.putInt(16)
        buf.putShort(1) // PCM
        buf.putShort(1) // mono
        buf.putInt(sampleRate)
        buf.putInt(sampleRate * 2)
        buf.putShort(2)
        buf.putShort(16)
        buf.put("data".toByteArray(Charsets.US_ASCII))
        buf.putInt(dataBytes)
        for (i in 0 until numSamples) {
            val sample = (sin(2.0 * PI * freqHz * i / sampleRate) * 16000.0).roundToInt().toShort()
            buf.putShort(sample)
        }
        Files.write(output, buf.array())
    }

    /**
     * Generates a standards-compliant Ogg-FLAC (`.ogg`) audio file decoded natively by libmpv/FFmpeg.
     */
    fun generateOggFlac(output: Path, durationSec: Double = 2.0, freqHz: Double = 523.25) {
        Files.createDirectories(output.parent)
        val sampleRate = 44100
        val blockSize = 1152 // standard FLAC frame size code 0x03
        val totalFrames = ((sampleRate * durationSec) / blockSize).roundToInt().coerceAtLeast(10)
        val totalSamples = totalFrames.toLong() * blockSize.toLong()
        val serial = 0x4B495241 // "KIRA"

        val streamInfo = ByteArray(34)
        // min/max block size (16-bit big endian)
        streamInfo[0] = (blockSize ushr 8).toByte()
        streamInfo[1] = (blockSize and 0xFF).toByte()
        streamInfo[2] = (blockSize ushr 8).toByte()
        streamInfo[3] = (blockSize and 0xFF).toByte()
        // min/max frame size = 0 (unknown)
        // 20-bit sampleRate (44100) | 3-bit (channels-1=0) | 5-bit (bps-1=15) | 36-bit totalSamples
        val sr = sampleRate.toLong()
        val packed = (sr shl 44) or (0L shl 41) or (15L shl 36) or (totalSamples and 0xFFFFFFFFFL)
        for (i in 0 until 8) {
            streamInfo[10 + i] = ((packed ushr (56 - i * 8)) and 0xFF).toByte()
        }
        // bytes 18..33 MD5 left zero (permitted by FLAC spec = unset)

        // Ogg-FLAC BOS packet: 0x7F "FLAC" 0x01 0x00 0x00 0x01 "fLaC" + STREAMINFO metadata block (last=0)
        val bosPacket = ByteArrayOutputStream().apply {
            write(0x7F)
            write("FLAC".toByteArray(Charsets.US_ASCII))
            write(byteArrayOf(0x01, 0x00, 0x00, 0x01))
            write("fLaC".toByteArray(Charsets.US_ASCII))
            write(byteArrayOf(0x00, 0x00, 0x00, 34)) // metadata type 0 (STREAMINFO), not last, len 34
            write(streamInfo)
        }.toByteArray()

        // Vorbis comment metadata block (last=1, type=4)
        val vendor = "KiraStream".toByteArray(Charsets.UTF_8)
        val vcBody = ByteBuffer.allocate(4 + vendor.size + 4).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(vendor.size)
            put(vendor)
            putInt(0)
        }.array()
        val vcPacket = ByteArrayOutputStream().apply {
            write(0x84) // isLast=1, type=4 (VORBIS_COMMENT)
            write((vcBody.size ushr 16) and 0xFF)
            write((vcBody.size ushr 8) and 0xFF)
            write(vcBody.size and 0xFF)
            write(vcBody)
        }.toByteArray()

        val out = ByteArrayOutputStream()
        var pageSeq = 0
        out.write(buildOggPage(headerType = 0x02, granule = 0L, serial = serial, seq = pageSeq++, payload = bosPacket))
        out.write(buildOggPage(headerType = 0x00, granule = 0L, serial = serial, seq = pageSeq++, payload = vcPacket))

        for (frameIdx in 0 until totalFrames) {
            val flacFrame = encodeFlacVerbatimFrame(frameIdx, blockSize, sampleRate, freqHz)
            val isLast = frameIdx == totalFrames - 1
            val granule = (frameIdx + 1L) * blockSize.toLong()
            out.write(
                buildOggPage(
                    headerType = if (isLast) 0x04 else 0x00,
                    granule = granule,
                    serial = serial,
                    seq = pageSeq++,
                    payload = flacFrame,
                ),
            )
        }
        Files.write(output, out.toByteArray())
    }

    private fun encodeFlacVerbatimFrame(frameIdx: Int, blockSize: Int, sampleRate: Int, freqHz: Double): ByteArray {
        val frame = ByteArrayOutputStream(blockSize * 2 + 16)
        // Sync code 0xFFF8 (fixed blocksize)
        frame.write(0xFF)
        frame.write(0xF8)
        // Blocksize code 0x03 (1152) | Sample rate code 0x09 (44.1kHz)
        frame.write(0x39)
        // Channel assignment 0x0 (1ch mono) | Sample size code 0x4 (16-bit) | reserved 0 -> 0x08
        frame.write(0x08)
        // UTF-8 coded frame number
        writeFlacUtf8Number(frame, frameIdx.toLong())
        // Header CRC-8
        val headerBytes = frame.toByteArray()
        frame.write(flacCrc8(headerBytes))

        // Subframe header: zero-bit=0, type=000001 (VERBATIM), wasted-bits=0 -> 0x02
        frame.write(0x02)
        val baseSample = frameIdx.toLong() * blockSize.toLong()
        for (i in 0 until blockSize) {
            val s = (sin(2.0 * PI * freqHz * (baseSample + i) / sampleRate) * 14000.0).roundToInt()
            frame.write((s ushr 8) and 0xFF)
            frame.write(s and 0xFF)
        }
        // Frame CRC-16
        val bodyBytes = frame.toByteArray()
        val crc16 = flacCrc16(bodyBytes)
        frame.write((crc16 ushr 8) and 0xFF)
        frame.write(crc16 and 0xFF)
        return frame.toByteArray()
    }

    private fun writeFlacUtf8Number(out: ByteArrayOutputStream, value: Long) {
        when {
            value < 0x80L -> out.write(value.toInt())
            value < 0x800L -> {
                out.write((0xC0 or (value ushr 6).toInt()))
                out.write((0x80 or (value and 0x3F).toInt()))
            }
            else -> {
                out.write((0xE0 or (value ushr 12).toInt()))
                out.write((0x80 or ((value ushr 6) and 0x3F).toInt()))
                out.write((0x80 or (value and 0x3F).toInt()))
            }
        }
    }

    private fun flacCrc8(data: ByteArray): Int {
        var crc = 0
        for (b in data) {
            crc = crc xor (b.toInt() and 0xFF)
            repeat(8) {
                crc = if ((crc and 0x80) != 0) ((crc shl 1) xor 0x07) and 0xFF else (crc shl 1) and 0xFF
            }
        }
        return crc
    }

    private fun flacCrc16(data: ByteArray): Int {
        var crc = 0
        for (b in data) {
            crc = crc xor ((b.toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if ((crc and 0x8000) != 0) ((crc shl 1) xor 0x8005) and 0xFFFF else (crc shl 1) and 0xFFFF
            }
        }
        return crc
    }

    private fun buildOggPage(
        headerType: Int,
        granule: Long,
        serial: Int,
        seq: Int,
        payload: ByteArray,
    ): ByteArray {
        val segs = mutableListOf<Int>()
        var rem = payload.size
        while (rem >= 255) {
            segs += 255
            rem -= 255
        }
        segs += rem

        val totalSize = 27 + segs.size + payload.size
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("OggS".toByteArray(Charsets.US_ASCII))
        buf.put(0.toByte()) // version
        buf.put(headerType.toByte())
        buf.putLong(granule)
        buf.putInt(serial)
        buf.putInt(seq)
        buf.putInt(0) // CRC placeholder
        buf.put(segs.size.toByte())
        for (s in segs) buf.put(s.toByte())
        buf.put(payload)

        val arr = buf.array()
        val crc = oggCrc32(arr)
        arr[22] = (crc and 0xFF).toByte()
        arr[23] = ((crc ushr 8) and 0xFF).toByte()
        arr[24] = ((crc ushr 16) and 0xFF).toByte()
        arr[25] = ((crc ushr 24) and 0xFF).toByte()
        return arr
    }

    private fun oggCrc32(data: ByteArray): Int {
        var crc = 0
        for (b in data) {
            crc = crc xor ((b.toInt() and 0xFF) shl 24)
            repeat(8) {
                crc = if ((crc and 0x80000000.toInt()) != 0) (crc shl 1) xor 0x04C11DB7 else (crc shl 1)
            }
        }
        return crc
    }

    // ---- Minimal EBML / Matroska encoding helpers ----

    private fun mkvBlockPayload(trackNum: Int, relTs: Int, flags: Int, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(data.size + 8)
        out.write(0x80 or trackNum) // VINT track number (1..126)
        out.write((relTs ushr 8) and 0xFF)
        out.write(relTs and 0xFF)
        out.write(flags and 0xFF)
        out.write(data)
        return out.toByteArray()
    }

    private fun ebmlElement(id: Int, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(payload.size + 12)
        writeEbmlId(out, id)
        writeEbmlSize(out, payload.size.toLong())
        out.write(payload)
        return out.toByteArray()
    }

    private fun ebmlUint(id: Int, value: Long): ByteArray {
        val bytes = when {
            value <= 0xFFL -> byteArrayOf(value.toByte())
            value <= 0xFFFFL -> byteArrayOf((value ushr 8).toByte(), value.toByte())
            value <= 0xFFFFFFL -> byteArrayOf((value ushr 16).toByte(), (value ushr 8).toByte(), value.toByte())
            else -> byteArrayOf(
                (value ushr 24).toByte(),
                (value ushr 16).toByte(),
                (value ushr 8).toByte(),
                value.toByte(),
            )
        }
        return ebmlElement(id, bytes)
    }

    private fun ebmlFloat64(id: Int, value: Double): ByteArray {
        val baos = ByteArrayOutputStream(8)
        DataOutputStream(baos).writeDouble(value)
        return ebmlElement(id, baos.toByteArray())
    }

    private fun ebmlString(id: Int, s: String): ByteArray = ebmlElement(id, s.toByteArray(Charsets.UTF_8))

    private fun ebmlBinary(id: Int, bytes: ByteArray): ByteArray = ebmlElement(id, bytes)

    private fun writeEbmlId(out: ByteArrayOutputStream, id: Int) {
        when {
            id <= 0xFF -> out.write(id)
            id <= 0xFFFF -> {
                out.write((id ushr 8) and 0xFF)
                out.write(id and 0xFF)
            }
            id <= 0xFFFFFF -> {
                out.write((id ushr 16) and 0xFF)
                out.write((id ushr 8) and 0xFF)
                out.write(id and 0xFF)
            }
            else -> {
                out.write((id ushr 24) and 0xFF)
                out.write((id ushr 16) and 0xFF)
                out.write((id ushr 8) and 0xFF)
                out.write(id and 0xFF)
            }
        }
    }

    private fun writeEbmlSize(out: ByteArrayOutputStream, size: Long) {
        // Use 4-byte EBML VINT size (supports up to 268 MB)
        val v = size or 0x10000000L
        out.write(((v ushr 24) and 0xFF).toInt())
        out.write(((v ushr 16) and 0xFF).toInt())
        out.write(((v ushr 8) and 0xFF).toInt())
        out.write((v and 0xFF).toInt())
    }
}
