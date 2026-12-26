package com.example.myplayer

import android.app.Activity
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.*
import android.widget.*
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlin.math.abs

class PlayerActivity : Activity() {
    private lateinit var player: ExoPlayer
    private lateinit var view: PlayerView
    private lateinit var video: Uri
    private val prefs by lazy { getSharedPreferences("resume", MODE_PRIVATE) }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        video = intent.data ?: return finish()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        player = ExoPlayer.Builder(this).build()
        view = PlayerView(this)
        view.player = player
        view.setShowSubtitleButton(true)

        val bar = LinearLayout(this)
        bar.addView(button("Load subtitle") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 2)
        })
        bar.addView(button("Fit / Zoom") {
            view.resizeMode =
                if (view.resizeMode == AspectRatioFrameLayout.RESIZE_MODE_FIT)
                    AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                else AspectRatioFrameLayout.RESIZE_MODE_FIT
        })
        view.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { bar.visibility = it })

        val root = FrameLayout(this)
        root.addView(view)
        root.addView(bar, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
        setContentView(root)
        setupGestures()

        player.setMediaItem(MediaItem.fromUri(video), prefs.getLong(video.toString(), 0))
        player.prepare()
        player.play()
    }

    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        setOnClickListener { action() }
    }

    // Left swipe up/down: brightness. Right: volume. Sideways: seek.
    private fun setupGestures() {
        val audio = getSystemService(AUDIO_SERVICE) as AudioManager
        val maxVolume = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        var mode = 0
        var startVolume = 0
        var startBright = 0.5f
        var startPosition = 0L
        var toast: Toast? = null
        fun show(s: String) {
            toast?.cancel()
            toast = Toast.makeText(this, s, Toast.LENGTH_SHORT).also { it.show() }
        }
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                mode = 0
                startVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                startBright = window.attributes.screenBrightness.takeIf { it >= 0 } ?: 0.5f
                startPosition = player.currentPosition
                return true
            }
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                val first = e1 ?: return false
                val x = e2.x - first.x
                val y = first.y - e2.y
                if (mode == 0) mode = if (abs(x) > abs(y)) 1 else if (first.x < view.width / 2) 2 else 3
                val part = y / view.height
                when (mode) {
                    1 -> {
                        val end = player.duration.takeIf { it > 0 } ?: return true
                        val to = (startPosition + (x / view.width * 90_000).toLong()).coerceIn(0, end)
                        player.seekTo(to)
                        show("%d:%02d".format(to / 60000, to / 1000 % 60))
                    }
                    2 -> {
                        val b = (startBright + part).coerceIn(0.01f, 1f)
                        window.attributes = window.attributes.apply { screenBrightness = b }
                        show("Brightness ${(b * 100).toInt()}%")
                    }
                    3 -> {
                        val v = (startVolume + (part * maxVolume).toInt()).coerceIn(0, maxVolume)
                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0)
                        show("Volume $v/$maxVolume")
                    }
                }
                return true
            }
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (view.isControllerFullyVisible) view.hideController() else view.showController()
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (player.isPlaying) player.pause() else player.play()
                return true
            }
        })
        view.setOnTouchListener { _, e -> detector.onTouchEvent(e); true }
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        val uri = data?.data ?: return
        if (request != 2 || result != RESULT_OK) return
        var name = ""
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) name = it.getString(0).lowercase() }
        val type = when {
            name.endsWith(".vtt") -> MimeTypes.TEXT_VTT
            name.endsWith(".ass") || name.endsWith(".ssa") -> MimeTypes.TEXT_SSA
            else -> MimeTypes.APPLICATION_SUBRIP
        }
        val subtitle = MediaItem.SubtitleConfiguration.Builder(uri)
            .setMimeType(type).setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()
        val position = player.currentPosition
        player.setMediaItem(MediaItem.Builder().setUri(video)
            .setSubtitleConfigurations(listOf(subtitle)).build(), position)
        player.prepare()
        player.play()
    }

    override fun onStop() {
        super.onStop()
        if (!::player.isInitialized) return
        val position = if (player.playbackState == Player.STATE_ENDED) 0 else player.currentPosition
        prefs.edit().putLong(video.toString(), position).apply()
        player.pause()
    }

    override fun onDestroy() {
        if (::player.isInitialized) player.release()
        super.onDestroy()
    }
}
