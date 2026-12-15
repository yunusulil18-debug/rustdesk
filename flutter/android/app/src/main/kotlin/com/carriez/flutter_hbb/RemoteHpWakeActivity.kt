package com.carriez.flutter_hbb

/**
 * Aktivitas transparan sekali jalan: tampil di atas layar kunci, menyalakan
 * layar, dan meminta keyguard dibuka. PIN tidak bisa dilewati; bila keyguard
 * menolak, rantai berhenti dengan alasan tertulis. Tidak ada tampilan dan
 * aktivitas ini tidak pernah muncul saat aplikasi dibuka manual.
 */

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.WindowManager

class RemoteHpWakeActivity : Activity() {
    private var reported = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val keyguard = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (!keyguard.isKeyguardLocked) {
            report(true)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            keyguard.requestDismissKeyguard(
                this,
                object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() = report(true)
                    override fun onDismissError() = report(false)
                    override fun onDismissCancelled() = report(false)
                }
            )
        } else {
            // Jalur lama memakai FLAG_DISMISS_KEYGUARD di atas; beri jeda
            // sebentar lalu periksa keadaan keyguard apa adanya.
            window.decorView.postDelayed({
                report(!keyguard.isKeyguardLocked)
            }, 800)
        }
    }

    private fun report(unlocked: Boolean) {
        if (reported) return
        reported = true
        RemoteHpChain.onKeyguardResult(this, unlocked)
        finish()
    }
}
