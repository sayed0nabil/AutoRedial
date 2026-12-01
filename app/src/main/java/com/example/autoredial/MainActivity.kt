package com.example.autoredial

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.ContactsContract
import android.text.InputType
import android.view.Gravity
import android.widget.*

class MainActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var contactTv: TextView
    private lateinit var statusTv: TextView
    private lateinit var retriesEt: EditText
    private lateinit var delayEt: EditText
    private lateinit var talkEt: EditText
    private lateinit var toggleBtn: Button

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        runOnUiThread { refresh() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("cfg", MODE_PRIVATE)

        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        val pickBtn = Button(this).apply {
            text = "Select contact"
            setOnClickListener {
                startActivityForResult(
                    Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI),
                    REQ_PICK
                )
            }
        }
        contactTv = TextView(this).apply { textSize = 18f; gravity = Gravity.CENTER_HORIZONTAL }

        retriesEt = numberField("Number of retries", prefs.getInt("retries", 5).toString())
        delayEt = numberField("Seconds between retries", prefs.getInt("delay", 30).toString())
        talkEt = numberField(
            "Seconds of talk time to count as answered",
            prefs.getInt("talk", 1).toString()
        )

        toggleBtn = Button(this).apply { setOnClickListener { onToggle() } }
        statusTv = TextView(this).apply { textSize = 16f; setPadding(0, pad, 0, 0) }

        root.addView(pickBtn)
        root.addView(contactTv)
        root.addView(label("Number of retries"))
        root.addView(retriesEt)
        root.addView(label("Seconds between retries (after call ends)"))
        root.addView(delayEt)
        root.addView(label("Seconds of talk time to count as answered"))
        root.addView(talkEt)
        root.addView(toggleBtn)
        root.addView(statusTv)
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun label(t: String) = TextView(this).apply { text = t; setPadding(0, 24, 0, 0) }

    private fun numberField(hintText: String, value: String) = EditText(this).apply {
        hint = hintText
        setText(value)
        inputType = InputType.TYPE_CLASS_NUMBER
    }

    override fun onResume() {
        super.onResume()
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        refresh()
    }

    override fun onPause() {
        prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        super.onPause()
    }

    private fun refresh() {
        val name = prefs.getString("name", null)
        val number = prefs.getString("number", null)
        contactTv.text = if (number == null) "No contact selected" else "$name\n$number"
        statusTv.text = "Status: " + prefs.getString("status", "Idle")
        toggleBtn.text = if (prefs.getBoolean("running", false)) "STOP" else "START"
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK && resultCode == RESULT_OK && data?.data != null) {
            contentResolver.query(
                data.data!!,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ), null, null, null
            )?.use {
                if (it.moveToFirst()) {
                    prefs.edit()
                        .putString("name", it.getString(0))
                        .putString("number", it.getString(1))
                        .apply()
                }
            }
        }
    }

    private fun onToggle() {
        if (prefs.getBoolean("running", false)) {
            stopService(Intent(this, RetryService::class.java))
            return
        }
        if (prefs.getString("number", null) == null) {
            Toast.makeText(this, "Select a contact first", Toast.LENGTH_SHORT).show()
            return
        }
        val missing = requiredPermissions().filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), REQ_PERM)
            return
        }
        startRetrying()
    }

    private fun requiredPermissions(): List<String> {
        val list = mutableListOf(
            Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG
        )
        if (Build.VERSION.SDK_INT >= 33) list += Manifest.permission.POST_NOTIFICATIONS
        return list
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (code == REQ_PERM) {
            if (results.all { it == PackageManager.PERMISSION_GRANTED }) startRetrying()
            else Toast.makeText(this, "All permissions are required", Toast.LENGTH_LONG).show()
        }
    }

    private fun startRetrying() {
        prefs.edit()
            .putInt("retries", retriesEt.text.toString().toIntOrNull() ?: 0)
            .putInt("delay", delayEt.text.toString().toIntOrNull() ?: 10)
            .putInt("talk", talkEt.text.toString().toIntOrNull() ?: 1)
            .putString("status", "Starting…")
            .apply()
        startForegroundService(Intent(this, RetryService::class.java))
    }

    companion object {
        private const val REQ_PICK = 1
        private const val REQ_PERM = 2
    }
}
