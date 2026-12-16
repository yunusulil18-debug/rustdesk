package com.carriez.flutter_hbb

/**
 * Pendengar perintah Remote HP: koneksi keluar ke ntfy.sh pada topik rahasia
 * per HP. Pesan "BUKA" menjalankan rantai bangun layar sekali. Layanan ini
 * tidak mengetuk apa pun sendiri dan diam saat aplikasi dibuka manual.
 */

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.concurrent.thread

class RemoteHpAgentService : Service() {
    private val logTag = "RemoteHpAgent"
    @Volatile private var listening = false
    private var connection: HttpURLConnection? = null
    private var lastMessageId: String? = null
    private var sinceUnix: Long = System.currentTimeMillis() / 1000

    companion object {
        private const val CHANNEL_ID = "remote_hp_agent"
        private const val NOTIFICATION_ID = 4201

        fun startIfEnabled(context: Context) {
            if (!RemoteHpPrefs.isEnabled(context)) return
            // Pastikan topik per HP sudah dibuat sebelum mendengarkan.
            RemoteHpPrefs.topic(context)
            val intent = Intent(context, RemoteHpAgentService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                Log.d("RemoteHpAgent", "startIfEnabled gagal: ${e.message}")
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, RemoteHpAgentService::class.java))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        listening = true
        thread(name = "remote-hp-ntfy") { listenLoop() }
        thread(name = "remote-hp-heartbeat") {
            while (listening) {
                RemoteHpStore.publishHeartbeat(this)
                try {
                    Thread.sleep(30_000)
                } catch (e: InterruptedException) {
                    break
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onDestroy() {
        listening = false
        try {
            connection?.disconnect()
        } catch (e: Exception) {
            Log.d(logTag, "disconnect gagal: ${e.message}")
        }
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Agen Remote HP",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Pendengar perintah bangun layar Remote HP"
                    setShowBadge(false)
                }
            )
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, RemoteHpActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_stat_logo)
            .setContentTitle("Agen Remote HP aktif")
            .setContentText("Menunggu perintah bangun layar")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun listenLoop() {
        var backoffMs = 5_000L
        while (listening) {
            try {
                listenOnce()
                backoffMs = 5_000L
            } catch (e: Exception) {
                if (listening) {
                    Log.d(logTag, "koneksi ntfy putus: ${e.message}, coba lagi ${backoffMs / 1000} dtk")
                }
            }
            if (!listening) break
            try {
                Thread.sleep(backoffMs)
            } catch (e: InterruptedException) {
                break
            }
            backoffMs = minOf(backoffMs * 2, 60_000L)
        }
    }

    private fun listenOnce() {
        val topic = RemoteHpPrefs.topic(this)
        val since = URLEncoder.encode(sinceUnix.toString(), "UTF-8")
        val url = URL("https://ntfy.sh/$topic/json?since=$since")
        val conn = url.openConnection() as HttpURLConnection
        connection = conn
        conn.connectTimeout = 15_000
        conn.readTimeout = 0
        conn.setRequestProperty("Accept", "application/x-ndjson")
        val reader = BufferedReader(InputStreamReader(conn.inputStream, "UTF-8"))
        while (listening) {
            val line = reader.readLine() ?: break
            if (line.isBlank()) continue
            handleLine(line)
        }
        reader.close()
        conn.disconnect()
    }

    private fun handleLine(line: String) {
        try {
            val json = JSONObject(line)
            if (json.optString("event") != "message") return
            val id = json.optString("id")
            if (id.isNotEmpty() && id == lastMessageId) return
            lastMessageId = id
            val time = json.optLong("time", 0)
            if (time > 0) sinceUnix = time + 1
            val message = json.optString("message").trim().uppercase()
            Log.d(logTag, "perintah masuk: $message")
            if (message.startsWith("BUKA")) {
                RemoteHpChain.start(this, "perintah jarak jauh")
            } else if (message.startsWith("CABUT")) {
                // Pengendali mencabut HP ini: topik lama dimatikan, agen
                // pindah ke topik baru yang hanya diketahui HP ini.
                RemoteHpPrefs.rotateTopic(this)
                RemoteHpStore.addHistory(this, "Akses pengendali dicabut, topik diganti")
                try {
                    connection?.disconnect()
                } catch (e: Exception) {
                    Log.d(logTag, "disconnect sesudah CABUT gagal: ${e.message}")
                }
            }
        } catch (e: Exception) {
            Log.d(logTag, "baris ntfy tidak terbaca: ${e.message}")
        }
    }
}
