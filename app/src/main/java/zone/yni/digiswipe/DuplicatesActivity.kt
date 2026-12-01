package zone.yni.digiswipe

import android.app.Activity
import android.os.Bundle
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Findet doppelte Bilder/Videos. Pro Gruppe bleibt das beste (höchste Auflösung) automatisch erhalten. */
class DuplicatesActivity : MediaOpsActivity() {

    private lateinit var prefs: Prefs
    private lateinit var progressBox: View
    private lateinit var progressText: TextView
    private lateinit var progressBar: LinearProgressIndicator
    private lateinit var emptyText: TextView
    private lateinit var bottomBar: View
    private lateinit var summary: TextView
    private lateinit var btnApply: MaterialButton
    private lateinit var toggle: MaterialButtonToggleGroup
    private lateinit var adapter: DupAdapter

    private var hashed: List<DupFinder.Hashed> = emptyList()
    private val groups = mutableListOf<MutableList<MediaItem>>()
    private val toDelete = HashSet<Long>()
    private var scanned = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(R.layout.activity_duplicates)
        setResult(Activity.RESULT_OK)

        findViewById<View>(R.id.btn_back).setOnClickListener { finish() }
        progressBox = findViewById(R.id.progress_box)
        progressText = findViewById(R.id.progress_text)
        progressBar = findViewById(R.id.progress_bar)
        emptyText = findViewById(R.id.empty_text)
        bottomBar = findViewById(R.id.bottom_bar)
        summary = findViewById(R.id.summary)
        btnApply = findViewById(R.id.btn_apply)
        toggle = findViewById(R.id.mode_toggle)

        adapter = DupAdapter(lifecycleScope, groups, { it in toDelete }) { item, pos ->
            if (!toDelete.remove(item.id)) toDelete.add(item.id)
            adapter.notifyItemChanged(pos)
            updateSummary()
        }
        val list = findViewById<RecyclerView>(R.id.dup_list)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter

        toggle.check(R.id.mode_exact)
        toggle.addOnButtonCheckedListener { _, _, checked -> if (checked && scanned) regroup() }
        btnApply.setOnClickListener { confirmApply() }

        scan()
    }

    private fun threshold() =
        if (toggle.checkedButtonId == R.id.mode_similar) DupFinder.THRESHOLD_SIMILAR else DupFinder.THRESHOLD_EXACT

    private fun scan() {
        progressBox.isVisible = true
        emptyText.isVisible = false
        bottomBar.isVisible = false
        lifecycleScope.launch {
            val ctx = this@DuplicatesActivity
            val items = withContext(Dispatchers.IO) { MediaRepo.query(ctx, trashedOnly = false) }
            hashed = DupFinder.hashAll(ctx, items) { done, total ->
                progressText.text = getString(R.string.dup_scanning, done, total)
                progressBar.setProgressCompat(if (total == 0) 100 else done * 100 / total, true)
            }
            scanned = true
            regroup()
        }
    }

    private fun regroup() {
        val t = threshold()
        lifecycleScope.launch {
            val result = withContext(Dispatchers.Default) { DupFinder.group(hashed, t) }
            groups.clear()
            result.forEach { groups.add(it.toMutableList()) }
            toDelete.clear()
            groups.forEach { g -> g.drop(1).forEach { toDelete.add(it.id) } }
            adapter.notifyDataSetChanged()
            progressBox.isVisible = false
            updateSummary()
        }
    }

    private fun selected(): List<MediaItem> = groups.flatten().filter { it.id in toDelete }

    private fun updateSummary() {
        val sel = selected()
        val empty = groups.isEmpty()
        emptyText.isVisible = empty && !progressBox.isVisible
        bottomBar.isVisible = !empty
        val bytes = sel.sumOf { it.size }
        summary.text = getString(
            R.string.dup_summary,
            groups.size,
            sel.size,
            Formatter.formatShortFileSize(this, bytes)
        )
        btnApply.isEnabled = sel.isNotEmpty()
        btnApply.setText(
            if (prefs.deleteMode == DeleteMode.TRASH) R.string.dup_apply_trash else R.string.dup_apply_delete
        )
    }

    private fun confirmApply() {
        val sel = selected()
        if (sel.isEmpty()) return
        val trashMode = prefs.deleteMode == DeleteMode.TRASH
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dup_confirm_title)
            .setMessage(
                getString(
                    if (trashMode) R.string.dup_confirm_trash else R.string.dup_confirm_delete,
                    sel.size,
                    prefs.retentionDays
                )
            )
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(if (trashMode) R.string.dup_apply_trash else R.string.dup_apply_delete) { _, _ ->
                apply(sel, trashMode)
            }
            .show()
    }

    private fun apply(sel: List<MediaItem>, trashMode: Boolean) {
        val uris = sel.map { it.uri }
        val done: (Boolean) -> Unit = { ok ->
            if (ok) {
                if (trashMode) {
                    val now = System.currentTimeMillis()
                    prefs.addTrash(sel.map { TrashEntry(it.id, it.isVideo, now) })
                }
                val ids = sel.map { it.id }.toSet()
                groups.forEach { g -> g.removeAll { it.id in ids } }
                groups.removeAll { it.size < 2 }
                toDelete.removeAll(ids)
                adapter.notifyDataSetChanged()
                updateSummary()
                toast(R.string.dup_done)
            } else {
                toast(R.string.delete_cancelled)
            }
        }
        if (trashMode) requestTrash(uris, true, done) else requestDelete(uris, done)
    }
}

