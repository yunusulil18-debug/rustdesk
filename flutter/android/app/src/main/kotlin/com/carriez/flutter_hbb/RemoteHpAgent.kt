package com.carriez.flutter_hbb

/**
 * Remote HP Tahap 2: agen pendengar perintah + rantai bangun layar internal.
 *
 * Aturan paten bro:
 * - Kunci sentuhan WAJIB aktif SEBELUM layar dibangun; pill penanda di atas,
 *   batal darurat ketuk pill 3x, lepas saat selesai/gagal/batal/timeout.
 * - Tanpa makro: layanan dinyalakan dari dalam (jalur yang sama dengan
 *   BootReceiver), dialog tangkap layar diketuk sekali lewat deteksi label
 *   aksesibilitas, titik kalibrasi hanya cadangan bila label tidak ketemu.
 * - Agen diam total saat aplikasi dibuka manual: rantai hanya jalan dari
 *   perintah jarak jauh (ntfy) atau tombol Uji Jalankan.
 * - Notifikasi bilah atas (layanan + sambungan) tetap tampil; yang dibuang
 *   hanya dialog peringatan SCAM dan ikon mengambang.
 * - Topik ntfy dibuat acak per HP saat pertama kali agen disiapkan dan hanya
 *   disimpan di HP ini; tidak ada topik/link rahasia yang ditanam di APK.
 */

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.TextView
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

object RemoteHpPrefs {
    const val NAME = "remote_hp_agent"
    private const val KEY_TOPIC = "topic"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_CALIB_X = "calib_x"
    private const val KEY_CALIB_Y = "calib_y"
    private const val KEY_LAST_REPORT = "last_report"
    private const val KEY_LAST_RESULT = "last_result"

    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    /** Topik perintah per HP; dibuat sekali, acak, tidak pernah ditanam di APK. */
    fun topic(context: Context): String {
        val p = prefs(context)
        p.getString(KEY_TOPIC, null)?.let { if (it.isNotBlank()) return it }
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        val topic = "remotehp-" + bytes.joinToString("") { "%02x".format(it) }
        p.edit().putString(KEY_TOPIC, topic).apply()
        return topic
    }

    /** Ganti topik perintah; topik lama langsung mati (cabut akses). */
    fun rotateTopic(context: Context): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        val topic = "remotehp-" + bytes.joinToString("") { "%02x".format(it) }
        prefs(context).edit().putString(KEY_TOPIC, topic).apply()
        return topic
    }

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun calibration(context: Context): Pair<Float, Float>? {
        val p = prefs(context)
        val x = p.getFloat(KEY_CALIB_X, -1f)
        val y = p.getFloat(KEY_CALIB_Y, -1f)
        return if (x in 0f..1f && y in 0f..1f) Pair(x, y) else null
    }

    fun setCalibration(context: Context, x: Float, y: Float) {
        prefs(context).edit().putFloat(KEY_CALIB_X, x).putFloat(KEY_CALIB_Y, y).apply()
    }

    /** Simpan titik kalibrasi cadangan (pecahan 0..1 dari ukuran layar). */
    fun saveCalibration(context: Context, x: Float, y: Float) =
        setCalibration(context, x, y)

    fun clearCalibration(context: Context) {
        prefs(context).edit().remove(KEY_CALIB_X).remove(KEY_CALIB_Y).apply()
    }

    fun saveReport(context: Context, report: String, result: String) {
        prefs(context).edit()
            .putString(KEY_LAST_REPORT, report)
            .putString(KEY_LAST_RESULT, result)
            .apply()
    }

    fun lastReport(context: Context): String =
        prefs(context).getString(KEY_LAST_REPORT, "") ?: ""

    fun lastResult(context: Context): String =
        prefs(context).getString(KEY_LAST_RESULT, "") ?: ""
}

object RemoteHpChain {
    private const val logTag = "RemoteHpChain"
    private const val TOTAL_TIMEOUT_MS = 120_000L
    private const val LABEL_WAIT_MS = 5_000L
    private val START_LABELS = listOf(
        "mulai sekarang", "start now", "mulai", "start", "izinkan", "allow"
    )
    private val SERVICE_LABELS = listOf("mulai layanan", "start service")

    private val main = Handler(Looper.getMainLooper())
    @Volatile var isRunning = false
        private set
    @Volatile private var cancelled = false
    @Volatile private var tappedDialog = false
    @Volatile private var tappedService = false
    private var appOpenedAt = 0L
    private var appContext: Context? = null
    private var windowManager: WindowManager? = null
    private var lockView: View? = null
    private var lockParams: WindowManager.LayoutParams? = null
    private var pillView: TextView? = null
    private var pillParams: WindowManager.LayoutParams? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var startedAt = 0L
    private var serviceStartedAt = 0L
    private val steps = mutableListOf<String>()
    @Volatile private var currentStage = ""
    @Volatile private var currentResult = ""
    private var pillTapCount = 0
    private var pillFirstTapAt = 0L

