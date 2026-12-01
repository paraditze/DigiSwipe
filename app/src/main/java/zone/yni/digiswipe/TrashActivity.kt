package zone.yni.digiswipe

import android.app.Activity
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.ceil

class TrashActivity : MediaOpsActivity() {

    private lateinit var prefs: Prefs
    private lateinit var adapter: TrashAdapter
    private lateinit var emptyText: View
    private lateinit var infoText: TextView
    private lateinit var actions: View

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(R.layout.activity_trash)
        setResult(Activity.RESULT_OK)

        findViewById<View>(R.id.btn_back).setOnClickListener { finish() }
        emptyText = findViewById(R.id.empty_text)
        infoText = findViewById(R.id.trash_info)
        actions = findViewById(R.id.trash_actions)

        adapter = TrashAdapter(lifecycleScope) { pos -> onItem(pos) }
        val list = findViewById<RecyclerView>(R.id.trash_list)
        list.layoutManager = GridLayoutManager(this, 3)
        list.adapter = adapter

        findViewById<View>(R.id.btn_restore_all).setOnClickListener { restore(adapter.data) }
        findViewById<View>(R.id.btn_empty).setOnClickListener {
            if (adapter.data.isEmpty()) return@setOnClickListener
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.empty_trash_title)
                .setMessage(getString(R.string.empty_trash_message, adapter.data.size))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.delete_forever) { _, _ -> deleteForever(adapter.data) }
                .show()
        }
        load()
    }

    private fun load() {
        lifecycleScope.launch {
            val ctx = this@TrashActivity
            val trashed = withContext(Dispatchers.IO) { MediaRepo.query(ctx, trashedOnly = true) }
            prefs.retainTrash(trashed.map { it.id }.toSet())
            val records = prefs.trash().associateBy { it.id }
            adapter.retentionDays = prefs.retentionDays
            adapter.data = trashed.mapNotNull { m -> records[m.id]?.let { m to it } }
                .sortedByDescending { it.second.trashedAt }
            adapter.notifyDataSetChanged()

            val empty = adapter.data.isEmpty()
            emptyText.isVisible = empty
            actions.isVisible = !empty
            infoText.text = if (prefs.deleteMode == DeleteMode.TRASH) {
                getString(R.string.trash_info, prefs.retentionDays)
            } else {
                getString(R.string.trash_info_immediate)
            }
        }
    }

    private fun onItem(pos: Int) {
        val entry = adapter.data.getOrNull(pos) ?: return
        MaterialAlertDialogBuilder(this)
            .setTitle(entry.first.name)
            .setItems(arrayOf(getString(R.string.restore), getString(R.string.delete_forever))) { _, which ->
                if (which == 0) restore(listOf(entry)) else deleteForever(listOf(entry))
            }
            .show()
    }

    private fun restore(list: List<Pair<MediaItem, TrashEntry>>) {
        if (list.isEmpty()) return
        requestTrash(list.map { it.first.uri }, false) { ok ->
            if (ok) prefs.removeTrash(list.map { it.first.id })
            load()
        }
    }

    private fun deleteForever(list: List<Pair<MediaItem, TrashEntry>>) {
        if (list.isEmpty()) return
        requestDelete(list.map { it.first.uri }) { ok ->
            if (ok) prefs.removeTrash(list.map { it.first.id })
            load()
        }
    }
}

class TrashAdapter(
    private val scope: CoroutineScope,
    private val onClick: (Int) -> Unit,
) : RecyclerView.Adapter<TrashAdapter.VH>() {

    var data: List<Pair<MediaItem, TrashEntry>> = emptyList()
    var retentionDays = 7

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val img: ImageView = v.findViewById(R.id.thumb)
        val days: TextView = v.findViewById(R.id.days_left)
        val video: View = v.findViewById(R.id.video_icon)
        var job: Job? = null
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_trash, parent, false))

    override fun getItemCount(): Int = data.size

    override fun onBindViewHolder(h: VH, position: Int) {
        val (m, e) = data[position]
        val ctx = h.itemView.context
        h.video.isVisible = m.isVideo
        val leftMs = e.trashedAt + retentionDays * DAY_MS - System.currentTimeMillis()
        val leftDays = ceil(leftMs / DAY_MS.toDouble()).toInt().coerceAtLeast(0)
        h.days.text = if (leftDays <= 0) {
            ctx.getString(R.string.days_left_today)
        } else {
            ctx.resources.getQuantityString(R.plurals.days_left, leftDays, leftDays)
        }
        h.job?.cancel()
        val cached = Thumbs.cached(m, GRID_SIZE)
        h.img.setImageBitmap(cached)
        if (cached == null) {
            h.job = scope.launch {
                val bmp = Thumbs.load(ctx, m, GRID_SIZE)
                if (h.bindingAdapterPosition == position) h.img.setImageBitmap(bmp)
            }
        }
        h.itemView.setOnClickListener {
            val p = h.bindingAdapterPosition
            if (p != RecyclerView.NO_POSITION) onClick(p)
        }
    }
}
