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
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlin.math.abs

class PlayerActivity : Activity() {
    private lateinit var player: ExoPlayer
    private lateinit var view: PlayerView
    private lateinit var video: Uri
    private val prefs by lazy { getSharedPreferences("resume", MODE_PRIVATE) }
    private val handler = Handler(Looper.getMainLooper())
    private val accent by lazy {
        Color.parseColor(getSharedPreferences("settings", MODE_PRIVATE)
            .getString("accent", "#E6A84A"))
    }
    private lateinit var controls: FrameLayout
    private lateinit var unlock: ImageView
    private lateinit var playButton: ImageView
    private lateinit var seek: SeekBar
    private lateinit var now: TextView
    private lateinit var total: TextView
    private var locked = false
    private var normalSpeed = 0f
    private var follow = false
    private val sized = mutableListOf<View>()
    private val edges = mutableListOf<View>()
    private lateinit var hud: TextView
    private lateinit var leftBar: LinearLayout
    private lateinit var rightBar: LinearLayout
    private val hideHud = Runnable {
        hud.visibility = View.GONE
        leftBar.visibility = View.GONE
        rightBar.visibility = View.GONE
    }
    private var dragging = false
    private var inPopup = false
    private var picking = false
    // Voice sync: positive plays the voice later, negative earlier
    @Volatile private var delayUs = 0L
    @Volatile private var subDelayUs = 0L
    private val syncPrefs by lazy { getSharedPreferences("sync", MODE_PRIVATE) }
    private var equalizer: android.media.audiofx.Equalizer? = null
    private var list = arrayOf<String>()
    private lateinit var heading: TextView
    private lateinit var details: TextView
    private lateinit var panel: LinearLayout
    private val audio by lazy { getSystemService(AUDIO_SERVICE) as AudioManager }
    private val sleep = Runnable { player.pause() }
    private val hide = Runnable {
        controls.visibility = View.GONE
        unlock.visibility = View.GONE
        panel.visibility = View.GONE
        liftSubtitles(false)
    }
    private val tick = object : Runnable {
        override fun run() {
            val length = player.duration.coerceAtLeast(0)
            total.text = time(length)
            if (!dragging) {
                seek.max = length.toInt()
                seek.progress = player.currentPosition.toInt()
                now.text = time(player.currentPosition)
            }
            playButton.setImageDrawable(icon(
                if (player.playWhenReady && player.playbackState != Player.STATE_ENDED) "pause"
                else "play"))
            handler.postDelayed(this, 300)
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        video = intent.data ?: return finish()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Phone decoders first, FFmpeg for audio they cannot play (EAC3, DTS...)
        delayUs = syncPrefs.getInt(video.toString(), 0) * 1000L
        subDelayUs = syncPrefs.getInt("sub:$video", 0) * 1000L
        val factory = object : DefaultRenderersFactory(this) {
            // Subtitle delay: the subtitle renderer is given a shifted time
            override fun buildTextRenderers(context: android.content.Context,
                    output: androidx.media3.exoplayer.text.TextOutput, outputLooper: Looper,
                    extensionRendererMode: Int, out: ArrayList<Renderer>) {
                val first = out.size
                super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, out)
                for (n in first until out.size) out[n] = object : ForwardingRenderer(out[n]) {
                    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
                        super.render(positionUs - subDelayUs, elapsedRealtimeUs)
                    }
                }
            }

            override fun buildAudioSink(context: android.content.Context,
                    enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink {
                val sink = DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .build()
                // The picture follows the audio clock, so shifting the clock shifts the voice
                return object : ForwardingAudioSink(sink) {
                    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
                        val position = super.getCurrentPositionUs(sourceEnded)
                        return if (position == AudioSink.CURRENT_POSITION_NOT_SET) position
                        else position + delayUs
                    }
                }
            }
        }
        val renderers = factory
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
        player = ExoPlayer.Builder(this, renderers).build()
        // Pause for calls / other apps, and when headphones are removed
        player.setAudioAttributes(AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        player.setHandleAudioBecomingNoisy(true)
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state != Player.STATE_ENDED) return
                val auto = getSharedPreferences("settings", MODE_PRIVATE)
                    .getBoolean("autonext", true)
                val i = list.indexOf(video.toString())
                if (auto && i >= 0 && i + 1 < list.size) step(1) else stopKeeping()
            }
            override fun onPlayerError(error: PlaybackException) {
                Toast.makeText(this@PlayerActivity,
                    "Cannot play this video: ${error.errorCodeName}", Toast.LENGTH_LONG).show()
            }
        })
        setupEqualizer()
        view = PlayerView(this)
        view.player = player
        view.useController = false
        view.setBackgroundColor(Color.BLACK)
        view.setShutterBackgroundColor(Color.BLACK)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.BLACK))
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        list = intent.getStringArrayExtra("list") ?: arrayOf()
        if (android.os.Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        build()
        resize()
        applyStyle()
        showInfo()
        setupGestures()
        player.setMediaItem(MediaItem.fromUri(video), startAt())
        player.prepare()
        player.play()
        handler.post(tick)
        showControls()
    }

    // After the video ends, play starts it again from the beginning
    private fun playPause() {
        if (player.playbackState == Player.STATE_ENDED) {
            player.seekTo(0)
            player.play()
        } else if (player.playWhenReady) player.pause() else player.play()
    }

    // Saved position, or the beginning when Resume is off in Settings
    private fun startAt(): Long =
        // Live streams should open at the live point
        if (video.toString().contains(".m3u8")) C.TIME_UNSET
        else if (getSharedPreferences("settings", MODE_PRIVATE).getBoolean("resume", true))
            prefs.getLong(video.toString(), 0)
        else 0L

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun time(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
        else "%02d:%02d".format(s / 60, s % 60)
    }

    private fun shape(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(24).toFloat()
        setStroke(dp(1), (accent and 0x00FFFFFF) or 0x55000000)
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
                "hold" -> {
                    c.drawRoundRect(4f, 2f, 15f, 20f, 2f, 2f, p)
                    p.style = Paint.Style.FILL
                    c.drawRoundRect(12f, 15f, 22f, 22f, 1.5f, 1.5f, p)
                    p.style = Paint.Style.STROKE
                    c.drawArc(14f, 10f, 20f, 18f, 180f, 180f, false, p)
                }
                "auto" -> {
                    c.save(); c.rotate(-45f, 12f, 12f)
                    c.drawRoundRect(8f, 5f, 16f, 19f, 2f, 2f, p)
                    c.restore()
                    c.drawArc(2f, 2f, 22f, 22f, -70f, 50f, false, p)
                    c.drawArc(2f, 2f, 22f, 22f, 110f, 50f, false, p)
                }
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
                "forward", "rewind" -> {
                    val ahead = name == "forward"
                    c.drawArc(4f, 4f, 20f, 20f, if (ahead) -50f else -90f, 320f, false, p)
                    val x = if (ahead) 17f else 7f
                    val d = if (ahead) -4f else 4f
                    line(x, 5.9f, x + d, 5.9f); line(x, 5.9f, x, 2f)
                    p.style = Paint.Style.FILL
                    p.textSize = 7f
                    p.textAlign = Paint.Align.CENTER
                    c.drawText("10", 12f, 14.5f, p)
                }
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
                    c.drawRoundRect(3f, 3f, 11f, 19f, 2f, 2f, p)
                    c.drawRoundRect(3f, 12f, 21f, 20f, 2f, 2f, p)
                    c.drawArc(8f, 4f, 19f, 15f, 270f, 90f, false, p)
                    line(19f, 9.5f, 16.5f, 7.5f); line(19f, 9.5f, 21.5f, 7f)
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

    private fun fade(from: GradientDrawable.Orientation) =
        GradientDrawable(from, intArrayOf(0xCC000000.toInt(), 0))

    private fun build() {
        controls = FrameLayout(this)

        val top = LinearLayout(this)
        top.orientation = LinearLayout.VERTICAL
        top.background = fade(GradientDrawable.Orientation.TOP_BOTTOM)
        top.setPadding(dp(8), dp(12), dp(8), dp(24))
        val bar = capsule()
        bar.background = null
        bar.addView(button("back", 52) { finish() })
        val words = LinearLayout(this)
        words.orientation = LinearLayout.VERTICAL
        heading = label("")
        heading.textSize = 18f
        details = label("")
        details.textSize = 13f
        details.setTextColor(Color.LTGRAY)
        for (t in listOf(heading, details)) {
            t.maxLines = 1
            t.ellipsize = android.text.TextUtils.TruncateAt.END
            t.gravity = Gravity.START
            words.addView(t)
        }
        bar.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(button("audio", 52) { chooseTrack(C.TRACK_TYPE_AUDIO) })
        bar.addView(button("subtitle", 52) { chooseTrack(C.TRACK_TYPE_TEXT) })
        val speed = label("1x")
        speed.textSize = 17f
        speed.setOnClickListener {
            val names = arrayOf("0.5x", "0.75x", "1x", "1.25x", "1.5x", "2x")
            AlertDialog.Builder(this).setTitle("Speed").setItems(names) { _, i ->
                player.setPlaybackSpeed(names[i].dropLast(1).toFloat())
                speed.text = names[i]
            }.show()
            showControls()
        }
        bar.addView(speed, LinearLayout.LayoutParams(dp(48), dp(48)))
        bar.addView(button("more", 52) {
            panel.visibility = if (panel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        })
        top.addView(bar)

        panel = capsule()
        panel.visibility = View.GONE
        fun tile(value: String, action: (TextView) -> Unit) = label(value).apply {
            layoutParams = LinearLayout.LayoutParams(dp(64), dp(52))
            setOnClickListener {
                action(this)
                panel.visibility = View.GONE
                showControls()
            }
        }
        panel.addView(tile("Sleep\ntimer") { _ ->
            val minutes = intArrayOf(0, 15, 30, 60)
            AlertDialog.Builder(this).setTitle("Sleep timer")
                .setItems(arrayOf("Off", "15 min", "30 min", "60 min")) { _, i ->
                    handler.removeCallbacks(sleep)
                    if (i > 0) handler.postDelayed(sleep, minutes[i] * 60_000L)
                }.show()
        })
        panel.addView(tile("Screen\nshot") { _ -> screenshot() })
        panel.addView(tile("Book\nmark") { _ -> showMarks() })
        panel.addView(tile("Audio\nEQ") { _ -> showEqualizer() })
        if (android.os.Build.VERSION.SDK_INT >= 26)
            panel.addView(tile("Popup") { _ -> popup() })
        val panelAt = LinearLayout.LayoutParams(-2, -2)
        panelAt.gravity = Gravity.END
        top.addView(panel, panelAt)
        controls.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        val bottom = LinearLayout(this)
        bottom.orientation = LinearLayout.VERTICAL
        bottom.background = fade(GradientDrawable.Orientation.BOTTOM_TOP)
        bottom.setPadding(dp(8), dp(32), dp(8), dp(12))
        bottom.isClickable = true
        val timeline = LinearLayout(this)
        timeline.gravity = Gravity.CENTER_VERTICAL
        now = label("00:00")
        total = label("00:00")
        seek = SeekBar(this)
        seek.progressTintList = android.content.res.ColorStateList.valueOf(accent)
        seek.thumbTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser) { player.seekTo(value.toLong()); now.text = time(value.toLong()) }
            }
            override fun onStartTrackingTouch(s: SeekBar) {
                dragging = true
                handler.removeCallbacks(hide)
            }
            override fun onStopTrackingTouch(s: SeekBar) { dragging = false; showControls() }
        })
        timeline.addView(now)
        timeline.addView(seek, LinearLayout.LayoutParams(0, -2, 1f))
        timeline.addView(total)
        bottom.addView(timeline, LinearLayout.LayoutParams(-1, -2))

        val row = LinearLayout(this)
        row.gravity = Gravity.CENTER_VERTICAL
        fun add(child: View, size: Int = 40, weight: Float = 1f) {
            val cell = FrameLayout(this)
            cell.addView(child, FrameLayout.LayoutParams(dp(size), dp(size), Gravity.CENTER))
            row.addView(cell, LinearLayout.LayoutParams(0, -2, weight))
            sized += child
        }
        add(button("lock", 40) { locked = true })
        add(button("prev", 40) { step(-1) })
        playButton = button("pause", 56) { playPause() }
        playButton.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setStroke(dp(2), accent)
        }
        add(playButton, 56, 1.4f)
        add(button("next", 40) { step(1) })
        add(button("fit", 40) {
            view.resizeMode =
                if (view.resizeMode == AspectRatioFrameLayout.RESIZE_MODE_FIT)
                    AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                else AspectRatioFrameLayout.RESIZE_MODE_FIT
        })
        bottom.addView(row, LinearLayout.LayoutParams(-1, -2))
        edges += listOf(top, bottom)
        controls.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        val side = LinearLayout(this)
        side.orientation = LinearLayout.VERTICAL
        fun say(text: String) {
            hud.text = text
            hud.visibility = View.VISIBLE
            handler.removeCallbacks(hideHud)
            handler.postDelayed(hideHud, 1200)
        }
        fun upright() = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        val turn = button("rotate", 52) {
            follow = false
            requestedOrientation =
                if (upright()) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        }
        turn.setOnLongClickListener {
            follow = !follow
            requestedOrientation = when {
                follow -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
                upright() -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
            say(if (follow) "Auto rotate" else "Orientation locked")
            showControls()
            true
        }
        turn.background = shape(0x99000000.toInt())
        side.addView(turn, LinearLayout.LayoutParams(dp(52), dp(52)))
        controls.addView(side, FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL))
        edges += side

        unlock = button("lock", 56) { locked = false }
        unlock.background = shape(accent)
        unlock.visibility = View.GONE
        hud = label("")
        hud.textSize = 26f
        hud.typeface = Typeface.DEFAULT_BOLD
        hud.setShadowLayer(8f, 0f, 2f, Color.BLACK)
        hud.visibility = View.GONE
        val root = FrameLayout(this)
        root.addView(view)
        root.addView(controls)
        val hudAt = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        hudAt.topMargin = dp(72)
        root.addView(hud, hudAt)
        leftBar = levelBar()
        rightBar = levelBar()
        for ((bar, edge) in listOf(leftBar to Gravity.START, rightBar to Gravity.END)) {
            val at = FrameLayout.LayoutParams(dp(56), -2, edge or Gravity.CENTER_VERTICAL)
            at.setMargins(dp(40), 0, dp(40), 0)
            root.addView(bar, at)
        }
        root.addView(unlock, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER))
        setContentView(root)
    }

    private fun resize() {
        val wide = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        for (child in sized) {
            val size = if (child === playButton) { if (wide) 76 else 56 } else { if (wide) 56 else 42 }
            child.layoutParams = FrameLayout.LayoutParams(dp(size), dp(size), Gravity.CENTER)
            if (child is ImageView) dp(size / 5).let { child.setPadding(it, it, it, it) }
            if (child is TextView) child.textSize = if (wide) 18f else 14f
        }
        // keeps the buttons clear of the notch and rounded corners
        val side = dp(if (wide) 36 else 8)
        for (edge in edges) edge.setPadding(side, edge.paddingTop, side, edge.paddingBottom)
    }

    override fun onConfigurationChanged(config: Configuration) {
        super.onConfigurationChanged(config)
        if (::controls.isInitialized) resize()
    }

    private fun levelBar() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        visibility = View.GONE
        val number = label("")
        number.textSize = 16f
        number.setPadding(0, 0, 0, dp(8))
        number.setShadowLayer(8f, 0f, 2f, Color.BLACK)
        addView(number)
        val track = FrameLayout(context)
        track.background = shape(0x66FFFFFF)
        track.clipToOutline = true
        val fill = View(context)
        fill.setBackgroundColor(Color.WHITE)
        track.addView(fill, FrameLayout.LayoutParams(-1, 0, Gravity.BOTTOM))
        addView(track, LinearLayout.LayoutParams(dp(6), dp(150)))
    }

    private fun level(bar: LinearLayout, fraction: Float, text: String) {
        (bar.getChildAt(0) as TextView).text = text
        val fill = (bar.getChildAt(1) as FrameLayout).getChildAt(0)
        fill.layoutParams =
            FrameLayout.LayoutParams(-1, (dp(150) * fraction).toInt(), Gravity.BOTTOM)
        hud.visibility = View.GONE
        bar.visibility = View.VISIBLE
        handler.removeCallbacks(hideHud)
        handler.postDelayed(hideHud, 800)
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
        details.text = if (video.scheme?.startsWith("http") == true) "Network stream"
            else "%.2f GB".format(size / 1_073_741_824.0)
    }

    private fun step(by: Int) {
        val i = list.indexOf(video.toString())
        if (i < 0 || i + by !in list.indices) return
        // A finished video starts from the beginning next time
        val watched = if (player.playbackState == Player.STATE_ENDED) 0L else player.currentPosition
        prefs.edit().putLong(video.toString(), watched)
            .putLong("at:$video", System.currentTimeMillis()).apply()
        video = Uri.parse(list[i + by])
        subDelayUs = syncPrefs.getInt("sub:$video", 0) * 1000L
        delayUs = syncPrefs.getInt(video.toString(), 0) * 1000L
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverrides().build()
        player.setMediaItem(MediaItem.fromUri(video), startAt())
        player.prepare()
        player.play()
        showInfo()
    }

    private val eqPrefs by lazy { getSharedPreferences("eq", MODE_PRIVATE) }

    private fun setupEqualizer() {
        try {
            val eq = android.media.audiofx.Equalizer(0, player.audioSessionId)
            for (i in 0 until eq.numberOfBands)
                eq.setBandLevel(i.toShort(), eqPrefs.getInt("band$i", 0).toShort())
            eq.enabled = true
            equalizer = eq
        } catch (e: Exception) { equalizer = null }
    }

    private fun showEqualizer() {
        val eq = equalizer
        if (eq == null) {
            Toast.makeText(this, "Equalizer is not supported on this phone", Toast.LENGTH_SHORT).show()
            return
        }
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(16), dp(8), dp(16), dp(8))
        val low = eq.bandLevelRange[0].toInt()
        val high = eq.bandLevelRange[1].toInt()
        val bars = mutableListOf<SeekBar>()
        for (i in 0 until eq.numberOfBands) {
            val band = i.toShort()
            val hz = eq.getCenterFreq(band) / 1000
            val kind = if (hz < 250) "Bass" else if (hz < 4000) "Voice" else "Treble"
            box.addView(label(kind + "  •  " + if (hz >= 1000) "${hz / 1000} kHz" else "$hz Hz"))
            val bar = SeekBar(this)
            bar.max = high - low
            bar.progress = eq.getBandLevel(band) - low
            bar.progressTintList = android.content.res.ColorStateList.valueOf(accent)
            bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, value: Int, fromUser: Boolean) {
                    eq.setBandLevel(band, (value + low).toShort())
                    eqPrefs.edit().putInt("band$i", value + low).apply()
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
            bars += bar
            box.addView(bar, LinearLayout.LayoutParams(-1, dp(40)))
        }
        // One-tap sound styles. Gain is in millibels for each frequency in Hz.
        fun preset(gain: (Int) -> Int) {
            for ((i, bar) in bars.withIndex()) {
                val hz = eq.getCenterFreq(i.toShort()) / 1000
                bar.progress = gain(hz).coerceIn(low, high) - low
            }
        }
        val styles = listOf<Pair<String, (Int) -> Int>>(
            "Normal" to { _ -> 0 },
            "Bass" to { hz -> if (hz <= 120) 600 else if (hz <= 400) 350 else 0 },
            "Treble" to { hz -> if (hz >= 10000) 600 else if (hz >= 3000) 400 else 0 },
            "Voice" to { hz ->
                if (hz < 200) -200 else if (hz < 600) 100 else if (hz <= 4000) 450 else 0 },
            "Chill" to { hz ->
                if (hz <= 120) 200 else if (hz <= 400) 100 else if (hz <= 1500) 0
                else if (hz <= 5000) -100 else -250 })
        var line = LinearLayout(this)
        for ((n, style) in styles.withIndex()) {
            if (n % 3 == 0) {
                line = LinearLayout(this)
                box.addView(line, n / 3)
            }
            val pill = label(style.first)
            pill.background = shape(0xFF3A3550.toInt())
            pill.setOnClickListener { preset(style.second) }
            val at = LinearLayout.LayoutParams(0, dp(44), 1f)
            at.setMargins(dp(3), dp(3), dp(3), dp(3))
            line.addView(pill, at)
        }
        val scroll = ScrollView(this)
        scroll.addView(box)
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Equalizer").setView(scroll).setPositiveButton("Done", null)
        sidePanel(dialog.show())
    }

    private fun delayPanel(title: String, key: String, stepMs: Int, start: Long,
                           onChange: (Long) -> Unit) {
        var current = start
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(16), dp(8), dp(16), dp(8))
        val value = label("")
        value.textSize = 22f
        box.addView(value, LinearLayout.LayoutParams(-1, dp(56)))
        fun refresh() { value.text = "%+.1f sec".format(current / 1_000_000.0) }
        fun change(ms: Int) {
            val to = ms.coerceIn(-10000, 10000)
            current = to * 1000L
            onChange(current)
            syncPrefs.edit().putInt(key, to).apply()
            player.seekTo(player.currentPosition)
            refresh()
        }
        fun pill(name: String, action: () -> Unit) {
            val view = label(name)
            view.background = shape(0xFF3A3550.toInt())
            view.setOnClickListener { action() }
            val at = LinearLayout.LayoutParams(-1, dp(48))
            at.setMargins(0, dp(4), 0, dp(4))
            box.addView(view, at)
        }
        pill("$title comes early") { change((current / 1000).toInt() + stepMs) }
        pill("$title comes late") { change((current / 1000).toInt() - stepMs) }
        pill("Reset") { change(0) }
        refresh()
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("$title sync").setView(box).setPositiveButton("Done", null).show()
        dialog.window?.setDimAmount(0f)
        sidePanel(dialog)
    }

    private fun liftSubtitles(up: Boolean) {
        view.subtitleView?.setBottomPaddingFraction(if (up) 0.32f else 0.08f)
    }

    private fun showControls() {
        if (inPopup) { hide.run(); return }
        liftSubtitles(!locked)
        handler.removeCallbacks(hide)
        controls.visibility = if (locked) View.GONE else View.VISIBLE
        unlock.visibility = if (locked) View.VISIBLE else View.GONE
        handler.postDelayed(hide, 3500)
    }

    override fun onWindowFocusChanged(focus: Boolean) {
        super.onWindowFocusChanged(focus)
        if (focus) window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    }

    private fun trackName(f: Format, number: Int): String {
        val code = f.language
        val language = if (code == null || code == "und") "Track $number"
            else java.util.Locale.forLanguageTag(code).getDisplayLanguage(java.util.Locale.ENGLISH)
        val codec = when (f.sampleMimeType) {
            MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "DD+"
            MimeTypes.AUDIO_AC3 -> "DD"
            MimeTypes.AUDIO_AAC -> "AAC"
            MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD -> "DTS"
            else -> ""
        }
        val channels = when (f.channelCount) { 2 -> "2.0"; 6 -> "5.1"; 8 -> "7.1"; else -> "" }
        val info = "$codec $channels".trim()
        val first = if (info.isEmpty()) language else "$language  •  $info"
        return f.label?.let { "$first\n$it" } ?: first
    }

    private fun chooseTrack(type: Int) {
        val labels = mutableListOf("Off")
        val choices = mutableListOf<Pair<TrackGroup, Int>>()
        var selected = 0
        for (group in player.currentTracks.groups.filter { it.type == type }) {
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                choices += group.mediaTrackGroup to i
                labels += trackName(group.getTrackFormat(i), choices.size)
                if (group.isTrackSelected(i)) selected = choices.size
            }
        }
        val isText = type == C.TRACK_TYPE_TEXT
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(if (isText) "Subtitle" else "Audio track")
            .setSingleChoiceItems(labels.toTypedArray(), selected) { d, i ->
                val p = player.trackSelectionParameters.buildUpon()
                    .clearOverridesOfType(type).setTrackTypeDisabled(type, i == 0)
                if (i > 0) p.addOverride(
                    TrackSelectionOverride(choices[i - 1].first, choices[i - 1].second))
                player.trackSelectionParameters = p.build()
                d.dismiss()
            }
        if (isText) dialog.setNeutralButton("Add") { _, _ -> addSubtitle() }
        if (isText) dialog.setNegativeButton("Style") { _, _ -> chooseStyle() }
        else dialog.setNeutralButton("Voice sync") { _, _ ->
            delayPanel("Voice", video.toString(), 100, delayUs) { delayUs = it }
        }
        if (isText) dialog.setPositiveButton("Delay") { _, _ ->
            delayPanel("Subtitle", "sub:$video", 500, subDelayUs) { subDelayUs = it }
        }
        sidePanel(dialog.show())
    }

    // Puts a dialog on the right side, full height
    private fun sidePanel(dialog: AlertDialog) {
        val w = dialog.window ?: return
        w.setGravity(Gravity.END)
        w.setLayout(minOf(dp(340), resources.displayMetrics.widthPixels),
            WindowManager.LayoutParams.MATCH_PARENT)
        w.setBackgroundDrawable(
            android.graphics.drawable.ColorDrawable(0xF2201D2B.toInt()))
    }

    private val style by lazy { getSharedPreferences("subs", MODE_PRIVATE) }

    private fun applyStyle() {
        val subtitles = view.subtitleView ?: return
        subtitles.setApplyEmbeddedStyles(false)
        subtitles.setApplyEmbeddedFontSizes(false)
        subtitles.setFractionalTextSize(0.0533f * style.getInt("size", 100) / 100f)
        subtitles.setStyle(androidx.media3.ui.CaptionStyleCompat(
            style.getInt("colour", Color.WHITE),
            if (style.getBoolean("box", false)) 0xB0000000.toInt() else Color.TRANSPARENT,
            Color.TRANSPARENT,
            androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_OUTLINE,
            Color.BLACK, null))
    }

    private val bookmarks by lazy { getSharedPreferences("marks", MODE_PRIVATE) }

    private fun marks() =
        HashSet(bookmarks.getStringSet(video.toString(), emptySet()) ?: emptySet())

    private fun showMarks() {
        val times = marks().map { it.toLong() }.sorted()
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(if (times.isEmpty()) "No bookmarks yet" else "Bookmarks")
            .setItems(times.map { time(it) }.toTypedArray()) { _, i -> player.seekTo(times[i]) }
        dialog.setPositiveButton("+ Add here") { _, _ ->
            val set = marks()
            set += player.currentPosition.toString()
            bookmarks.edit().putStringSet(video.toString(), set).apply()
        }
        if (times.isNotEmpty()) dialog.setNeutralButton("Delete all") { _, _ ->
            bookmarks.edit().remove(video.toString()).apply()
        }
        sidePanel(dialog.show())
    }

    // Saves the current video frame to Pictures/MyPlayer
    private fun screenshot() {
        fun say(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
        val surface = view.videoSurfaceView as? SurfaceView
        if (android.os.Build.VERSION.SDK_INT < 29 || surface == null || surface.width == 0) {
            say("Screenshot is not supported on this phone")
            return
        }
        val bitmap = Bitmap.createBitmap(surface.width, surface.height, Bitmap.Config.ARGB_8888)
        PixelCopy.request(surface, bitmap, { result ->
            var saved = false
            if (result == PixelCopy.SUCCESS) try {
                val values = android.content.ContentValues()
                values.put("_display_name", "MyPlayer_${System.currentTimeMillis()}.png")
                values.put("mime_type", "image/png")
                values.put("relative_path", "Pictures/MyPlayer")
                val uri = contentResolver.insert(
                    android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                if (uri != null) contentResolver.openOutputStream(uri)?.use {
                    saved = bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            } catch (e: Exception) { }
            say(if (saved) "Screenshot saved: Pictures/MyPlayer" else "Screenshot failed")
        }, handler)
    }

    private fun chooseStyle() {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(16), dp(8), dp(16), dp(8))
        fun row(title: String, vararg choices: Pair<String, () -> Unit>) {
            box.addView(label(title))
            val line = LinearLayout(this)
            for ((name, action) in choices) {
                val pill = label(name)
                pill.background = shape(0xFF3A3550.toInt())
                pill.setOnClickListener { action(); applyStyle() }
                val at = LinearLayout.LayoutParams(0, dp(44), 1f)
                at.setMargins(dp(4), dp(6), dp(4), dp(14))
                line.addView(pill, at)
            }
            box.addView(line)
        }
        fun size(by: Int) = style.edit()
            .putInt("size", (style.getInt("size", 100) + by).coerceIn(50, 200)).apply()
        fun colour(value: Int) = style.edit().putInt("colour", value).apply()
        row("Text size", "A −" to { size(-10) }, "A +" to { size(10) })
        row("Text colour", "White" to { colour(Color.WHITE) },
            "Yellow" to { colour(Color.YELLOW) }, "Cyan" to { colour(Color.CYAN) })
        row("Background", "None" to { style.edit().putBoolean("box", false).apply() },
            "Black box" to { style.edit().putBoolean("box", true).apply() })
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Subtitle style").setView(box).setPositiveButton("Done", null)
        sidePanel(dialog.show())
    }

    // Left swipe up/down: brightness. Right: volume. Sideways: seek.
    private fun setupGestures() {
        val audio = getSystemService(AUDIO_SERVICE) as AudioManager
        val maxVolume = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        var mode = 0
        var startVolume = 0
        var startBright = 0.5f
        var startPosition = 0L
        fun show(s: String) {
            hud.text = s
            hud.visibility = View.VISIBLE
            handler.removeCallbacks(hideHud)
            handler.postDelayed(hideHud, 800)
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
                if (first.y < dp(48) || first.y > view.height - dp(72) ||
                    first.x < dp(32) || first.x > view.width - dp(32)) return true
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
                        level(leftBar, b, "☀ ${(b * 100).toInt()}")
                    }
                    3 -> {
                        val v = (startVolume + (part * maxVolume).toInt()).coerceIn(0, maxVolume)
                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0)
                        level(rightBar, v.toFloat() / maxVolume, "♪ $v")
                    }
                }
                return true
            }
            override fun onLongPress(e: MotionEvent) {
                if (locked || !player.isPlaying) return
                normalSpeed = player.playbackParameters.speed
                player.setPlaybackSpeed(2f)
                handler.removeCallbacks(hideHud)
                hud.text = "2x  ▶▶"
                hud.visibility = View.VISIBLE
            }
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (controls.visibility == View.VISIBLE || unlock.visibility == View.VISIBLE) hide.run() else showControls()
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (locked) return true
                // Left side: back 10s. Right side: forward 10s. Middle: play or pause.
                if (e.x < view.width / 3) {
                    player.seekTo((player.currentPosition - 10_000).coerceAtLeast(0))
                    show("-10 sec")
                } else if (e.x > view.width * 2 / 3) {
                    player.seekTo(player.currentPosition + 10_000)
                    show("+10 sec")
                } else playPause()
                return true
            }
        })
        view.setOnTouchListener { _, e ->
            detector.onTouchEvent(e)
            val lifted = e.actionMasked == MotionEvent.ACTION_UP ||
                e.actionMasked == MotionEvent.ACTION_CANCEL
            if (lifted && normalSpeed > 0) {
                player.setPlaybackSpeed(normalSpeed)
                normalSpeed = 0f
                hud.visibility = View.GONE
            }
            true
        }
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        val uri = data?.data ?: return
        if (request != 2 || result != RESULT_OK) return
        var name = ""
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) name = it.getString(0)?.lowercase() ?: "" }
        val type = when {
            name.endsWith(".vtt") -> MimeTypes.TEXT_VTT
            name.endsWith(".ass") || name.endsWith(".ssa") -> MimeTypes.TEXT_SSA
            else -> MimeTypes.APPLICATION_SUBRIP
        }
        if (type != MimeTypes.APPLICATION_SUBRIP) { loadSubtitle(uri, type); return }
        askLanguage(uri)
    }

    private fun askLanguage(uri: Uri) {
        val type = MimeTypes.APPLICATION_SUBRIP
        val names = arrayOf("Original", "Tamil", "Hindi", "Telugu", "Kannada")
        val codes = arrayOf("", TranslateLanguage.TAMIL, TranslateLanguage.HINDI,
            TranslateLanguage.TELUGU, TranslateLanguage.KANNADA)
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("English to... (Google Translate)")
            .setItems(names) { _, i ->
                if (i == 0) loadSubtitle(uri, type) else translate(uri, codes[i])
            }
            .show()
    }

    private val online by lazy { getSharedPreferences("online", MODE_PRIVATE) }

    private fun popupBuilder() =
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)

    private fun note(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun addSubtitle() {
        popupBuilder().setTitle("Add subtitle")
            .setItems(arrayOf("From phone", "Download online", "OpenSubtitles account")) { _, i ->
                if (i == 0) {
                    picking = true
                    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 2)
                } else if (i == 1 && online.getString("key", "")!!.isNotEmpty()) searchBox()
                else account()
            }
            .show()
    }

    private fun account() {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), 0)
        fun field(hint: String, saved: String, type: Int): android.widget.EditText {
            val input = android.widget.EditText(this)
            input.hint = hint
            input.inputType = type
            input.setText(online.getString(saved, ""))
            box.addView(input)
            return input
        }
        val plain = android.text.InputType.TYPE_CLASS_TEXT
        val key = field("API key", "key", plain)
        val user = field("Username", "user", plain)
        val pass = field("Password", "pass",
            plain or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD)
        popupBuilder().setTitle("OpenSubtitles.com account").setView(box)
            .setPositiveButton("Save") { _, _ ->
                online.edit().putString("key", key.text.toString().trim())
                    .putString("user", user.text.toString().trim())
                    .putString("pass", pass.text.toString()).apply()
                if (key.text.isNotBlank()) searchBox()
            }
            .setNegativeButton("Cancel", null).show()
    }

    // Runs on a background thread. Sends JSON when a body is given.
    private fun api(path: String, body: org.json.JSONObject?, token: String?): org.json.JSONObject {
        val link = java.net.URL("https://api.opensubtitles.com/api/v1/$path")
        val web = link.openConnection() as java.net.HttpURLConnection
        web.connectTimeout = 15000
        web.readTimeout = 15000
        web.setRequestProperty("Api-Key", online.getString("key", ""))
        web.setRequestProperty("User-Agent", "VibePlay v1.0")
        web.setRequestProperty("Accept", "application/json")
        if (token != null) web.setRequestProperty("Authorization", "Bearer $token")
        if (body != null) {
            web.doOutput = true
            web.setRequestProperty("Content-Type", "application/json")
            web.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        if (web.responseCode != 200) throw Exception("Error ${web.responseCode}")
        return org.json.JSONObject(web.inputStream.bufferedReader().use { it.readText() })
    }

    private fun background(work: () -> Unit) {
        Thread {
            try { work() } catch (e: Exception) {
                runOnUiThread { if (!isDestroyed) note("Download problem: ${e.message}") }
            }
        }.start()
    }

    private fun searchBox() {
        val input = android.widget.EditText(this)
        input.setSingleLine()
        input.setText(heading.text.toString().substringBeforeLast('.')
            .replace('.', ' ').replace('_', ' '))
        popupBuilder().setTitle("Search English subtitle").setView(input)
            .setPositiveButton("Search") { _, _ -> search(input.text.toString().trim()) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun search(query: String) {
        note("Searching...")
        val started = video
        background {
            val words = java.net.URLEncoder.encode(query.lowercase(), "UTF-8")
            val data = api("subtitles?languages=en&query=$words", null, null).getJSONArray("data")
            val names = mutableListOf<String>()
            val ids = mutableListOf<Long>()
            for (n in 0 until data.length()) {
                val info = data.getJSONObject(n).getJSONObject("attributes")
                val file = info.getJSONArray("files").optJSONObject(0) ?: continue
                names += file.optString("file_name", info.optString("release"))
                ids += file.getLong("file_id")
            }
            runOnUiThread {
                if (isDestroyed || video != started) return@runOnUiThread
                if (ids.isEmpty()) note("No subtitle found. Try a shorter name.")
                else popupBuilder().setTitle("Choose subtitle")
                    .setItems(names.toTypedArray()) { _, i -> download(ids[i]) }.show()
            }
        }
    }

    private fun download(id: Long) {
        note("Downloading...")
        val started = video
        background {
            val user = online.getString("user", "")!!
            val token = if (user.isEmpty()) null else api("login", org.json.JSONObject()
                .put("username", user).put("password", online.getString("pass", "")), null)
                .getString("token")
            val link = api("download", org.json.JSONObject().put("file_id", id), token)
                .getString("link")
            val file = java.io.File(cacheDir, "online.srt")
            java.net.URL(link).openStream().use { from ->
                file.outputStream().use { from.copyTo(it) }
            }
            runOnUiThread {
                if (!isDestroyed && video == started) askLanguage(Uri.fromFile(file))
            }
        }
    }

    // Translates an English .srt line by line on the phone, then shows the result
    private fun translate(uri: Uri, target: String) {
        fun say(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()
        val blocks = try {
            contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
                .removePrefix("\uFEFF").replace("\r", "").trim().split(Regex("\n\\s*\n"))
        } catch (e: Exception) { say("Cannot read this file"); return }
        // Join subtitle pieces of one sentence, so the translator sees the whole meaning
        fun millis(t: String): Long {
            val n = Regex("\\d+").findAll(t).map { it.value.toLong() }.toList()
            return if (n.size < 4) 0 else ((n[0] * 60 + n[1]) * 60 + n[2]) * 1000 + n[3]
        }
        val parts = mutableListOf<Pair<String, String>>()
        var joined = 0
        for (block in blocks) {
            val lines = block.split("\n")
            val at = lines.indexOfFirst { it.contains("-->") }
            if (at < 0) continue
            val words = lines.drop(at + 1).joinToString(" ")
                .replace(Regex("<[^>]*>"), "").trim()
            if (words.isEmpty()) continue
            val time = lines[at].trim()
            val last = parts.lastOrNull()
            val unfinished = last != null && last.second.last() !in ".?!\")]♪" &&
                words.first() !in "-[(♪" && joined < 2 &&
                last.second.length + words.length <= 140 &&
                millis(time.substringBefore("-->")) - millis(last.first.substringAfter("-->")) < 1000
            if (last != null && unfinished) {
                parts[parts.lastIndex] = Pair(
                    last.first.substringBefore("-->") + "-->" + time.substringAfter("-->"),
                    last.second + " " + words)
                joined++
            } else {
                parts += Pair(time, words)
                joined = 0
            }
        }
        val translator = Translation.getClient(TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.ENGLISH).setTargetLanguage(target).build())
        val started = video
        var cancelled = false
        val progress = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Translated by Google")
            .setMessage("Getting language (first time needs internet)...")
            .setNegativeButton("Cancel") { _, _ -> cancelled = true }
            .setCancelable(false).show()
        val result = StringBuilder()
        fun stop(message: String?) {
            translator.close()
            if (isDestroyed) return
            progress.dismiss()
            if (message != null) say(message)
        }
        fun next(n: Int) {
            if (cancelled || isDestroyed || video != started) { stop(null); return }
            if (n == parts.size) {
                val file = java.io.File(cacheDir, "translated_$target.srt")
                file.writeText(result.toString())
                stop(null)
                loadSubtitle(Uri.fromFile(file), MimeTypes.APPLICATION_SUBRIP)
                // Do not start playing if the user has left the app meanwhile
                if (window.decorView.windowVisibility != View.VISIBLE) player.pause()
                return
            }
            progress.setMessage("Translating ${n * 100 / parts.size}%")
            val (time, words) = parts[n]
            translator.translate(words)
                .addOnSuccessListener {
                    result.append("${n + 1}\n$time\n$it\n\n")
                    next(n + 1)
                }
                .addOnFailureListener { stop("Translation failed") }
        }
        translator.downloadModelIfNeeded()
            .addOnSuccessListener { next(0) }
            .addOnFailureListener { stop("Download failed. Check internet.") }
    }

    private fun loadSubtitle(uri: Uri, type: String) {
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
        prefs.edit().putLong(video.toString(), position)
            .putLong("at:$video", System.currentTimeMillis()).apply()
        val keep = !isFinishing && !inPopup && !picking && player.playWhenReady &&
            getSharedPreferences("settings", MODE_PRIVATE).getBoolean("background", false)
        if (!keep) { player.pause(); return }
        try {
            val service = Intent(this, KeepService::class.java)
            if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(service)
            else startService(service)
        } catch (e: Exception) { player.pause() }
    }

    override fun onResume() {
        super.onResume()
        inPopup = false
        picking = false
        stopKeeping()
    }

    private fun stopKeeping() { stopService(Intent(this, KeepService::class.java)) }

    // Small floating window (Android 8 and later)
    private fun popup() {
        if (android.os.Build.VERSION.SDK_INT < 26) return
        val params = android.app.PictureInPictureParams.Builder()
        val size = player.videoSize
        if (size.width > 0 && size.height > 0 &&
            size.width.toFloat() / size.height in 0.42f..2.38f)
            params.setAspectRatio(android.util.Rational(size.width, size.height))
        try {
            inPopup = enterPictureInPictureMode(params.build())
        } catch (e: Exception) { }
        if (inPopup) hide.run()
        else Toast.makeText(this, "Popup is not supported on this phone", Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        stopKeeping()
        equalizer?.release()
        if (::player.isInitialized) player.release()
        super.onDestroy()
    }
}
