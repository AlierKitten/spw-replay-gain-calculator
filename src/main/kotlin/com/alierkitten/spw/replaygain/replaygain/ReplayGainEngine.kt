package com.alierkitten.spw.replaygain.replaygain

import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.javacv.FFmpegFrameFilter
import org.bytedeco.javacv.FFmpegFrameGrabber
import org.bytedeco.javacv.Frame
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * Measures integrated loudness (LUFS) and true peak.
 *
 * By default decoding and the `ebur128` filter run in-process using the FFmpeg
 * native libraries bundled in the plugin. When an explicit external executable
 * is supplied (from the `ffmpegPath` config), it is used instead and the CLI
 * output is parsed. No PATH/FFMPEG_PATH auto-detection is performed.
 */
class ReplayGainEngine(
    private val externalExecutable: String? = null
) {

    /** True when the selected backend can be used. */
    fun isAvailable(): Boolean {
        if (externalExecutable != null) return true
        return runCatching { FFmpegFrameGrabber.tryLoad() }.isSuccess
    }

    fun measure(path: String, referenceLoudness: Double): ReplayGainResult {
        ensureNotInterrupted()
        val file = File(path)
        require(file.isFile) { "File not found: $path" }

        val measurement = if (externalExecutable != null) {
            measureWithExternal(file)
        } else {
            measureWithBundled(file)
        }

        return ReplayGainResult(
            integratedLoudness = round2(measurement.integrated),
            truePeakDb = round2(measurement.peakDb),
            trackGainDb = round2(referenceLoudness - measurement.integrated),
            trackPeakLinear = round6(Math.pow(10.0, measurement.peakDb / 20.0)),
            referenceLoudness = referenceLoudness
        )
    }

    /** In-process measurement via the bundled FFmpeg native libraries. */
    private fun measureWithBundled(file: File): Measurement {
        val grabber = FFmpegFrameGrabber(file)
        val filter = FFmpegFrameFilter(FILTER_GRAPH, TARGET_CHANNELS)
        var integrated: Double? = null
        var truePeakLinear: Double? = null
        val deadline = System.nanoTime() + TIMEOUT_NANOS

        try {
            // Resample to a fixed rate/layout so the ebur128 graph is deterministic
            // for every track, regardless of the source format.
            grabber.sampleRate = TARGET_SAMPLE_RATE
            grabber.audioChannels = TARGET_CHANNELS
            grabber.start()

            val channels = grabber.audioChannels
            if (channels <= 0) {
                throw IllegalStateException("No audio stream in ${file.name}")
            }
            filter.setAudioChannels(channels)
            filter.sampleRate = grabber.sampleRate
            filter.start()

            while (true) {
                ensureNotInterrupted()
                ensureWithinDeadline(deadline, file)
                val frame = grabber.grabSamples() ?: break
                filter.push(frame)
            }
            // EOF makes ebur128 flush its final gated loudness / true peak values.
            filter.push(null as Frame?)

            while (true) {
                ensureNotInterrupted()
                ensureWithinDeadline(deadline, file)
                val frame = filter.pullSamples() ?: break
                val avFrame = frame.opaque as? AVFrame ?: continue
                // ebur128 updates these frame metadata entries on every 100 ms block.
                // The last one is the converged value for the whole track.
                readMetadata(avFrame, "lavfi.r128.I")
                    ?.toDoubleOrNull()
                    ?.let { integrated = it }
                // Unlike the CLI summary, the frame metadata value is linear
                // amplitude (e.g. 0.5), not dBFS (e.g. -6.0).
                readMetadata(avFrame, "lavfi.r128.true_peak")
                    ?.toDoubleOrNull()
                    ?.let { truePeakLinear = it }
            }
        } finally {
            runCatching { filter.stop() }
            runCatching { grabber.stop() }
            runCatching { grabber.release() }
        }

        val loudness = integrated
            ?: throw IllegalStateException("Unable to parse integrated loudness for ${file.name}")
        val peakLinear = truePeakLinear ?: 1.0
        val peakDb = if (peakLinear > 0.0) 20.0 * Math.log10(peakLinear) else -70.0
        return Measurement(loudness, peakDb)
    }

    /** Measurement via an explicitly configured external ffmpeg executable. */
    private fun measureWithExternal(file: File): Measurement {
        val process = ProcessBuilder(
            externalExecutable,
            "-hide_banner",
            "-nostats",
            "-i", file.absolutePath,
            "-af", "ebur128=peak=true",
            "-f", "null", "-"
        ).redirectErrorStream(true).start()

        // Drain output concurrently so a full pipe buffer cannot block FFmpeg.
        val output = CompletableFuture.supplyAsync {
            process.inputStream.bufferedReader().use { it.readText() }
        }

        try {
            if (!process.waitFor(TIMEOUT_MINUTES, TimeUnit.MINUTES)) {
                process.destroyForcibly()
                output.cancel(true)
                throw IllegalStateException("FFmpeg timed out while measuring ${file.name}")
            }
        } catch (error: InterruptedException) {
            // Cancellation (e.g. plugin stop): kill FFmpeg so it does not keep
            // decoding in the background, then propagate to unwind the task.
            process.destroyForcibly()
            output.cancel(true)
            throw error
        }

        val exit = process.exitValue()
        val captured = output.get(30, TimeUnit.SECONDS)
        if (exit != 0) {
            throw IllegalStateException("FFmpeg exited with $exit for ${file.name}: ${captured.takeLast(500)}")
        }

        // ebur128 prints an instantaneous line per interval plus a final summary;
        // the last match is the converged value that matches the summary.
        val loudness = INTEGRATED_REGEX.findAll(captured)
            .lastOrNull()
            ?.groupValues
            ?.getOrNull(1)
            ?.toDoubleOrNull()
            ?: throw IllegalStateException("Unable to parse integrated loudness for ${file.name}")
        val peakDb = TRUE_PEAK_REGEX.findAll(captured)
            .lastOrNull()
            ?.groupValues
            ?.getOrNull(1)
            ?.toDoubleOrNull()
            ?: 0.0
        return Measurement(loudness, peakDb)
    }

    private fun readMetadata(frame: AVFrame, key: String): String? {
        val entry = avutil.av_dict_get(frame.metadata(), key, null, 0) ?: return null
        return entry.value()?.getString()
    }

    private fun ensureNotInterrupted() {
        if (Thread.currentThread().isInterrupted) {
            throw InterruptedException("ReplayGain measurement interrupted")
        }
    }

    private fun ensureWithinDeadline(deadline: Long, file: File) {
        if (System.nanoTime() > deadline) {
            throw IllegalStateException(
                "FFmpeg timed out while measuring ${file.name} after $TIMEOUT_MINUTES minutes"
            )
        }
    }

    private data class Measurement(val integrated: Double, val peakDb: Double)

    companion object {
        private const val TARGET_SAMPLE_RATE = 48_000
        private const val TARGET_CHANNELS = 2
        private const val FILTER_GRAPH = "ebur128=peak=true:metadata=true"
        private const val TIMEOUT_MINUTES = 10L
        private val TIMEOUT_NANOS = TimeUnit.MINUTES.toNanos(TIMEOUT_MINUTES)

        private val INTEGRATED_REGEX = Regex("""I:\s*(-?\d+(?:\.\d+)?)\s*LUFS""")
        private val TRUE_PEAK_REGEX = Regex("""Peak:\s*(-?\d+(?:\.\d+)?)\s*dBFS""")

        fun round2(value: Double): Double = Math.round(value * 100.0) / 100.0

        fun round6(value: Double): Double = Math.round(value * 1_000_000.0) / 1_000_000.0
    }
}
