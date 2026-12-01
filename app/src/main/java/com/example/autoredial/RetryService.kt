package com.example.autoredial

import android.annotation.SuppressLint
import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.CallLog
import android.telecom.TelecomManager
import android.telephony.TelephonyManager

class RetryService : Service() {

    @Volatile private var stopped = false
    private var worker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Auto redial", NotificationManager.IMPORTANCE_LOW)
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setContentTitle("Auto Redial is running")
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, notification)
        }

        if (worker?.isAlive != true) {
            stopped = false
            worker = Thread { runLoop() }.also { it.start() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopped = true
        worker?.interrupt()
        prefs().edit().putBoolean("running", false).apply()
        super.onDestroy()
    }

    private fun prefs() = getSharedPreferences("cfg", MODE_PRIVATE)

    private fun status(text: String) = prefs().edit().putString("status", text).apply()

    private fun runLoop() {
        val p = prefs()
        val number = p.getString("number", null) ?: return stopSelf()
        val name = p.getString("name", number)
        val retries = p.getInt("retries", 0)
        val delay = p.getInt("delay", 10)
        val minTalk = p.getInt("talk", 1)
        val total = retries + 1
        p.edit().putBoolean("running", true).apply()

        try {
            for (attempt in 1..total) {
                status("Attempt $attempt of $total: calling $name…")
                val startTime = System.currentTimeMillis()
                placeCall(number)

                // wait for the call to begin (up to 30s), then for it to end
                if (waitForCall(true, 30_000)) waitForCall(false, Long.MAX_VALUE)
                Thread.sleep(2000) // let Android write the call log entry

                val talked = lastOutgoingDuration(startTime)
                if (talked >= minTalk) {
                    status("Call answered (talk time ${talked}s). Done.")
                    return
                }
                if (attempt < total) {
                    for (s in delay downTo 1) {
                        status("No answer / busy. Retry ${attempt} of $retries in ${s}s")
                        Thread.sleep(1000)
                    }
                }
            }
            status("Finished: not answered after $total attempts")
        } catch (e: InterruptedException) {
            status("Stopped")
        } finally {
            stopSelf()
        }
    }

    @SuppressLint("MissingPermission")
    private fun placeCall(number: String) {
        val tc = getSystemService(TelecomManager::class.java)
        val clean = number.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
        tc.placeCall(Uri.fromParts("tel", clean, null), Bundle())
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    private fun waitForCall(active: Boolean, timeoutMs: Long): Boolean {
        val tm = getSystemService(TelephonyManager::class.java)
        val end = if (timeoutMs == Long.MAX_VALUE) Long.MAX_VALUE
                  else System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (stopped) throw InterruptedException()
            val isActive = tm.callState != TelephonyManager.CALL_STATE_IDLE
            if (isActive == active) return true
            Thread.sleep(300)
        }
        return false
    }

    @SuppressLint("MissingPermission")
    private fun lastOutgoingDuration(since: Long): Int {
        contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(CallLog.Calls.DURATION),
            "${CallLog.Calls.TYPE}=? AND ${CallLog.Calls.DATE}>=?",
            arrayOf(CallLog.Calls.OUTGOING_TYPE.toString(), (since - 5000).toString()),
            "${CallLog.Calls.DATE} DESC"
        )?.use { if (it.moveToFirst()) return it.getInt(0) }
        return 0
    }

    companion object { private const val CHANNEL = "redial" }
}
