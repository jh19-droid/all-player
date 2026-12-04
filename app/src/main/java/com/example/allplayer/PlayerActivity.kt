package com.example.allplayer

import android.app.PictureInPictureParams
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File
import kotlin.math.abs

class PlayerActivity : AppCompatActivity() {

    private lateinit var libVLC: LibVLC
    private lateinit var player: MediaPlayer
    private lateinit var audio: AudioManager
    private var uris: List<Uri> = emptyList()
    private var titles: List<String> = emptyList()
    private var index = 0
    private var pfd: ParcelFileDescriptor? = null
    private val h = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("resume", Context.MODE_PRIVATE) }

    private lateinit var topBar: View
    private lateinit var bottomBar: View
    private lateinit var tvInfo: TextView
    private lateinit var tvTitle: TextView
    private lateinit var tvCur: TextView
    private lateinit var tvTotal: TextView
    private lateinit var btnPlay: TextView
    private lateinit var btnUnlock: View
    private lateinit var seek: SeekBar

    private var locked = false
    private var barsShown = true
    private var dragging = false
    private var wasPlaying = false
    private var mode = 0 // 1 seek, 2 brightness, 3 volume
    private var seekStart = 0L
    private var seekTarget = 0L
    private var volAcc = 0f
    private var scaleIdx = 0

    private val scales = listOf(
        MediaPlayer.ScaleType.SURFACE_BEST_FIT to "Fit",
        MediaPlayer.ScaleType.SURFACE_FIT_SCREEN to "Crop to fill",
        MediaPlayer.ScaleType.SURFACE_FILL to "Stretch",
        MediaPlayer.ScaleType.SURFACE_16_9 to "16:9",
        MediaPlayer.ScaleType.SURFACE_4_3 to "4:3",
        MediaPlayer.ScaleType.SURFACE_ORIGINAL to "100%"
    )
    private val speeds = floatArrayOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f, 4f)

    private val subPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) addSubtitle(u)
    }

    private val hideBars = Runnable { if (!dragging) showBars(false) }
    private val hideInfo = Runnable { tvInfo.visibility = View.GONE }
    private val hideUnlock = Runnable { btnUnlock.visibility = View.GONE }

    private val ticker = object : Runnable {
        override fun run() {
            val len = player.length
            if (len > 0 && !dragging) {
                seek.progress = (player.position * 1000).toInt()
                tvCur.text = fmt(player.time)
                tvTotal.text = fmt(len)
            }
            btnPlay.text = if (player.isPlaying) "⏸" else "▶"
            h.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val extra = intent.getStringArrayListExtra("uris")
        if (extra != null) {
            uris = extra.map { Uri.parse(it) }
            titles = intent.getStringArrayListExtra("titles") ?: extra
            index = intent.getIntExtra("index", 0)
        } else {
            val d = intent.data
            if (d == null) { finish(); return }
            uris = listOf(d)
            titles = listOf(d.lastPathSegment ?: "Video")
        }

        setContentView(R.layout.activity_player)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        topBar = findViewById(R.id.topBar)
        bottomBar = findViewById(R.id.bottomBar)
        tvInfo = findViewById(R.id.tvInfo)
        tvTitle = findViewById(R.id.tvTitle)
        tvCur = findViewById(R.id.tvCur)
        tvTotal = findViewById(R.id.tvTotal)
        btnPlay = findViewById(R.id.btnPlay)
        btnUnlock = findViewById(R.id.btnUnlock)
        seek = findViewById(R.id.seek)

        libVLC = LibVLC(this, arrayListOf("--no-drop-late-frames", "--no-skip-frames", "--audio-time-stretch"))
        player = MediaPlayer(libVLC)
        player.attachViews(findViewById<VLCVideoLayout>(R.id.videoLayout), null, true, false)
        player.setEventListener(MediaPlayer.EventListener { e ->
            runOnUiThread {
                when (e.type) {
                    MediaPlayer.Event.EndReached -> {
                        prefs.edit().remove(uris[index].toString()).apply()
                        if (index < uris.size - 1) open(index + 1) else finish()
                    }
                    MediaPlayer.Event.EncounteredError ->
                        Toast.makeText(this, "Cannot play this file", Toast.LENGTH_LONG).show()
                    else -> {}
                }
            }
        })

        setupControls()
        setupGestures()
        open(index)
        h.post(ticker)
        showBars(true)
    }

    // ---------- playback ----------

    private fun open(i: Int) {
        saveResume()
        index = i
        pfd?.close(); pfd = null
        val uri = uris[i]
        val media = if (uri.scheme == "content") {
            pfd = contentResolver.openFileDescriptor(uri, "r")
            Media(libVLC, pfd!!.fileDescriptor)
        } else Media(libVLC, uri)
        val resume = prefs.getLong(uri.toString(), 0L)
        if (resume > 0) media.addOption(":start-time=${resume / 1000.0}")
        media.setHWDecoderEnabled(true, false)
        player.setMedia(media)
        media.release()
        player.play()
        tvTitle.text = titles.getOrElse(i) { "Video" }
        findViewById<View>(R.id.btnPrev).alpha = if (i > 0) 1f else 0.3f
        findViewById<View>(R.id.btnNext).alpha = if (i < uris.size - 1) 1f else 0.3f
    }

    private fun saveResume() {
        if (uris.isEmpty() || !::player.isInitialized) return
        val t = player.time
        val l = player.length
        if (l > 0) {
            val key = uris[index].toString()
            if (t < 5000 || t > l - 5000) prefs.edit().remove(key).apply()
            else prefs.edit().putLong(key, t).apply()
        }
    }

    private fun seekBy(ms: Long) {
        val len = player.length
        if (len <= 0) return
        player.setTime((player.time + ms).coerceIn(0, len))
        info((if (ms > 0) "▶▶ +" else "◀◀ -") + abs(ms / 1000) + "s")
    }

    // ---------- UI ----------

    private fun setupControls() {
        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        btnPlay.setOnClickListener { togglePlay() }
        findViewById<View>(R.id.btnPrev).setOnClickListener { if (index > 0) open(index - 1) }
        findViewById<View>(R.id.btnNext).setOnClickListener { if (index < uris.size - 1) open(index + 1) }
        findViewById<View>(R.id.btnRotate).setOnClickListener {
            val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            requestedOrientation = if (land) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        findViewById<View>(R.id.btnLock).setOnClickListener { locked = true; showBars(false) }
        btnUnlock.setOnClickListener { locked = false; btnUnlock.visibility = View.GONE; showBars(true) }

        val pip = findViewById<View>(R.id.btnPip)
        if (Build.VERSION.SDK_INT >= 26) pip.setOnClickListener { enterPip() } else pip.visibility = View.GONE

        findViewById<View>(R.id.btnAspect).setOnClickListener {
            scaleIdx = (scaleIdx + 1) % scales.size
            player.setVideoScale(scales[scaleIdx].first)
            info(scales[scaleIdx].second)
        }
        val speedBtn = findViewById<TextView>(R.id.btnSpeed)
        speedBtn.setOnClickListener {
            val names = speeds.map { "${it}x" }.toTypedArray()
            val cur = speeds.indexOfFirst { it == player.rate }.coerceAtLeast(0)
            AlertDialog.Builder(this).setTitle("Playback speed")
                .setSingleChoiceItems(names, cur) { d, which ->
                    player.setRate(speeds[which])
                    speedBtn.text = names[which]
                    d.dismiss()
                }.show()
        }
        findViewById<View>(R.id.btnAudio).setOnClickListener {
            trackDialog("Audio track", player.audioTracks, player.audioTrack) { player.setAudioTrack(it) }
        }
        findViewById<View>(R.id.btnSub).setOnClickListener {
            val tracks = player.spuTracks ?: emptyArray()
            val names = tracks.map { it.name }.toMutableList()
            names.add("＋ Load subtitle file…")
            AlertDialog.Builder(this).setTitle("Subtitles")
                .setSingleChoiceItems(names.toTypedArray(), tracks.indexOfFirst { it.id == player.spuTrack }) { d, which ->
                    if (which == tracks.size) subPicker.launch(arrayOf("*/*")) else player.setSpuTrack(tracks[which].id)
                    d.dismiss()
                }.show()
        }

        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) tvCur.text = fmt(player.length * p / 1000)
            }
            override fun onStartTrackingTouch(s: SeekBar?) { dragging = true }
            override fun onStopTrackingTouch(s: SeekBar?) {
                dragging = false
                player.setPosition(seek.progress / 1000f)
                scheduleHide()
            }
        })
    }

    private fun trackDialog(
        title: String, tracks: Array<MediaPlayer.TrackDescription>?, current: Int, set: (Int) -> Unit
    ) {
        if (tracks == null || tracks.isEmpty()) {
            Toast.makeText(this, "No tracks available", Toast.LENGTH_SHORT).show(); return
        }
        AlertDialog.Builder(this).setTitle(title)
            .setSingleChoiceItems(tracks.map { it.name }.toTypedArray(), tracks.indexOfFirst { it.id == current }) { d, which ->
                set(tracks[which].id); d.dismiss()
            }.show()
    }

    private fun addSubtitle(u: Uri) {
        val name = contentResolver.query(u, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null
        } ?: "sub.srt"
        val f = File(cacheDir, "sub_$name")
        contentResolver.openInputStream(u)?.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
        player.addSlave(Media.Slave.Type.Subtitle, Uri.fromFile(f), true)
        Toast.makeText(this, "Subtitle loaded", Toast.LENGTH_SHORT).show()
    }

    private fun togglePlay() {
        if (player.isPlaying) player.pause() else player.play()
        btnPlay.text = if (player.isPlaying) "⏸" else "▶"
    }

    private fun showBars(show: Boolean) {
        barsShown = show && !locked
        val v = if (barsShown) View.VISIBLE else View.GONE
        topBar.visibility = v
        bottomBar.visibility = v
        h.removeCallbacks(hideBars)
        if (barsShown) scheduleHide()
    }

    private fun scheduleHide() { h.removeCallbacks(hideBars); h.postDelayed(hideBars, 3500) }

    private fun info(text: String) {
        tvInfo.text = text
        tvInfo.visibility = View.VISIBLE
        h.removeCallbacks(hideInfo)
        h.postDelayed(hideInfo, 900)
    }

    // ---------- gestures ----------

    private fun setupGestures() {
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean { mode = 0; return true }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (locked) {
                    btnUnlock.visibility = View.VISIBLE
                    h.removeCallbacks(hideUnlock); h.postDelayed(hideUnlock, 2500)
                } else showBars(!barsShown)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (locked) return true
                val w = findViewById<View>(R.id.touch).width
                when {
                    e.x < w / 3f -> seekBy(-10_000)
                    e.x > w * 2 / 3f -> seekBy(10_000)
                    else -> togglePlay()
                }
                return true
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (locked || e1 == null) return false
                val v = findViewById<View>(R.id.touch)
                val w = v.width.toFloat()
                val ht = v.height.toFloat()
                if (mode == 0) {
                    mode = if (abs(e2.x - e1.x) > abs(e2.y - e1.y) * 1.2f) 1 else if (e1.x < w / 2) 2 else 3
                    seekStart = player.time
                    volAcc = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()
                }
                when (mode) {
                    1 -> {
                        val len = player.length
                        if (len > 0) {
                            seekTarget = (seekStart + (e2.x - e1.x) / w * 90_000).toLong().coerceIn(0, len)
                            val diff = (seekTarget - seekStart) / 1000
                            info("${fmt(seekTarget)}  (${if (diff >= 0) "+" else ""}${diff}s)")
                        }
                    }
                    2 -> {
                        val lp = window.attributes
                        val cur = if (lp.screenBrightness < 0) 0.5f else lp.screenBrightness
                        lp.screenBrightness = (cur + dy / ht).coerceIn(0.01f, 1f)
                        window.attributes = lp
                        info("☀ ${(lp.screenBrightness * 100).toInt()}%")
                    }
                    3 -> {
                        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                        volAcc = (volAcc + dy / ht * max * 1.5f).coerceIn(0f, max.toFloat())
                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, volAcc.toInt(), 0)
                        info("🔊 ${(volAcc / max * 100).toInt()}%")
                    }
                }
                return true
            }
        })
        findViewById<View>(R.id.touch).setOnTouchListener { _, ev ->
            gd.onTouchEvent(ev)
            if (ev.action == MotionEvent.ACTION_UP || ev.action == MotionEvent.ACTION_CANCEL) {
                if (mode == 1 && ev.action == MotionEvent.ACTION_UP) player.setTime(seekTarget)
                mode = 0
            }
            true
        }
    }

    // ---------- Picture in picture ----------

    private fun enterPip() {
        if (Build.VERSION.SDK_INT >= 26) enterPictureInPictureMode(PictureInPictureParams.Builder().build())
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (::player.isInitialized && player.isPlaying) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) { topBar.visibility = View.GONE; bottomBar.visibility = View.GONE }
        else showBars(true)
    }

    // ---------- lifecycle ----------

    override fun onStart() {
        super.onStart()
        if (wasPlaying && ::player.isInitialized) player.play()
    }

    override fun onStop() {
        super.onStop()
        if (!::player.isInitialized) return
        val inPip = Build.VERSION.SDK_INT >= 24 && isInPictureInPictureMode
        if (!inPip) { wasPlaying = player.isPlaying; player.pause() }
        saveResume()
    }

    override fun onDestroy() {
        h.removeCallbacksAndMessages(null)
        if (::player.isInitialized) {
            saveResume()
            player.stop(); player.detachViews(); player.release(); libVLC.release()
        }
        pfd?.close()
        super.onDestroy()
    }
}
