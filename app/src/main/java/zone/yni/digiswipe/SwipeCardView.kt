package zone.yni.digiswipe

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign

/** Darstellungszustand einer Karte – wird zwischen Positionen interpoliert. */
data class CardState(
    val tx: Float = 0f,
    val ty: Float = 0f,
    val rot: Float = 0f,
    val rotY: Float = 0f,
    val scale: Float = 1f,
    val alpha: Float = 1f,
    val blur: Float = 0f,
    val tint: Float = 0f,
) {
    fun lerp(o: CardState, f: Float) = CardState(
        tx + (o.tx - tx) * f,
        ty + (o.ty - ty) * f,
        rot + (o.rot - rot) * f,
        rotY + (o.rotY - rotY) * f,
        scale + (o.scale - scale) * f,
        alpha + (o.alpha - alpha) * f,
        blur + (o.blur - blur) * f,
        tint + (o.tint - tint) * f,
    )
}

/**
 * Eine Karte über die ganze Bühne. Das Bild selbst sitzt zentriert im passenden Seitenverhältnis.
 * Beim Ziehen neigt und verkleinert sich das Bild und färbt sich rot (löschen) bzw. grün (behalten) mit Glow.
 */
class SwipeCardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    interface Listener {
        fun onDrag(card: SwipeCardView, progress: Float)
        fun onSettle(card: SwipeCardView)
        fun onSwipeCommitted(card: SwipeCardView, toRight: Boolean)
        fun onFlownOut(card: SwipeCardView)
        fun onTap(card: SwipeCardView)
    }

    var listener: Listener? = null
    var interactive = false

    var state = CardState()
        private set

    var item: MediaItem? = null
        private set

    private val density = resources.displayMetrics.density
    private val glow: View
    private val content: FrameLayout
    private val image: ImageView
    private val texture: TextureView
    private val tintView: View
    private val actionIcon: ImageView
    private val videoBadge: View
    private val videoDuration: TextView
    private val muteIcon: ImageView

    private val colorDelete = ContextCompat.getColor(context, R.color.delete)
    private val colorKeep = ContextCompat.getColor(context, R.color.keep)
    private val glowShape = GradientDrawable().apply { cornerRadius = 36 * density }
    private val glowPad = (56 * density).roundToInt()
    private var lastTintColor = 0
    private var lastBlurPx = -1

    private var aspect = 0.75f
    private var anim: ValueAnimator? = null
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
        clipChildren = false
        clipToPadding = false
        LayoutInflater.from(context).inflate(R.layout.view_swipe_card, this, true)
        glow = findViewById(R.id.card_glow)
        content = findViewById(R.id.card_content)
        image = findViewById(R.id.card_image)
        texture = findViewById(R.id.card_video)
        tintView = findViewById(R.id.card_tint)
        actionIcon = findViewById(R.id.card_action)
        videoBadge = findViewById(R.id.video_badge)
        videoDuration = findViewById(R.id.video_duration)
        muteIcon = findViewById(R.id.mute_icon)

        val radius = 30 * density
        content.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
        content.clipToOutline = true

        glow.background = InsetDrawable(glowShape, glowPad + (6 * density).roundToInt())
        glow.alpha = 0f
        if (Build.VERSION.SDK_INT >= 31) {
            val r = 26 * density
            glow.setRenderEffect(RenderEffect.createBlurEffect(r, r, Shader.TileMode.DECAL))
        } else {
            glow.isVisible = false
        }
        cameraDistance = 14000 * density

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

    // ------------------------------------------------------------------ Größe

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        if (w > 0 && h > 0) {
            val maxW = w * 0.78f
            val maxH = h * 0.92f
            var cw = maxW
            var ch = cw / aspect
            if (ch > maxH) {
                ch = maxH
                cw = ch * aspect
            }
            (content.layoutParams as LayoutParams).apply {
                width = cw.roundToInt()
                height = ch.roundToInt()
                gravity = Gravity.CENTER
            }
            (glow.layoutParams as LayoutParams).apply {
                width = cw.roundToInt() + glowPad * 2
                height = ch.roundToInt() + glowPad * 2
                gravity = Gravity.CENTER
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun setAspect(a: Float) {
        val v = a.coerceIn(0.35f, 2.6f)
        if (abs(v - aspect) > 0.005f) {
            aspect = v
            requestLayout()
        }
    }

    // ------------------------------------------------------------------ Inhalt

    fun bind(item: MediaItem, scope: CoroutineScope) {
        val same = this.item?.id == item.id
        this.item = item
        videoBadge.isVisible = item.isVideo
        muteIcon.isVisible = item.isVideo
        videoDuration.text = formatDuration(item.durationMs)
        if (same && image.drawable != null) return

        loadJob?.cancel()
        setAspect(item.aspect)
        val cached = Thumbs.cached(item, CARD_SIZE)
        image.setImageBitmap(cached)
        image.alpha = 1f
        if (cached != null) {
            setAspect(cached.width.toFloat() / cached.height)
        } else {
            loadJob = scope.launch {
                val bmp = Thumbs.load(context, item, CARD_SIZE) ?: return@launch
                if (this@SwipeCardView.item?.id != item.id) return@launch
                setAspect(bmp.width.toFloat() / bmp.height)
                image.alpha = 0f
                image.setImageBitmap(bmp)
                image.animate().alpha(1f).setDuration(220).start()
            }
        }
    }

    fun clear() {
        loadJob?.cancel()
        stopVideo()
        item = null
        image.setImageDrawable(null)
        isVisible = false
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
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                    texture.animate().alpha(1f).setDuration(200).start()
                }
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
        texture.animate().cancel()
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

    /** Video im Bildausschnitt füllend (wie centerCrop). */
    private fun fitVideo(w: Int, h: Int) {
        if (w == 0 || h == 0 || texture.width == 0 || texture.height == 0) return
        val vw = texture.width.toFloat()
        val vh = texture.height.toFloat()
        val scale = maxOf(vw / w, vh / h)
        val m = Matrix()
        m.setScale(w * scale / vw, h * scale / vh, vw / 2f, vh / 2f)
        texture.setTransform(m)
    }

    // ------------------------------------------------------------------ Zustand / Animation

    fun applyState(s: CardState) {
        state = s
        translationX = s.tx
        translationY = s.ty
        rotation = s.rot
        rotationY = s.rotY
        scaleX = s.scale
        scaleY = s.scale
        alpha = s.alpha.coerceIn(0f, 1f)
        setBlur(s.blur)
        setTint(s.tint)
    }

    fun animateTo(
        target: CardState,
        duration: Long,
        interp: TimeInterpolator = EMPHASIZED,
        end: (() -> Unit)? = null,
    ) {
        anim?.cancel()
        val from = state
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration
            interpolator = interp
            addUpdateListener { applyState(from.lerp(target, it.animatedValue as Float)) }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (!cancelled) end?.invoke()
                }
            })
            start()
        }
    }

    fun cancelAnim() {
        anim?.cancel()
        anim = null
    }

    private fun setBlur(r: Float) {
        if (Build.VERSION.SDK_INT < 31) return
        val px = (r.coerceAtLeast(0f) * density).roundToInt()
        if (px == lastBlurPx) return
        lastBlurPx = px
        content.setRenderEffect(
            if (px <= 0) null else RenderEffect.createBlurEffect(px.toFloat(), px.toFloat(), Shader.TileMode.CLAMP)
        )
    }

    private fun setTint(t: Float) {
        val a = abs(t).coerceIn(0f, 1f)
        if (a < 0.01f) {
            tintView.alpha = 0f
            actionIcon.alpha = 0f
            glow.alpha = 0f
            return
        }
        val color = if (t < 0) colorDelete else colorKeep
        if (color != lastTintColor) {
            lastTintColor = color
            tintView.setBackgroundColor(color)
            glowShape.setColor(color)
            actionIcon.setImageResource(if (t < 0) R.drawable.ic_close else R.drawable.ic_check)
        }
        tintView.alpha = a * 0.45f
        actionIcon.alpha = a
        val s = 0.55f + 0.45f * a
        actionIcon.scaleX = s
        actionIcon.scaleY = s
        glow.alpha = a * 0.85f
    }

    // ------------------------------------------------------------------ Gesten

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!interactive || item == null) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX
                downY = e.rawY
                dragging = false
                tracker?.recycle()
                tracker = VelocityTracker.obtain().also { it.addMovement(e) }
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                tracker?.addMovement(e)
                val dx = e.rawX - downX
                val dy = e.rawY - downY
                if (!dragging && hypot(dx, dy) > slop) {
                    dragging = true
                    cancelAnim()
                }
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
                    val threshold = width * THRESHOLD
                    when {
                        dx > threshold || (vx > FLING && dx > 0) -> flyOut(true, vx)
                        dx < -threshold || (vx < -FLING && dx < 0) -> flyOut(false, vx)
                        else -> settle()
                    }
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                tracker?.recycle()
                tracker = null
                if (dragging) settle()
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
        val w = width.coerceAtLeast(1).toFloat()
        val p = (dx / w).coerceIn(-1.5f, 1.5f)
        val k = (abs(dx) / (w * THRESHOLD)).coerceIn(0f, 1f)
        // weich auslaufend statt linear
        val ease = 1f - (1f - k) * (1f - k)
        applyState(
            CardState(
                tx = dx,
                ty = dy * 0.18f,
                rot = p * 26f,
                rotY = -p * 12f,
                scale = 1f - 0.2f * ease,
                alpha = 1f,
                blur = 0f,
                tint = sign(dx) * ease,
            )
        )
        listener?.onDrag(this, sign(dx) * ease)
    }

    /** Karte rauswerfen – per Geste oder Button. */
    fun flyOut(toRight: Boolean, velocity: Float = 0f) {
        if (!interactive || item == null) return
        interactive = false
        performHapticFeedback(
            if (toRight) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.REJECT
        )
        val w = width.toFloat()
        val s = if (toRight) 1f else -1f
        val target = CardState(
            tx = s * w * 1.25f,
            ty = state.ty + 70 * density,
            rot = s * 34f,
            rotY = -s * 16f,
            scale = 0.66f,
            alpha = 0f,
            blur = 0f,
            tint = s,
        )
        val remaining = abs(target.tx - state.tx)
        val dur = if (abs(velocity) > 800f) {
            (remaining / abs(velocity) * 1000f).toLong().coerceIn(180L, 360L)
        } else {
            360L
        }
        listener?.onSwipeCommitted(this, toRight)
        animateTo(target, dur, FLY) { listener?.onFlownOut(this) }
    }

    private fun settle() {
        listener?.onSettle(this)
        animateTo(CardState(), 520L, SPRINGY)
    }

    companion object {
        private const val THRESHOLD = 0.26f
        private const val FLING = 1600f

        val EMPHASIZED: TimeInterpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
        val FLY: TimeInterpolator = PathInterpolator(0.3f, 0f, 0.8f, 0.4f)

        /** Leichtes Nachfedern beim Zurückschnappen. */
        val SPRINGY = TimeInterpolator { t ->
            if (t >= 1f) 1f else 1f - kotlin.math.exp(-7f * t) * kotlin.math.cos(8f * t)
        }

        fun formatDuration(ms: Long): String {
            val total = ms / 1000
            val h = total / 3600
            val m = (total % 3600) / 60
            val sec = total % 60
            return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
        }
    }
}
