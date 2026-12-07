package com.lyricscast.app

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.java_websocket.client.WebSocketClient
import org.java_websocket.handshake.ServerHandshake
import org.json.JSONObject
import java.net.URI

class WsClient(
    private val listener: Listener
) {
    interface Listener {
        fun onConnectionChanged(status: ConnectionStatus, serverLabel: String)
        fun onTrackState(state: TrackState)
        fun onLyrics(lyrics: LyricsPayload)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentHost: String = ""
    private var currentPort: Int = 8765
    private var activeSocket: WebSocketClient? = null
    private var shouldReconnect = false
    private var reconnectDelayMs = 1500L
    private var serverName = ""

    private val reconnectRunnable = Runnable {
        if (shouldReconnect && currentHost.isNotEmpty()) {
            openSocket()
        }
    }

    fun connect(host: String, port: Int) {
        currentHost = host.trim()
        currentPort = port
        serverName = "$currentHost:$currentPort"
        shouldReconnect = true
        reconnectDelayMs = 1500L
        mainHandler.removeCallbacks(reconnectRunnable)
        closeCurrentSocket()
        openSocket()
    }

    fun disconnect() {
        shouldReconnect = false
        mainHandler.removeCallbacks(reconnectRunnable)
        closeCurrentSocket()
        notifyStatus(ConnectionStatus.DISCONNECTED, "")
    }

    fun sendCommand(cmd: String, positionMs: Long? = null) {
        val s = activeSocket ?: return
        if (!s.isOpen) return
        try {
            val obj = JSONObject()
            obj.put("cmd", cmd)
            if (positionMs != null) {
                obj.put("positionMs", positionMs)
            }
            s.send(obj.toString())
        } catch (_: Exception) {
        }
    }

    fun isConnected(): Boolean = activeSocket?.isOpen == true

    private fun closeCurrentSocket() {
        val old = activeSocket
        activeSocket = null
        if (old != null) {
            try {
                old.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun openSocket() {
        if (currentHost.isEmpty()) return
        notifyStatus(ConnectionStatus.CONNECTING, serverName)

        val uri = try {
            URI("ws://$currentHost:$currentPort/ws")
        } catch (_: Exception) {
            notifyStatus(ConnectionStatus.DISCONNECTED, "")
            return
        }

        val client = object : WebSocketClient(uri) {
            override fun onOpen(handshakedata: ServerHandshake?) {
                reconnectDelayMs = 1500L
                notifyStatus(ConnectionStatus.CONNECTED, serverName)
            }

            override fun onMessage(message: String?) {
                if (message.isNullOrEmpty()) return
                parseIncoming(message)
            }

            override fun onClose(code: Int, reason: String?, remote: Boolean) {
                if (this@WsClient.activeSocket === this) {
                    this@WsClient.activeSocket = null
                    notifyStatus(ConnectionStatus.DISCONNECTED, serverName)
                    scheduleReconnect()
                }
            }

            override fun onError(ex: Exception?) {
                // onClose will trigger reconnect cleanly
            }
        }
        client.connectionLostTimeout = 15
        activeSocket = client
        try {
            client.connect()
        } catch (_: Exception) {
            scheduleReconnect()
        }
    }

    private fun scheduleReconnect() {
        if (!shouldReconnect || currentHost.isEmpty()) return
        mainHandler.removeCallbacks(reconnectRunnable)
        mainHandler.postDelayed(reconnectRunnable, reconnectDelayMs)
        reconnectDelayMs = (reconnectDelayMs * 2).coerceAtMost(8000L)
    }

    private fun parseIncoming(raw: String) {
        try {
            val json = JSONObject(raw)
            when (json.optString("type")) {
                "hello" -> {
                    val name = json.optString("name", "")
                    if (name.isNotEmpty()) {
                        serverName = "$name ($currentHost)"
                        notifyStatus(ConnectionStatus.CONNECTED, serverName)
                    }
                }
                "state" -> {
                    val state = TrackState(
                        active = json.optBoolean("active", false),
                        title = json.optString("title", ""),
                        artist = json.optString("artist", ""),
                        album = json.optString("album", ""),
                        sourceApp = json.optString("sourceApp", ""),
                        playbackStatus = json.optString("playbackStatus", "Stopped"),
                        positionMs = json.optLong("positionMs", 0L),
                        durationMs = json.optLong("durationMs", 0L),
                        serverTimestampMs = json.optLong("serverTimestampMs", 0L),
                        receivedAtElapsedMs = SystemClock.elapsedRealtime()
                    )
                    mainHandler.post { listener.onTrackState(state) }
                }
                "lyrics" -> {
                    val linesList = ArrayList<LyricLine>()
                    val linesArr = json.optJSONArray("lines")
                    if (linesArr != null) {
                        for (i in 0 until linesArr.length()) {
                            val item = linesArr.optJSONObject(i) ?: continue
                            linesList.add(
                                LyricLine(
                                    timeMs = item.optLong("timeMs", 0L),
                                    text = item.optString("text", "")
                                )
                            )
                        }
                    }

                    val plainList = ArrayList<String>()
                    val plainArr = json.optJSONArray("plainLines")
                    if (plainArr != null) {
                        for (i in 0 until plainArr.length()) {
                            val line = plainArr.optString(i, "")
                            if (line.isNotEmpty()) plainList.add(line)
                        }
                    }

                    val payload = LyricsPayload(
                        trackKey = json.optString("trackKey", ""),
                        status = json.optString("status", "idle"),
                        synced = json.optBoolean("synced", false),
                        lines = linesList,
                        plainLines = plainList
                    )
                    mainHandler.post { listener.onLyrics(payload) }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun notifyStatus(status: ConnectionStatus, label: String) {
        mainHandler.post { listener.onConnectionChanged(status, label) }
    }
}
