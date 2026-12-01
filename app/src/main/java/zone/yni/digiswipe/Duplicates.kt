package zone.yni.digiswipe

import android.content.Context
import android.graphics.Bitmap
import android.util.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Findet doppelte / sehr ähnliche Bilder und Videos über einen Wahrnehmungs-Hash (dHash, 64 Bit).
 * Hashes werden zwischengespeichert, damit der zweite Scan fast sofort fertig ist.
 */
object DupFinder {

    data class Hashed(val item: MediaItem, val hash: Long)

    /** Hamming-Distanz-Grenzen */
    const val THRESHOLD_EXACT = 3
    const val THRESHOLD_SIMILAR = 10

    private val pool by lazy { Executors.newFixedThreadPool(4).asCoroutineDispatcher() }

    suspend fun hashAll(
        context: Context,
        items: List<MediaItem>,
        onProgress: (done: Int, total: Int) -> Unit,
    ): List<Hashed> = coroutineScope {
        val app = context.applicationContext
        val cache = withContext(Dispatchers.IO) { loadCache(app) }
        val out = ArrayList<Hashed>(items.size)
        val todo = ArrayList<MediaItem>()
        for (m in items) {
            val c = cache[m.id]
            if (c != null && c.first == m.size) out.add(Hashed(m, c.second)) else todo.add(m)
        }
        var done = items.size - todo.size
        onProgress(done, items.size)
        for (chunk in todo.chunked(48)) {
            val results = chunk.map { m -> async(pool) { m to computeHash(app, m) } }.awaitAll()
            for ((m, h) in results) {
                if (h != null) {
                    out.add(Hashed(m, h))
                    cache[m.id] = m.size to h
                }
            }
            done += chunk.size
            onProgress(done, items.size)
        }
        if (todo.isNotEmpty()) withContext(Dispatchers.IO) { saveCache(app, cache) }
        out
    }

    /** Gruppiert Elemente, deren Hashes höchstens [threshold] Bits voneinander abweichen. */
    fun group(list: List<Hashed>, threshold: Int): List<List<MediaItem>> {
        // Einfarbige Flächen (z. B. schwarze Bilder) liefern triviale Hashes – nicht vergleichen
        val v = list.filter { it.hash != 0L && it.hash != -1L }
        val n = v.size
        val hashes = LongArray(n) { v[it].hash }
        val video = BooleanArray(n) { v[it].item.isVideo }
        val parent = IntArray(n) { it }

        fun find(x: Int): Int {
            var r = x
            while (parent[r] != r) r = parent[r]
            var c = x
            while (parent[c] != r) {
                val nx = parent[c]
                parent[c] = r
                c = nx
            }
            return r
        }

        for (i in 0 until n) {
            val hi = hashes[i]
            for (j in i + 1 until n) {
                if (video[i] != video[j]) continue
                if (java.lang.Long.bitCount(hi xor hashes[j]) > threshold) continue
                if (video[i] && abs(v[i].item.durationMs - v[j].item.durationMs) > 1500) continue
                val a = find(i)
                val b = find(j)
                if (a != b) parent[a] = b
            }
        }

        val groups = HashMap<Int, MutableList<MediaItem>>()
        for (i in 0 until n) groups.getOrPut(find(i)) { mutableListOf() }.add(v[i].item)

        val best = compareByDescending<MediaItem> { it.width.toLong() * it.height }
            .thenByDescending { it.size }
            .thenBy { it.dateMillis }
        return groups.values
            .filter { it.size > 1 }
            .map { it.sortedWith(best) }
            .sortedByDescending { g -> g.drop(1).sumOf { it.size } }
    }

    /** dHash: 9×8 Graustufen, jedes Pixel mit seinem rechten Nachbarn vergleichen. */
    private fun computeHash(context: Context, item: MediaItem): Long? {
        return try {
            val thumb = context.contentResolver.loadThumbnail(item.uri, Size(96, 96), null)
            val soft = if (thumb.config == Bitmap.Config.HARDWARE) {
                thumb.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                thumb
            }
            val small = Bitmap.createScaledBitmap(soft, 9, 8, true)
            val px = IntArray(72)
            small.getPixels(px, 0, 9, 0, 0, 9, 8)
            var hash = 0L
            var bit = 0
            for (y in 0 until 8) {
                for (x in 0 until 8) {
                    if (luma(px[y * 9 + x]) > luma(px[y * 9 + x + 1])) hash = hash or (1L shl bit)
                    bit++
                }
            }
            if (small !== soft) small.recycle()
            if (soft !== thumb) soft.recycle()
            hash
        } catch (e: Exception) {
            null
        }
    }

    private fun luma(c: Int): Int {
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        return (r * 299 + g * 587 + b * 114) / 1000
    }

    // ---- Cache: Zeilen "id;size;hash"

    private fun cacheFile(ctx: Context) = File(ctx.filesDir, "hashes.txt")

    private fun loadCache(ctx: Context): HashMap<Long, Pair<Long, Long>> {
        val map = HashMap<Long, Pair<Long, Long>>()
        try {
            val f = cacheFile(ctx)
            if (f.exists()) {
                f.forEachLine { line ->
                    val p = line.split(';')
                    if (p.size == 3) {
                        val id = p[0].toLongOrNull()
                        val size = p[1].toLongOrNull()
                        val h = p[2].toLongOrNull()
                        if (id != null && size != null && h != null) map[id] = size to h
                    }
                }
            }
        } catch (_: Exception) {
        }
        return map
    }

    private fun saveCache(ctx: Context, map: Map<Long, Pair<Long, Long>>) {
        try {
            cacheFile(ctx).bufferedWriter().use { w ->
                for ((id, v) in map) {
                    w.write("$id;${v.first};${v.second}")
                    w.newLine()
                }
            }
        } catch (_: Exception) {
        }
    }
}
