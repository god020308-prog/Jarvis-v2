package com.jarvis.ai

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*

object Cfg {
    fun key(c: android.content.Context): String =
        c.getSharedPreferences("jarvis", 0).getString("key", "") ?: ""
}

class MainActivity : Activity() {
    private val cyan = Color.parseColor("#00E5FF")
    private lateinit var status: TextView
    private lateinit var keyBox: EditText

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(56, 120, 56, 56)
            setBackgroundColor(Color.parseColor("#02060F"))
        }
        col.addView(TextView(this).apply {
            text = "J A R V I S"; textSize = 36f; setTextColor(cyan); gravity = Gravity.CENTER
            setShadowLayer(24f, 0f, 0f, cyan)
        })
        col.addView(TextView(this).apply {
            text = "Your Personal AI Assistant"; textSize = 14f
            setTextColor(Color.parseColor("#8FB8C8")); gravity = Gravity.CENTER; setPadding(0, 8, 0, 56)
        })
        keyBox = EditText(this).apply {
            hint = "Gemini API Key"; setHintTextColor(Color.GRAY); setTextColor(Color.WHITE)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(Cfg.key(this@MainActivity))
        }
        col.addView(keyBox)
        col.addView(btn("1. Overlay permission") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        col.addView(btn("2. Mic + Notification permission") {
            val p = mutableListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA, Manifest.permission.READ_CONTACTS)
            if (Build.VERSION.SDK_INT >= 33) p.add(Manifest.permission.POST_NOTIFICATIONS)
            requestPermissions(p.toTypedArray(), 12)
        })
        col.addView(btn("3. Accessibility ON karein (JARVIS)") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        col.addView(btn("4. START JARVIS") { start() })
        status = TextView(this).apply { setTextColor(Color.parseColor("#8FB8C8")); setPadding(0, 48, 0, 0) }
        col.addView(status)
        setContentView(ScrollView(this).apply { addView(col) })
    }

    override fun onResume() {
        super.onResume()
        val ok = { v: Boolean -> if (v) "✓" else "✗" }
        status.text = "Overlay ${ok(Settings.canDrawOverlays(this))}   " +
            "Mic ${ok(checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)}   " +
            "Accessibility ${ok(JarvisAccessibilityService.instance != null)}"
    }

    private fun btn(t: String, f: () -> Unit) = Button(this).apply {
        text = t; setTextColor(cyan); isAllCaps = false
        background = GradientDrawable().apply { setColor(0x2200E5FF); setStroke(3, cyan); cornerRadius = 24f }
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 28 }
        setOnClickListener { f() }
    }

    private fun start() {
        val key = keyBox.text.toString().trim()
        if (key.isEmpty()) { Toast.makeText(this, "Pehle Gemini API key daalein", Toast.LENGTH_LONG).show(); return }
        getSharedPreferences("jarvis", 0).edit().putString("key", key).apply()
        if (!Settings.canDrawOverlays(this) ||
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Pehle step 1 aur 2 poore karein", Toast.LENGTH_LONG).show(); return
        }
        startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), 11)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(rc: Int, res: Int, data: Intent?) {
        super.onActivityResult(rc, res, data)
        if (rc == 11 && res == RESULT_OK && data != null) {
            startForegroundService(Intent(this, JarvisService::class.java).putExtra("code", res).putExtra("data", data))
            moveTaskToBack(true)
        }
    }
}
