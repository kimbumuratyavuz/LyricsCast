package com.lyricscast.app

data class TrackState(
    val active: Boolean = false,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val sourceApp: String = "",
    val playbackStatus: String = "Stopped",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val serverTimestampMs: Long = 0L,
    val receivedAtElapsedMs: Long = 0L
) {
    val isPlaying: Boolean
        get() = playbackStatus.equals("Playing", ignoreCase = true)
}

data class LyricLine(
    val timeMs: Long,
    val text: String
)

data class LyricsPayload(
    val trackKey: String = "",
    val status: String = "idle", // idle | loading | found | not_found
    val synced: Boolean = false,
    val lines: List<LyricLine> = emptyList(),
    val plainLines: List<String> = emptyList()
)

data class DiscoveredServer(
    val name: String,
    val ip: String,
    val port: Int,
    val lastSeenMs: Long = System.currentTimeMillis()
) {
    val address: String get() = "$ip:$port"
}

enum class ConnectionStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED
}
