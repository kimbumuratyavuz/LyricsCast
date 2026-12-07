package com.lyricscast.app

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.content.res.ResourcesCompat
import androidx.core.widget.TextViewCompat
import com.google.zxing.integration.android.IntentIntegrator
import java.util.LinkedHashMap
import java.util.Locale

class MainActivity : AppCompatActivity(), WsClient.Listener {

    companion object {
        init {
            AppCompatDelegate.setCompatVectorFromResourcesEnabled(true)
        }

        private const val PREFS_NAME = "lyricscast_prefs"
        private const val KEY_HOST = "server_host"
        private const val KEY_PORT = "server_port"
        private const val KEY_OFFSET_MS = "lyric_offset_ms"
    }

    private val uiHandler = Handler(Looper.getMainLooper())
    private lateinit var wsClient: WsClient
    private lateinit var lanDiscovery: LanDiscovery
    private var pixelFont: Typeface? = null

    private var connectionStatus: ConnectionStatus = ConnectionStatus.DISCONNECTED
    private var connectedServerLabel: String = ""
    private var trackState: TrackState = TrackState()
    private var lyricsPayload: LyricsPayload = LyricsPayload()
    private var lyricOffsetMs: Long = 0L
    private var lastDisplayedLineIndex: Int = Int.MIN_VALUE
    private var lastRenderedTrackKey: String = ""
    private var autoConnectedOnce: Boolean = false

    private val discoveredServers = LinkedHashMap<String, DiscoveredServer>()

    // Active view bindings (re-bound cleanly on orientation change)
    private lateinit var headerCard: View
    private lateinit var tvTitle: TextView
    private lateinit var tvArtist: TextView
    private lateinit var tvTime: TextView
    private lateinit var btnRefresh: ImageView
    private lateinit var syncedLyricsContainer: View
    private lateinit var plainLyricsScroll: ScrollView
    private lateinit var tvPlainLyrics: TextView
    private lateinit var tvLyricPrev2: TextView
    private lateinit var tvLyricPrev: TextView
    private lateinit var tvLyricCurrent: TextView
    private lateinit var tvLyricNext: TextView
    private lateinit var tvLyricNext2: TextView
    private lateinit var btnConnectPrompt: TextView
    private lateinit var btnPrev: View
    private lateinit var btnPlayPause: View
    private lateinit var btnNext: View
    private lateinit var ivPlayPause: ImageView
    private lateinit var tvPlayPauseLabel: TextView

    // Connection dialog references when open
    private var connectionDialog: Dialog? = null
    private var dialogDiscoveredContainer: LinearLayout? = null
    private var dialogScanningHint: TextView? = null
    private var dialogStatusText: TextView? = null
    private var dialogOffsetText: TextView? = null

