package com.lyricscast.app

import java.util.Locale

object SyncEngine {

    /**
     * Computes smooth interpolated playback position using local monotonic elapsed time.
     */
    fun computeCurrentPositionMs(
        state: TrackState,
        nowElapsedMs: Long
    ): Long {
        if (!state.active) return 0L
        var pos = state.positionMs.coerceAtLeast(0L)
        if (state.isPlaying && state.receivedAtElapsedMs > 0L) {
            val delta = (nowElapsedMs - state.receivedAtElapsedMs).coerceAtLeast(0L)
            pos += delta
        }
        if (state.durationMs > 0L && pos > state.durationMs) {
            pos = state.durationMs
        }
        return pos
    }

    /**
     * Binary search for the active lyric line index given position and optional user offset.
     * Returns -1 if playback hasn't reached the first line yet.
     */
    fun findActiveLineIndex(
        lines: List<LyricLine>,
        positionMs: Long,
        offsetMs: Long = 0L
    ): Int {
        if (lines.isEmpty()) return -1
        val effectivePos = positionMs + offsetMs
        if (effectivePos < lines[0].timeMs) return -1

        var lo = 0
        var hi = lines.size - 1
        var ans = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].timeMs <= effectivePos) {
                ans = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return ans
    }

    /**
     * Formats milliseconds as MM:SS.
     */
    fun formatClock(ms: Long): String {
        val safeSec = (ms.coerceAtLeast(0L) / 1000L)
        val mins = safeSec / 60L
        val secs = safeSec % 60L
        return String.format(Locale.US, "%02d:%02d", mins, secs)
    }

    /**
     * Formats current/total timer string matching the reference UI ("00:36/03:24").
     */
    fun formatProgressPair(positionMs: Long, durationMs: Long): String {
        return "${formatClock(positionMs)}/${formatClock(durationMs)}"
    }

    /**
     * Parses manual IP/port or QR URI ("lyricscast://192.168.1.5:8765", "http://...", "192.168.1.5").
     */
    fun parseServerAddress(raw: String, defaultPort: Int = 8765): Pair<String, Int>? {
        val cleaned = raw.trim()
            .removePrefix("lyricscast://")
            .removePrefix("ws://")
            .removePrefix("http://")
            .removePrefix("https://")
            .substringBefore("/")
            .trim()

        if (cleaned.isEmpty()) return null

        val colonIdx = cleaned.lastIndexOf(':')
        return if (colonIdx > 0) {
            val host = cleaned.substring(0, colonIdx).trim()
            val port = cleaned.substring(colonIdx + 1).trim().toIntOrNull() ?: defaultPort
            if (host.isEmpty() || port !in 1..65535) null else Pair(host, port)
        } else {
            Pair(cleaned, defaultPort)
        }
    }
}