    /** Izin tampil di atas aplikasi lain (syarat kunci sentuhan overlay). */
    fun canDrawOverlay(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
            Settings.canDrawOverlays(context)

    private fun stamp(): String =
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())

    private fun step(text: String) {
        val line = "${stamp()} $text"
        synchronized(steps) { steps.add(line) }
        Log.d(logTag, line)
        currentStage = text
        main.post { pillView?.text = "🔒 Remote HP • $text\nketuk pill 3x untuk batal" }
        persist("BERJALAN")
        publishStatus()
    }

    /** Kabar tahap ke pengendali seketika, bukan menunggu heartbeat berkala. */
    private fun publishStatus() {
        val ctx = appContext ?: return
        val stage = currentStage
        val result = currentResult
        thread(name = "remote-hp-status") {
            RemoteHpStore.publishHeartbeat(ctx, stage, result)
        }
    }

    private fun persist(result: String) {
        val ctx = appContext ?: return
        val report = synchronized(steps) { steps.joinToString("\n") }
        RemoteHpPrefs.saveReport(ctx, report, result)
    }

    /**
     * Mulai rantai. Kunci sentuhan dipasang pertama kali, sebelum layar
     * dibangun. Tanpa izin tampil di atas aplikasi, rantai berhenti dengan
     * alasan tertulis dan layar tidak dibangun sama sekali.
     */
    fun start(context: Context, source: String) {
        main.post {
            if (isRunning) {
                Log.d(logTag, "rantai sudah berjalan, perintah $source diabaikan")
                return@post
            }
            val ctx = context.applicationContext
            appContext = ctx
            synchronized(steps) { steps.clear() }
            cancelled = false
            tappedDialog = false
            tappedService = false
            appOpenedAt = 0L
            currentStage = ""
            currentResult = "" 
            pillTapCount = 0
            startedAt = System.currentTimeMillis()
            serviceStartedAt = 0L
            isRunning = true
            step("Perintah diterima ($source)")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                !Settings.canDrawOverlays(ctx)
            ) {
                finish(false, "Izin Tampil di Atas Aplikasi belum menyala, kunci sentuhan tidak bisa dipasang")
                return@post
            }
            if (!installTouchLock(ctx)) {
                finish(false, "Kunci sentuhan gagal dipasang")
                return@post
            }
            step("Kunci sentuhan aktif")
            main.postDelayed({ if (isRunning) finish(false, "Batas waktu 120 detik habis di tahap: $currentStage") }, TOTAL_TIMEOUT_MS)

            if (MainService.isReady) {
                step("Layanan sudah siap, tidak perlu dibangunkan")
                finish(true, "Layanan sudah siap")
                return@post
            }
            wakeScreen(ctx)
            step("Layar dibangunkan, membuka kunci layar")
            // Aktivitas transparan showWhenLocked/turnScreenOn yang meminta
            // dismiss keyguard; hasilnya masuk lewat onKeyguardResult.
            try {
                ctx.startActivity(
                    Intent(ctx, RemoteHpWakeActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (e: Exception) {
                finish(false, "Gagal membuka layar: ${e.message}")
            }
        }
    }

    /** Dipanggil RemoteHpWakeActivity sesudah keyguard beres/gagal. */
    fun onKeyguardResult(context: Context, unlocked: Boolean) {
        main.post {
            if (!isRunning) return@post
            if (cancelled) return@post
            if (!unlocked) {
                finish(false, "Layar terkunci PIN, rantai tidak bisa lanjut")
                return@post
            }
            // Alur manual yang terbukti (arahan bro): buka aplikasi Remote HP
            // -> ketuk Mulai Layanan -> dialog tangkap layar diketuk agen.
            step("Membuka aplikasi Remote HP")
            try {
                val launch = context.packageManager
                    .getLaunchIntentForPackage(context.packageName)
                    ?: Intent(context, MainActivity::class.java)
                launch.addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
                context.startActivity(launch)
            } catch (e: Exception) {
                finish(false, "Gagal membuka aplikasi Remote HP: ${e.message}")
                return@post
            }
            appOpenedAt = System.currentTimeMillis()
            step("Menunggu tombol Mulai Layanan")
            main.postDelayed({ pollServiceButton(context) }, 800)
        }
    }

    /** Ketuk Mulai Layanan sekali lewat label; cadangan jalur internal. */
    private fun pollServiceButton(context: Context) {
        if (!isRunning || cancelled) return
        if (MainService.isReady) {
            step("Layanan siap, layar bisa disambung")
            finish(true, "Layanan siap")
            return
        }
        if (!tappedService) {
            val button = findButton(SERVICE_LABELS, ownAppOnly = true)
            if (button != null) {
                tappedService = true
                step("Mengetuk Mulai Layanan")
                serviceStartedAt = System.currentTimeMillis()
                tapNodeOrPoint(button)
                step("Menunggu dialog tangkap layar")
                main.postDelayed({ pollDialog() }, 600)
                return
            }
            if (System.currentTimeMillis() - appOpenedAt >= 15_000L) {
                // Tombol tidak ketemu (mis. halaman lain): jalur internal
                // yang sama dengan BootReceiver sebagai cadangan terakhir.
                tappedService = true
                step("Tombol Mulai tidak ketemu, menyalakan layanan dari dalam")
                val intent = Intent(context, MainService::class.java).apply {
                    action = ACT_INIT_MEDIA_PROJECTION_AND_SERVICE
                    putExtra(EXT_INIT_FROM_BOOT, true)
                }
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        context.startForegroundService(intent)
                    } else {
                        context.startService(intent)
                    }
                } catch (e: Exception) {
                    finish(false, "Gagal menyalakan layanan: ${e.message}")
                    return
                }
                serviceStartedAt = System.currentTimeMillis()
                step("Menunggu dialog tangkap layar")
                main.postDelayed({ pollDialog() }, 600)
                return
            }
        }
        main.postDelayed({ pollServiceButton(context) }, 400)
    }