class DupAdapter(
    private val scope: CoroutineScope,
    private val groups: List<List<MediaItem>>,
    private val isMarked: (Long) -> Boolean,
    private val onToggle: (MediaItem, Int) -> Unit,
) : RecyclerView.Adapter<DupAdapter.VH>() {

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.group_title)
        val row: LinearLayout = v.findViewById(R.id.group_row)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_dup_group, parent, false))

    override fun getItemCount(): Int = groups.size

    override fun onBindViewHolder(h: VH, position: Int) {
        val g = groups[position]
        val ctx = h.itemView.context
        val anyVideo = g.any { it.isVideo }
        h.title.text = ctx.getString(
            if (anyVideo) R.string.dup_group_videos else R.string.dup_group_images,
            g.size
        )
        h.row.removeAllViews()
        val inflater = LayoutInflater.from(ctx)
        g.forEachIndexed { i, m ->
            val v = inflater.inflate(R.layout.item_dup_thumb, h.row, false)
            val img = v.findViewById<ImageView>(R.id.thumb)
            val mark = v.findViewById<View>(R.id.mark)
            val icon = v.findViewById<ImageView>(R.id.mark_icon)
            val label = v.findViewById<TextView>(R.id.label)
            val best = v.findViewById<View>(R.id.best_tag)

            best.isVisible = i == 0
            val res = if (m.width > 0) "${m.width}×${m.height}" else ""
            label.text = listOf(res, android.text.format.Formatter.formatShortFileSize(ctx, m.size))
                .filter { it.isNotEmpty() }.joinToString("  ·  ")

            val del = isMarked(m.id)
            mark.setBackgroundResource(if (del) R.drawable.bg_dup_delete else R.drawable.bg_dup_keep)
            icon.setImageResource(if (del) R.drawable.ic_close else R.drawable.ic_check)
            icon.setBackgroundResource(if (del) R.drawable.bg_badge else R.drawable.bg_badge_keep)
            img.alpha = if (del) 0.55f else 1f

            val cached = Thumbs.cached(m, GRID_SIZE)
            img.setImageBitmap(cached)
            if (cached == null) {
                scope.launch {
                    val b = Thumbs.load(ctx, m, GRID_SIZE)
                    if (img.isAttachedToWindow || h.bindingAdapterPosition == position) img.setImageBitmap(b)
                }
            }
            v.setOnClickListener {
                val p = h.bindingAdapterPosition
                if (p != RecyclerView.NO_POSITION) onToggle(m, p)
            }
            h.row.addView(v)
        }
    }
}
