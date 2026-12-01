package zone.yni.digiswipe

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.AccelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isVisible
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/** Eine Karte, die man nach links (löschen) oder rechts (behalten) wischen kann. */
class SwipeCardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    interface Listener {
        fun onSwiped(card: SwipeCardView, toRight: Boolean)
        fun onTap(card: SwipeCardView)
    }

    var listener: Listener? = null

    /** Fortschritt -1 (ganz links) .. 1 (ganz rechts) während des Ziehens. */
    var onDrag: ((Float) -> Unit)? = null

    var swipeEnabled = true
        private set

    private val image: ImageView
    private val texture: TextureView
    private val stampKeep: View
    private val stampDelete: View
    private val videoBadge: View
    private val videoDuration: TextView
    private val muteIcon: ImageView

    private var boundId = -1L
    private var loadJob: Job? = null

    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var videoUri: Uri? = null
    private var muted = true

    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var tracker: VelocityTracker? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    init {
        LayoutInflater.from(context).inflate(R.layout.view_swipe_card, this, true)
        image = findViewById(R.id.card_image)
        texture = findViewById(R.id.card_video)
        stampKeep = findViewById(R.id.stamp_keep)
        stampDelete = findViewById(R.id.stamp_delete)
        videoBadge = findViewById(R.id.video_badge)
        videoDuration = findViewById(R.id.video_duration)
        muteIcon = findViewById(R.id.mute_icon)
        setBackgroundResource(R.drawable.bg_card)
        clipToOutline = true

        texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                videoUri?.let { startPlayer(it) }
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                player?.let { fitVideo(it.videoWidth, it.videoHeight) }
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                releasePlayer()
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
    }

    // ------------------------------------------------------------------ Inhalt

    fun bind(item: MediaItem, scope: CoroutineScope) {
        videoBadge.isVisible = item.isVideo
        muteIcon.isVisible = item.isVideo
        videoDuration.text = formatDuration(item.durationMs)
        if (boundId == item.id && image.drawable != null) return
        boundId = item.id
        loadJob?.cancel()
        val cached = Thumbs.cached(item, CARD_SIZE)
        image.setImageBitmap(cached)
        if (cached == null) {
            loadJob = scope.launch {
                val bmp = Thumbs.load(context, item, CARD_SIZE)
                if (boundId == item.id) image.setImageBitmap(bmp)
            }
        }
    }

    fun playVideo(uri: Uri, muted: Boolean) {
        this.muted = muted
        updateMuteIcon()
        if (videoUri == uri && player != null) return
        releasePlayer()
        videoUri = uri
        if (texture.isAvailable) startPlayer(uri)
    }

    fun stopVideo() {
        videoUri = null
        releasePlayer()
    }

    fun setMuted(m: Boolean) {
        muted = m
        val v = if (m) 0f else 1f
        player?.setVolume(v, v)
        updateMuteIcon()
    }

    private fun updateMuteIcon() {
        muteIcon.setImageResource(if (muted) R.drawable.ic_volume_off else R.drawable.ic_volume_on)
    }

    private fun startPlayer(uri: Uri) {
        val st = texture.surfaceTexture ?: return
        releasePlayer()
        val s = Surface(st)
        surface = s
        val mp = MediaPlayer()
        player = mp
        try {
            mp.setDataSource(context, uri)
            mp.setSurface(s)
            mp.isLooping = true
            val v = if (muted) 0f else 1f
            mp.setVolume(v, v)
            mp.setOnVideoSizeChangedListener { _, w, h -> fitVideo(w, h) }
            mp.setOnInfoListener { _, what, _ ->
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) texture.alpha = 1f
                false
            }
            mp.setOnPreparedListener { it.start() }
            mp.setOnErrorListener { _, _, _ ->
                texture.alpha = 0f
                true
            }
            mp.prepareAsync()
        } catch (e: Exception) {
            releasePlayer()
        }
    }

    private fun releasePlayer() {
        texture.alpha = 0f
        player?.let {
            try {
                it.reset()
                it.release()
            } catch (_: Exception) {
            }
        }
        player = null
        surface?.release()
        surface = null
    }

    private fun fitVideo(w: Int, h: Int) {
        if (w == 0 || h == 0 || texture.width == 0 || texture.height == 0) return
        val vw = texture.width.toFloat()
        val vh = texture.height.toFloat()
        val scale = min(vw / w, vh / h)
        val m = Matrix()
        m.setScale(w * scale / vw, h * scale / vh, vw / 2f, vh / 2f)
        texture.setTransform(m)
    }

    // ------------------------------------------------------------------ Gesten

    fun reset() {
        animate().cancel()
        translationX = 0f
        translationY = 0f
        rotation = 0f
        stampKeep.alpha = 0f
        stampDelete.alpha = 0f
        swipeEnabled = true
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!swipeEnabled) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX
                downY = e.rawY
                dragging = false
                animate().cancel()
                tracker?.recycle()
                tracker = VelocityTracker.obtain().also { it.addMovement(e) }
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                tracker?.addMovement(e)
                val dx = e.rawX - downX
                val dy = e.rawY - downY
                if (!dragging && hypot(dx, dy) > slop) dragging = true
                if (dragging) applyDrag(dx, dy)
            }
            MotionEvent.ACTION_UP -> {
                tracker?.addMovement(e)
                tracker?.computeCurrentVelocity(1000)
                val vx = tracker?.xVelocity ?: 0f
                tracker?.recycle()
                tracker = null
                val dx = e.rawX - downX
                if (!dragging) {
                    performClick()
                } else {
                    val threshold = width * 0.28f
                    when {
                        dx > threshold || (vx > FLING && dx > 0) -> flyOut(true)
                        dx < -threshold || (vx < -FLING && dx < 0) -> flyOut(false)
                        else -> settle()
                    }
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                tracker?.recycle()
                tracker = null
                settle()
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        listener?.onTap(this)
        return true
    }

    private fun applyDrag(dx: Float, dy: Float) {
        translationX = dx
        translationY = dy * 0.25f
        rotation = dx / width.coerceAtLeast(1) * 12f
        val p = (abs(dx) / (width * 0.28f).coerceAtLeast(1f)).coerceIn(0f, 1f)
        stampKeep.alpha = if (dx > 0) p else 0f
        stampDelete.alpha = if (dx < 0) p else 0f
        onDrag?.invoke((dx / width.coerceAtLeast(1)).coerceIn(-1f, 1f))
    }

    /** Karte rauswerfen (auch per Button nutzbar). */
    fun flyOut(toRight: Boolean) {
        if (!swipeEnabled) return
        swipeEnabled = false
        performHapticFeedback(
            if (toRight) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.REJECT
        )
        val dist = ((parent as? View)?.width ?: width).toFloat()
        val target = if (toRight) dist * 1.4f else -dist * 1.4f
        (if (toRight) stampKeep else stampDelete).alpha = 1f
        onDrag?.invoke(if (toRight) 1f else -1f)
        animate()
            .translationX(target)
            .translationY(translationY + 60f)
            .rotation(if (toRight) 22f else -22f)
            .setDuration(230)
            .setInterpolator(AccelerateInterpolator())
            .withEndAction { listener?.onSwiped(this, toRight) }
            .start()
    }

    private fun settle() {
        onDrag?.invoke(0f)
        stampKeep.animate().alpha(0f).setDuration(150).start()
        stampDelete.animate().alpha(0f).setDuration(150).start()
        animate()
            .translationX(0f)
            .translationY(0f)
            .rotation(0f)
            .setDuration(260)
            .setInterpolator(OvershootInterpolator(1.1f))
            .start()
    }

    companion object {
        private const val FLING = 1800f

        fun formatDuration(ms: Long): String {
            val total = ms / 1000
            val h = total / 3600
            val m = (total % 3600) / 60
            val s = total % 60
            return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
        }
    }
}