    private fun pollDialog() {
        if (!isRunning || cancelled) return
        if (MainService.isReady) {
            step("Layanan siap, layar bisa disambung")
            finish(true, "Layanan siap")
            return
        }
        val ctx = appContext ?: return
        val waited = System.currentTimeMillis() - serviceStartedAt
        if (!tappedDialog) {
            val button = findStartButton()
            if (button != null) {
                tappedDialog = true
                step("Label dialog ketemu, diketuk sekali")
                tapNodeOrPoint(button)
            } else if (waited >= LABEL_WAIT_MS) {
                val calib = RemoteHpPrefs.calibration(ctx)
                if (calib != null) {
                    tappedDialog = true
                    step("Label tidak ketemu, memakai titik kalibrasi cadangan")
                    val metrics = ctx.resources.displayMetrics
                    tapPoint(
                        (calib.first * metrics.widthPixels).toInt(),
                        (calib.second * metrics.heightPixels).toInt()
                    )
                } else if (waited >= LABEL_WAIT_MS + 45_000L) {
                    finish(false, "Dialog tangkap layar tidak muncul / label tidak ketemu dan belum ada titik kalibrasi")
                    return
                }
            }
        }
        main.postDelayed({ pollDialog() }, 250)
    }

    /**
     * Cari tombol mulai pada dialog sistem. Hanya membaca jendela sistem
     * (systemui) dan hanya selama rantai berjalan; di luar rantai agen diam.
     */
    private fun findStartButton(): AccessibilityNodeInfo? =
        findButton(START_LABELS, ownAppOnly = false)

    private fun findButton(
        labels: List<String>,
        ownAppOnly: Boolean
    ): AccessibilityNodeInfo? {
        val service = InputService.ctx ?: return null
        val roots = mutableListOf<AccessibilityNodeInfo>()
        try {
            service.windows?.forEach { window ->
                window.root?.let { roots.add(it) }
            }
        } catch (e: Exception) {
            Log.d(logTag, "windows gagal dibaca: ${e.message}")
        }
        if (roots.isEmpty()) {
            try {
                service.rootInActiveWindow?.let { roots.add(it) }
            } catch (e: Exception) {
                Log.d(logTag, "rootInActiveWindow gagal: ${e.message}")
            }
        }
        val ownPackage = appContext?.packageName ?: ""
        for (root in roots) {
            val pkg = root.packageName?.toString() ?: ""
            if (ownAppOnly) {
                if (pkg != ownPackage) continue
            } else if (pkg.isNotEmpty() && !pkg.contains("systemui") &&
                !pkg.contains("permissioncontroller") && pkg != "android"
            ) continue
            findByLabel(root, labels)?.let { return it }
        }
        return null
    }

    private fun findByLabel(
        node: AccessibilityNodeInfo,
        labels: List<String>
    ): AccessibilityNodeInfo? {
        val text = (node.text?.toString() ?: node.contentDescription?.toString() ?: "")
            .trim().lowercase(Locale.US)
        if (text in labels) {
            var target: AccessibilityNodeInfo? = node
            while (target != null && !target.isClickable) {
                target = target.parent
            }
            return target ?: node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findByLabel(child, labels)?.let { return it }
        }
        return null
    }

