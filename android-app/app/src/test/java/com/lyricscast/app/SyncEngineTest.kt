package com.lyricscast.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SyncEngineTest {

    @Test
    fun findsCorrectActiveLyricLineWithBinarySearch() {
        val lines = listOf(
            LyricLine(31500L, "Ne olur ağlama kıyamam sana"),
            LyricLine(36000L, "Bu aşk saklı içimde"),
            LyricLine(40250L, "Sen de gitme acılarla")
        )

        assertEquals(-1, SyncEngine.findActiveLineIndex(lines, 10000L))
        assertEquals(0, SyncEngine.findActiveLineIndex(lines, 31500L))
        assertEquals(0, SyncEngine.findActiveLineIndex(lines, 35999L))
        assertEquals(1, SyncEngine.findActiveLineIndex(lines, 36000L))
        assertEquals(1, SyncEngine.findActiveLineIndex(lines, 39000L))
        assertEquals(2, SyncEngine.findActiveLineIndex(lines, 45000L))
    }

    @Test
    fun appliesSyncOffsetAccurately() {
        val lines = listOf(
            LyricLine(10000L, "Satır 1"),
            LyricLine(15000L, "Satır 2")
        )
        assertEquals(0, SyncEngine.findActiveLineIndex(lines, 14600L, offsetMs = 0L))
        assertEquals(1, SyncEngine.findActiveLineIndex(lines, 14600L, offsetMs = 500L))
        assertEquals(0, SyncEngine.findActiveLineIndex(lines, 15400L, offsetMs = -500L))
    }

    @Test
    fun interpolatesPositionWhenPlayingAndFreezesWhenPaused() {
        val playing = TrackState(
            active = true,
            playbackStatus = "Playing",
            positionMs = 36000L,
            durationMs = 204000L,
            receivedAtElapsedMs = 1000L
        )
        assertEquals(38500L, SyncEngine.computeCurrentPositionMs(playing, nowElapsedMs = 3500L))
        assertEquals(204000L, SyncEngine.computeCurrentPositionMs(playing, nowElapsedMs = 999999L))

        val paused = playing.copy(playbackStatus = "Paused")
        assertEquals(36000L, SyncEngine.computeCurrentPositionMs(paused, nowElapsedMs = 8000L))
    }

    @Test
    fun formatsProgressPairLikeReferenceUi() {
        assertEquals("00:36/03:24", SyncEngine.formatProgressPair(36000L, 204000L))
        assertEquals("00:00/00:00", SyncEngine.formatProgressPair(0L, 0L))
    }

    @Test
    fun parsesQrAndManualAddresses() {
        assertEquals(Pair("192.168.1.42", 8765), SyncEngine.parseServerAddress("lyricscast://192.168.1.42:8765"))
        assertEquals(Pair("192.168.1.42", 9000), SyncEngine.parseServerAddress("http://192.168.1.42:9000/"))
        assertEquals(Pair("192.168.1.42", 8765), SyncEngine.parseServerAddress("192.168.1.42"))
        assertNull(SyncEngine.parseServerAddress(""))
    }
}
