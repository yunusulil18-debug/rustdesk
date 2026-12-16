package com.carriez.flutter_hbb

/**
 * Penyimpanan Remote HP: mode aplikasi, daftar HP rumah terpasang di
 * pengendali (kata sandi terenkripsi Android Keystore), riwayat sambungan,
 * heartbeat status ke topik ntfy pendamping, dan kirim perintah.
 * Tidak ada rahasia yang ditanam di APK; semua dibuat per HP saat pairing.
 */

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object RemoteHpStore {
    private const val PREFS = "remote_hp_agent"
    private const val KEY_MODE = "mode"
    private const val KEY_PHONES = "phones_json"
    private const val KEY_HISTORY = "history"
    private const val KEY_ALIAS = "remote_hp_pw"

    const val MODE_HOME = "home"
    const val MODE_CONTROLLER = "controller"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun mode(context: Context): String =
        prefs(context).getString(KEY_MODE, "") ?: ""

    fun setMode(context: Context, mode: String) {
        prefs(context).edit().putString(KEY_MODE, mode).apply()
    }

    // ---------- riwayat ----------
    fun addHistory(context: Context, text: String) {
        val stamp = SimpleDateFormat("dd MMM HH:mm", Locale("id", "ID")).format(Date())
        val old = prefs(context).getString(KEY_HISTORY, "") ?: ""
        val lines = (listOf("$stamp • $text") + old.lines().filter { it.isNotBlank() })
            .take(50)
        prefs(context).edit().putString(KEY_HISTORY, lines.joinToString("\n")).apply()
    }

    fun history(context: Context): String =
        prefs(context).getString(KEY_HISTORY, "") ?: ""

    // ---------- daftar HP rumah (pengendali) ----------
    fun phones(context: Context): JSONArray {
        return try {
            JSONArray(prefs(context).getString(KEY_PHONES, "[]") ?: "[]")
        } catch (e: Exception) {
            JSONArray()
        }
    }

    fun phonesForUi(context: Context): String {
        val source = phones(context)
        val out = JSONArray()
        for (i in 0 until source.length()) {
            val item = source.optJSONObject(i) ?: continue
            out.put(
                JSONObject()
                    .put("name", item.optString("name"))
                    .put("id", item.optString("id"))
                    .put("topic", item.optString("topic"))
                    .put("hasPassword", item.optString("pw").isNotEmpty())
            )
        }
        return out.toString()
    }

    fun addPhone(
        context: Context,
        name: String,
        id: String,
        topic: String,
        password: String
    ) {
        val list = phones(context)
        val out = JSONArray()
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            if (item.optString("id") != id) out.put(item)
        }
        out.put(
            JSONObject()
                .put("name", name)
                .put("id", id)
                .put("topic", topic)
                .put("pw", encrypt(password))
        )
        prefs(context).edit().putString(KEY_PHONES, out.toString()).apply()
        addHistory(context, "HP rumah ditambah: $name")
    }

    fun removePhone(context: Context, id: String): JSONObject? {
        val list = phones(context)
        val out = JSONArray()
        var removed: JSONObject? = null
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            if (item.optString("id") == id) removed = item else out.put(item)
        }
        prefs(context).edit().putString(KEY_PHONES, out.toString()).apply()
        if (removed != null) {
            addHistory(context, "HP dicabut dari daftar: ${removed.optString("name")}")
        }
        return removed
    }

    fun phonePassword(context: Context, id: String): String {
        val list = phones(context)
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            if (item.optString("id") == id) return decrypt(item.optString("pw"))
        }
        return ""
    }

    // ---------- enkripsi kata sandi pairing ----------
    private fun secretKey(): SecretKey? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let {
            return it.secretKey
        }
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore"
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return generator.generateKey()
    }

    private fun encrypt(plain: String): String {
        if (plain.isEmpty()) return ""
        return try {
            val key = secretKey() ?: return "plain:$plain"
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
            val body = Base64.encodeToString(
                cipher.doFinal(plain.toByteArray(Charsets.UTF_8)),
                Base64.NO_WRAP
            )
            "gcm:$iv:$body"
        } catch (e: Exception) {
            Log.d("RemoteHpStore", "enkripsi gagal: ${e.message}")
            ""
        }
    }

    private fun decrypt(stored: String): String {
        if (stored.isEmpty()) return ""
        if (stored.startsWith("plain:")) return stored.removePrefix("plain:")
        return try {
            val parts = stored.split(":")
            if (parts.size != 3 || parts[0] != "gcm") return ""
            val key = secretKey() ?: return ""
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                key,
                GCMParameterSpec(128, Base64.decode(parts[1], Base64.NO_WRAP))
            )
            String(
                cipher.doFinal(Base64.decode(parts[2], Base64.NO_WRAP)),
                Charsets.UTF_8
            )
        } catch (e: Exception) {
            Log.d("RemoteHpStore", "dekripsi gagal: ${e.message}")
            ""
        }
    }

    // ---------- baterai ----------
    fun battery(context: Context): Pair<Int, Boolean> {
        val intent = context.registerReceiver(
            null,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        ) ?: return Pair(-1, false)
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else -1
        return Pair(percent, charging)
    }

    // ---------- ntfy: perintah + heartbeat ----------
    fun statusTopic(topic: String): String = "$topic-st"

    fun publish(topic: String, message: String): Boolean {
        return try {
            val conn = URL("https://ntfy.sh/$topic").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.doOutput = true
            conn.outputStream.use { it.write(message.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            conn.disconnect()
            code in 200..299
        } catch (e: Exception) {
            Log.d("RemoteHpStore", "publish gagal: ${e.message}")
            false
        }
    }

    fun publishHeartbeat(context: Context, stage: String = "", result: String = "") {
        if (mode(context) == MODE_CONTROLLER) return
        val topic = RemoteHpPrefs.topic(context)
        val (percent, charging) = battery(context)
        val payload = JSONObject()
            .put("ts", System.currentTimeMillis() / 1000)
            .put("ready", MainService.isReady)
            .put("input", InputService.isOpen)
            .put("overlay", RemoteHpChain.canDrawOverlay(context))
            .put("agent", RemoteHpPrefs.isEnabled(context))
            .put("battery", percent)
            .put("charging", charging)
            .put("stage", stage)
            .put("result", result)
            .put("chain", RemoteHpChain.isRunning)
            .toString()
        publish(statusTopic(topic), payload)
    }

    /** Ambil heartbeat terakhir; null bila tidak ada/tidak terbaca. */
    fun fetchHeartbeat(topic: String, sinceSeconds: Long = 12 * 3600): JSONObject? {
        return try {
            val since = System.currentTimeMillis() / 1000 - sinceSeconds
            val url = URL("https://ntfy.sh/${statusTopic(topic)}/json?poll=1&since=$since")
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            var last: JSONObject? = null
            conn.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (line.isBlank()) continue
                    try {
                        val event = JSONObject(line)
                        if (event.optString("event") == "message") {
                            last = JSONObject(event.optString("message"))
                        }
                    } catch (e: Exception) {
                        // Baris rusak dilewati.
                    }
                }
            }
            conn.disconnect()
            last
        } catch (e: Exception) {
            Log.d("RemoteHpStore", "fetchHeartbeat gagal: ${e.message}")
            null
        }
    }
}