    private fun tapNodeOrPoint(node: AccessibilityNodeInfo) {
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            step("Dialog diketuk lewat label")
            return
        }
        val rect = Rect()
        node.getBoundsInScreen(rect)
        tapPoint(rect.centerX(), rect.centerY())
    }

    /**
     * Ketuk titik lewat gestur aksesibilitas. Overlay kunci sentuhan dibuat
     * tidak bisa disentuh sesaat supaya gestur agen sampai ke dialog, lalu
     * kunci dipasang lagi begitu gestur selesai.
     */
    private fun tapPoint(x: Int, y: Int) {
        val service = InputService.ctx
        if (service == null) {
            finish(false, "Aksesibilitas Remote HP Input belum menyala, dialog tidak bisa diketuk")
            return
        }
        setLockTouchable(false)
        main.postDelayed({
            if (!isRunning) {
                setLockTouchable(true)
                return@postDelayed
            }
            service.tapAt(x.toFloat(), y.toFloat()) { ok ->
                main.post {
                    setLockTouchable(true)
                    step(if (ok) "Dialog diketuk" else "Ketukan dialog gagal terkirim")
                }
            }
        }, 200)
    }

    private fun wakeScreen(ctx: Context) {
        try {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            @Suppress("DEPRECATION")
            wakeLock = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "remotehp:chain"
            ).apply { acquire(125_000) }
        } catch (e: Exception) {
            Log.d(logTag, "wakeLock gagal: ${e.message}")
        }
    }

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun installTouchLock(ctx: Context): Boolean {
        return try {
            val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            windowManager = wm
            val lock = FrameLayout(ctx).apply {
                setBackgroundColor(Color.argb(70, 10, 18, 38))
                setOnTouchListener { _, _ -> true }
            }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )
            wm.addView(lock, lp)
            lockView = lock
            lockParams = lp

            val density = ctx.resources.displayMetrics.density
            val pill = TextView(ctx).apply {
                text = "🔒 Remote HP\nketuk pill 3x untuk batal"
                setTextColor(Color.WHITE)
                textSize = 12f
                gravity = Gravity.CENTER
                val padH = (14 * density).toInt()
                val padV = (7 * density).toInt()
                setPadding(padH, padV, padH, padV)
                background = GradientDrawable().apply {
                    cornerRadius = 999f
                    setColor(Color.argb(225, 16, 24, 48))
                    setStroke((1 * density).toInt(), Color.argb(120, 255, 255, 255))
                }
                setOnClickListener { onPillTap() }
            }
            val pp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = (36 * density).toInt()
            }
            wm.addView(pill, pp)
            pillView = pill
            pillParams = pp
            true
        } catch (e: Exception) {
            Log.e(logTag, "installTouchLock gagal", e)
            removeTouchLock()
            false
        }
    }

    private fun setLockTouchable(touchable: Boolean) {
        val wm = windowManager ?: return
        try {
            lockParams?.let { lp ->
                lp.flags = if (touchable) {
                    lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                } else {
                    lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                }
                lockView?.let { wm.updateViewLayout(it, lp) }
            }
            pillParams?.let { pp ->
                pp.flags = if (touchable) {
                    pp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                } else {
                    pp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                }
                pillView?.let { wm.updateViewLayout(it, pp) }
            }
        } catch (e: Exception) {
            Log.d(logTag, "setLockTouchable gagal: ${e.message}")
        }
    }

    private fun onPillTap() {
        val now = System.currentTimeMillis()
        if (now - pillFirstTapAt > 1_500) {
            pillFirstTapAt = now
            pillTapCount = 1
        } else {
            pillTapCount++
        }
        if (pillTapCount >= 3) {
            cancelled = true
            step("Dibatalkan dari pill")
            finish(false, "Dibatalkan manual (ketuk pill 3x)")
        }
    }

    private fun removeTouchLock() {
        val wm = windowManager
        try {
            lockView?.let { wm?.removeView(it) }
        } catch (e: Exception) {
            Log.d(logTag, "remove lock gagal: ${e.message}")
        }
        try {
            pillView?.let { wm?.removeView(it) }
        } catch (e: Exception) {
            Log.d(logTag, "remove pill gagal: ${e.message}")
        }
        lockView = null
        pillView = null
        lockParams = null
        pillParams = null
    }

    private fun finish(success: Boolean, reason: String) {
        if (!isRunning) return
        isRunning = false
        val seconds = (System.currentTimeMillis() - startedAt) / 1000
        step("${if (success) "BERHASIL" else "GAGAL"}: $reason (${seconds} dtk)")
        currentResult = if (success) "BERHASIL: $reason" else "GAGAL: $reason"
        persist(currentResult)
        publishStatus()
        removeTouchLock()
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (e: Exception) {
            Log.d(logTag, "release wakeLock gagal: ${e.message}")
        }
        wakeLock = null
    }
}
// Build final putaran perbaikan: alur manual buka aplikasi -> Mulai Layanan.
