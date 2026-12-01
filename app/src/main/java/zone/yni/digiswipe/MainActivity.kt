package zone.yni.digiswipe

import android.content.Intent
import android.os.Bundle
import android.text.format.Formatter
import android.view.View
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min

class MainActivity : MediaOpsActivity(), SwipeCardView.Listener {

    private enum class Status { KEPT, PENDING, TRASHED, DELETED, CANCELLED }

    private lateinit var prefs: Prefs
    private lateinit var topCard: SwipeCardView
    private lateinit var backCard: SwipeCardView
    private lateinit var emptyView: View
    private lateinit var loadingView: View
    private lateinit var counter: TextView
    private lateinit var info: TextView
    private lateinit var pendingChip: TextView
    private lateinit var trashBadge: TextView
    private lateinit var btnDelete: View
    private lateinit var btnKeep: View
    private lateinit var btnUndo: View

    private var items: MutableList<MediaItem> = mutableListOf()
    private var index = 0
    private val status = HashMap<Long, Status>()
    private var muted = true
    private var loaded = false

    private val dateFormat = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Locale.GERMANY)

    private val openChild =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { reload() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        if (!prefs.onboardingDone || !Perms.hasRead(this)) {
            startActivity(Intent(this, OnboardingActivity::class.java))
            finish()
            return
        }
        setContentView(R.layout.activity_main)

        topCard = findViewById(R.id.top_card)
        backCard = findViewById(R.id.back_card)
        emptyView = findViewById(R.id.empty_view)
        loadingView = findViewById(R.id.loading)
        counter = findViewById(R.id.counter)
        info = findViewById(R.id.info)
        pendingChip = findViewById(R.id.pending_chip)
        trashBadge = findViewById(R.id.trash_badge)
        btnDelete = findViewById(R.id.btn_delete)
        btnKeep = findViewById(R.id.btn_keep)
        btnUndo = findViewById(R.id.btn_undo)

        backCard.isEnabled = false
        topCard.listener = this
        topCard.onDrag = { p ->
            val s = BACK_SCALE + (1f - BACK_SCALE) * min(1f, abs(p) * 3f)
            backCard.scaleX = s
            backCard.scaleY = s
        }

        btnDelete.setOnClickListener { if (current() != null) topCard.flyOut(false) }
        btnKeep.setOnClickListener { if (current() != null) topCard.flyOut(true) }
        btnUndo.setOnClickListener { undo() }
        pendingChip.setOnClickListener { flush(force = true) }
        findViewById<View>(R.id.btn_trash).setOnClickListener {
            openChild.launch(Intent(this, TrashActivity::class.java))
        }
        findViewById<View>(R.id.btn_settings).setOnClickListener {
            openChild.launch(Intent(this, SettingsActivity::class.java))
        }
        findViewById<View>(R.id.btn_restart).setOnClickListener {
            prefs.clearKept()
            reload()
        }

        reload()
    }

    override fun onResume() {
        super.onResume()
        if (!::prefs.isInitialized || !::topCard.isInitialized) return
        if (!Perms.hasRead(this)) {
            startActivity(Intent(this, OnboardingActivity::class.java))
            finish()
            return
        }
        current()?.let { if (it.isVideo) topCard.playVideo(it.uri, muted) }
        updateChrome()
    }

    override fun onPause() {
        super.onPause()
        if (::topCard.isInitialized) topCard.stopVideo()
    }

    private fun current(): MediaItem? = items.getOrNull(index)

    // ------------------------------------------------------------------ Laden

    private fun reload() {
        loadingView.isVisible = true
        lifecycleScope.launch {
            val ctx = this@MainActivity
            val all = withContext(Dispatchers.IO) { MediaRepo.query(ctx, trashedOnly = false) }
            val trashed = withContext(Dispatchers.IO) { MediaRepo.query(ctx, trashedOnly = true) }
            val kept = prefs.keptIds()
            val pending = prefs.pending().map { it.id }.toSet()
            items = all.filter { it.id !in kept && it.id !in pending }.toMutableList()
            index = 0
            status.clear()
            prefs.retainTrash(trashed.map { it.id }.toSet())
            loaded = true
            loadingView.isVisible = false
            showCards()
            // Reste aus der letzten Sitzung anwenden + abgelaufenen Papierkorb leeren
            flush(force = true)
            purgeExpired()
        }
    }

    private fun showCards() {
        val cur = current()
        val next = items.getOrNull(index + 1)
        if (cur == null) {
            topCard.stopVideo()
            topCard.isVisible = false
            backCard.isVisible = false
            emptyView.isVisible = loaded
            info.text = ""
            flush(force = true)
        } else {
            emptyView.isVisible = false
            topCard.reset()
            topCard.isVisible = true
            topCard.bind(cur, lifecycleScope)
            if (cur.isVideo) topCard.playVideo(cur.uri, muted) else topCard.stopVideo()

            if (next != null) {
                backCard.reset()
                backCard.scaleX = BACK_SCALE
                backCard.scaleY = BACK_SCALE
                backCard.isVisible = true
                backCard.bind(next, lifecycleScope)
                backCard.stopVideo()
            } else {
                backCard.isVisible = false
            }
            items.getOrNull(index + 2)?.let { Thumbs.prefetch(this, it, CARD_SIZE, lifecycleScope) }
            info.text = describe(cur)
        }
        updateChrome()
    }

    private fun describe(item: MediaItem): String =
        "${dateFormat.format(Date(item.dateMillis))}  ·  ${Formatter.formatShortFileSize(this, item.size)}"

    private fun updateChrome() {
        val remaining = (items.size - index).coerceAtLeast(0)
        counter.text = getString(R.string.remaining, remaining)

        val trashCount = prefs.trash().size
        trashBadge.isVisible = trashCount > 0
        trashBadge.text = if (trashCount > 99) "99+" else trashCount.toString()

        val p = prefs.pending().size
        pendingChip.isVisible = p > 0 && !Perms.canManageMedia(this)
        pendingChip.text = getString(
            if (prefs.deleteMode == DeleteMode.TRASH) R.string.pending_apply_trash else R.string.pending_apply_delete,
            p
        )

        btnUndo.isEnabled = index > 0
        btnUndo.alpha = if (index > 0) 1f else 0.35f
        val has = current() != null
        btnDelete.isEnabled = has
        btnKeep.isEnabled = has
        btnDelete.alpha = if (has) 1f else 0.35f
        btnKeep.alpha = if (has) 1f else 0.35f
    }

    // ------------------------------------------------------------------ Swipen

    override fun onSwiped(card: SwipeCardView, toRight: Boolean) {
        val item = current() ?: return
        if (toRight) {
            prefs.addKept(item.id)
            status[item.id] = Status.KEPT
        } else {
            prefs.addPending(PendingEntry(item.id, item.isVideo))
            status[item.id] = Status.PENDING
        }
        index++
        showCards()
        if (!toRight) flush(force = false)
    }

    override fun onTap(card: SwipeCardView) {
        val cur = current() ?: return
        if (cur.isVideo) {
            muted = !muted
            topCard.setMuted(muted)
        }
    }

    /**
     * Wendet ausstehende Lösch-Swipes an. Mit "Medienverwaltung" sofort und ohne Dialog,
     * sonst gesammelt (alle [BATCH] Elemente, am Ende oder per Button) mit einer System-Abfrage.
     */
    private fun flush(force: Boolean) {
        val pending = prefs.pending()
        if (pending.isEmpty() || isBusy) {
            updateChrome()
            return
        }
        val auto = Perms.canManageMedia(this)
        if (!force && !auto && pending.size < BATCH) {
            updateChrome()
            return
        }
        val ids = pending.map { it.id }
        val uris = pending.map { MediaItem.uriFor(it.id, it.isVideo) }
        val trashMode = prefs.deleteMode == DeleteMode.TRASH

        val done: (Boolean) -> Unit = { ok ->
            prefs.removePending(ids)
            if (ok) {
                if (trashMode) {
                    val now = System.currentTimeMillis()
                    prefs.addTrash(pending.map { TrashEntry(it.id, it.isVideo, now) })
                }
                ids.forEach { id ->
                    if (status.containsKey(id)) {
                        status[id] = if (trashMode) Status.TRASHED else Status.DELETED
                    }
                }
            } else {
                ids.forEach { id ->
                    if (status.containsKey(id)) {
                        status[id] = Status.CANCELLED
                    }
                }
                toast(R.string.delete_cancelled)
            }
            updateChrome()
            if (prefs.pending().isNotEmpty()) flush(force = false)
        }
        if (trashMode) requestTrash(uris, true, done) else requestDelete(uris, done)
        updateChrome()
    }

    /** Löscht Elemente endgültig, die länger als die eingestellten Tage im Papierkorb liegen. */
    private fun purgeExpired() {
        val limit = prefs.retentionDays * DAY_MS
        val now = System.currentTimeMillis()
        val expired = prefs.trash().filter { now - it.trashedAt >= limit }
        if (expired.isEmpty()) return
        requestDelete(expired.map { MediaItem.uriFor(it.id, it.isVideo) }) { ok ->
            if (ok) prefs.removeTrash(expired.map { it.id })
            updateChrome()
            flush(force = false)
        }
    }

    private fun undo() {
        if (index == 0) return
        if (isBusy) {
            toast(R.string.please_wait)
            return
        }
        val item = items[index - 1]
        when (status[item.id]) {
            Status.KEPT -> {
                prefs.removeKept(item.id)
                stepBack(item)
            }
            Status.PENDING -> {
                prefs.removePending(listOf(item.id))
                stepBack(item)
            }
            Status.TRASHED -> requestTrash(listOf(item.uri), false) { ok ->
                if (ok) {
                    prefs.removeTrash(listOf(item.id))
                    stepBack(item)
                }
            }
            Status.DELETED -> toast(R.string.undo_impossible)
            Status.CANCELLED, null -> stepBack(item)
        }
    }

    private fun stepBack(item: MediaItem) {
        status.remove(item.id)
        index--
        showCards()
    }

    companion object {
        private const val BATCH = 10
        private const val BACK_SCALE = 0.94f
    }
}
