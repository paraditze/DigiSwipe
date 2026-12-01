package zone.yni.digiswipe

import android.app.Activity
import android.app.PendingIntent
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

/**
 * Basis für Activities, die Medien in den Papierkorb verschieben / löschen / wiederherstellen.
 * Android verlangt dafür eine System-Bestätigung – mit "Medienverwaltung" läuft sie ohne Dialog durch.
 * Anfragen werden nacheinander abgearbeitet.
 */
abstract class MediaOpsActivity : AppCompatActivity() {

    private val queue = ArrayDeque<Pair<() -> PendingIntent, (Boolean) -> Unit>>()
    private var running: ((Boolean) -> Unit)? = null

    private val launcher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
            val cb = running
            running = null
            cb?.invoke(r.resultCode == Activity.RESULT_OK)
            next()
        }

    protected val isBusy: Boolean get() = running != null || queue.isNotEmpty()

    protected fun requestTrash(uris: List<Uri>, trash: Boolean, cb: (Boolean) -> Unit) {
        if (uris.isEmpty()) { cb(true); return }
        enqueue({ MediaStore.createTrashRequest(contentResolver, uris, trash) }, cb)
    }

    protected fun requestDelete(uris: List<Uri>, cb: (Boolean) -> Unit) {
        if (uris.isEmpty()) { cb(true); return }
        enqueue({ MediaStore.createDeleteRequest(contentResolver, uris) }, cb)
    }

    private fun enqueue(make: () -> PendingIntent, cb: (Boolean) -> Unit) {
        queue.addLast(make to cb)
        if (running == null) next()
    }

    private fun next() {
        if (running != null) return
        val (make, cb) = queue.removeFirstOrNull() ?: return
        try {
            val pi = make()
            running = cb
            launcher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
        } catch (e: Exception) {
            running = null
            cb(false)
            next()
        }
    }

    protected fun toast(res: Int) = Toast.makeText(this, res, Toast.LENGTH_SHORT).show()
}
