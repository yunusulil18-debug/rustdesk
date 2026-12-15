package com.carriez.flutter_hbb

/**
 * Layar Agen Remote HP (Tahap 2, native ramping): status agen, topik rahasia
 * per HP, uji rantai, satu titik kalibrasi cadangan, jeda agen, dan jalan
 * pintas izin. Dibuka dari notifikasi agen atau pintasan tekan-lama ikon.
 */

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class RemoteHpActivity : Activity() {
    private lateinit var statusText: TextView
    private lateinit var topicText: TextView
    private lateinit var reportText: TextView
    private lateinit var pauseButton: Button
    private var calibrationView: View? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Remote HP"
        RemoteHpPrefs.topic(this)
        RemoteHpAgentService.startIfEnabled(this)
        setContentView(buildLayout())
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onDestroy() {
        removeCalibrationOverlay()
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun card(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.rgb(0x1C, 0x24, 0x33))
                setStroke(dp(1), Color.rgb(0x33, 0x40, 0x55))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
    }

    private fun label(text: String, size: Float = 14f, bold: Boolean = false): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(Color.rgb(0xE8, 0xED, 0xF5))
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, dp(2), 0, dp(2))
        }
    }

    private fun actionButton(text: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            this.text = text
            isAllCaps = false
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
            setOnClickListener { onClick() }
        }
    }

    private fun buildLayout(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundColor(Color.rgb(0x0E, 0x14, 0x20))
        }
        root.addView(label("Remote HP", 15f, bold = true))
        root.addView(label("Agen Perintah", 20f, bold = true))

        val statusCard = card()
        statusText = label("")
        statusCard.addView(statusText)
        reportText = label("", 13f)
        statusCard.addView(reportText)
        root.addView(statusCard)

        val topicCard = card()
        topicCard.addView(label("Topik perintah HP ini (rahasia)", 14f, bold = true))
        topicText = label("", 13f)
        topicCard.addView(topicText)
        topicCard.addView(label("Jangan dibagikan. Topik ini kunci membangunkan HP ini.", 12f))
        topicCard.addView(actionButton("Salin Topik") {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("topik Remote HP", RemoteHpPrefs.topic(this)))
            Toast.makeText(this, "Topik tersalin", Toast.LENGTH_SHORT).show()
        })
        root.addView(topicCard)

        val chainCard = card()
        chainCard.addView(label("Rantai Bangun Layar", 14f, bold = true))
        chainCard.addView(label("Kunci sentuhan wajib aktif sebelum layar dibangun. Batal darurat: ketuk pill 3x.", 12f))
        chainCard.addView(actionButton("Uji Jalankan Rantai") {
            RemoteHpChain.start(this, "uji manual")
            Toast.makeText(this, "Rantai dijalankan", Toast.LENGTH_SHORT).show()
        })
        chainCard.addView(actionButton("Ambil Titik Kalibrasi Cadangan") { startCalibration() })
        chainCard.addView(actionButton("Hapus Titik Kalibrasi") {
            RemoteHpPrefs.clearCalibration(this)
            refresh()
            Toast.makeText(this, "Titik kalibrasi dihapus", Toast.LENGTH_SHORT).show()
        })
        root.addView(chainCard)

        val agentCard = card()
        agentCard.addView(label("Agen & Izin", 14f, bold = true))
        pauseButton = actionButton("") {
            val enabled = !RemoteHpPrefs.isEnabled(this)
            RemoteHpPrefs.setEnabled(this, enabled)
            if (enabled) RemoteHpAgentService.startIfEnabled(this) else RemoteHpAgentService.stop(this)
            refresh()
        }
        agentCard.addView(pauseButton)
        agentCard.addView(actionButton("Izin Tampil di Atas Aplikasi") {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            }
        })
        agentCard.addView(actionButton("Izin Aksesibilitas (Kontrol Input)") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        root.addView(agentCard)

        return ScrollView(this).apply { addView(root) }
    }

    private fun refresh() {
        if (!::statusText.isInitialized) return
        val enabled = RemoteHpPrefs.isEnabled(this)
        val overlay = RemoteHpChain.canDrawOverlay(this)
        val input = InputService.isOpen
        val ready = MainService.isReady
        val calib = RemoteHpPrefs.calibration(this)
        statusText.text = buildString {
            appendLine("Agen: ${if (enabled) "aktif mendengarkan" else "jeda"}")
            appendLine("Layanan bagikan layar: ${if (ready) "siap" else "berhenti"}")
            appendLine("Kunci sentuhan (tampil di atas): ${if (overlay) "izin ada" else "izin BELUM ada"}")
            appendLine("Kontrol Input aksesibilitas: ${if (input) "menyala" else "MATI"}")
            append(
                "Titik kalibrasi cadangan: " +
                    if (calib == null) "belum diambil" else "tersimpan"
            )
        }
        topicText.text = RemoteHpPrefs.topic(this)
        val report = RemoteHpPrefs.lastReport(this)
        reportText.text = if (report.isEmpty()) {
            "Belum ada rantai yang berjalan."
        } else {
            "Laporan rantai terakhir:\n$report"
        }
        pauseButton.text = if (enabled) "Jeda Agen" else "Lanjutkan Agen"
    }

    private fun startCalibration() {
        if (!RemoteHpChain.canDrawOverlay(this)) {
            Toast.makeText(this, "Nyalakan izin Tampil di Atas Aplikasi dulu", Toast.LENGTH_LONG).show()
            return
        }
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val view = TextView(this).apply {
            text = "Ketuk titik tombol \"Mulai sekarang\" pada dialog tangkap layar.\nKetuk di mana saja untuk menyimpan titik itu."
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
            setBackgroundColor(Color.argb(170, 10, 16, 28))
        }
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        view.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_DOWN) {
                val metrics = resources.displayMetrics
                RemoteHpPrefs.saveCalibration(
                    this,
                    event.rawX / metrics.widthPixels.toFloat(),
                    event.rawY / metrics.heightPixels.toFloat()
                )
                removeCalibrationOverlay()
                refresh()
                Toast.makeText(this, "Titik kalibrasi tersimpan", Toast.LENGTH_SHORT).show()
            }
            true
        }
        calibrationView = view
        wm.addView(view, params)
    }

    private fun removeCalibrationOverlay() {
        val view = calibrationView ?: return
        calibrationView = null
        try {
            (getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(view)
        } catch (e: Exception) {
            // Sudah terlepas.
        }
    }
}
