package com.example.allplayer

import android.Manifest
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide

class MainActivity : AppCompatActivity() {

    private val videos = mutableListOf<Video>()
    private val rows = mutableListOf<Row>()
    private var folder: String? = null
    private lateinit var adapter: RowAdapter
    private lateinit var empty: TextView

    private val permission = if (Build.VERSION.SDK_INT >= 33)
        Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE

    private val askPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) load() else showEmpty("Video access is needed to list your videos.\nTap here to allow.")
    }

    private val openFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) startPlayer(listOf(uri), listOf(displayName(uri)), 0)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        empty = findViewById(R.id.empty)
        empty.setOnClickListener { askPermission.launch(permission) }

        adapter = RowAdapter(rows) { r ->
            if (r.folder != null) {
                folder = r.folder
                refresh()
            } else {
                val list = videos.filter { it.folder == folder }
                startPlayer(list.map { it.uri }, list.map { it.title }, r.videoIndex)
            }
        }
        findViewById<RecyclerView>(R.id.list).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = this@MainActivity.adapter
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (folder != null) { folder = null; refresh() } else finish()
            }
        })
    }

    override fun onStart() {
        super.onStart()
        if (ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED) load()
        else askPermission.launch(permission)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, "Open file").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        menu.add(0, 2, 1, "Network stream").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            1 -> openFile.launch(arrayOf("video/*", "audio/*", "application/octet-stream"))
            2 -> {
                val input = EditText(this).apply { hint = "http://, https://, rtsp:// ..." }
                AlertDialog.Builder(this).setTitle("Play network stream").setView(input)
                    .setPositiveButton("Play") { _, _ ->
                        val url = input.text.toString().trim()
                        if (url.isNotEmpty()) startPlayer(listOf(Uri.parse(url)), listOf(url), 0)
                    }.setNegativeButton("Cancel", null).show()
            }
        }
        return true
    }

    private fun startPlayer(uris: List<Uri>, titles: List<String>, index: Int) {
        startActivity(Intent(this, PlayerActivity::class.java).apply {
            putStringArrayListExtra("uris", ArrayList(uris.map { it.toString() }))
            putStringArrayListExtra("titles", ArrayList(titles))
            putExtra("index", index)
        })
    }

    private fun displayName(uri: Uri): String =
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null
        } ?: (uri.lastPathSegment ?: "Video")

    private fun load() {
        Thread {
            val out = ArrayList<Video>()
            val base = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            val proj = arrayOf(
                MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.DURATION, MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.BUCKET_DISPLAY_NAME
            )
            contentResolver.query(base, proj, null, null, "${MediaStore.Video.Media.DISPLAY_NAME} COLLATE NOCASE ASC")?.use { c ->
                while (c.moveToNext()) {
                    out.add(Video(
                        ContentUris.withAppendedId(base, c.getLong(0)),
                        c.getString(1) ?: "video", c.getLong(2), c.getLong(3), c.getString(4) ?: "Other"
                    ))
                }
            }
            runOnUiThread { videos.clear(); videos.addAll(out); refresh() }
        }.start()
    }

    private fun refresh() {
        rows.clear()
        val f = folder
        if (f == null) {
            videos.groupBy { it.folder }.toSortedMap(String.CASE_INSENSITIVE_ORDER).forEach { (name, list) ->
                rows.add(Row("📁 $name", "${list.size} videos", list[0].uri, name, -1))
            }
        } else {
            videos.filter { it.folder == f }.forEachIndexed { i, v ->
                rows.add(Row(v.title, "${fmt(v.duration)}  •  ${v.size / 1048576} MB", v.uri, null, i))
            }
        }
        supportActionBar?.title = f ?: "All Format Player"
        adapter.notifyDataSetChanged()
        if (rows.isEmpty()) showEmpty("No videos found.\nUse the menu to open a file or stream.") else empty.visibility = View.GONE
    }

    private fun showEmpty(msg: String) { empty.text = msg; empty.visibility = View.VISIBLE }

    class RowAdapter(private val rows: List<Row>, private val onClick: (Row) -> Unit) :
        RecyclerView.Adapter<RowAdapter.VH>() {

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val thumb: ImageView = v.findViewById(R.id.thumb)
            val title: TextView = v.findViewById(R.id.title)
            val sub: TextView = v.findViewById(R.id.sub)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_video, parent, false))

        override fun getItemCount() = rows.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val r = rows[position]
            holder.title.text = r.title
            holder.sub.text = r.sub
            Glide.with(holder.thumb).load(r.thumb).centerCrop().into(holder.thumb)
            holder.itemView.setOnClickListener { onClick(r) }
        }
    }
}
