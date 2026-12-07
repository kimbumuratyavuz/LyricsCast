package com.lyricscast.app

import android.content.Context
import android.net.wifi.WifiManager
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean

class LanDiscovery(
    private val context: Context,
    private val onServerDiscovered: (DiscoveredServer) -> Unit
) {
    private val running = AtomicBoolean(false)
    private var workerThread: Thread? = null
    private var socket: DatagramSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return

        try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wm?.createMulticastLock("LyricsCastUdpLock")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }

        workerThread = Thread({
            listenLoop()
        }, "LyricsCast-UDP-Discovery").apply {
            isDaemon = true
            start()
        }
    }

    fun sendProbeNow() {
        Thread({
            try {
                val probeData = "LYRICSCAST_DISCOVER".toByteArray(Charsets.UTF_8)
                val broadcastAddr = InetAddress.getByName("255.255.255.255")
                val packet = DatagramPacket(probeData, probeData.size, broadcastAddr, UDP_PORT)
                val s = socket
                if (s != null && !s.isClosed) {
                    s.send(packet)
                } else {
                    DatagramSocket().use { tmp ->
                        tmp.broadcast = true
                        tmp.send(packet)
                    }
                }
            } catch (_: Exception) {
            }
        }, "LyricsCast-UDP-Probe").start()
    }

    private fun listenLoop() {
        try {
            val ds = DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                soTimeout = 1500
                bind(InetSocketAddress(UDP_PORT))
            }
            socket = ds

            val probeData = "LYRICSCAST_DISCOVER".toByteArray(Charsets.UTF_8)
            var lastProbeAt = 0L
            val buf = ByteArray(2048)

            while (running.get() && !ds.isClosed) {
                val now = System.currentTimeMillis()
                if (now - lastProbeAt >= 2500L) {
                    lastProbeAt = now
                    try {
                        val bcast = InetAddress.getByName("255.255.255.255")
                        ds.send(DatagramPacket(probeData, probeData.size, bcast, UDP_PORT))
                    } catch (_: Exception) {
                    }
                }

                try {
                    val pkt = DatagramPacket(buf, buf.size)
                    ds.receive(pkt)
                    val msg = String(pkt.data, pkt.offset, pkt.length, Charsets.UTF_8).trim()
                    if (!msg.startsWith("{")) continue

                    val json = JSONObject(msg)
                    if (json.optString("service") != "lyrics-cast") continue

                    val senderIp = pkt.address?.hostAddress ?: ""
                    val announcedIp = json.optString("ip", "")
                    val ip = if (senderIp.isNotEmpty() && senderIp != "0.0.0.0") senderIp else announcedIp
                    val port = json.optInt("port", 8765)
                    val name = json.optString("name", "Windows PC")

                    if (ip.isNotEmpty()) {
                        onServerDiscovered(DiscoveredServer(name = name, ip = ip, port = port))
                    }
                } catch (_: SocketTimeoutException) {
                    // Normal receive timeout, loop continues
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
            // Fallback: send probe on ephemeral port if 41234 bind fails
            fallbackProbeLoop()
        } finally {
            closeSocket()
        }
    }

    private fun fallbackProbeLoop() {
        try {
            DatagramSocket().use { ds ->
                ds.broadcast = true
                ds.soTimeout = 1500
                val probeData = "LYRICSCAST_DISCOVER".toByteArray(Charsets.UTF_8)
                val buf = ByteArray(2048)
                while (running.get()) {
                    try {
                        val bcast = InetAddress.getByName("255.255.255.255")
                        ds.send(DatagramPacket(probeData, probeData.size, bcast, UDP_PORT))
                        val pkt = DatagramPacket(buf, buf.size)
                        ds.receive(pkt)
                        val msg = String(pkt.data, pkt.offset, pkt.length, Charsets.UTF_8).trim()
                        if (msg.startsWith("{")) {
                            val json = JSONObject(msg)
                            if (json.optString("service") == "lyrics-cast") {
                                val ip = pkt.address?.hostAddress ?: json.optString("ip", "")
                                val port = json.optInt("port", 8765)
                                val name = json.optString("name", "Windows PC")
                                if (ip.isNotEmpty()) {
                                    onServerDiscovered(DiscoveredServer(name = name, ip = ip, port = port))
                                }
                            }
                        }
                    } catch (_: Exception) {
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun closeSocket() {
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
    }

    fun stop() {
        running.set(false)
        closeSocket()
        try {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        } catch (_: Exception) {
        }
        multicastLock = null
        workerThread = null
    }

    companion object {
        const val UDP_PORT = 41234
    }
}
