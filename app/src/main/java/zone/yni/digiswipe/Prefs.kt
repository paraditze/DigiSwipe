package zone.yni.digiswipe

import android.content.Context

enum class DeleteMode { TRASH, IMMEDIATE }

data class TrashEntry(val id: Long, val isVideo: Boolean, val trashedAt: Long)

data class PendingEntry(val id: Long, val isVideo: Boolean)

const val DAY_MS = 86_400_000L

/** Einfache Persistenz über SharedPreferences. */
class Prefs(context: Context) {

    private val sp = context.applicationContext
        .getSharedPreferences("digiswipe", Context.MODE_PRIVATE)

    var onboardingDone: Boolean
        get() = sp.getBoolean(KEY_ONBOARDING, false)
        set(v) = sp.edit().putBoolean(KEY_ONBOARDING, v).apply()

    var deleteMode: DeleteMode
        get() = if (sp.getString(KEY_MODE, null) == DeleteMode.IMMEDIATE.name) {
            DeleteMode.IMMEDIATE
        } else {
            DeleteMode.TRASH
        }
        set(v) = sp.edit().putString(KEY_MODE, v.name).apply()

    var retentionDays: Int
        get() = sp.getInt(KEY_DAYS, 7)
        set(v) = sp.edit().putInt(KEY_DAYS, v).apply()

    // ---- Behaltene Elemente (tauchen nicht erneut auf) ----

    fun keptIds(): Set<Long> = set(KEY_KEPT).mapNotNull { it.toLongOrNull() }.toSet()

    fun addKept(id: Long) = edit(KEY_KEPT) { it.add(id.toString()) }

    fun removeKept(id: Long) = edit(KEY_KEPT) { it.remove(id.toString()) }

    fun clearKept() = sp.edit().remove(KEY_KEPT).apply()

    // ---- Noch nicht angewendete Lösch-Swipes ----

    fun pending(): List<PendingEntry> = set(KEY_PENDING).mapNotNull { s ->
        val p = s.split('|')
        val id = p.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
        PendingEntry(id, p.getOrNull(1) == "1")
    }

    fun addPending(e: PendingEntry) = edit(KEY_PENDING) {
        it.add("${e.id}|${if (e.isVideo) 1 else 0}")
    }

    fun removePending(ids: Collection<Long>) = edit(KEY_PENDING) { set ->
        set.removeAll { idOf(it) in ids }
    }

    // ---- Papierkorb (Zeitpunkt des Verschiebens) ----

    fun trash(): List<TrashEntry> = set(KEY_TRASH).mapNotNull { s ->
        val p = s.split('|')
        val id = p.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
        val ts = p.getOrNull(2)?.toLongOrNull() ?: return@mapNotNull null
        TrashEntry(id, p.getOrNull(1) == "1", ts)
    }

    fun addTrash(entries: Collection<TrashEntry>) = edit(KEY_TRASH) { set ->
        val ids = entries.map { it.id }.toSet()
        set.removeAll { idOf(it) in ids }
        entries.forEach { set.add("${it.id}|${if (it.isVideo) 1 else 0}|${it.trashedAt}") }
    }

    fun removeTrash(ids: Collection<Long>) = edit(KEY_TRASH) { set ->
        set.removeAll { idOf(it) in ids }
    }

    /** Entfernt Einträge, die nicht mehr im System-Papierkorb liegen. */
    fun retainTrash(existing: Set<Long>) = edit(KEY_TRASH) { set ->
        set.removeAll { idOf(it) !in existing }
    }

    private fun idOf(s: String): Long = s.substringBefore('|').toLongOrNull() ?: -1L

    private fun set(key: String): Set<String> = sp.getStringSet(key, null) ?: emptySet()

    private fun edit(key: String, block: (MutableSet<String>) -> Unit) {
        val copy = HashSet(set(key))
        block(copy)
        sp.edit().putStringSet(key, copy).apply()
    }

    companion object {
        private const val KEY_ONBOARDING = "onboarding_done"
        private const val KEY_MODE = "delete_mode"
        private const val KEY_DAYS = "retention_days"
        private const val KEY_KEPT = "kept"
        private const val KEY_PENDING = "pending"
        private const val KEY_TRASH = "trash"
    }
}
