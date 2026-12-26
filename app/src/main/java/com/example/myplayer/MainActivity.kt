package com.example.myplayer

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.TextUtils
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private class Video(val id: Long, val uri: Uri, val name: String, val millis: Long,
                        val bytes: Long, val folderId: String, val folder: String)

    private val accent = Color.parseColor("#7C4DFF")
    private val background = Color.parseColor("#121316")
    private lateinit var header: TextView
    private lateinit var list: ListView
    private var videos = listOf<Video>()
    private var openFolder: String? = null
    private val cache = LruCache<Long, Bitmap>(80)
    private val worker = Executors.newFixedThreadPool(2)
    private val permission =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun allowed() = Build.VERSION.SDK_INT < 23 ||
        checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    override fun onCreate(state: Bundle?) {
        setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(state)
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        window.statusBarColor = background
        header = text("", 22f, Color.WHITE)
        header.setPadding(dp(20), dp(16), dp(20), dp(12))
        header.setOnClickListener { openFolder = null; show() }
        list = ListView(this)
        list.divider = null
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(background)
        root.fitsSystemWindows = true
        root.addView(header)
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        openFolder = state?.getString("folder")
        if (!allowed()) requestPermissions(arrayOf(permission), 1)
    }

    override fun onResume() {
        super.onResume()
        if (allowed()) { load(); show() }
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, results: IntArray) {
        if (allowed()) { load(); show() }
        else Toast.makeText(this, "Video permission venum", Toast.LENGTH_LONG).show()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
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
            "bucket_id", "bucket_display_name")
        contentResolver.query(base, columns, null, null, "date_added DESC")?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                found += Video(id, ContentUris.withAppendedId(base, id), c.getString(1) ?: "Video",
                    c.getLong(2), c.getLong(3), c.getString(4) ?: "", c.getString(5) ?: "Storage")
            }
        }
        videos = found
    }

    private fun show() {
        val inside = videos.filter { it.folderId == openFolder }
        if (inside.isEmpty()) openFolder = null
        if (openFolder == null) {
            val folders = videos.groupBy { it.folderId }.values.sortedBy { it[0].folder.lowercase() }
            header.text = "My Player"
            setRows(folders.size) { i ->
                val f = folders[i]
                val icon = text("▶", 20f, accent)
                icon.gravity = Gravity.CENTER
                row(icon, 56, f[0].folder, "${f.size} videos")
            }
            list.setOnItemClickListener { _, _, i, _ -> openFolder = folders[i][0].folderId; show() }
        } else {
            header.text = "←  ${inside[0].folder}"
            setRows(inside.size) { i ->
                val v = inside[i]
                val s = v.millis / 1000
                val time = if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
                    else "%d:%02d".format(s / 60, s % 60)
                row(thumbnail(v), 120, v.name, "$time  •  ${v.bytes / 1_048_576} MB")
            }
            list.setOnItemClickListener { _, _, i, _ ->
                startActivity(Intent(this, PlayerActivity::class.java).setData(inside[i].uri)
                    .putExtra("list", inside.map { it.uri.toString() }.toTypedArray()))
            }
        }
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

    private fun box() = GradientDrawable().apply {
        setColor(Color.parseColor("#23252B"))
        cornerRadius = dp(10).toFloat()
    }

    private fun row(picture: View, width: Int, title: String, info: String): View {
        picture.background = box()
        picture.clipToOutline = true
        val name = text(title, 15f, Color.WHITE)
        name.maxLines = 2
        name.ellipsize = TextUtils.TruncateAt.END
        val words = LinearLayout(this)
        words.orientation = LinearLayout.VERTICAL
        words.setPadding(dp(14), 0, 0, 0)
        words.addView(name)
        words.addView(text(info, 12f, Color.GRAY))
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
            addView(picture, LinearLayout.LayoutParams(dp(width), dp(if (width > 60) 70 else 52)))
            addView(words, LinearLayout.LayoutParams(0, -2, 1f))
        }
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
