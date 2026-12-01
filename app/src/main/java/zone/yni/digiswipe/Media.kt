package zone.yni.digiswipe

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max

const val CARD_SIZE = 1440
const val GRID_SIZE = 360

data class MediaItem(
    val id: Long,
    val isVideo: Boolean,
    val name: String,
    val dateMillis: Long,
    val size: Long,
    val durationMs: Long,
    val width: Int = 0,
    val height: Int = 0,
) {
    val uri: Uri get() = uriFor(id, isVideo)

    /** Seitenverhältnis Breite/Höhe (bereits gedreht), Standard 3:4. */
    val aspect: Float
        get() = if (width > 0 && height > 0) width.toFloat() / height else 0.75f

    companion object {
        fun uriFor(id: Long, isVideo: Boolean): Uri {
            val base = if (isVideo) {
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            } else {
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            }
            return ContentUris.withAppendedId(base, id)
        }
    }
}

object MediaRepo {

    private val projection = arrayOf(
        MediaStore.Files.FileColumns._ID,
        MediaStore.Files.FileColumns.MEDIA_TYPE,
        MediaStore.MediaColumns.DISPLAY_NAME,
        MediaStore.MediaColumns.DATE_TAKEN,
        MediaStore.MediaColumns.DATE_ADDED,
        MediaStore.MediaColumns.SIZE,
        MediaStore.MediaColumns.DURATION,
        MediaStore.MediaColumns.WIDTH,
        MediaStore.MediaColumns.HEIGHT,
        MediaStore.MediaColumns.ORIENTATION,
    )

    /** Alle Bilder + Videos, neueste zuerst. trashedOnly = nur Elemente im System-Papierkorb. */
    fun query(context: Context, trashedOnly: Boolean): List<MediaItem> {
        val result = ArrayList<MediaItem>()
        val args = Bundle().apply {
            putString(
                ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?, ?)"
            )
            putStringArray(
                ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                arrayOf(
                    MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
                    MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString()
                )
            )
            putString(
                ContentResolver.QUERY_ARG_SQL_SORT_ORDER,
                "${MediaStore.MediaColumns.DATE_ADDED} DESC"
            )
            if (trashedOnly) putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
        }
        try {
            context.contentResolver.query(
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
                projection, args, null
            )?.use { c ->
                val iId = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val iType = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
                val iName = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val iTaken = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_TAKEN)
                val iAdded = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                val iSize = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val iDur = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DURATION)
                val iW = c.getColumnIndexOrThrow(MediaStore.MediaColumns.WIDTH)
                val iH = c.getColumnIndexOrThrow(MediaStore.MediaColumns.HEIGHT)
                val iOr = c.getColumnIndexOrThrow(MediaStore.MediaColumns.ORIENTATION)
                while (c.moveToNext()) {
                    val taken = if (c.isNull(iTaken)) 0L else c.getLong(iTaken)
                    val date = if (taken > 0) taken else c.getLong(iAdded) * 1000L
                    val rw = if (c.isNull(iW)) 0 else c.getInt(iW)
                    val rh = if (c.isNull(iH)) 0 else c.getInt(iH)
                    val orient = if (c.isNull(iOr)) 0 else c.getInt(iOr)
                    val swap = orient == 90 || orient == 270
                    result.add(
                        MediaItem(
                            id = c.getLong(iId),
                            isVideo = c.getInt(iType) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO,
                            name = c.getString(iName) ?: "",
                            dateMillis = date,
                            size = if (c.isNull(iSize)) 0L else c.getLong(iSize),
                            durationMs = if (c.isNull(iDur)) 0L else c.getLong(iDur),
                            width = if (swap) rh else rw,
                            height = if (swap) rw else rh,
                        )
                    )
                }
            }
        } catch (e: Exception) {
            // Keine Berechtigung o. ä. -> leere Liste
        }
        return result
    }
}

/** Lädt verkleinerte Bitmaps und hält ein paar im Speicher. */
object Thumbs {

    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 6).toInt()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    private fun key(item: MediaItem, maxDim: Int) = "${item.id}_$maxDim"

    fun cached(item: MediaItem, maxDim: Int): Bitmap? = cache.get(key(item, maxDim))

    suspend fun load(context: Context, item: MediaItem, maxDim: Int): Bitmap? {
        cached(item, maxDim)?.let { return it }
        val app = context.applicationContext
        val bmp = withContext(Dispatchers.IO) { decode(app, item, maxDim) }
        if (bmp != null) cache.put(key(item, maxDim), bmp)
        return bmp
    }

    fun prefetch(context: Context, item: MediaItem, maxDim: Int, scope: CoroutineScope) {
        if (cached(item, maxDim) == null) scope.launch { load(context, item, maxDim) }
    }

    private fun decode(context: Context, item: MediaItem, maxDim: Int): Bitmap? {
        val cr = context.contentResolver
        if (!item.isVideo) {
            try {
                return ImageDecoder.decodeBitmap(ImageDecoder.createSource(cr, item.uri)) { decoder, info, _ ->
                    val largest = max(info.size.width, info.size.height)
                    if (largest > maxDim) decoder.setTargetSampleSize(max(1, largest / maxDim))
                }
            } catch (e: Exception) {
                // Fallback unten
            }
        }
        return try {
            cr.loadThumbnail(item.uri, Size(maxDim, maxDim), null)
        } catch (e: Exception) {
            null
        }
    }
}