    private val clockTickRunnable = object : Runnable {
        override fun run() {
            updateLiveTimingAndLyrics(animateChange = true)
            uiHandler.postDelayed(this, 100L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyImmersiveMode()

        pixelFont = try {
            ResourcesCompat.getFont(this, R.font.press_start_2p)
        } catch (_: Exception) {
            Typeface.MONOSPACE
        }

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        lyricOffsetMs = prefs.getLong(KEY_OFFSET_MS, 0L)

        wsClient = WsClient(this)
        lanDiscovery = LanDiscovery(this) { server ->
            uiHandler.post { handleDiscoveredServer(server) }
        }

        bindContentView()

        val savedHost = prefs.getString(KEY_HOST, "") ?: ""
        val savedPort = prefs.getInt(KEY_PORT, 8765)
        if (savedHost.isNotEmpty()) {
            autoConnectedOnce = true
            wsClient.connect(savedHost, savedPort)
        }
    }

    override fun onStart() {
        super.onStart()
        lanDiscovery.start()
        uiHandler.removeCallbacks(clockTickRunnable)
        uiHandler.post(clockTickRunnable)
    }

    override fun onStop() {
        super.onStop()
        lanDiscovery.stop()
        uiHandler.removeCallbacks(clockTickRunnable)
    }

    override fun onDestroy() {
        super.onDestroy()
        connectionDialog?.dismiss()
        wsClient.disconnect()
        lanDiscovery.stop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveMode()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindContentView()
        renderFullState(animateLyrics = false)
    }

    private fun applyImmersiveMode() {
        @Suppress("DEPRECATION")
        val flags = (View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            or View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = flags
    }

    private fun bindContentView() {
        setContentView(R.layout.activity_main)

        headerCard = findViewById(R.id.headerCard)
        tvTitle = findViewById(R.id.tvTitle)
        tvArtist = findViewById(R.id.tvArtist)
        tvTime = findViewById(R.id.tvTime)
        btnRefresh = findViewById(R.id.btnRefresh)
        syncedLyricsContainer = findViewById(R.id.syncedLyricsContainer)
        plainLyricsScroll = findViewById(R.id.plainLyricsScroll)
        tvPlainLyrics = findViewById(R.id.tvPlainLyrics)
        tvLyricPrev2 = findViewById(R.id.tvLyricPrev2)
        tvLyricPrev = findViewById(R.id.tvLyricPrev)
        tvLyricCurrent = findViewById(R.id.tvLyricCurrent)
        tvLyricNext = findViewById(R.id.tvLyricNext)
        tvLyricNext2 = findViewById(R.id.tvLyricNext2)
        btnConnectPrompt = findViewById(R.id.btnConnectPrompt)
        btnPrev = findViewById(R.id.btnPrev)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        btnNext = findViewById(R.id.btnNext)
        ivPlayPause = findViewById(R.id.ivPlayPause)
        tvPlayPauseLabel = findViewById(R.id.tvPlayPauseLabel)

        applyPixelFontRecursively(findViewById(R.id.rootContainer))

        // Enable smooth auto-shrink on the hero active lyric line so long lyrics fit tiny screens
        val minSp = (resources.getDimension(R.dimen.lyric_current_min_size) / resources.displayMetrics.scaledDensity).toInt().coerceAtLeast(10)
        val maxSp = (resources.getDimension(R.dimen.lyric_current_size) / resources.displayMetrics.scaledDensity).toInt().coerceAtLeast(minSp + 2)
        TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
            tvLyricCurrent,
            minSp,
            maxSp,
            1,
            TypedValue.COMPLEX_UNIT_SP
        )

        tvTitle.isSelected = true
        tvArtist.isSelected = true

        headerCard.setOnClickListener { showConnectionDialog() }
        btnConnectPrompt.setOnClickListener { showConnectionDialog() }

        btnRefresh.setOnClickListener {
            btnRefresh.animate().rotationBy(360f).setDuration(420L).start()
            if (wsClient.isConnected()) {
                wsClient.sendCommand("refresh")
            } else {
                lanDiscovery.sendProbeNow()
                showConnectionDialog()
            }
        }
        btnRefresh.setOnLongClickListener {
            showConnectionDialog()
            true
        }

        attachPressScale(btnPrev) { wsClient.sendCommand("previous") }
        attachPressScale(btnPlayPause) { wsClient.sendCommand("play_pause") }
        attachPressScale(btnNext) { wsClient.sendCommand("next") }

        tvLyricPrev.setOnClickListener { seekByDeltaLine(-1) }
        tvLyricNext.setOnClickListener { seekByDeltaLine(+1) }

        renderFullState(animateLyrics = false)
    }

    private fun attachPressScale(view: View, onClick: () -> Unit) {
        view.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.95f).scaleY(0.95f).setDuration(70L).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f).setDuration(90L).start()
            }
            false
        }
        view.setOnClickListener {
            if (!wsClient.isConnected()) {
                showConnectionDialog()
            } else {
                onClick()
            }
        }
    }

    private fun seekByDeltaLine(delta: Int) {
        if (!wsClient.isConnected() || !lyricsPayload.synced || lyricsPayload.lines.isEmpty()) return
        val nowPos = SyncEngine.computeCurrentPositionMs(trackState, SystemClock.elapsedRealtime())
        val currentIdx = SyncEngine.findActiveLineIndex(lyricsPayload.lines, nowPos, lyricOffsetMs)
        val targetIdx = (currentIdx + delta).coerceIn(0, lyricsPayload.lines.size - 1)
        val targetTime = lyricsPayload.lines[targetIdx].timeMs
        wsClient.sendCommand("seek", positionMs = targetTime)
    }

    private fun applyPixelFontRecursively(view: View) {
        val font = pixelFont ?: return
        when (view) {
            is TextView -> view.typeface = font
            is ViewGroup -> {
                for (i in 0 until view.childCount) {
                    applyPixelFontRecursively(view.getChildAt(i))
                }
            }
        }
    }

    // --- WsClient.Listener ---

    override fun onConnectionChanged(status: ConnectionStatus, serverLabel: String) {
        connectionStatus = status
        connectedServerLabel = serverLabel
        renderHeaderAndControls()
        updateDialogStatus()
        updateLiveTimingAndLyrics(animateChange = false)
    }

    override fun onTrackState(state: TrackState) {
        val trackChanged = state.title != trackState.title || state.artist != trackState.artist
        trackState = state
        if (trackChanged) {
            lastDisplayedLineIndex = Int.MIN_VALUE
        }
        renderHeaderAndControls()
        updateLiveTimingAndLyrics(animateChange = !trackChanged)
    }

    override fun onLyrics(lyrics: LyricsPayload) {
        lyricsPayload = lyrics
        if (lyrics.trackKey != lastRenderedTrackKey) {
            lastRenderedTrackKey = lyrics.trackKey
            lastDisplayedLineIndex = Int.MIN_VALUE
        }
        updateLiveTimingAndLyrics(animateChange = false)
    }

    // --- UI Rendering ---

    private fun renderFullState(animateLyrics: Boolean) {
        lastDisplayedLineIndex = Int.MIN_VALUE
        renderHeaderAndControls()
        updateLiveTimingAndLyrics(animateChange = animateLyrics)
    }

    private fun renderHeaderAndControls() {
        when {
            connectionStatus != ConnectionStatus.CONNECTED -> {
                tvTitle.text = getString(R.string.no_song_title)
                tvArtist.text = if (connectionStatus == ConnectionStatus.CONNECTING && connectedServerLabel.isNotEmpty()) {
                    "Bağlanıyor: $connectedServerLabel"
                } else {
                    getString(R.string.no_song_artist)
                }
                tvTime.text = "00:00/00:00"
            }
            !trackState.active -> {
                tvTitle.text = getString(R.string.connected_idle_title)
                tvArtist.text = if (connectedServerLabel.isNotEmpty()) connectedServerLabel else getString(R.string.connected_idle_artist)
                tvTime.text = "00:00/00:00"
            }
            else -> {
                tvTitle.text = trackState.title.ifEmpty { getString(R.string.connected_idle_title) }
                tvArtist.text = trackState.artist.ifEmpty { trackState.sourceApp.ifEmpty { connectedServerLabel } }
            }
        }

        if (trackState.active && trackState.isPlaying) {
            ivPlayPause.setImageDrawable(AppCompatResources.getDrawable(this, R.drawable.ic_pause))
            tvPlayPauseLabel.text = getString(R.string.btn_pause)
        } else {
            ivPlayPause.setImageDrawable(AppCompatResources.getDrawable(this, R.drawable.ic_play))
            tvPlayPauseLabel.text = getString(R.string.btn_play)
        }
    }

    private fun updateLiveTimingAndLyrics(animateChange: Boolean) {
        val nowElapsed = SystemClock.elapsedRealtime()
        val posMs = SyncEngine.computeCurrentPositionMs(trackState, nowElapsed)

        if (connectionStatus == ConnectionStatus.CONNECTED && trackState.active) {
            tvTime.text = SyncEngine.formatProgressPair(posMs, trackState.durationMs)
        }

        // Not connected
        if (connectionStatus != ConnectionStatus.CONNECTED) {
            showSyncedStageMessage(
                message = if (discoveredServers.isEmpty()) getString(R.string.lyrics_waiting) else "PC bulundu — bağlanmak için dokunun",
                showConnectButton = true
            )
            return
        }

        // Connected but nothing playing on PC
        if (!trackState.active) {
            showSyncedStageMessage(
                message = getString(R.string.lyrics_idle),
                showConnectButton = false
            )
            return
        }

        // Lyrics loading or missing
        when (lyricsPayload.status) {
            "loading", "idle" -> {
                showSyncedStageMessage(getString(R.string.lyrics_loading), false)
                return
            }
            "not_found" -> {
                showSyncedStageMessage(getString(R.string.lyrics_not_found), false)
                return
            }
        }

        // Unsynced plain lyrics fallback
        if (!lyricsPayload.synced && lyricsPayload.plainLines.isNotEmpty()) {
            syncedLyricsContainer.visibility = View.GONE
            plainLyricsScroll.visibility = View.VISIBLE
            val joined = lyricsPayload.plainLines.joinToString("\n")
            if (tvPlainLyrics.text.toString() != joined) {
                tvPlainLyrics.text = joined
                plainLyricsScroll.scrollTo(0, 0)
            }
            return
        }

        // Synced LRC lyrics!
        val lines = lyricsPayload.lines
        if (lines.isEmpty()) {
            showSyncedStageMessage(getString(R.string.lyrics_not_found), false)
            return
        }

        syncedLyricsContainer.visibility = View.VISIBLE
        plainLyricsScroll.visibility = View.GONE
        btnConnectPrompt.visibility = View.GONE

        val activeIdx = SyncEngine.findActiveLineIndex(lines, posMs, lyricOffsetMs)
        if (activeIdx == lastDisplayedLineIndex) return
        lastDisplayedLineIndex = activeIdx

        val prev2Text = lines.getOrNull(activeIdx - 2)?.text ?: ""
        val prevText = lines.getOrNull(activeIdx - 1)?.text ?: ""
        val curText = if (activeIdx >= 0) lines[activeIdx].text else "♪  ♪  ♪"
        val nextText = lines.getOrNull(activeIdx + 1)?.text ?: ""
        val next2Text = lines.getOrNull(activeIdx + 2)?.text ?: ""

        tvLyricPrev2.text = prev2Text
        tvLyricPrev.text = prevText
        tvLyricCurrent.text = curText
        tvLyricNext.text = nextText
        tvLyricNext2.text = next2Text

        if (animateChange) {
            animateLyricTransition()
        }
    }

    private fun showSyncedStageMessage(message: String, showConnectButton: Boolean) {
        syncedLyricsContainer.visibility = View.VISIBLE
        plainLyricsScroll.visibility = View.GONE
        tvLyricPrev2.text = ""
        tvLyricPrev.text = ""
        tvLyricCurrent.text = message
        tvLyricNext.text = ""
        tvLyricNext2.text = ""
        btnConnectPrompt.visibility = if (showConnectButton) View.VISIBLE else View.GONE
        lastDisplayedLineIndex = Int.MIN_VALUE
    }

    private fun animateLyricTransition() {
        val dy = 14f * resources.displayMetrics.density
        val interp = DecelerateInterpolator()
        val targets = listOf(tvLyricPrev2, tvLyricPrev, tvLyricCurrent, tvLyricNext, tvLyricNext2)
        for (tv in targets) {
            if (tv.visibility != View.VISIBLE || tv.text.isNullOrEmpty()) continue
            tv.animate().cancel()
            tv.translationY = dy
            tv.alpha = if (tv === tvLyricCurrent) 0.45f else 0.35f
            tv.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(220L)
                .setInterpolator(interp)
                .start()
        }
    }

    // --- Discovery & Connection Dialog ---

    private fun handleDiscoveredServer(server: DiscoveredServer) {
        discoveredServers[server.address] = server
        refreshDialogDiscoveredList()

        // Auto-connect to first discovered PC if user hasn't connected yet
        if (!autoConnectedOnce && connectionStatus == ConnectionStatus.DISCONNECTED) {
            autoConnectedOnce = true
            connectAndSave(server.ip, server.port)
        }
    }

    private fun connectAndSave(host: String, port: Int) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_HOST, host)
            .putInt(KEY_PORT, port)
            .apply()
        autoConnectedOnce = true
        wsClient.connect(host, port)
    }

    private fun showConnectionDialog() {
        connectionDialog?.dismiss()
        lanDiscovery.sendProbeNow()

        val dialog = Dialog(this, R.style.Theme_LyricsCast_Dialog)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_connection, null)
        dialog.setContentView(view)
        applyPixelFontRecursively(view)

        val maxW = (resources.displayMetrics.widthPixels * 0.92f).toInt().coerceAtMost(
            (460 * resources.displayMetrics.density).toInt()
        )
        dialog.window?.setLayout(maxW, ViewGroup.LayoutParams.WRAP_CONTENT)

        dialogStatusText = view.findViewById(R.id.tvDialogStatus)
        dialogDiscoveredContainer = view.findViewById(R.id.discoveredContainer)
        dialogScanningHint = view.findViewById(R.id.tvScanningHint)
        dialogOffsetText = view.findViewById(R.id.tvOffsetValue)

        val etAddress: EditText = view.findViewById(R.id.etServerAddress)
        val btnScanQr: View = view.findViewById(R.id.btnScanQr)
        val btnManualConnect: View = view.findViewById(R.id.btnManualConnect)
        val btnOffsetMinus: View = view.findViewById(R.id.btnOffsetMinus)
        val btnOffsetPlus: View = view.findViewById(R.id.btnOffsetPlus)
        val btnClose: View = view.findViewById(R.id.btnCloseDialog)

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedHost = prefs.getString(KEY_HOST, "") ?: ""
        val savedPort = prefs.getInt(KEY_PORT, 8765)
        if (savedHost.isNotEmpty()) {
            etAddress.setText("$savedHost:$savedPort")
        }

        val hasCamera = packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) ||
            @Suppress("DEPRECATION") packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA)
        btnScanQr.visibility = if (hasCamera) View.VISIBLE else View.GONE

        btnScanQr.setOnClickListener {
            dialog.dismiss()
            startQrScanner()
        }

        btnManualConnect.setOnClickListener {
            val parsed = SyncEngine.parseServerAddress(etAddress.text.toString())
            if (parsed == null) {
                Toast.makeText(this, "Geçerli IP girin (ör. 192.168.1.50:8765)", Toast.LENGTH_SHORT).show()
            } else {
                connectAndSave(parsed.first, parsed.second)
                dialog.dismiss()
            }
        }

        btnOffsetMinus.setOnClickListener { adjustOffset(-500L) }
        btnOffsetPlus.setOnClickListener { adjustOffset(+500L) }
        dialogOffsetText?.setOnClickListener {
            lyricOffsetMs = 0L
            saveOffset()
            updateOffsetLabel()
            lastDisplayedLineIndex = Int.MIN_VALUE
            updateLiveTimingAndLyrics(animateChange = false)
        }

        btnClose.setOnClickListener { dialog.dismiss() }

        dialog.setOnDismissListener {
            dialogDiscoveredContainer = null
            dialogScanningHint = null
            dialogStatusText = null
            dialogOffsetText = null
            applyImmersiveMode()
        }

        connectionDialog = dialog
        updateDialogStatus()
        updateOffsetLabel()
        refreshDialogDiscoveredList()
        dialog.show()
    }

    private fun adjustOffset(deltaMs: Long) {
        lyricOffsetMs = (lyricOffsetMs + deltaMs).coerceIn(-10000L, 10000L)
        saveOffset()
        updateOffsetLabel()
        lastDisplayedLineIndex = Int.MIN_VALUE
        updateLiveTimingAndLyrics(animateChange = false)
    }

    private fun saveOffset() {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_OFFSET_MS, lyricOffsetMs)
            .apply()
    }

    private fun updateOffsetLabel() {
        val sec = lyricOffsetMs / 1000.0
        val sign = if (sec > 0) "+" else ""
        dialogOffsetText?.text = String.format(Locale.US, "%s%.1fs", sign, sec)
    }

    private fun updateDialogStatus() {
        val label = when (connectionStatus) {
            ConnectionStatus.CONNECTED -> "BAĞLI: $connectedServerLabel"
            ConnectionStatus.CONNECTING -> "BAĞLANIYOR: $connectedServerLabel"
            ConnectionStatus.DISCONNECTED -> "BAĞLANTI YOK"
        }
        dialogStatusText?.text = label
    }

    private fun refreshDialogDiscoveredList() {
        val container = dialogDiscoveredContainer ?: return
        container.removeAllViews()

        if (discoveredServers.isEmpty()) {
            dialogScanningHint?.visibility = View.VISIBLE
            return
        }

        dialogScanningHint?.visibility = View.GONE
        val inflater = LayoutInflater.from(this)
        for (server in discoveredServers.values) {
            val row = inflater.inflate(R.layout.item_discovered_server, container, false)
            val tvName: TextView = row.findViewById(R.id.tvServerName)
            val tvIp: TextView = row.findViewById(R.id.tvServerIp)
            tvName.text = server.name
            tvIp.text = server.address
            applyPixelFontRecursively(row)
            row.setOnClickListener {
                connectAndSave(server.ip, server.port)
                connectionDialog?.dismiss()
            }
            container.addView(row)
        }
    }

    private fun startQrScanner() {
        try {
            val integrator = IntentIntegrator(this)
            integrator.setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
            integrator.setPrompt("Bilgisayardaki LyricsCast QR kodunu okutun")
            integrator.setBeepEnabled(false)
            integrator.setOrientationLocked(false)
            integrator.initiateScan()
        } catch (_: Exception) {
            Toast.makeText(this, "Kamera açılamadı, manuel IP girebilirsiniz.", Toast.LENGTH_SHORT).show()
            showConnectionDialog()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val result = IntentIntegrator.parseActivityResult(requestCode, resultCode, data)
        if (result != null) {
            val contents = result.contents
            if (!contents.isNullOrEmpty()) {
                val parsed = SyncEngine.parseServerAddress(contents)
                if (parsed != null) {
                    connectAndSave(parsed.first, parsed.second)
                    Toast.makeText(this, "Bağlanıyor: ${parsed.first}:${parsed.second}", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Geçersiz QR kodu", Toast.LENGTH_SHORT).show()
                }
            }
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }
}
