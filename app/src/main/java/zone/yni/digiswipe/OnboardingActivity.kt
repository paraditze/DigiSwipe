package zone.yni.digiswipe

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView

/** Erster Start: Galerie-Zugriff, Lösch-Berechtigung, Papierkorb oder sofort löschen. */
class OnboardingActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var steps: List<View>
    private lateinit var stepLabel: TextView
    private lateinit var btnGallery: MaterialButton
    private lateinit var galleryHint: TextView
    private lateinit var optionTrash: MaterialCardView
    private lateinit var optionImmediate: MaterialCardView

    private var step = 0
    private var mode = DeleteMode.TRASH
    private var deniedOnce = false

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (Perms.hasRead(this)) {
                goAfterPermission()
            } else {
                deniedOnce = true
                galleryHint.isVisible = true
                btnGallery.setText(R.string.open_settings)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(R.layout.activity_onboarding)

        steps = listOf(
            findViewById(R.id.step_gallery),
            findViewById(R.id.step_delete),
            findViewById(R.id.step_mode),
        )
        stepLabel = findViewById(R.id.step_label)
        btnGallery = findViewById(R.id.btn_grant_gallery)
        galleryHint = findViewById(R.id.gallery_hint)
        optionTrash = findViewById(R.id.option_trash)
        optionImmediate = findViewById(R.id.option_immediate)

        btnGallery.setOnClickListener {
            if (deniedOnce) {
                startActivity(Perms.appSettingsIntent(this))
            } else {
                permLauncher.launch(Perms.readPermissions())
            }
        }
        findViewById<View>(R.id.btn_grant_delete).setOnClickListener {
            try {
                startActivity(Perms.manageMediaIntent(this))
            } catch (e: Exception) {
                show(2)
            }
        }
        findViewById<View>(R.id.btn_skip_delete).setOnClickListener { show(2) }

        optionTrash.setOnClickListener { selectMode(DeleteMode.TRASH) }
        optionImmediate.setOnClickListener { selectMode(DeleteMode.IMMEDIATE) }
        findViewById<View>(R.id.btn_start).setOnClickListener {
            prefs.deleteMode = mode
            prefs.retentionDays = 7
            prefs.onboardingDone = true
            startActivity(Intent(this, MainActivity::class.java))
            finish()
        }

        selectMode(DeleteMode.TRASH)
        if (Perms.hasRead(this)) goAfterPermission() else show(0)
    }

    override fun onResume() {
        super.onResume()
        if (step == 0 && Perms.hasRead(this)) goAfterPermission()
        if (step == 1 && Perms.canManageMedia(this)) show(2)
    }

    private fun goAfterPermission() {
        show(if (Perms.supportsManageMedia() && !Perms.canManageMedia(this)) 1 else 2)
    }

    private fun show(i: Int) {
        step = i
        steps.forEachIndexed { idx, v -> v.isVisible = idx == i }
        stepLabel.text = getString(R.string.step_of, i + 1, steps.size)
    }

    private fun selectMode(m: DeleteMode) {
        mode = m
        val accent = ContextCompat.getColor(this, R.color.accent)
        val stroke = ContextCompat.getColor(this, R.color.stroke)
        val dp = resources.displayMetrics.density
        listOf(optionTrash to DeleteMode.TRASH, optionImmediate to DeleteMode.IMMEDIATE).forEach { (card, cm) ->
            val selected = cm == m
            card.strokeColor = if (selected) accent else stroke
            card.strokeWidth = ((if (selected) 2 else 1) * dp).toInt()
            card.cardElevation = if (selected) 6 * dp else 0f
        }
    }
}
