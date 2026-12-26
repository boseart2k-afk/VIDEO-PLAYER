package com.example.myplayer

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
    private val handler = Handler(Looper.getMainLooper())
    private val accent = Color.parseColor("#7C4DFF")
    private lateinit var controls: FrameLayout
    private lateinit var unlock: ImageView
    private lateinit var playButton: ImageView
    private lateinit var seek: SeekBar
    private lateinit var now: TextView
    private lateinit var total: TextView
    private var locked = false
    private var dragging = false
    private var a = -1L
    private var b = -1L
    private var list = arrayOf<String>()
    private lateinit var heading: TextView
    private lateinit var details: TextView
    private lateinit var panel: LinearLayout
    private lateinit var brightness: SeekBar
    private lateinit var volume: SeekBar
    private lateinit var volumeBox: View
    private val audio by lazy { getSystemService(AUDIO_SERVICE) as AudioManager }
    private val sleep = Runnable { player.pause() }
    private val hide = Runnable { controls.visibility = View.GONE; unlock.visibility = View.GONE }
    private val tick = object : Runnable {
        override fun run() {
            val length = player.duration.coerceAtLeast(0)
            total.text = time(length)
            if (!dragging) {
                seek.max = length.toInt()
                seek.progress = player.currentPosition.toInt()
                now.text = time(player.currentPosition)
            }
            if (a >= 0 && b > a && player.currentPosition >= b) player.seekTo(a)
            volume.progress = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            brightness.progress = (window.attributes.screenBrightness.takeIf { it >= 0 } ?: 0.5f).times(100).toInt()
            playButton.setImageDrawable(icon(if (player.playWhenReady) "pause" else "play"))
            handler.postDelayed(this, 300)
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        video = intent.data ?: return finish()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        player = ExoPlayer.Builder(this).build()
        view = PlayerView(this)
        view.player = player
        view.useController = false
        view.setBackgroundColor(Color.BLACK)
        view.setShutterBackgroundColor(Color.BLACK)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.BLACK))
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        list = intent.getStringArrayExtra("list") ?: arrayOf()
        build()
        showInfo()
        setupGestures()
        player.setMediaItem(MediaItem.fromUri(video), prefs.getLong(video.toString(), 0))
        player.prepare()
        player.play()
        handler.post(tick)
        showControls()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun time(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
        else "%02d:%02d".format(s / 60, s % 60)
    }

    private fun shape(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(24).toFloat()
        setStroke(dp(1), 0x557C4DFF)
    }

    private fun capsule() = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = shape(0xD9140F1F.toInt())
        setPadding(dp(6), dp(4), dp(6), dp(4))
        isClickable = true
    }

    private fun label(value: String) = TextView(this).apply {
        text = value
        textSize = 13f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        setPadding(dp(10), 0, dp(10), 0)
    }

    // Icons drawn on a 24 x 24 grid
    private fun icon(name: String): Drawable = object : Drawable() {
        override fun draw(c: Canvas) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.color = Color.WHITE
            p.strokeWidth = 2f
            p.strokeCap = Paint.Cap.ROUND
            p.style = Paint.Style.STROKE
            c.save()
            c.translate(bounds.left.toFloat(), bounds.top.toFloat())
            c.scale(bounds.width() / 24f, bounds.height() / 24f)
            fun line(a: Float, b: Float, d: Float, e: Float) = c.drawLine(a, b, d, e, p)
            fun triangle(x: Float, w: Float) {
                p.style = Paint.Style.FILL
                val path = Path()
                path.moveTo(x, 5f); path.lineTo(x + w, 12f); path.lineTo(x, 19f); path.close()
                c.drawPath(path, p)
            }
            when (name) {
                "next" -> { triangle(5f, 11f); line(18f, 5f, 18f, 19f) }
                "prev" -> { c.scale(-1f, 1f, 12f, 12f); triangle(5f, 11f); line(18f, 5f, 18f, 19f) }
                "more" -> { p.style = Paint.Style.FILL; for (x in listOf(5f, 12f, 19f)) c.drawCircle(x, 12f, 2f, p) }
                "back" -> { line(4f, 12f, 20f, 12f); line(4f, 12f, 11f, 5f); line(4f, 12f, 11f, 19f) }
                "play" -> triangle(7f, 12f)
                "pause" -> {
                    p.style = Paint.Style.FILL
                    c.drawRoundRect(6f, 5f, 10f, 19f, 1f, 1f, p)
                    c.drawRoundRect(14f, 5f, 18f, 19f, 1f, 1f, p)
                }
                "forward" -> { triangle(3f, 9f); triangle(12f, 9f) }
                "rewind" -> { c.scale(-1f, 1f, 12f, 12f); triangle(3f, 9f); triangle(12f, 9f) }
                "audio" -> {
                    line(12f, 4f, 12f, 17f); line(12f, 4f, 18f, 7f)
                    p.style = Paint.Style.FILL; c.drawCircle(9f, 17f, 3.5f, p)
                }
                "subtitle" -> {
                    c.drawRoundRect(3f, 5f, 21f, 19f, 3f, 3f, p)
                    line(7f, 15f, 11f, 15f); line(14f, 15f, 17f, 15f)
                }
                "fit" -> {
                    for (x in listOf(4f, 20f)) for (y in listOf(5f, 19f)) {
                        line(x, y, if (x < 12) x + 4 else x - 4, y)
                        line(x, y, x, if (y < 12) y + 4 else y - 4)
                    }
                }
                "rotate" -> {
                    c.drawArc(5f, 5f, 19f, 19f, 30f, 290f, false, p)
                    line(18f, 8f, 18f, 3f); line(18f, 8f, 13f, 8f)
                }
                "lock" -> {
                    c.drawRoundRect(5f, 11f, 19f, 21f, 2f, 2f, p)
                    c.drawArc(8f, 3f, 16f, 13f, 180f, 180f, false, p)
                    line(8f, 8f, 8f, 11f); line(16f, 8f, 16f, 11f)
                }
            }
            c.restore()
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(filter: ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    private fun button(name: String, size: Int = 44, action: () -> Unit) = ImageView(this).apply {
        setImageDrawable(icon(name))
        scaleType = ImageView.ScaleType.FIT_XY
        val pad = dp(size / 4)
        setPadding(pad, pad, pad, pad)
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
        setOnClickListener { action(); showControls() }
    }

    private fun build() {
        controls = FrameLayout(this)
        val top = LinearLayout(this)
        top.orientation = LinearLayout.VERTICAL
        val heading = capsule()
        heading.addView(button("back") { finish() })
        val words = LinearLayout(this)
        words.orientation = LinearLayout.VERTICAL
        this.heading = label("")
        details = label("")
        details.textSize = 11f
        details.setTextColor(Color.LTGRAY)
        for (t in listOf(this.heading, details)) {
            t.maxLines = 1
            t.ellipsize = android.text.TextUtils.TruncateAt.END
            t.gravity = Gravity.START
            words.addView(t)
        }
        heading.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
        heading.addView(button("more") {
            panel.visibility = if (panel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            volumeBox.visibility = if (panel.visibility == View.VISIBLE) View.INVISIBLE else View.VISIBLE
        })
        top.addView(heading)

        panel = capsule()
        panel.orientation = LinearLayout.VERTICAL
        panel.visibility = View.GONE
        fun tile(mark: String, text: String, action: (TextView) -> Unit) = label("$mark\n$text").apply {
            layoutParams = LinearLayout.LayoutParams(dp(78), dp(58))
            setOnClickListener { action(this); showControls() }
        }
        val first = LinearLayout(this)
        first.addView(tile("◷", "Sleep") { _ ->
            val minutes = intArrayOf(0, 15, 30, 60)
            AlertDialog.Builder(this).setTitle("Sleep timer")
                .setItems(arrayOf("Off", "15 min", "30 min", "60 min")) { _, i ->
                    handler.removeCallbacks(sleep)
                    if (i > 0) handler.postDelayed(sleep, minutes[i] * 60_000L)
                }.show()
        })
        first.addView(tile("A-B", "Repeat") { t ->
            if (a < 0) { a = player.currentPosition; t.text = "A-…\nSet B" }
            else if (b < 0 && player.currentPosition > a) { b = player.currentPosition; t.text = "A-B ✓\nClear" }
            else { a = -1; b = -1; t.text = "A-B\nRepeat" }
        })
        panel.addView(first)
        val panelAt = LinearLayout.LayoutParams(-2, -2)
        panelAt.gravity = Gravity.END
        panelAt.topMargin = dp(8)
        top.addView(panel, panelAt)
        controls.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        brightness = SeekBar(this)
        brightness.max = 100
        volume = SeekBar(this)
        volume.max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        controls.addView(slider("☀", brightness) { v ->
            window.attributes = window.attributes.apply { screenBrightness = v.coerceAtLeast(1) / 100f }
        }, FrameLayout.LayoutParams(dp(48), -2, Gravity.START or Gravity.CENTER_VERTICAL)
            .apply { bottomMargin = dp(70) })
        volumeBox = slider("🔊", volume) { v -> audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0) }
        controls.addView(volumeBox, FrameLayout.LayoutParams(dp(48), -2, Gravity.END or Gravity.CENTER_VERTICAL)
            .apply { bottomMargin = dp(70) })

        val bottom = capsule()
        bottom.orientation = LinearLayout.VERTICAL
        val timeline = LinearLayout(this)
        timeline.gravity = Gravity.CENTER_VERTICAL
        now = label("00:00")
        total = label("00:00")
        seek = SeekBar(this)
        seek.progressTintList = android.content.res.ColorStateList.valueOf(accent)
        seek.thumbTintList = android.content.res.ColorStateList.valueOf(accent)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser) { player.seekTo(value.toLong()); now.text = time(value.toLong()) }
            }
            override fun onStartTrackingTouch(bar: SeekBar) {
                dragging = true
                handler.removeCallbacks(hide)
            }
            override fun onStopTrackingTouch(bar: SeekBar) { dragging = false; showControls() }
        })
        timeline.addView(now)
        timeline.addView(seek, LinearLayout.LayoutParams(0, -2, 1f))
        timeline.addView(total)
        bottom.addView(timeline, LinearLayout.LayoutParams(-1, -2))

        val row = LinearLayout(this)
        row.gravity = Gravity.CENTER
        row.addView(button("prev") { step(-1) })
        row.addView(button("rewind", 48) { player.seekTo((player.currentPosition - 10_000).coerceAtLeast(0)) })
        playButton = button("pause", 52) { if (player.playWhenReady) player.pause() else player.play() }
        playButton.background = shape(accent)
        row.addView(playButton)
        row.addView(button("forward", 48) { player.seekTo(player.currentPosition + 10_000) })
        row.addView(button("next") { step(1) })
        bottom.addView(row, LinearLayout.LayoutParams(-1, -2))
        val options = LinearLayout(this)
        fun add(child: View) {
            val cell = FrameLayout(this)
            cell.addView(child, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER))
            options.addView(cell, LinearLayout.LayoutParams(0, dp(44), 1f))
        }
        fun round(name: String, action: () -> Unit) = button(name, 40, action).apply {
            background = shape(0x337C4DFF)
        }
        add(round("lock") { locked = true })
        add(round("rotate") {
            requestedOrientation =
                if (resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT)
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        })
        add(round("audio") { chooseTrack(C.TRACK_TYPE_AUDIO) })
        val speed = label("1x")
        speed.background = shape(0x337C4DFF)
        speed.setOnClickListener {
            val names = arrayOf("0.5x", "0.75x", "1x", "1.25x", "1.5x", "2x")
            AlertDialog.Builder(this).setTitle("Speed").setItems(names) { _, i ->
                player.setPlaybackSpeed(names[i].dropLast(1).toFloat())
                speed.text = names[i]
            }.show()
            showControls()
        }
        add(speed)
        add(round("subtitle") { chooseTrack(C.TRACK_TYPE_TEXT) })
        add(round("fit") {
            view.resizeMode =
                if (view.resizeMode == AspectRatioFrameLayout.RESIZE_MODE_FIT)
                    AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                else AspectRatioFrameLayout.RESIZE_MODE_FIT
        })
        bottom.addView(options, LinearLayout.LayoutParams(-1, -2))
        controls.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        controls.setPadding(dp(24), dp(16), dp(24), dp(16))

        unlock = button("lock", 56) { locked = false }
        unlock.background = shape(accent)
        unlock.visibility = View.GONE
        val root = FrameLayout(this)
        root.addView(view)
        root.addView(controls)
        root.addView(unlock, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER))
        setContentView(root)
    }

    private fun slider(mark: String, bar: SeekBar, change: (Int) -> Unit): View {
        val box = capsule()
        box.orientation = LinearLayout.VERTICAL
        box.gravity = Gravity.CENTER_HORIZONTAL
        box.addView(label(mark))
        bar.rotation = -90f
        bar.progressTintList = android.content.res.ColorStateList.valueOf(accent)
        bar.thumbTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser) change(value)
            }
            override fun onStartTrackingTouch(s: SeekBar) { handler.removeCallbacks(hide) }
            override fun onStopTrackingTouch(s: SeekBar) { showControls() }
        })
        val holder = FrameLayout(this)
        holder.clipChildren = false
        holder.addView(bar, FrameLayout.LayoutParams(dp(100), dp(36), Gravity.CENTER))
        box.clipChildren = false
        box.addView(holder, LinearLayout.LayoutParams(dp(36), dp(100)))
        return box
    }

    private fun showInfo() {
        var title = video.lastPathSegment ?: ""
        var size = 0L
        try {
            contentResolver.query(video, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null, null, null)?.use {
                if (it.moveToFirst()) { title = it.getString(0); size = it.getLong(1) }
            }
        } catch (e: Exception) { }
        heading.text = title
        details.text = "%.2f GB".format(size / 1_073_741_824.0)
    }

    private fun step(by: Int) {
        val i = list.indexOf(video.toString())
        if (i < 0 || i + by !in list.indices) return
        prefs.edit().putLong(video.toString(), player.currentPosition).apply()
        video = Uri.parse(list[i + by])
        a = -1; b = -1
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverrides().build()
        player.setMediaItem(MediaItem.fromUri(video), prefs.getLong(video.toString(), 0))
        player.prepare()
        player.play()
        showInfo()
    }

    private fun showControls() {
        handler.removeCallbacks(hide)
        controls.visibility = if (locked) View.GONE else View.VISIBLE
        unlock.visibility = if (locked) View.VISIBLE else View.GONE
        handler.postDelayed(hide, 3500)
    }

    override fun onWindowFocusChanged(focus: Boolean) {
        super.onWindowFocusChanged(focus)
        if (focus) window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }

    private fun chooseTrack(type: Int) {
        val labels = mutableListOf("Off")
        val choices = mutableListOf<Pair<TrackGroup, Int>>()
        for (group in player.currentTracks.groups.filter { it.type == type }) {
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val f = group.getTrackFormat(i)
                labels += f.label ?: f.language ?: "Track ${choices.size + 1}"
                choices += group.mediaTrackGroup to i
            }
        }
        val isText = type == C.TRACK_TYPE_TEXT
        if (isText) labels += "Open subtitle file…"
        AlertDialog.Builder(this).setTitle(if (isText) "Subtitle" else "Audio track")
            .setItems(labels.toTypedArray()) { _, i ->
                if (isText && i == labels.lastIndex) {
                    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 2)
                } else {
                    val p = player.trackSelectionParameters.buildUpon()
                        .clearOverridesOfType(type).setTrackTypeDisabled(type, i == 0)
                    if (i > 0) p.addOverride(
                        TrackSelectionOverride(choices[i - 1].first, choices[i - 1].second))
                    player.trackSelectionParameters = p.build()
                }
            }.show()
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
                if (locked) return true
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
                if (controls.visibility == View.VISIBLE || unlock.visibility == View.VISIBLE) hide.run() else showControls()
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (locked) return true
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
        handler.removeCallbacksAndMessages(null)
        if (::player.isInitialized) player.release()
        super.onDestroy()
    }
}
