package com.example.myplayer

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private class Video(val id: Long, val uri: Uri, val name: String, val millis: Long,
                        val bytes: Long, val folderId: String, val folder: String, val added: Long, val height: Int)

    private val accent by lazy {
        Color.parseColor(getSharedPreferences("settings", MODE_PRIVATE)
            .getString("accent", "#E6A84A"))
    }
    private val dark = Color.parseColor("#101116")
    private val card = Color.parseColor("#1A1B23")
    private lateinit var header: TextView
    private lateinit var search: EditText
    private lateinit var list: ListView
    private lateinit var nav: LinearLayout
    private var videos = listOf<Video>()
    private var renameUri: Uri? = null
    private var renameTo = ""
    private var tab = 1 // Home, Folders, Favorites, Recent
    private val favourites by lazy { getSharedPreferences("favourites", MODE_PRIVATE) }
    private var openFolder: String? = null
    private val cache = LruCache<Long, Bitmap>(80)
    private val worker = Executors.newFixedThreadPool(2)
    private val prefs by lazy { getSharedPreferences("resume", MODE_PRIVATE) }
    private val permission =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun allowed() = Build.VERSION.SDK_INT < 23 ||
        checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    override fun onCreate(state: Bundle?) {
        setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(state)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        window.statusBarColor = dark
        window.navigationBarColor = dark
        tab = state?.getInt("tab", 1) ?: 1
        openFolder = state?.getString("folder")

        header = text("", 22f, Color.WHITE)
        header.typeface = Typeface.DEFAULT_BOLD
        header.maxLines = 1
        header.ellipsize = TextUtils.TruncateAt.END
        header.setOnClickListener { if (openFolder != null) { openFolder = null; show() } }
        search = EditText(this)
        search.hint = "Search videos"
        search.setSingleLine()
        search.setTextColor(Color.WHITE)
        search.setHintTextColor(Color.parseColor("#A9A5B8"))
        search.visibility = View.GONE
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { show() }
            override fun afterTextChanged(s: Editable?) {}
        })
        val find = text("⌕", 30f, Color.WHITE)
        find.setPadding(dp(16), 0, 0, 0)
        find.setOnClickListener {
            if (search.visibility == View.GONE) {
                search.visibility = View.VISIBLE
                search.requestFocus()
            } else {
                search.visibility = View.GONE
                search.setText("")
            }
        }
        val bar = LinearLayout(this)
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(dp(20), dp(12), dp(20), dp(8))
        bar.addView(header, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(find)
        val link = text("URL", 14f, Color.WHITE)
        link.typeface = Typeface.DEFAULT_BOLD
        link.setPadding(dp(18), dp(8), 0, dp(8))
        link.setOnClickListener { openLink() }
        bar.addView(link)
        val order = text("⇅", 24f, Color.WHITE)
        order.setPadding(dp(18), 0, 0, 0)
        order.setOnClickListener { chooseSort() }
        bar.addView(order)
        val scan = ImageView(this)
        scan.setImageDrawable(scanIcon())
        scan.contentDescription = "Scan for videos"
        scan.setPadding(dp(14), dp(8), 0, dp(8))
        scan.setOnClickListener { scanVideos() }
        bar.addView(scan, LinearLayout.LayoutParams(dp(38), dp(40)))
        val gear = text("⚙", 24f, Color.WHITE)
        gear.setPadding(dp(18), 0, 0, 0)
        gear.setOnClickListener { showSettings() }
        bar.addView(gear)

        list = ListView(this)
        list.divider = null
        nav = LinearLayout(this)
        nav.background = shape(card, 32)
        nav.setPadding(dp(8), dp(6), dp(8), dp(6))

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(dark)
        root.fitsSystemWindows = true
        root.addView(bar)
        root.addView(search)
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        val navAt = LinearLayout.LayoutParams(-1, -2)
        navAt.setMargins(dp(12), dp(6), dp(12), dp(10))
        root.addView(nav, navAt)
        setContentView(root)
        if (state == null) showSplash()
        if (!allowed()) requestPermissions(arrayOf(permission), 1)
    }

    override fun onResume() {
        super.onResume()
        if (allowed()) {
            // Keep the list where it was after returning from the player
            val at = if (list.adapter != null) list.onSaveInstanceState() else null
            load()
            show()
            if (at != null) list.onRestoreInstanceState(at)
        }
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, results: IntArray) {
        if (allowed()) { load(); show() }
        else Toast.makeText(this, "Video permission is required", Toast.LENGTH_LONG).show()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putInt("tab", tab)
        out.putString("folder", openFolder)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (openFolder != null) { openFolder = null; show() } else super.onBackPressed()
    }

    private fun load() {
        val found = mutableListOf<Video>()
        val base = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val columns = arrayOf("_id", "_display_name", "duration", "_size",
            "bucket_id", "bucket_display_name", "date_added", "height")
        contentResolver.query(base, columns, null, null, "date_added DESC")?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                found += Video(id, ContentUris.withAppendedId(base, id), c.getString(1) ?: "Video",
                    c.getLong(2), c.getLong(3), c.getString(4) ?: "",
                    c.getString(5) ?: "Storage", c.getLong(6), c.getInt(7))
            }
        }
        videos = found
    }

    private fun show() {
        showNav()
        val words = search.text.toString().trim()
        val folders = tab == 1 && openFolder == null && words.isEmpty()
        if (folders) {
            list.onItemLongClickListener = null
            header.text = android.text.SpannableString("VIBE PLAY").apply {
                setSpan(android.text.style.ForegroundColorSpan(accent), 5, 9, 0)
            }
            val groups = videos.groupBy { it.folderId }.values.sortedBy { it[0].folder.lowercase() }
            setRows(groups.size) { i ->
                val g = groups[i]
                val icon = View(this)
                icon.background = folderIcon()
                val arrow = text("›", 24f, Color.parseColor("#A9A5B8"))
                val item = row(icon, 48, 40, g[0].folder,
                    if (g.size == 1) "1 video" else "${g.size} videos", arrow)
                item.background = android.graphics.drawable.InsetDrawable(
                    shape(card, 14), dp(12), dp(4), dp(12), dp(4))
                item.setPadding(dp(28), dp(14), dp(28), dp(14))
                item
            }
            list.setOnItemClickListener { _, _, i, _ -> openFolder = groups[i][0].folderId; show() }
            return
        }
        var shown = when {
            tab == 2 -> videos.filter { favourites.contains(it.uri.toString()) }
            tab == 3 -> videos.filter { prefs.contains("at:${it.uri}") }
                .sortedByDescending { prefs.getLong("at:${it.uri}", 0) }
            tab == 1 && openFolder != null -> videos.filter { it.folderId == openFolder }
            else -> videos
        }
        if (words.isNotEmpty()) shown = shown.filter { it.name.contains(words, true) }
        // Recent stays in watched order
        if (tab != 3) shown = when (getSharedPreferences("settings", MODE_PRIVATE).getInt("sort", 0)) {
            1 -> shown.sortedBy { it.added }
            2 -> shown.sortedBy { it.name.lowercase() }
            3 -> shown.sortedByDescending { it.bytes }
            4 -> shown.sortedByDescending { it.millis }
            else -> shown
        }
        header.text = when {
            tab == 2 -> "Favorites"
            tab == 3 -> "Recent"
            tab == 1 && openFolder != null -> "←  ${shown.firstOrNull()?.folder ?: "Folder"}"
            else -> "Videos"
        }
        setRows(shown.size) { i ->
            val v = shown[i]
            val key = v.uri.toString()
            val liked = favourites.contains(key)
            val heart = text(if (liked) "♥" else "♡", 16f,
                if (liked) accent else Color.parseColor("#A9A5B8"))
            heart.setPadding(dp(10), dp(10), 0, dp(10))
            heart.isFocusable = false
            heart.setOnClickListener {
                if (liked) favourites.edit().remove(key).apply()
                else favourites.edit().putBoolean(key, true).apply()
                val at = list.onSaveInstanceState()
                show()
                list.onRestoreInstanceState(at)
            }
            val s = v.millis / 1000
            val length = if (s >= 3600) "${s / 3600}h ${s / 60 % 60}m"
                else if (s >= 60) "${s / 60} min" else "$s sec"
            val quality = if (v.height > 0) "  •  ${v.height}p" else ""
            row(picture(v), 112, 64, v.name, length + quality, heart)
        }
        list.setOnItemLongClickListener { _, _, i, _ -> fileOptions(shown[i]); true }
        list.setOnItemClickListener { _, _, i, _ ->
            startActivity(Intent(this, PlayerActivity::class.java).setData(shown[i].uri)
                .putExtra("list", shown.map { it.uri.toString() }.toTypedArray()))
        }
    }

    // Long press menu. Rename and delete need Android 11 or later.
    private fun fileOptions(v: Video) {
        val choices = if (Build.VERSION.SDK_INT >= 30) arrayOf("Share", "Rename", "Delete")
            else arrayOf("Share")
        android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(v.name)
            .setItems(choices) { _, i ->
                when (i) {
                    0 -> startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND)
                        .setType("video/*").putExtra(Intent.EXTRA_STREAM, v.uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share video"))
                    1 -> rename(v)
                    2 -> if (Build.VERSION.SDK_INT >= 30) // Android asks the user to confirm
                        startIntentSenderForResult(MediaStore.createDeleteRequest(
                            contentResolver, listOf(v.uri)).intentSender, 10, null, 0, 0, 0)
                }
                Unit
            }
            .show()
    }

    private fun rename(v: Video) {
        val ending = v.name.substringAfterLast('.', "")
        val input = EditText(this)
        input.setSingleLine()
        input.setText(v.name.substringBeforeLast('.'))
        android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Rename")
            .setView(input)
            .setPositiveButton("OK") { _, _ ->
                val name = input.text.toString().trim()
                if (Build.VERSION.SDK_INT >= 30 && name.isNotEmpty() && !name.contains('/')) {
                    renameUri = v.uri
                    renameTo = if (ending.isEmpty()) name else "$name.$ending"
                    startIntentSenderForResult(MediaStore.createWriteRequest(
                        contentResolver, listOf(v.uri)).intentSender, 11, null, 0, 0, 0)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        val uri = renameUri
        if (request != 11 || result != RESULT_OK || uri == null) return
        try {
            val values = android.content.ContentValues()
            values.put("_display_name", renameTo)
            contentResolver.update(uri, values, null, null)
        } catch (e: Exception) {
            Toast.makeText(this, "Rename failed", Toast.LENGTH_SHORT).show()
        }
    }

    // Four corner brackets with a play triangle in the middle
    private fun scanIcon() = object : android.graphics.drawable.Drawable() {
        private val pen = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)

        override fun draw(c: android.graphics.Canvas) {
            val u = bounds.width() / 24f
            c.save()
            c.translate(bounds.left.toFloat(), bounds.exactCenterY() - 12 * u)
            c.scale(u, u)
            pen.color = Color.WHITE
            pen.strokeWidth = 2f
            pen.strokeCap = android.graphics.Paint.Cap.ROUND
            pen.style = android.graphics.Paint.Style.STROKE
            for ((x, dx) in listOf(3f to 5f, 21f to -5f))
                for ((y, dy) in listOf(3f to 5f, 21f to -5f)) {
                    c.drawLine(x, y, x + dx, y, pen)
                    c.drawLine(x, y, x, y + dy, pen)
                }
            pen.style = android.graphics.Paint.Style.FILL
            val play = android.graphics.Path()
            play.moveTo(9.5f, 8f)
            play.lineTo(16.5f, 12f)
            play.lineTo(9.5f, 16f)
            play.close()
            c.drawPath(play, pen)
            c.restore()
        }

        override fun setAlpha(alpha: Int) { pen.alpha = alpha }
        override fun setColorFilter(filter: android.graphics.ColorFilter?) { pen.colorFilter = filter }
        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    private var scanning = false

    // Looks through the phone storage and asks Android to add any missed video
    private fun scanVideos() {
        if (scanning || !allowed()) return
        scanning = true
        Toast.makeText(this, "Scanning...", Toast.LENGTH_SHORT).show()
        val before = videos.size
        val context = applicationContext
        Thread {
            val root = android.os.Environment.getExternalStorageDirectory()
            val kinds = setOf("mp4", "mkv", "avi", "mov", "webm", "flv", "3gp", "ts", "m4v",
                "mpg", "mpeg", "wmv")
            val paths = mutableListOf(root.absolutePath)
            root.walkTopDown()
                .onEnter { it == root || (!it.name.startsWith(".") && it.name != "Android") }
                .forEach {
                    if (it.isFile && it.extension.lowercase() in kinds) paths += it.absolutePath
                }
            val left = java.util.concurrent.atomic.AtomicInteger(paths.size)
            android.media.MediaScannerConnection.scanFile(context, paths.toTypedArray(), null) { _, _ ->
                if (left.decrementAndGet() == 0) runOnUiThread {
                    scanning = false
                    if (!isDestroyed) {
                        load()
                        show()
                        val added = videos.size - before
                        Toast.makeText(this,
                            if (added > 0) "New videos found: $added" else "No new videos found",
                            Toast.LENGTH_LONG).show()
                    }
                }
            }
        }.start()
    }

    private fun chooseSort() {
        val settings = getSharedPreferences("settings", MODE_PRIVATE)
        android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Sort videos")
            .setSingleChoiceItems(arrayOf("Newest first", "Oldest first", "Name", "Largest size",
                "Longest"), settings.getInt("sort", 0)) { dialog, i ->
                settings.edit().putInt("sort", i).apply()
                dialog.dismiss()
                show()
            }
            .show()
    }

    // Play a direct video link without downloading it
    private fun openLink() {
        val input = EditText(this)
        input.hint = "https://example.com/video.mp4"
        input.setSingleLine()
        android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Network stream")
            .setView(input)
            .setPositiveButton("Play") { _, _ ->
                val url = input.text.toString().trim()
                if (url.startsWith("http://", true) || url.startsWith("https://", true))
                    startActivity(Intent(this, PlayerActivity::class.java).setData(Uri.parse(url)))
                else Toast.makeText(this, "Enter a link that starts with http or https",
                    Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showSettings() {
        val page = android.app.Dialog(this, android.R.style.Theme_Material_NoActionBar)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(20), dp(12), dp(20), dp(12))

        val title = text("←  Settings", 22f, Color.WHITE)
        title.typeface = Typeface.DEFAULT_BOLD
        title.setPadding(0, 0, 0, dp(20))
        title.setOnClickListener { page.dismiss() }
        root.addView(title)

        val settings = getSharedPreferences("settings", MODE_PRIVATE)
        val resume = Switch(this)
        resume.text = "Resume play"
        resume.textSize = 16f
        resume.setTextColor(Color.WHITE)
        resume.isChecked = settings.getBoolean("resume", true)
        resume.setOnCheckedChangeListener { _, on ->
            settings.edit().putBoolean("resume", on).apply()
        }
        root.addView(resume, LinearLayout.LayoutParams(-1, dp(48)))
        root.addView(text("Continue from where you stopped", 12f,
            Color.parseColor("#A9A5B8")))

        val background = Switch(this)
        background.text = "Background audio"
        background.textSize = 16f
        background.setTextColor(Color.WHITE)
        background.isChecked = settings.getBoolean("background", false)
        background.setOnCheckedChangeListener { _, on ->
            settings.edit().putBoolean("background", on).apply()
            if (on && Build.VERSION.SDK_INT >= 33)
                requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 3)
        }
        root.addView(background, LinearLayout.LayoutParams(-1, dp(48)))
        root.addView(text("Keep playing sound when the screen is off or in another app", 12f,
            Color.parseColor("#A9A5B8")))

        val autoNext = Switch(this)
        autoNext.text = "Auto next"
        autoNext.textSize = 16f
        autoNext.setTextColor(Color.WHITE)
        autoNext.isChecked = settings.getBoolean("autonext", true)
        autoNext.setOnCheckedChangeListener { _, on ->
            settings.edit().putBoolean("autonext", on).apply()
        }
        root.addView(autoNext, LinearLayout.LayoutParams(-1, dp(48)))
        root.addView(text("Play the next video when one ends", 12f, Color.parseColor("#A9A5B8")))

        fun heading(value: String) {
            val t = text(value, 16f, accent)
            t.setPadding(0, dp(28), 0, dp(10))
            root.addView(t)
        }
        fun pills(vararg choices: Pair<String, () -> Unit>) {
            val line = LinearLayout(this)
            for ((name, action) in choices) {
                val pill = text(name, 13f, Color.WHITE)
                pill.gravity = Gravity.CENTER
                pill.background = shape(card, 12)
                pill.setOnClickListener { action() }
                val at = LinearLayout.LayoutParams(0, dp(44), 1f)
                at.setMargins(dp(3), dp(4), dp(3), dp(4))
                line.addView(pill, at)
            }
            root.addView(line)
        }

        heading("Colour theme")
        val themes = listOf("Violet" to "#8C7AE6", "Ice" to "#7EC8F2", "Teal" to "#3DBFA8",
            "Amber" to "#E6A84A", "Rose" to "#E6748F")
        val colours = LinearLayout(this)
        for ((name, hex) in themes) {
            val chosen = Color.parseColor(hex) == accent
            val item = text(if (chosen) "✓\n$name" else "●\n$name", 13f, Color.parseColor(hex))
            item.gravity = Gravity.CENTER
            item.setOnClickListener {
                settings.edit().putString("accent", hex).apply()
                page.dismiss()
                recreate()
            }
            colours.addView(item, LinearLayout.LayoutParams(0, dp(56), 1f))
        }
        root.addView(colours)

        heading("Subtitle style")
        val subs = getSharedPreferences("subs", MODE_PRIVATE)
        val sample = text("Subtitle preview\nThis is how it looks", 16f, Color.WHITE)
        sample.gravity = Gravity.CENTER
        sample.setShadowLayer(4f, 0f, 0f, Color.BLACK)
        val screen = FrameLayout(this)
        screen.background = shape(Color.parseColor("#4A5260"), 14)
        screen.addView(sample, FrameLayout.LayoutParams(-2, -2,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        screen.setPadding(dp(8), dp(8), dp(8), dp(12))
        root.addView(screen, LinearLayout.LayoutParams(-1, dp(150)))
        fun preview() {
            sample.textSize = 16f * subs.getInt("size", 100) / 100f
            sample.setTextColor(subs.getInt("colour", Color.WHITE))
            sample.setBackgroundColor(
                if (subs.getBoolean("box", false)) 0xB0000000.toInt() else Color.TRANSPARENT)
        }
        fun size(by: Int) {
            subs.edit().putInt("size", (subs.getInt("size", 100) + by).coerceIn(50, 200)).apply()
            preview()
        }
        fun colour(value: Int) { subs.edit().putInt("colour", value).apply(); preview() }
        fun box(on: Boolean) { subs.edit().putBoolean("box", on).apply(); preview() }
        pills("A −" to { size(-10) }, "A +" to { size(10) })
        pills("White" to { colour(Color.WHITE) }, "Yellow" to { colour(Color.YELLOW) },
            "Cyan" to { colour(Color.CYAN) })
        pills("No background" to { box(false) }, "Black box" to { box(true) })
        preview()

        val scroll = ScrollView(this)
        scroll.setBackgroundColor(dark)
        scroll.fitsSystemWindows = true
        scroll.addView(root)
        page.setContentView(scroll)
        page.window?.statusBarColor = dark
        page.window?.navigationBarColor = dark
        page.show()
    }

    private fun showSplash() {
        val splash = android.app.Dialog(this, android.R.style.Theme_Material_NoActionBar)
        val name = text("", 34f, Color.WHITE)
        name.text = android.text.SpannableString("VIBE PLAY").apply {
            setSpan(android.text.style.ForegroundColorSpan(accent), 5, 9, 0)
        }
        name.typeface = Typeface.DEFAULT_BOLD
        name.gravity = Gravity.CENTER
        name.setBackgroundColor(dark)
        splash.setContentView(name, ViewGroup.LayoutParams(-1, -1))
        splash.window?.statusBarColor = dark
        splash.window?.navigationBarColor = dark
        splash.show()
        window.decorView.postDelayed({ if (splash.isShowing) splash.dismiss() }, 900)
    }

    private fun showNav() {
        nav.removeAllViews()
        nav.isBaselineAligned = false
        listOf("Home", "Folders", "Favorites", "Recent").forEachIndexed { i, name ->
            val item = text(name, 12f, if (i == tab) accent else Color.parseColor("#A9A5B8"))
            item.gravity = Gravity.CENTER
            val icon = navIcon(i, item.currentTextColor)
            icon.setBounds(0, 0, dp(20), dp(18))
            item.setCompoundDrawables(null, icon, null, null)
            item.setPadding(0, dp(6), 0, dp(6))
            item.setOnClickListener { tab = i; openFolder = null; show() }
            if (i > 0) nav.addView(item, LinearLayout.LayoutParams(0, -2, 1f))
        }
    }

    private fun navIcon(tabNumber: Int, color: Int): Drawable = object : Drawable() {
        override fun draw(c: Canvas) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.color = color
            p.textAlign = Paint.Align.CENTER
            p.textSize = h * 1.15f
            if (tabNumber == 0) {
                val path = Path()
                path.moveTo(w * 0.05f, h * 0.5f)
                path.lineTo(w * 0.5f, h * 0.05f)
                path.lineTo(w * 0.95f, h * 0.5f)
                path.close()
                c.drawPath(path, p)
                c.drawRect(w * 0.2f, h * 0.45f, w * 0.8f, h * 0.95f, p)
            } else if (tabNumber == 1) {
                c.drawRoundRect(0f, h * 0.1f, w * 0.5f, h * 0.5f, 3f, 3f, p)
                c.drawRoundRect(0f, h * 0.25f, w, h * 0.9f, 5f, 5f, p)
            } else if (tabNumber == 2) {
                c.drawText("♥", w / 2, h * 0.92f, p)
            } else {
                p.style = Paint.Style.STROKE
                p.strokeWidth = h / 10
                c.drawCircle(w / 2, h / 2, h * 0.42f, p)
                c.drawLine(w / 2, h / 2, w / 2, h * 0.27f, p)
                c.drawLine(w / 2, h / 2, w * 0.68f, h / 2, p)
            }
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(filter: ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    private fun setRows(count: Int, make: (Int) -> View) {
        list.adapter = object : BaseAdapter() {
            override fun getCount() = count
            override fun getItem(i: Int) = i
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, old: View?, parent: ViewGroup) = make(i)
        }
    }

    private fun text(value: String, size: Float, color: Int) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
    }

    private fun shape(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun folderIcon(): Drawable = object : Drawable() {
        override fun draw(c: Canvas) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.color = Color.rgb(Color.red(accent) * 3 / 4, Color.green(accent) * 3 / 4,
                Color.blue(accent) * 3 / 4)
            c.drawRoundRect(0f, 0f, w * 0.5f, h * 0.5f, w / 10, w / 10, p)
            p.color = accent
            c.drawRoundRect(0f, h * 0.16f, w, h, w / 8, w / 8, p)
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(filter: ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    private fun row(picture: View, width: Int, height: Int, title: String, info: String,
                    end: View? = null): View {
        val name = text(title, 15f, Color.WHITE)
        name.maxLines = 2
        name.ellipsize = TextUtils.TruncateAt.END
        val words = LinearLayout(this)
        words.orientation = LinearLayout.VERTICAL
        words.setPadding(dp(14), 0, 0, 0)
        words.addView(name)
        words.addView(text(info, 12f, Color.parseColor("#A9A5B8")))
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
            addView(picture, LinearLayout.LayoutParams(dp(width), dp(height)))
            addView(words, LinearLayout.LayoutParams(0, -2, 1f))
            if (end != null) addView(end)
        }
    }

    private fun badge(value: String, color: Int) = text(value, 11f, Color.WHITE).apply {
        background = shape(color, 8)
        setPadding(dp(6), dp(1), dp(6), dp(1))
    }

    // Thumbnail with duration, NEW badge and watched bar
    private fun picture(v: Video): View {
        val box = FrameLayout(this)
        box.background = shape(card, 14)
        box.clipToOutline = true
        box.addView(thumbnail(v), FrameLayout.LayoutParams(-1, -1))
        val s = v.millis / 1000
        val time = if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
            else "%d:%02d".format(s / 60, s % 60)
        val timeAt = FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END)
        timeAt.setMargins(0, 0, dp(6), dp(8))
        box.addView(badge(time, 0xCC000000.toInt()), timeAt)
        val watched = prefs.getLong(v.uri.toString(), 0)
        val recent = System.currentTimeMillis() / 1000 - v.added < 7 * 86400
        if (recent && !prefs.contains(v.uri.toString())) {
            val newAt = FrameLayout.LayoutParams(-2, -2)
            newAt.setMargins(dp(6), dp(6), 0, 0)
            box.addView(badge("NEW", accent), newAt)
        }
        if (watched > 0 && v.millis > 0) {
            val line = View(this)
            line.setBackgroundColor(accent)
            val width = (dp(112) * watched / v.millis).toInt()
            box.addView(line, FrameLayout.LayoutParams(width, dp(3), Gravity.BOTTOM))
        }
        return box
    }

    private fun thumbnail(v: Video): ImageView {
        val image = ImageView(this)
        image.scaleType = ImageView.ScaleType.CENTER_CROP
        val saved = cache.get(v.id)
        if (saved != null) image.setImageBitmap(saved)
        else worker.execute {
            val bitmap = try {
                if (Build.VERSION.SDK_INT >= 29)
                    contentResolver.loadThumbnail(v.uri, Size(320, 180), null)
                else @Suppress("DEPRECATION") MediaStore.Video.Thumbnails.getThumbnail(
                    contentResolver, v.id, MediaStore.Video.Thumbnails.MINI_KIND, null)
            } catch (e: Exception) { null }
            if (bitmap != null) {
                cache.put(v.id, bitmap)
                runOnUiThread { image.setImageBitmap(bitmap) }
            }
        }
        return image
    }
}
