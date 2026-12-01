package zone.yni.digiswipe

import android.content.Intent
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.os.Bundle
import android.text.format.Formatter
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class MainActivity : MediaOpsActivity(), SwipeCardView.Listener {

    private enum class Status { KEPT, PENDING, TRASHED, DELETED, CANCELLED }

    private lateinit var prefs: Prefs
    private lateinit var stage: View
    private lateinit var cur: SwipeCardView
    private lateinit var nxt: SwipeCardView
    private lateinit var aft: SwipeCardView
    private lateinit var ambientA: ImageView
    private lateinit var ambientB: ImageView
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
    private var ambientOnA = false
    private var ambientId = -1L
    private val ambientAlpha = if (Build.VERSION.SDK_INT >= 31) 0.55f else 0f

    private val dateFormat = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Locale.GERMANY)

    private val openChild =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { reload() }

    // Positionen der Karten auf der Bühne
    private val center = CardState()
    private fun nextState() = CardState(
        tx = stage.width * 0.6f, rot = 8f, rotY = -14f, scale = 0.72f, alpha = 0.7f, blur = 10f
    )
    private fun afterState() = CardState(
        tx = stage.width * 1.0f, rot = 13f, rotY = -20f, scale = 0.6f, alpha = 0f, blur = 18f
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        if (!prefs.onboardingDone || !Perms.hasRead(this)) {
            startActivity(Intent(this, OnboardingActivity::class.java))
            finish()
            return
        }
        setContentView(R.layout.activity_main)

        stage = findViewById(R.id.stage)
        cur = findViewById(R.id.card_a)
        nxt = findViewById(R.id.card_b)
        aft = findViewById(R.id.card_c)
        ambientA = findViewById(R.id.ambient_a)
        ambientB = findViewById(R.id.ambient_b)
        emptyView = findViewById(R.id.empty_view)
        loadingView = findViewById(R.id.loading)
        counter = findViewById(R.id.counter)
        info = findViewById(R.id.info)
        pendingChip = findViewById(R.id.pending_chip)
        trashBadge = findViewById(R.id.trash_badge)
        btnDelete = findViewById(R.id.btn_delete)
        btnKeep = findViewById(R.id.btn_keep)
        btnUndo = findViewById(R.id.btn_undo)

        if (Build.VERSION.SDK_INT >= 31) {
            val r = 90f * resources.displayMetrics.density
            val fx = RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP)
            ambientA.setRenderEffect(fx)
            ambientB.setRenderEffect(fx)
        }

        listOf(cur, nxt, aft).forEach { it.listener = this }

        btnDelete.setOnClickListener { if (cur.item != null) cur.flyOut(false) }
        btnKeep.setOnClickListener { if (cur.item != null) cur.flyOut(true) }
        btnUndo.setOnClickListener { undo() }
        pendingChip.setOnClickListener { flush(force = true) }
        findViewById<View>(R.id.btn_trash).setOnClickListener {
            openChild.launch(Intent(this, TrashActivity::class.java))
        }
        findViewById<View>(R.id.btn_settings).setOnClickListener {
            openChild.launch(Intent(this, SettingsActivity::class.java))
        }
        val openDuplicates = View.OnClickListener {
            openChild.launch(Intent(this, DuplicatesActivity::class.java))
        }
        findViewById<View>(R.id.btn_duplicates).setOnClickListener(openDuplicates)
        findViewById<View>(R.id.btn_empty_duplicates).setOnClickListener(openDuplicates)
        findViewById<View>(R.id.btn_restart).setOnClickListener {
            prefs.clearKept()
            reload()
        }

        reload()
    }

    override fun onResume() {
        super.onResume()
        if (!::cur.isInitialized) return
        if (!Perms.hasRead(this)) {
            startActivity(Intent(this, OnboardingActivity::class.java))
            finish()
            return
        }
        cur.item?.let { if (it.isVideo) cur.playVideo(it.uri, muted) }
        updateChrome()
    }

    override fun onPause() {
        super.onPause()
        if (::cur.isInitialized) cur.stopVideo()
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
            stage.doOnLayout { renderDeck(intro = true) }
            flush(force = true)
            purgeExpired()
        }
    }

    /** Alle drei Karten frisch belegen (ohne Rollentausch). */
    private fun renderDeck(intro: Boolean) {
        place(cur, items.getOrNull(index), center)
        place(nxt, items.getOrNull(index + 1), nextState())
        place(aft, items.getOrNull(index + 2), afterState())
        if (intro && cur.item != null) {
            cur.applyState(CardState(ty = stage.height * 0.12f, scale = 0.9f, alpha = 0f))
            cur.animateTo(center, 560L)
            if (nxt.item != null) {
                nxt.applyState(afterState())
                nxt.animateTo(nextState(), 700L)
            }
        }
        afterDeckChange()
    }

    private fun place(card: SwipeCardView, item: MediaItem?, s: CardState) {
        card.cancelAnim()
        if (item == null) {
            card.clear()
        } else {
            card.isVisible = true
            card.bind(item, lifecycleScope)
            card.applyState(s)
        }
    }

    private fun afterDeckChange() {
        cur.translationZ = 3f
        nxt.translationZ = 2f
        aft.translationZ = 1f
        cur.interactive = true
        nxt.interactive = false
        aft.interactive = false
        nxt.stopVideo()
        aft.stopVideo()

        val c = current()
        if (c == null) {
            cur.clear()
            emptyView.isVisible = loaded
            info.text = ""
            flush(force = true)
        } else {
            emptyView.isVisible = false
            if (c.isVideo) cur.playVideo(c.uri, muted) else cur.stopVideo()
            info.text = describe(c)
            setAmbient(c)
            items.getOrNull(index + 3)?.let { Thumbs.prefetch(this, it, CARD_SIZE, lifecycleScope) }
        }
        updateChrome()
    }

    /** Weich überblendeter, stark unscharfer Hintergrund aus dem aktuellen Bild. */
    private fun setAmbient(item: MediaItem) {
        if (ambientAlpha <= 0f || item.id == ambientId) return
        ambientId = item.id
        lifecycleScope.launch {
            val bmp = Thumbs.load(this@MainActivity, item, GRID_SIZE) ?: return@launch
            if (ambientId != item.id) return@launch
            val show = if (ambientOnA) ambientB else ambientA
            val hide = if (ambientOnA) ambientA else ambientB
            ambientOnA = !ambientOnA
            show.setImageBitmap(bmp)
            show.animate().alpha(ambientAlpha).setDuration(650).start()
            hide.animate().alpha(0f).setDuration(650).start()
        }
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

        val canUndo = index > 0
        btnUndo.isEnabled = canUndo
        btnUndo.animate().alpha(if (canUndo) 1f else 0.3f).setDuration(200).start()
        val has = current() != null
        btnDelete.isEnabled = has
        btnKeep.isEnabled = has
        btnDelete.animate().alpha(if (has) 1f else 0.3f).setDuration(200).start()
        btnKeep.animate().alpha(if (has) 1f else 0.3f).setDuration(200).start()
    }

    // ------------------------------------------------------------------ Karten-Callbacks

    override fun onDrag(card: SwipeCardView, progress: Float) {
        if (card !== cur) return
        if (nxt.item != null) {
            nxt.cancelAnim()
            nxt.applyState(nextState().lerp(center, abs(progress) * 0.22f))
        }
        // Buttons reagieren mit
        val k = abs(progress)
        val target = if (progress < 0) btnDelete else btnKeep
        val other = if (progress < 0) btnKeep else btnDelete
        target.scaleX = 1f + 0.18f * k
        target.scaleY = 1f + 0.18f * k
        other.scaleX = 1f
        other.scaleY = 1f
    }

    override fun onSettle(card: SwipeCardView) {
        if (nxt.item != null) nxt.animateTo(nextState(), 520L)
        resetButtonScale()
    }

    private fun resetButtonScale() {
        btnDelete.animate().scaleX(1f).scaleY(1f).setDuration(250).start()
        btnKeep.animate().scaleX(1f).scaleY(1f).setDuration(250).start()
    }

    override fun onSwipeCommitted(card: SwipeCardView, toRight: Boolean) {
        if (card !== cur) return
        val item = current() ?: return
        if (toRight) {
            prefs.addKept(item.id)
            status[item.id] = Status.KEPT
        } else {
            prefs.addPending(PendingEntry(item.id, item.isVideo))
            status[item.id] = Status.PENDING
        }
        index++

        // Rollen weiterreichen: nächste Karte gleitet in die Mitte
        val old = cur
        cur = nxt
        nxt = aft
        aft = old
        if (cur.item != null) cur.animateTo(center, 560L)
        if (nxt.item != null) {
            nxt.isVisible = true
            nxt.animateTo(nextState(), 620L)
        }
        resetButtonScale()
        afterDeckChange()
        if (!toRight) flush(force = false)
    }

    override fun onFlownOut(card: SwipeCardView) {
        if (card === aft) place(aft, items.getOrNull(index + 2), afterState())
    }

    override fun onTap(card: SwipeCardView) {
        val c = current() ?: return
        if (card === cur && c.isVideo) {
            muted = !muted
            cur.setMuted(muted)
        }
    }

    // ------------------------------------------------------------------ Löschen anwenden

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

    // ------------------------------------------------------------------ Rückgängig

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
                stepBack(item, fromRight = true)
            }
            Status.PENDING -> {
                prefs.removePending(listOf(item.id))
                stepBack(item, fromRight = false)
            }
            Status.TRASHED -> requestTrash(listOf(item.uri), false) { ok ->
                if (ok) {
                    prefs.removeTrash(listOf(item.id))
                    stepBack(item, fromRight = false)
                }
            }
            Status.DELETED -> toast(R.string.undo_impossible)
            Status.CANCELLED, null -> stepBack(item, fromRight = false)
        }
    }

    /** Die zuletzt geswipte Karte fliegt von ihrer Seite zurück in die Mitte. */
    private fun stepBack(item: MediaItem, fromRight: Boolean) {
        status.remove(item.id)
        index--
        val back = aft
        aft = nxt
        nxt = cur
        cur = back

        cur.cancelAnim()
        cur.isVisible = true
        cur.bind(item, lifecycleScope)
        val s = if (fromRight) 1f else -1f
        cur.applyState(
            CardState(tx = s * stage.width * 1.15f, rot = s * 28f, rotY = -s * 14f, scale = 0.7f, alpha = 0f)
        )
        cur.animateTo(center, 600L)
        if (nxt.item != null) {
            nxt.isVisible = true
            nxt.animateTo(nextState(), 560L)
        }
        if (aft.item != null) aft.animateTo(afterState(), 480L)
        afterDeckChange()
    }

    companion object {
        private const val BATCH = 10
    }
}
