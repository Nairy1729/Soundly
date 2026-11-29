package com.soundly.audiostickers

import android.media.*
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import java.io.*
import java.nio.ByteOrder
import kotlin.math.*

data class Pcm(val file: File, val rate: Int, val channels: Int, val frames: Long) {
    val duration get() = frames * 1000 / rate
}
data class Edit(val start: Long, val end: Long, val gain: Float = 1f,
                val fadeIn: Boolean = false, val fadeOut: Boolean = false,
                val silence: Boolean = false, val normalize: Boolean = false)
object AudioEngine {
    const val maxBytes = 512L * 1024 * 1024

    suspend fun decode(source: File, raw: File): Pcm {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        try {
            extractor.setDataSource(source.path)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("No audio track. Choose a video or sound with playable audio.")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            decoder = codec
            codec.configure(format, null, null, 0)
            codec.start()
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var written = 0L
            var idle = 0
            val ordered = ByteOrder.LITTLE_ENDIAN
            raw.outputStream().buffered().use { out ->
                while (!outputDone) {
                    coroutineContext.ensureActive()
                    if (!inputDone) {
                        val i = codec.dequeueInputBuffer(5000)
                        if (i >= 0) {
                            val buffer = codec.getInputBuffer(i)!!
                            buffer.clear()
                            val size = extractor.readSampleData(buffer, 0)
                            inputDone = size < 0
                            codec.queueInputBuffer(i, 0, size.coerceAtLeast(0),
                                if (inputDone) 0 else extractor.sampleTime,
                                if (inputDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                            if (!inputDone) extractor.advance()
                        }
                    }
                    when (val i = codec.dequeueOutputBuffer(info, 5000)) {
                        MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val f = codec.outputFormat
                            rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            require(channels in 1..2) { "Choose mono or stereo audio." }
                            require(!f.containsKey(MediaFormat.KEY_PCM_ENCODING) ||
                                f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_16BIT) {
                                "This decoder returned an unsupported sample format."
                            }
                        }
                        MediaCodec.INFO_TRY_AGAIN_LATER -> check(++idle < 2000) { "Audio decoder timed out." }
                        else -> if (i >= 0) {
                            idle = 0
                            val data = codec.getOutputBuffer(i)!!.order(ordered)
                            data.position(info.offset)
                            data.limit(info.offset + info.size)
                            val chunk = ByteArray(info.size)
                            data.get(chunk)
                            written += chunk.size
                            check(written <= maxBytes && raw.usableSpace > 8 * 1024 * 1024) {
                                "Audio is too large or storage is low. Choose a shorter file."
                            }
                            out.write(chunk)
                            outputDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            codec.releaseOutputBuffer(i, false)
                        }
                    }
                }
            }
            require(channels in 1..2 && rate > 0 && written >= channels * 2) { "Audio is empty or unsupported." }
            return Pcm(raw, rate, channels, written / (channels * 2))
        } finally {
            decoder?.release()
            extractor.release()
        }
    }

    suspend fun waveform(pcm: Pcm, first: Long = 0, last: Long = pcm.frames, bins: Int = 72): List<Float> {
        val peaks = FloatArray(bins)
        walk(pcm, first, last) { frame, samples ->
            val index = (((frame - first) * bins) / (last - first)).toInt()
            peaks[index] = max(peaks[index], samples.maxOf { abs(it.toInt()) } / 32768f)
        }
        return peaks.toList()
    }

    private suspend fun walk(pcm: Pcm, first: Long, last: Long, block: (Long, ShortArray) -> Unit) {
        FileInputStream(pcm.file).use { input ->
            input.channel.position(first * pcm.channels * 2)
            val stream = BufferedInputStream(input)
            val values = ShortArray(pcm.channels)
            for (frame in first until last) {
                if (frame % 4096 == 0L) coroutineContext.ensureActive()
                for (channel in values.indices) {
                    val lo = stream.read()
                    val hi = stream.read()
                    check(hi >= 0 && lo >= 0) { "PCM file is incomplete." }
                    values[channel] = (lo or (hi shl 8)).toShort()
                }
                block(frame, values)
            }
        }
    }

    suspend fun remuxCompatibleAac(source: File, destination: File, bitrate: Int): Boolean {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(source.path)
            val index = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return false
            val format = extractor.getTrackFormat(index)
            if (format.getString(MediaFormat.KEY_MIME) != MediaFormat.MIMETYPE_AUDIO_AAC ||
                format.getInteger(MediaFormat.KEY_AAC_PROFILE, 0) != MediaCodecInfo.CodecProfileLevel.AACObjectLC ||
                format.getInteger(MediaFormat.KEY_BIT_RATE, 0) !in (bitrate * 9 / 10)..(bitrate * 11 / 10) ||
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE) !in listOf(44100, 48000)) return false
            extractor.selectTrack(index)
            val muxer = MediaMuxer(destination.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val track = muxer.addTrack(format)
                muxer.start()
                val data = java.nio.ByteBuffer.allocateDirect(256 * 1024)
                val info = MediaCodec.BufferInfo()
                val first = extractor.sampleTime
                var last = -1L
                while (true) {
                    coroutineContext.ensureActive()
                    data.clear()
                    if (extractor.sampleSize > data.capacity()) return false
                    val count = extractor.readSampleData(data, 0)
                    if (count < 0) break
                    val time = extractor.sampleTime - first
                    if (time <= last || extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED != 0) return false
                    info.set(0, count, time, 0)
                    muxer.writeSampleData(track, data, info)
                    last = time
                    extractor.advance()
                }
                if (last < 0) return false
                muxer.stop()
                return true
            } finally { muxer.release() }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        } finally { extractor.release() }
    }

    suspend fun encode(pcm: Pcm, destination: File, edit: Edit, bitrate: Int = 128000,
                       progress: (Float) -> Unit = {}): List<Float> {
        require(validTrim(edit.start, edit.end, pcm.duration)) { "Select a valid audio range." }
        var first = edit.start * pcm.rate / 1000
        var last = if (edit.end == pcm.duration) pcm.frames else edit.end * pcm.rate / 1000
        var peak = 0
        if (edit.silence || edit.normalize) {
            var audibleStart = -1L
            var audibleEnd = -1L
            walk(pcm, first, last) { frame, samples ->
                val amplitude = samples.maxOf { abs(it.toInt()) }
                peak = max(peak, amplitude)
                if (amplitude > 350) {
                    if (audibleStart < 0) audibleStart = frame
                    audibleEnd = frame + 1
                }
            }
            if (edit.silence) {
                require(audibleStart >= 0) { "The selected segment is silent." }
                first = audibleStart
                last = audibleEnd
            }
        }
        val levels = FloatArray(72)
        val mime = MediaFormat.MIMETYPE_AUDIO_AAC
        val codec = MediaCodec.createEncoderByType(mime)
        try {
            val format = MediaFormat.createAudioFormat(mime, pcm.rate, pcm.channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val muxer = MediaMuxer(destination.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                var track = -1
                var position = first
                var inputDone = false
                var outputDone = false
                var idle = 0
                val info = MediaCodec.BufferInfo()
                val length = last - first
                val fadeFrames = min(length / 2, pcm.rate / 4L).coerceAtLeast(1)
                val gain = edit.gain * if (edit.normalize && peak > 0) 29204f / peak else 1f
                FileInputStream(pcm.file).use { input ->
                    input.channel.position(first * pcm.channels * 2)
                    val stream = BufferedInputStream(input)
                    while (!outputDone) {
                        coroutineContext.ensureActive()
                        if (!inputDone) {
                            val i = codec.dequeueInputBuffer(5000)
                            if (i >= 0) {
                                val buffer = codec.getInputBuffer(i)!!.apply {
                                    clear()
                                    order(ByteOrder.LITTLE_ENDIAN)
                                }
                                val stamp = (position - first) * 1000000 / pcm.rate
                                while (position < last && buffer.remaining() >= pcm.channels * 2) {
                                    var factor = gain
                                    if (edit.fadeIn) factor *= ((position - first).toFloat() / fadeFrames).coerceAtMost(1f)
                                    if (edit.fadeOut) factor *= ((last - position - 1).toFloat() / fadeFrames).coerceAtMost(1f)
                                    val bin = ((position - first) * levels.size / length).toInt()
                                    repeat(pcm.channels) {
                                        val lo = stream.read()
                                        val hi = stream.read()
                                        check(hi >= 0 && lo >= 0) { "PCM file is incomplete." }
                                        val original = (lo or (hi shl 8)).toShort().toInt()
                                        val adjusted = (original * factor).roundToInt().coerceIn(-32768, 32767)
                                        levels[bin] = max(levels[bin], abs(adjusted) / 32768f)
                                        buffer.putShort(adjusted.toShort())
                                    }
                                    position++
                                }
                                inputDone = position == last
                                codec.queueInputBuffer(i, 0, buffer.position(), stamp,
                                    if (inputDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                                progress((position - first).toFloat() / length)
                            }
                        }
                        when (val i = codec.dequeueOutputBuffer(info, 5000)) {
                            MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                track = muxer.addTrack(codec.outputFormat)
                                muxer.start()
                            }
                            MediaCodec.INFO_TRY_AGAIN_LATER -> check(++idle < 2000) { "AAC encoder timed out." }
                            else -> if (i >= 0) {
                                idle = 0
                                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                    check(track >= 0) { "AAC encoder returned no track." }
                                    val buffer = codec.getOutputBuffer(i)!!
                                    buffer.position(info.offset)
                                    buffer.limit(info.offset + info.size)
                                    muxer.writeSampleData(track, buffer, info)
                                }
                                outputDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                                codec.releaseOutputBuffer(i, false)
                            }
                        }
                    }
                }
                muxer.stop()
            } finally {
                muxer.release()
            }
        } finally {
            codec.release()
        }
        require(destination.length() > 0) { "AAC encoding produced an empty file." }
        return levels.toList()
    }
}

