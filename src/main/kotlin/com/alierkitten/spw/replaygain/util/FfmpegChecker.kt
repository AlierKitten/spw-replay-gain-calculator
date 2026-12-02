package com.alierkitten.spw.replaygain.util

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

object FfmpegChecker {

    /** Successfully validated candidates, so repeated lookups do not spawn processes. */
    private val validated = ConcurrentHashMap<String, String>()

    /**
     * Validates an explicitly configured external FFmpeg executable.
     *
     * The configured value may be the executable itself or the directory containing
     * it. Returns `null` when blank or unusable; callers then fall back to the
     * FFmpeg libraries bundled in the plugin. No PATH/FFMPEG_PATH auto-detection is
     * performed: external FFmpeg is opt-in via the config value.
     */
    fun locate(configuredPath: String?): String? {
        val candidate = normalize(configuredPath) ?: return null
        validated[candidate]?.let { return it }
        val available = runCatching {
            val process = ProcessBuilder(candidate, "-version")
                .redirectErrorStream(true)
                .start()
            process.inputStream.bufferedReader().use { it.readText() }
            if (!process.waitFor(15, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                false
            } else {
                process.exitValue() == 0
            }
        }.getOrDefault(false)
        if (!available) return null
        validated[candidate] = candidate
        return candidate
    }

    private fun normalize(raw: String?): String? {
        val trimmed = raw?.trim()?.trim('"', '\'')?.takeIf { it.isNotEmpty() } ?: return null
        val asFile = File(trimmed)
        // External FFmpeg is opt-in with an absolute path; never fall back to PATH.
        if (!asFile.isAbsolute) return null
        if (!asFile.isDirectory) return trimmed
        val executableName = if (isWindows()) "ffmpeg.exe" else "ffmpeg"
        return asFile.resolve(executableName).absolutePath
    }

    private fun isWindows(): Boolean =
        System.getProperty("os.name").orEmpty().lowercase().contains("win")
}
