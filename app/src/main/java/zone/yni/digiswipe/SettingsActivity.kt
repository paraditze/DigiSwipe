package zone.yni.digiswipe

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class SettingsActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var daysSection: View
    private lateinit var manageStatus: TextView
    private lateinit var btnManage: MaterialButton

    private val dayButtons = mapOf(
        R.id.days_1 to 1,
        R.id.days_3 to 3,
        R.id.days_7 to 7,
        R.id.days_14 to 14,
        R.id.days_30 to 30,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(R.layout.activity_settings)
        setResult(Activity.RESULT_OK)

        findViewById<View>(R.id.btn_back).setOnClickListener { finish() }
        daysSection = findViewById(R.id.days_section)
        manageStatus = findViewById(R.id.manage_status)
        btnManage = findViewById(R.id.btn_manage)

        val modeGroup = findViewById<RadioGroup>(R.id.mode_group)
        modeGroup.check(if (prefs.deleteMode == DeleteMode.TRASH) R.id.radio_trash else R.id.radio_immediate)
        modeGroup.setOnCheckedChangeListener { _, id ->
            prefs.deleteMode = if (id == R.id.radio_immediate) DeleteMode.IMMEDIATE else DeleteMode.TRASH
            updateUi()
        }

        val daysGroup = findViewById<MaterialButtonToggleGroup>(R.id.days_group)
        val current = dayButtons.entries.firstOrNull { it.value == prefs.retentionDays }?.key ?: R.id.days_7
        daysGroup.check(current)
        daysGroup.addOnButtonCheckedListener { _, id, checked ->
            if (checked) dayButtons[id]?.let { prefs.retentionDays = it }
        }

        btnManage.setOnClickListener {
            try {
                startActivity(Perms.manageMediaIntent(this))
            } catch (e: Exception) {
                Toast.makeText(this, R.string.not_supported, Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<View>(R.id.btn_gallery_access).setOnClickListener {
            startActivity(Perms.appSettingsIntent(this))
        }
        findViewById<View>(R.id.btn_reset).setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.reset_title)
                .setMessage(R.string.reset_message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.reset_confirm) { _, _ ->
                    prefs.clearKept()
                    Toast.makeText(this, R.string.reset_done, Toast.LENGTH_SHORT).show()
                }
                .show()
        }
        findViewById<TextView>(R.id.version).text = getString(R.string.version_text, BuildConfig.VERSION_NAME)
        updateUi()
    }

    override fun onResume() {
        super.onResume()
        updateUi()
    }

    private fun updateUi() {
        daysSection.isVisible = prefs.deleteMode == DeleteMode.TRASH
        val section = findViewById<View>(R.id.manage_section)
        section.isVisible = Perms.supportsManageMedia()
        val ok = Perms.canManageMedia(this)
        manageStatus.setText(if (ok) R.string.manage_on else R.string.manage_off)
        btnManage.setText(if (ok) R.string.change else R.string.allow)
    }
}
